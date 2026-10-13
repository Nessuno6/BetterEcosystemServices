package com.deangelis.notificationsync

import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream

/**
 * The browsing side of storage sharing: issues operations to a paired device's [FileServer] over a
 * [FileStream]. Every call blocks until the reply is in and throws on failure, so callers run them
 * off the main thread. One operation at a time (guarded here), which is all a file browser does.
 */
class FileClient(private val stream: FileStream) {
    private val lock = Any()

    data class Entry(val name: String, val dir: Boolean, val size: Long, val mtime: Long)
    data class Root(val id: String, val name: String)

    fun roots(): List<Root> = synchronized(lock) {
        stream.writeJson(FileStream.REQUEST, JSONObject().put("op", "roots"))
        val arr = stream.readJson(FileStream.REPLY).optJSONArray("roots") ?: return emptyList()
        (0 until arr.length()).map { arr.getJSONObject(it).let { o -> Root(o.getString("id"), o.getString("name")) } }
    }

    fun list(path: String): List<Entry> = synchronized(lock) {
        stream.writeJson(FileStream.REQUEST, JSONObject().put("op", "list").put("path", path))
        val arr = stream.readJson(FileStream.REPLY).optJSONArray("entries") ?: return emptyList()
        (0 until arr.length()).map {
            arr.getJSONObject(it).let { o ->
                Entry(o.getString("name"), o.optBoolean("dir"), o.optLong("size"), o.optLong("mtime"))
            }
        }
    }

    fun mkdir(path: String) = control(JSONObject().put("op", "mkdir").put("path", path))
    fun rename(path: String, to: String) = control(JSONObject().put("op", "rename").put("path", path).put("to", to))
    fun delete(path: String) = control(JSONObject().put("op", "delete").put("path", path))

    private fun control(req: JSONObject) = synchronized(lock) {
        stream.writeJson(FileStream.REQUEST, req)
        stream.readJson(FileStream.REPLY)
        Unit
    }

    /** Downloads [path] into [sink]; [onProgress] gets bytes-so-far / total. Returns the total. */
    fun download(path: String, sink: OutputStream, onProgress: (Long, Long) -> Unit): Long = synchronized(lock) {
        stream.writeJson(FileStream.REQUEST, JSONObject().put("op", "get").put("path", path))
        val size = stream.readJson(FileStream.REPLY).optLong("size")
        var done = 0L
        while (true) {
            val f = stream.read()
            if (f.type == FileStream.DATA_END) break
            if (f.type != FileStream.DATA) throw java.io.IOException("transfer failed")
            sink.write(f.body)
            done += f.body.size
            onProgress(done, size)
        }
        size
    }

    /** Uploads [size] bytes from [source] to [path]; [onProgress] gets bytes-so-far / total. */
    fun upload(path: String, size: Long, source: InputStream, onProgress: (Long, Long) -> Unit) = synchronized(lock) {
        stream.writeJson(FileStream.REQUEST, JSONObject().put("op", "put").put("path", path).put("size", size))
        stream.readJson(FileStream.REPLY) // ready
        val buf = ByteArray(FileStream.CHUNK)
        var done = 0L
        while (true) {
            val n = source.read(buf)
            if (n < 0) break
            if (n > 0) {
                stream.write(FileStream.DATA, buf.copyOf(n))
                done += n
                onProgress(done, size)
            }
        }
        stream.write(FileStream.DATA_END)
        stream.readJson(FileStream.REPLY) // ok
        Unit
    }

    fun close() = stream.close()
}
