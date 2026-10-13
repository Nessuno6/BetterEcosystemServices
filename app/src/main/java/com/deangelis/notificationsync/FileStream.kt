package com.deangelis.notificationsync

import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Socket

/**
 * The connection a storage-sharing session runs over: one TCP socket between the two devices, every
 * frame sealed with the pairing key like all other traffic. Control messages are JSON; file bytes
 * travel as raw chunks. One request is answered before the next is sent (no pipelining), which is
 * all a file browser needs.
 *
 * Frame on the wire: [int32 length][sealed: type byte + body].
 */
class FileStream(private val socket: Socket, private val crypto: Crypto) {
    companion object {
        /** Client → server: a JSON request ({op:…}). */
        const val REQUEST: Byte = 1
        /** Server → client: a JSON reply (a listing, "ready", "ok", …). */
        const val REPLY: Byte = 2
        /** Either way: a raw chunk of file bytes. */
        const val DATA: Byte = 3
        /** Either way: the file's bytes are all sent. */
        const val DATA_END: Byte = 4
        /** Server → client: the request failed ({message:…}). */
        const val ERROR: Byte = 5

        /** Bytes per data chunk. */
        const val CHUNK = 64 * 1024

        /** Hard ceiling on a single frame, so a bad length can't make us allocate wildly. */
        private const val MAX_FRAME = 2 * 1024 * 1024

        private val EMPTY = ByteArray(0)
    }

    private val input = DataInputStream(socket.getInputStream().buffered(CHUNK))
    private val output = DataOutputStream(socket.getOutputStream().buffered(CHUNK))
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

    fun write(type: Byte, body: ByteArray = EMPTY) {
        val sealed = crypto.seal(byteArrayOf(type) + body)
        synchronized(writeLock) {
            output.writeInt(sealed.size)
            output.write(sealed)
            output.flush()
        }
    }

    fun writeJson(type: Byte, json: JSONObject) = write(type, json.toString().toByteArray())

    /** Reads a JSON frame of [expected] type, or throws with the server's error message. */
    fun readJson(expected: Byte): JSONObject {
        val f = read()
        val obj = runCatching { JSONObject(String(f.body)) }.getOrNull() ?: throw IOException("malformed reply")
        if (f.type == ERROR) throw IOException(obj.optString("message", "operation failed"))
        if (f.type != expected) throw IOException("unexpected reply ${f.type}")
        return obj
    }

    fun close() = runCatching { socket.close() }
}
