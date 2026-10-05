package com.deangelis.notificationsync

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Socket
import java.nio.ByteBuffer

/**
 * The connection a screen-mirroring session runs over: one TCP socket between the two devices,
 * every frame sealed with the pairing key like all other traffic.
 *
 * Frame: [int32 length][sealed: type byte + body].
 */
class ScreenStream(private val socket: Socket, private val crypto: Crypto) {
    companion object {
        /** Viewer → sharer, first frame: JSON {session}. */
        const val HELLO: Byte = 1
        /** Sharer → viewer: JSON {w, h, audio, control}; sent again when the screen rotates. */
        const val CONFIG: Byte = 2
        /** Sharer → viewer: [flags byte][int64 pts µs][H.264 data]. flags: 1 = codec config, 2 = key frame. */
        const val VIDEO: Byte = 3
        /** Sharer → viewer: 16-bit stereo PCM at 48 kHz. */
        const val AUDIO: Byte = 4
        /** Viewer → sharer: [action byte][float x][float y], x/y from 0 to 1 across the screen. */
        const val TOUCH: Byte = 5
        /** Viewer → sharer: [key byte] (see [KEY_BACK] …). */
        const val KEY: Byte = 6
        /** Either way: the session is over. */
        const val END: Byte = 7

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

    /** Blocks for the next frame; throws when the connection is gone or a frame isn't ours. */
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

    // ------------------------------------------------------------------ bodies

    fun writeTouch(action: Byte, x: Float, y: Float) =
        write(TOUCH, ByteBuffer.allocate(9).put(action).putFloat(x).putFloat(y).array())

    fun writeVideo(flags: Int, ptsUs: Long, data: ByteBuffer) {
        val body = ByteBuffer.allocate(9 + data.remaining()).put(flags.toByte()).putLong(ptsUs).put(data).array()
        write(VIDEO, body)
    }
}
