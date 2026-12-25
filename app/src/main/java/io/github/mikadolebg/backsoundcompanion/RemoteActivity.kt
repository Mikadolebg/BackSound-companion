package io.github.mikadolebg.backsoundcompanion

import android.Manifest.permission.POST_NOTIFICATIONS
import android.Manifest.permission.RECORD_AUDIO
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.graphics.Color
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import android.window.OnBackInvokedDispatcher

/**
 * A console's remote control: the page its service serves, so that the app does what the
 * console's version of BackSound does, in the console's language. What a page cannot do alone
 * in an app is done here: the files it adds are picked with Android's own screen, and the
 * sound its microphone panel sends is [SoundService]'s, once Android's permissions are given.
 */
class RemoteActivity : Activity() {
    private lateinit var console: Console
    private lateinit var page: WebView
    private lateinit var network: LocalNetwork
    private lateinit var keys: ConsoleKeys
    private lateinit var panel: MicrophonePanel

    /** The page has its microphone panel when it is secure only. */
    private var secure = false
    /** The page is there, or on its way; false until a network, and once it failed to load. */
    private var loaded = false

    /** What the page waits for: the files picked, the sound to send. */
    private var picking: ValueCallback<Array<Uri>>? = null
    private var asked: Sound? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_remote)
        keepClear(findViewById(R.id.band), findViewById(R.id.content))
        console = intent.console()
        secure = console.microphone
        keys = ConsoleKeys(this)
        title = console.name
        findViewById<TextView>(R.id.name).text = console.name
        findViewById<TextView>(R.id.gone_title).text = getString(R.string.gone, console.name)
        findViewById<TextView>(R.id.gone_how).text = getString(R.string.gone_how, getString(R.string.remote_path))
        findViewById<View>(R.id.back).setOnClickListener { leave() }
        findViewById<View>(R.id.retry).setOnClickListener { load() }
        page = findViewById(R.id.page)
        setUpPage()
        panel = MicrophonePanel(page, console.place, ::ask)
        network = LocalNetwork(this) { place ->
            // The page's own connections, and the sound's, go through the consoles' network too.
            network.bindProcess(place?.network)
            if (!loaded) if (place != null) load() else showGone()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, ::leave)
    }

    override fun onStart() {
        super.onStart()
        network.start()
        page.onResume()
        SoundService.follow(panel)
    }

    override fun onStop() {
        super.onStop()
        SoundService.follow(null)
        page.onPause()
        network.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        // Not in onStop(): files are sent on while Android's screen picks more, or another app shows.
        network.bindProcess(null)
        (page.parent as ViewGroup).removeView(page)
        page.destroy()
    }

    @SuppressLint("SetJavaScriptEnabled") // the console's own page, and no other: see isConsole()
    private fun setUpPage() {
        page.setBackgroundColor(Color.TRANSPARENT) // the screen's own, until the page is there
        page.settings.run {
            javaScriptEnabled = true
            // Where the page keeps which of its parts are folded.
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
        }
        page.webViewClient = Loading()
        page.webChromeClient = Asking()
    }

    /** [uri] is the console's page, secure or not: nothing else opens, or is given anything, here. */
    private fun isConsole(uri: Uri) = uri.scheme in setOf("http", "https") && uri.authority == console.place

    private inner class Loading : WebViewClient() {
        @Deprecated("Android's newer one calls it, from 7 on")
        override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
            val uri = Uri.parse(url)
            if (!isConsole(uri)) return true
            // The page leads to its secure self when the microphone is turned on meanwhile.
            secure = uri.scheme == "https"
            return false
        }

        @SuppressLint("WebViewClientOnReceivedSslError") // only for the key this console is known by
        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            if (Uri.parse(error.url).authority != console.place) return handler.cancel()
            val key = ConsoleKeys.of(error.certificate)
            if (key == null) {
                handler.cancel()
                return loadPlain()
            }
            when (keys.isKnown(console.id, key)) {
                true -> handler.proceed()
                false -> askAboutKey(key, handler)
                null -> {
                    keys.keep(console.id, key)
                    handler.proceed()
                }
            }
        }

        @Deprecated("Android's newer one calls it for the page itself, from 6 on")
        override fun onReceivedError(view: WebView, code: Int, description: String?, url: String) =
            pageFailed(Uri.parse(url))

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
            if (request.isForMainFrame) pageFailed(request.url)
        }

        private fun pageFailed(uri: Uri) {
            // The page asked for last, not a secure one just given up.
            if (uri.scheme == scheme()) failed()
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (url == NOTHING) return finish()
            findViewById<View>(R.id.loading).show(false)
            page.show(loaded)
            panel.takeOver()
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            recreate()
            return true
        }
    }

    private inner class Asking : WebChromeClient() {
        override fun onShowFileChooser(
            view: WebView,
            picked: ValueCallback<Array<Uri>>,
            params: FileChooserParams,
        ): Boolean {
            picking?.onReceiveValue(null)
            picking = picked
            val pick = Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                // Ogg files, Opus among them, are not always told as audio.
                .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/*", "application/ogg"))
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, params.mode == FileChooserParams.MODE_OPEN_MULTIPLE)
            try {
                startActivityForResult(pick, PICK_FILES)
            } catch (_: ActivityNotFoundException) {
                filesPicked(null)
            }
            return true
        }
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (request == SHARE_SOUND) return if (result == RESULT_OK) send(data) else notSent(null)
        if (request != PICK_FILES) return
        val several = data?.clipData?.let { clip -> List(clip.itemCount) { clip.getItemAt(it).uri } }
        filesPicked((several ?: listOfNotNull(data?.data)).takeIf { result == RESULT_OK && it.isNotEmpty() })
    }

    private fun filesPicked(files: List<Uri>?) {
        picking?.onReceiveValue(files?.toTypedArray())
        picking = null
    }

    /** Asks Android for what [sound] needs, then sends it. */
    private fun ask(sound: Sound) {
        asked = sound
        // Given with the installation before Android 6.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return askToShare()
        val needed = mutableListOf(RECORD_AUDIO)
        // For the notification that stops it: asked for, not required.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) needed += POST_NOTIFICATIONS
        val missing = needed.filter { checkSelfPermission(it) != PERMISSION_GRANTED }
        if (missing.isEmpty()) askToShare() else requestPermissions(missing.toTypedArray(), MAY_RECORD)
    }

    override fun onRequestPermissionsResult(request: Int, permissions: Array<String>, results: IntArray) {
        super.onRequestPermissionsResult(request, permissions, results)
        if (request != MAY_RECORD) return
        if (checkPermission(RECORD_AUDIO, Process.myPid(), Process.myUid()) == PERMISSION_GRANTED) askToShare()
        else notSent("page.mic_denied")
    }

    /** The device's own sound comes with the screen, in Android's words: only the sound is used. */
    private fun askToShare() {
        if (asked != Sound.DEVICE) return send(null)
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
                manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            else manager.createScreenCaptureIntent(),
            SHARE_SOUND,
        )
    }

    private fun send(consent: Intent?) {
        asked?.let { SoundService.start(this, console, it, consent) }
        asked = null
    }

    private fun notSent(why: String?) {
        asked = null
        panel.ended(why)
    }

    /** The console's key is not the one it had: its data was erased, or another device answers for it. */
    private fun askAboutKey(key: String, handler: SslErrorHandler) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.key_changed, title))
            .setMessage(R.string.key_changed_how)
            .setPositiveButton(R.string.key_accept) { _, _ ->
                keys.keep(console.id, key)
                handler.proceed()
            }
            .setNegativeButton(android.R.string.cancel) { dialog, _ -> dialog.cancel() }
            .setOnCancelListener {
                handler.cancel()
                loadPlain()
            }
            .show()
    }

    /** Through the page, which asks first when that would cut the sending of a file short. */
    private fun leave() = if (loaded) page.loadUrl(NOTHING) else finish()

    @Deprecated("Called before Android 13", ReplaceWith("leave()"))
    @SuppressLint("GestureBackNavigation") // the callback of onCreate() is used from Android 13
    override fun onBackPressed() = leave()

    private fun load() {
        loaded = true
        findViewById<View>(R.id.gone).show(false)
        findViewById<View>(R.id.loading).show(true)
        page.loadUrl("${scheme()}://${console.place}/")
    }

    private fun scheme() = if (secure) "https" else "http"

    /** The remote control without its microphone, when the secure page does not open. */
    private fun loadPlain() {
        secure = false
        load()
    }

    private fun failed() = if (secure) loadPlain() else showGone()

    private fun showGone() {
        loaded = false
        findViewById<View>(R.id.loading).show(false)
        findViewById<View>(R.id.gone).show(true)
        page.show(false)
    }

    companion object {
        private const val NOTHING = "about:blank"

        private const val PICK_FILES = 1
        private const val MAY_RECORD = 2
        private const val SHARE_SOUND = 3

        fun intent(context: Context, console: Console): Intent =
            Intent(context, RemoteActivity::class.java).putConsole(console)
    }
}
