package io.github.mikadolebg.backsoundcompanion

import org.json.JSONException
import org.json.JSONObject

/**
 * The PS4's own discovery, which Remote Play finds consoles with: a console that is on answers a
 * datagram to its port 987 with a few lines, its name among them.
 */
object Discovery {
    const val PORT = 987

    val REQUEST = "SRCH * HTTP/1.1\ndevice-discovery-protocol-version:00020020\n\n".toByteArray()

    private const val FIELD_MAX = 64

    /** A PS4: the [name] its owner gave it, and an [id] that stays when its address changes. */
    data class Ps4(val id: String, val name: String)

    /** The PS4 that sent [answer]; null for one in rest mode or anything else. */
    fun ps4(answer: String): Ps4? {
        val lines = answer.lines()
        if (!Regex("HTTP/1\\.\\d 200\\b.*").matches(lines.first())) return null
        val fields = lines.drop(1).filter { ':' in it }
            .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        if (fields["host-type"] != "PS4") return null
        fun field(name: String) = fields[name].orEmpty().filterNot(Char::isISOControl).take(FIELD_MAX)
        return Ps4(field("host-id"), field("host-name").ifBlank { "PS4" })
    }

    /** What BackSound's page is set to: its [microphone] takes the sound of the device that shows it. */
    data class Page(val microphone: Boolean)

    /**
     * BackSound's page, from [status], what /api/status answers; null for another app's: one of
     * the console may have a page on the same ports, with a status of its own.
     */
    fun page(status: String): Page? = try {
        JSONObject(status).run { if (has("path") && has("mic_enabled")) Page(optInt("mic_enabled") != 0) else null }
    } catch (_: JSONException) {
        null
    }
}
