package io.github.mikadolebg.backsoundcompanion

import android.os.Build
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONObject

/**
 * Has the microphone panel of the console's page drive [SoundService], whose sound goes on when
 * the app is left, where the page's own capture ends with the page; and adds the device's own
 * sound to its microphones. [onStart] is given what the page asks to send to [place].
 */
class MicrophonePanel(private val page: WebView, private val place: String, private val onStart: (Sound) -> Unit) :
    SoundService.Listener {
    /** The page asked for the end: it is not told what it knows, as it may have asked for more since. */
    private var stopping = false
    private val script = page.resources.openRawResource(R.raw.microphone_panel).use { it.reader().readText() }

    init {
        page.addJavascriptInterface(Host(), "Companion")
    }

    /** The page is there: its panel is taken over, then told what is being sent. */
    fun takeOver() = page.evaluateJavascript(script, null)

    override fun onSending(sending: SoundService.Sending?, why: String?) {
        if (sending?.place == place) call("${if (sending.live) "live" else "starting"}(${sending.sound == Sound.DEVICE})")
        else if (!stopping) ended(why)
    }

    override fun onLevel(peak: Float) {
        if (SoundService.sending?.place == place) call("level($peak)")
    }

    /** Nothing is sent, or will be: [why], one of the page's texts, or null. */
    fun ended(why: String?) = call("ended(${why?.let(JSONObject::quote)})")

    private fun call(what: String) = page.evaluateJavascript("window.companion && companion.$what", null)

    /** What the page calls, on a thread of its own. */
    private inner class Host {
        @JavascriptInterface
        fun ready() {
            page.post { SoundService.sending?.let { onSending(it, null) } }
        }

        @JavascriptInterface
        fun start(device: Boolean) {
            page.post { onStart(if (device) Sound.DEVICE else Sound.MICROPHONE) }
        }

        @JavascriptInterface
        fun stop() {
            page.post {
                stopping = true
                if (SoundService.sending?.place == place) SoundService.stop()
                stopping = false
            }
        }

        /** The name of the device's own sound among the microphones; empty where Android does not give it. */
        @JavascriptInterface
        fun deviceSound(): String =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) page.context.getString(R.string.device_sound) else ""
    }
}
