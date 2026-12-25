package io.github.mikadolebg.backsoundcompanion

import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.Socket
import kotlin.random.Random

/**
 * The client side of the WebSocket (RFC 6455) a console takes a sound through, its page's
 * microphone as a rule: 48 kHz stereo, 16-bit little-endian. [secure] goes over [plain], which
 * is closed first: that ends whatever waits on either.
 */
class SoundSocket(private val plain: Socket, private val secure: Socket, private val place: String) : Closeable {
    private val input = DataInputStream(secure.getInputStream())
    private val output = secure.getOutputStream()

    /** Asks the console to take the sound; fails when it does not (its microphone setting is off). */
    @Throws(IOException::class)
    fun open() {
        val request = listOf(
            "GET /api/mic HTTP/1.1", "Host: $place", "Origin: https://$place", "Connection: Upgrade",
            "Upgrade: websocket", "Sec-WebSocket-Version: 13", "Sec-WebSocket-Key: ${key()}", "", "",
        )
        output.write(request.joinToString("\r\n").toByteArray())
        val answer = readHead()
        if (!answer.startsWith("HTTP/1.1 101 ")) throw IOException("refused: ${answer.lineSequence().first()}")
    }

    /** Sends the first [size] bytes of [sound], as one message. */
    @Throws(IOException::class)
    fun send(sound: ByteArray, size: Int) = write(BINARY, sound, size)

    /** The console answers it: silence from its side then means that it is gone. */
    @Throws(IOException::class)
    fun ping() = write(PING, ByteArray(0), 0)

    /** Waits until the console ends the stream, or is silent for as long as the socket's timeout. */
    fun awaitEnd() {
        try {
            while (true) {
                val opcode = input.readUnsignedByte() and 0x0f
                // Only control frames come from the console: 125 bytes at most.
                input.readFully(ByteArray(input.readUnsignedByte() and 0x7f))
                if (opcode == CLOSE) return
            }
        } catch (_: IOException) {
            // Closed on either side, or silent.
        }
    }

    override fun close() {
        for (each in listOf(plain, secure)) try {
            each.close()
        } catch (_: IOException) {
            // Closed all the same.
        }
    }

    /** One frame in one write: a client masks what it sends. */
    private fun write(opcode: Int, payload: ByteArray, size: Int) {
        val mask = Random.nextBytes(4)
        val long = size > 125
        val start = if (long) 8 else 6
        val frame = ByteArray(start + size)
        frame[0] = (0x80 or opcode).toByte()
        frame[1] = (0x80 or if (long) 126 else size).toByte()
        if (long) {
            frame[2] = (size shr 8).toByte()
            frame[3] = size.toByte()
        }
        mask.copyInto(frame, start - 4)
        for (i in 0 until size) frame[start + i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
        output.write(frame)
    }

    private fun readHead(): String {
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) {
            if (head.length > MAX_HEAD) throw IOException("no end to the answer")
            head.append(input.readUnsignedByte().toChar())
        }
        return head.toString()
    }

    /** 16 random bytes in Base64, which ends them with 4 bits and "==". */
    private fun key() = String(CharArray(21) { BASE64.random() }) + "AQgw".random() + "=="

    private companion object {
        const val BINARY = 0x2
        const val CLOSE = 0x8
        const val PING = 0x9
        const val MAX_HEAD = 4096
        const val BASE64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    }
}
