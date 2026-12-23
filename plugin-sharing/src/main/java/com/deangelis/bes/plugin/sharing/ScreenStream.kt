package com.deangelis.bes.plugin.sharing

import com.deangelis.bes.plugin.api.Crypto
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Socket
import java.nio.ByteBuffer

class ScreenStream(private val socket: Socket, private val crypto: Crypto) {
    companion object {
        const val HELLO: Byte = 1
        const val CONFIG: Byte = 2
        const val VIDEO: Byte = 3
        const val AUDIO: Byte = 4
        const val TOUCH: Byte = 5
        const val KEY: Byte = 6
        const val END: Byte = 7
        const val RESIZE: Byte = 8
        const val KEYCODE: Byte = 9

        const val TOUCH_DOWN: Byte = 0
        const val TOUCH_MOVE: Byte = 1
        const val TOUCH_UP: Byte = 2

        const val KEY_BACK: Byte = 0
        const val KEY_HOME: Byte = 1
        const val KEY_RECENTS: Byte = 2
        const val KEY_NOTIFICATIONS: Byte = 3
        const val KEY_QUICK_SETTINGS: Byte = 4

        private const val MAX_FRAME = 8 * 1024 * 1024
    }

    private val input = DataInputStream(socket.getInputStream().buffered(64 * 1024))
    private val output = DataOutputStream(socket.getOutputStream().buffered(64 * 1024))
    private val writeLock = Any()

    class Frame(val type: Byte, val body: ByteArray)

    fun read(): Frame {
        val len = input.readInt()
        if (len <= 0 || len > MAX_FRAME) throw IOException("bad frame length $len")
        val buf = ByteArray(len)
        input.readFully(buf)
        val plain = crypto.open(buf) ?: throw IOException("frame not sealed with our key")
        return Frame(plain[0], plain.copyOfRange(1, plain.size))
    }

    fun write(type: Byte, body: ByteArray) {
        val sealed = crypto.seal(byteArrayOf(type) + body)
        synchronized(writeLock) {
            output.writeInt(sealed.size)
            output.write(sealed)
            output.flush()
        }
    }

    fun close() = runCatching { socket.close() }

    fun writeTouch(action: Byte, x: Float, y: Float) =
        write(TOUCH, ByteBuffer.allocate(9).put(action).putFloat(x).putFloat(y).array())

    fun writeVideo(flags: Int, ptsUs: Long, data: ByteBuffer) {
        val body = ByteBuffer.allocate(9 + data.remaining()).put(flags.toByte()).putLong(ptsUs).put(data).array()
        write(VIDEO, body)
    }
}

class StreamOutbox(private val requestKeyFrame: () -> Unit) {
    companion object {
        private const val MAX_QUEUED_FRAMES = 4
        const val SOCKET_SEND_BUFFER = 128 * 1024

        fun tune(socket: Socket) {
            socket.tcpNoDelay = true
            runCatching { socket.sendBufferSize = SOCKET_SEND_BUFFER }
        }
    }

    private val queue = java.util.concurrent.LinkedBlockingQueue<Pair<Byte, ByteArray>>()
    @Volatile private var awaitingKey = false
    @Volatile private var askedAt = 0L

    fun video(flags: Int, body: ByteArray) {
        val headers = flags and 1 != 0
        val key = flags and 2 != 0
        if (key) awaitingKey = false
        if (!headers && !key) {
            if (awaitingKey || queue.size >= MAX_QUEUED_FRAMES) {
                awaitingKey = true
                val now = System.currentTimeMillis()
                if (now - askedAt > 300) { askedAt = now; requestKeyFrame() }
                return
            }
        }
        queue.offer(ScreenStream.VIDEO to body)
    }

    fun offer(type: Byte, body: ByteArray) = queue.offer(type to body)

    val size get() = queue.size

    fun drain(s: ScreenStream, done: () -> Boolean) {
        while (!done()) {
            val (type, body) = queue.poll(500, java.util.concurrent.TimeUnit.MILLISECONDS) ?: continue
            s.write(type, body)
        }
    }
}
