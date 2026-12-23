package com.deangelis.bes.plugin.storage

import com.deangelis.bes.plugin.api.Crypto
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Socket

class FileStream(private val socket: Socket, private val crypto: Crypto) {
    companion object {
        const val REQUEST: Byte = 1
        const val REPLY: Byte = 2
        const val DATA: Byte = 3
        const val DATA_END: Byte = 4
        const val ERROR: Byte = 5
        const val CHUNK = 64 * 1024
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

    fun readJson(expected: Byte): JSONObject {
        val f = read()
        val obj = runCatching { JSONObject(String(f.body)) }.getOrNull() ?: throw IOException("malformed reply")
        if (f.type == ERROR) throw IOException(obj.optString("message", "operation failed"))
        if (f.type != expected) throw IOException("unexpected reply ${f.type}")
        return obj
    }

    fun close() = runCatching { socket.close() }
}
