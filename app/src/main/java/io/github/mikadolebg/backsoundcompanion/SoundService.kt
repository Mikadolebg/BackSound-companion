package io.github.mikadolebg.backsoundcompanion

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.max

/** What a console is sent: what the microphone hears, or what the device plays (from Android 10). */
enum class Sound { MICROPHONE, DEVICE }

/**
 * Sends a sound of this device to a console, which plays it over its game: until it is told to
 * stop, whether the app is shown or not. All but the sending itself is on the main thread.
 */
class SoundService : Service() {
    /** A sound for the console at [place]; [live] once the console takes it. */
    data class Sending(val place: String, val sound: Sound, val live: Boolean)

    interface Listener {
        /** [why] it ended, one of the page's own texts; null when it was asked to. */
        fun onSending(sending: Sending?, why: String?)

        /** The loudest of the last tenth of a second, from 0 to 1. */
        fun onLevel(peak: Float)
    }

    private val main = Handler(Looper.getMainLooper())
    private var sender: Sender? = null
    private var projection: MediaProjection? = null
    /** The last start: a stop does not reach one still on its way here. */
    private var start = 0

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        start = startId
        if (intent == null || intent.action == STOP) {
            finish(null)
            return START_NOT_STICKY
        }
        letGo()
        val sound = Sound.valueOf(requireNotNull(intent.getStringExtra(SOUND)))
        val console = intent.console()
        showNotification(sound, console.name)
        val recorder = recorder(sound, intent)
        if (recorder == null) {
            finish(UNAVAILABLE)
            return START_NOT_STICKY
        }
        sender = Sender(recorder, console).apply { start() }
        running = this
        tell(Sending(console.place, sound, live = false))
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        letGo()
        if (running === this) {
            running = null
            tell(null)
        }
    }

    private fun finish(why: String?) {
        letGo()
        running = null
        tell(null, why)
        @Suppress("DEPRECATION") // its replacement is of Android 7
        stopForeground(true)
        stopSelf(start)
    }

    private fun letGo() {
        sender?.cancel()
        sender = null
        projection?.stop()
        projection = null
    }

    /** Null when Android does not give it: the permission taken back, another app's call. */
    private fun recorder(sound: Sound, intent: Intent): AudioRecord? = try {
        val recorder =
            if (sound == Sound.DEVICE && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) deviceSound(intent)
            else microphone()
        recorder.takeIf { it.state == AudioRecord.STATE_INITIALIZED } ?: null.also { recorder.release() }
    } catch (_: SecurityException) {
        null
    } catch (_: UnsupportedOperationException) {
        null
    }

    @SuppressLint("MissingPermission") // RemoteActivity asks for it
    private fun microphone() = AudioRecord(
        MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT, bufferSize(),
    )

    // RemoteActivity asks for the permission; the other annotation comes with a library, AndroidX.
    @SuppressLint("MissingPermission", "UseRequiresApi")
    @TargetApi(Build.VERSION_CODES.Q)
    private fun deviceSound(intent: Intent): AudioRecord {
        @Suppress("DEPRECATION") // its replacement is of Android 13
        val consent = requireNotNull(intent.getParcelableExtra<Intent>(CONSENT))
        val given = (getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager)
            .getMediaProjection(Activity.RESULT_OK, consent) ?: throw SecurityException("consent used up")
        projection = given
        given.registerCallback(object : MediaProjection.Callback() {
            // From Android's own notice of it, or with the screen locked.
            override fun onStop() {
                if (projection === given) finish(null)
            }
        }, main)
        // The apps that refuse it, and calls, are left out by Android.
        val played = AudioPlaybackCaptureConfiguration.Builder(given)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder()
            .setSampleRate(RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build()
        return AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufferSize())
            .setAudioPlaybackCaptureConfig(played)
            .build()
    }

    private fun bufferSize() = max(
        AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT), 4 * BLOCK,
    )

    /** Records and sends, until [on] is false or the console ends it. */
    private inner class Sender(private val recorder: AudioRecord, private val console: Console) : Thread("sound") {
        @Volatile private var on = true
        @Volatile private var plain: Socket? = null

        /** Ends at once a wait for a console that is slow, or gone. */
        fun cancel() {
            on = false
            try {
                plain?.close()
            } catch (_: IOException) {
                // Closed all the same.
            }
        }

        override fun run() {
            var why = REFUSED
            try {
                connect().use { socket ->
                    // Closing it ends a send that waits for a console that is gone.
                    thread(name = "sound's end") { socket.use(SoundSocket::awaitEnd) }
                    main.post { if (on) sending?.let { tell(it.copy(live = true)) } }
                    why = ENDED
                    if (!record(socket)) why = UNAVAILABLE
                }
            } catch (_: IOException) {
                // Said by why.
            } finally {
                recorder.release()
            }
            main.post { if (on) finish(why) }
        }

        private fun connect(): SoundSocket {
            val (host, port) = console.address to console.port
            val plain = Socket()
            this.plain = plain
            try {
                if (!on) throw IOException("cancelled")
                plain.tcpNoDelay = true
                // Late sound is worth nothing: little of it may wait here.
                plain.sendBufferSize = 8 * BLOCK
                plain.connect(InetSocketAddress(host, port), TIMEOUT_MS)
                plain.soTimeout = TIMEOUT_MS
                val secure = ConsoleKeys(this@SoundService).sockets(console.id).createSocket(plain, host, port, true)
                return SoundSocket(plain, secure, console.place).apply { open() }
            } catch (e: IOException) {
                plain.close()
                throw e
            }
        }

        /** False when there is nothing to record from any more. */
        private fun record(socket: SoundSocket): Boolean {
            val block = ByteArray(BLOCK)
            var peak = 0
            var sent = 0
            if (on) recorder.startRecording()
            while (on) {
                val size = recorder.read(block, 0, block.size)
                if (size <= 0) return !on
                socket.send(block, size)
                peak = max(peak, peak(block, size))
                sent++
                if (sent % BLOCKS_OF_LEVEL == 0) {
                    val level = peak / 32768f
                    main.post { if (on) listener?.onLevel(level) }
                    peak = 0
                }
                if (sent % BLOCKS_OF_PING == 0) socket.ping()
            }
            return true
        }

        private fun peak(block: ByteArray, size: Int): Int {
            var peak = 0
            for (i in 0 until size - 1 step 2)
                peak = max(peak, abs((block[i + 1].toInt() shl 8) or (block[i].toInt() and 0xff)))
            return peak
        }
    }

    @Suppress("DEPRECATION") // the action's builder before Android 6
    private fun showNotification(sound: Sound, console: String) {
        val text = if (sound == Sound.DEVICE) R.string.sending_device else R.string.sending_microphone
        val open = Intent(this, ConsolesActivity::class.java)
            .setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val stop = Intent(this, SoundService::class.java).setAction(STOP)
        val fixed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        val stopIt = PendingIntent.getService(this, 0, stop, fixed)
        val notification = notificationBuilder()
            .setSmallIcon(R.drawable.sound)
            .setColor(ACCENT)
            .setContentTitle(getString(text, console))
            .setContentIntent(PendingIntent.getActivity(this, 0, open, fixed))
            .setOngoing(true)
            .addAction(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
                    Notification.Action.Builder(null as Icon?, getString(R.string.stop), stopIt).build()
                else Notification.Action.Builder(0, getString(R.string.stop), stopIt).build(),
            )
            .build()
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> startForeground(
                NOTIFICATION, notification,
                if (sound == Sound.DEVICE) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                else ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
            else -> startForeground(NOTIFICATION, notification)
        }
    }

    @Suppress("DEPRECATION") // the builder before Android 8
    private fun notificationBuilder(): Notification.Builder {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O)
            return Notification.Builder(this).setPriority(Notification.PRIORITY_LOW)
        val channel = NotificationChannel(CHANNEL, getString(R.string.sound_channel), NotificationManager.IMPORTANCE_LOW)
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        return Notification.Builder(this, CHANNEL)
    }

    companion object {
        /** What is being sent, and who is told of it. */
        var sending: Sending? = null
            private set
        private var listener: Listener? = null
        /** Why it ended, when there was no listener to tell. */
        private var missed: String? = null
        @SuppressLint("StaticFieldLeak") // from its start to its end only
        private var running: SoundService? = null

        /** With the [consent] Android asked for, for the device's sound. Replaces what is being sent. */
        fun start(context: Context, console: Console, sound: Sound, consent: Intent? = null) {
            val intent = Intent(context, SoundService::class.java)
                .putConsole(console)
                .putExtra(SOUND, sound.name)
                .putExtra(CONSENT, consent)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun stop() {
            running?.finish(null)
        }

        /** Tells [listener] how things are, then of each change; null for none. */
        fun follow(listener: Listener?) {
            this.listener = listener ?: return run { this.listener = null }
            listener.onSending(sending, missed)
            missed = null
        }

        private fun tell(sending: Sending?, why: String? = null) {
            this.sending = sending
            missed = why.takeIf { listener == null }
            listener?.onSending(sending, why)
        }

        /** The page's own texts, in the console's language. */
        private const val REFUSED = "page.mic_refused"
        private const val ENDED = "page.mic_ended"
        private const val UNAVAILABLE = "page.mic_unavailable"

        private const val SOUND = "sound"
        private const val CONSENT = "consent"
        private const val STOP = "stop"

        private const val CHANNEL = "sound"
        private const val NOTIFICATION = 1
        private const val ACCENT = 0x3d8bff

        private const val RATE = 48000
        /** 20 ms of stereo in 16 bits, as the page sends it. */
        private const val BLOCK = RATE / 50 * 4
        private const val BLOCKS_OF_LEVEL = 5
        private const val BLOCKS_OF_PING = 50
        private const val TIMEOUT_MS = 5000
    }
}
