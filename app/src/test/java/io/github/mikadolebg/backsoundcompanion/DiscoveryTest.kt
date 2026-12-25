package io.github.mikadolebg.backsoundcompanion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DiscoveryTest {
    /** What a PS4 on 10.50 answers, with a made-up host-id. */
    private val answer = """
        HTTP/1.1 200 Ok
        host-id:0123456789AB
        host-type:PS4
        host-name:PS4-470
        host-request-port:997
        device-discovery-protocol-version:00020020
        system-version:10508011
        running-app-name:BackSound
        running-app-titleid:BKSN00001
    """.trimIndent() + "\n"

    @Test
    fun `a console that is on gives its name`() {
        assertEquals("PS4-470", Discovery.ps4(answer)?.name)
        assertEquals("Salon: PS4", Discovery.ps4(answer.replace("PS4-470", "Salon: PS4"))?.name)
        assertEquals("PS4-470", Discovery.ps4(answer.replace("\n", "\r\n"))?.name)
    }

    @Test
    fun `a console is known by its id, when it gives one`() {
        assertEquals("0123456789AB", Discovery.ps4(answer)?.id)
        assertEquals("", Discovery.ps4(answer.replace("host-id:0123456789AB\n", ""))?.id)
    }

    @Test
    fun `a console in rest mode, or something else, does not count`() {
        assertNull(Discovery.ps4(answer.replace("200 Ok", "620 Server Standby")))
        assertNull(Discovery.ps4(answer.replace("host-type:PS4", "host-type:PS5")))
        assertNull(Discovery.ps4(""))
        assertNull(Discovery.ps4("SRCH * HTTP/1.1\ndevice-discovery-protocol-version:00020020\n\n"))
    }

    @Test
    fun `a name is shown short, without control characters`() {
        assertEquals("AB", Discovery.ps4(answer.replace("PS4-470", "A\u0007B"))?.name)
        assertEquals(64, Discovery.ps4(answer.replace("PS4-470", "x".repeat(500)))?.name?.length)
        assertEquals("PS4", Discovery.ps4(answer.replace("PS4-470", ""))?.name)
    }

    @Test
    fun `BackSound's status is told from another app's, with its microphone`() {
        fun status(mic: Int) = """{"state":"stopped","path":"","volume":70,"mic_enabled":$mic,"mic_live":0}"""
        assertEquals(Discovery.Page(microphone = true), Discovery.page(status(1)))
        assertEquals(Discovery.Page(microphone = false), Discovery.page(status(0)))
        assertNull(Discovery.page("""{"state":"stopped","surah":0,"recitation":"","volume":95}"""))
        assertNull(Discovery.page("<!DOCTYPE html><title>Something else</title>"))
        assertNull(Discovery.page(""))
    }
}
