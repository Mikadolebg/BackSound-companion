package io.github.mikadolebg.backsoundcompanion

import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sound's stream over real sockets, with a console made up on the loopback. */
class SoundSocketTest {
    private val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
    private val phone = Socket(server.inetAddress, server.localPort).apply { soTimeout = 30_000 }
    private val console = server.accept()
    private val received = DataInputStream(console.getInputStream())
    private val background = Executors.newSingleThreadExecutor()
    private val socket = SoundSocket(phone, phone, "192.168.1.20:8080")

    @After
    fun close() {
        background.shutdownNow()
        listOf(phone, console, server).forEach { it.close() }
    }

    private fun answer(text: String) = console.getOutputStream().write(text.replace("\n", "\r\n").toByteArray())

    /** A frame as the console reads it: its opcode, its payload unmasked. */
    private fun frame(): Pair<Int, ByteArray> {
        val first = received.readUnsignedByte()
        val second = received.readUnsignedByte()
        assertEquals("one whole message", 0x80, first and 0xf0)
        assertEquals("masked, as from any client", 0x80, second and 0x80)
        val size = (second and 0x7f).let { if (it == 126) received.readUnsignedShort() else it }
        val mask = ByteArray(4).also(received::readFully)
        val payload = ByteArray(size).also(received::readFully)
        return (first and 0x0f) to ByteArray(size) { (payload[it].toInt() xor mask[it % 4].toInt()).toByte() }
    }

    @Test
    fun `the stream is asked for as from the console's own page`() {
        answer("HTTP/1.1 101 Switching Protocols\nUpgrade: websocket\n\n")
        socket.open()
        val head = generateSequence { received.readLatin1Line().ifEmpty { null } }.toList()
        assertEquals("GET /api/mic HTTP/1.1", head.first())
        assertTrue(head.toString(), "Host: 192.168.1.20:8080" in head)
        assertTrue(head.toString(), "Origin: https://192.168.1.20:8080" in head)
        val key = head.single { it.startsWith("Sec-WebSocket-Key: ") }.substringAfter(": ")
        assertEquals(16, Base64.getDecoder().decode(key).size)
    }

    @Test
    fun `a console whose microphone setting is off refuses it`() {
        answer("HTTP/1.1 403 Forbidden\nContent-Length: 0\n\n")
        assertThrows(IOException::class.java) { socket.open() }
    }

    @Test
    fun `an answer without an end is given up`() {
        background.submit { answer("HTTP/1.1 101 " + "x".repeat(10_000)) }
        assertThrows(IOException::class.java) { socket.open() }
    }

    @Test
    fun `sound arrives as it was, whatever its size`() {
        val sound = ByteArray(3840) { (it * 7).toByte() }
        socket.send(sound, sound.size)
        socket.send(sound, 100)
        socket.ping()
        frame().let { (opcode, payload) ->
            assertEquals(2, opcode)
            assertArrayEquals(sound, payload)
        }
        assertArrayEquals(sound.copyOf(100), frame().second)
        assertEquals(9, frame().first)
    }

    @Test
    fun `the end comes with the console's close, not with its pongs`() {
        val pong = byteArrayOf(0x8a.toByte(), 2, 1, 2)
        val close = byteArrayOf(0x88.toByte(), 2, 3, 0xe8.toByte())
        console.getOutputStream().write(pong + pong + close + 42)
        background.submit(socket::awaitEnd).get(30, TimeUnit.SECONDS)
        assertEquals("read up to the close, no further", 42, phone.getInputStream().read())
    }

    @Test
    fun `a silent console is taken for gone`() {
        phone.soTimeout = 200
        background.submit(socket::awaitEnd).get(30, TimeUnit.SECONDS)
    }

    private fun DataInputStream.readLatin1Line() = buildString {
        while (true) {
            val c = readUnsignedByte().toChar()
            if (c == '\n') break
            if (c != '\r') append(c)
        }
    }
}
