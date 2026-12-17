package com.deangelis.notificationsync

import android.content.Context
import android.os.Environment
import android.os.storage.StorageManager
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.Socket

/**
 * Serves this device's shared storage to a paired device that's browsing it, over a [FileStream].
 *
 * Confinement, enforced here and not relaxed by anything:
 *  - only the shared-storage volumes are exposed (internal storage, and an SD card if present);
 *  - Android/data and Android/obb are never resolved or listed — the per-app sandboxes stay private.
 *    (Android's "All files access" already blocks those at the OS level; this is the second lock.)
 *  - every resolved path is checked to stay inside its root, so "…/.." can't climb out.
 *
 * This never uses root or Shizuku: file access is deliberately plain app access, so the protected
 * Android folders stay protected even on a rooted device.
 */
object FileServer {
    private const val TAG = "FileServer"

    /** A browsable top-level volume. [id] is stable and goes in paths ("primary/DCIM/…"). */
    data class Root(val id: String, val name: String, val base: File)

    /** Whether this device can share storage right now (the "All files access" permission is granted). */
    fun available(): Boolean = Environment.isExternalStorageManager()

    /** The shared-storage volumes to expose: internal storage first, then any removable ones. */
    fun roots(ctx: Context): List<Root> {
        val sm = ctx.getSystemService(StorageManager::class.java) ?: return emptyList()
        val out = mutableListOf<Root>()
        for (v in sm.storageVolumes) {
            val dir = v.directory ?: continue
            if (v.isPrimary) out.add(0, Root("primary", "Internal storage", dir))
            else out.add(Root(v.uuid ?: dir.name, v.getDescription(ctx), dir))
        }
        return out
    }

    /** Resolves a "rootId/relative/path" to a real file inside an allowed, non-protected location. */
    private fun resolve(ctx: Context, path: String): File? {
        val segs = path.split('/').filter { it.isNotEmpty() }
        if (segs.isEmpty()) return null
        val root = roots(ctx).firstOrNull { it.id == segs[0] } ?: return null
        val rel = segs.drop(1)
        val target = if (rel.isEmpty()) root.base else File(root.base, rel.joinToString("/"))
        // Resolve symlinks and "…/.." and make sure we're still inside the root and outside protected dirs.
        val canonicalBase = runCatching { root.base.canonicalFile }.getOrNull() ?: return null
        val canonical = runCatching { target.canonicalFile }.getOrNull() ?: return null
        if (canonical != canonicalBase && !canonical.path.startsWith(canonicalBase.path + File.separator)) return null
        val canonicalRel = if (canonical == canonicalBase) emptyList()
        else canonical.path.removePrefix(canonicalBase.path + File.separator).split(File.separatorChar).filter { it.isNotEmpty() }
        if (isProtected(canonicalRel)) return null
        return canonical
    }

    /** Android/data and Android/obb (the per-app sandboxes) are off limits, however they're reached. */
    private fun isProtected(rel: List<String>): Boolean =
        rel.size >= 2 && rel[0].equals("Android", true) && (rel[1].equals("data", true) || rel[1].equals("obb", true))

    // ------------------------------------------------------------------ serving

    /** Handles one browsing connection until the client disconnects. Runs on its own thread. */
    fun handle(ctx: Context, socket: Socket, crypto: Crypto) {
        socket.use {
            val stream = FileStream(socket, crypto)
            while (true) {
                val frame = try { stream.read() } catch (_: Exception) { return }
                if (frame.type != FileStream.REQUEST) return
                val req = runCatching { JSONObject(String(frame.body)) }.getOrNull() ?: return
                try {
                    dispatch(ctx, stream, req)
                } catch (e: Exception) {
                    Log.w(TAG, "op ${req.optString("op")} failed", e)
                    runCatching { stream.writeJson(FileStream.ERROR, JSONObject().put("message", e.message ?: "failed")) }
                }
            }
        }
    }

    private fun dispatch(ctx: Context, stream: FileStream, req: JSONObject) {
        when (req.optString("op")) {
            "roots" -> {
                val arr = JSONArray()
                for (r in roots(ctx)) arr.put(JSONObject().put("id", r.id).put("name", r.name))
                stream.writeJson(FileStream.REPLY, JSONObject().put("roots", arr))
            }
            "list" -> {
                val dir = resolve(ctx, req.optString("path")) ?: throw IOException("Not available")
                if (!dir.isDirectory) throw IOException("Not a folder")
                val entries = JSONArray()
                dir.listFiles()?.forEach { f ->
                    if (isProtected(relativeOf(ctx, f))) return@forEach
                    entries.put(
                        JSONObject().put("name", f.name).put("dir", f.isDirectory)
                            .put("size", if (f.isFile) f.length() else 0).put("mtime", f.lastModified()),
                    )
                }
                stream.writeJson(FileStream.REPLY, JSONObject().put("entries", entries))
            }
            "get" -> {
                val file = resolve(ctx, req.optString("path")) ?: throw IOException("Not available")
                if (!file.isFile) throw IOException("Not a file")
                stream.writeJson(FileStream.REPLY, JSONObject().put("size", file.length()))
                file.inputStream().use { ins ->
                    val buf = ByteArray(FileStream.CHUNK)
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        if (n > 0) stream.write(FileStream.DATA, buf.copyOf(n))
                    }
                }
                stream.write(FileStream.DATA_END)
            }
            "put" -> {
                val file = resolve(ctx, req.optString("path")) ?: throw IOException("Can't write there")
                file.parentFile?.mkdirs()
                stream.writeJson(FileStream.REPLY, JSONObject().put("ready", true))
                val tmp = File(file.parentFile, ".${file.name}.part")
                tmp.outputStream().use { outs ->
                    while (true) {
                        val f = stream.read()
                        if (f.type == FileStream.DATA_END) break
                        if (f.type == FileStream.DATA) outs.write(f.body) else throw IOException("bad upload frame")
                    }
                }
                if (file.exists()) file.delete()
                if (!tmp.renameTo(file)) throw IOException("Couldn't save the file")
                stream.writeJson(FileStream.REPLY, JSONObject().put("ok", true))
            }
            "mkdir" -> {
                val dir = resolve(ctx, req.optString("path")) ?: throw IOException("Can't create that")
                if (!dir.exists() && !dir.mkdirs()) throw IOException("Couldn't create the folder")
                stream.writeJson(FileStream.REPLY, JSONObject().put("ok", true))
            }
            "rename" -> {
                val from = resolve(ctx, req.optString("path")) ?: throw IOException("Not available")
                val to = resolve(ctx, req.optString("to")) ?: throw IOException("Bad name")
                if (!from.renameTo(to)) throw IOException("Couldn't rename")
                stream.writeJson(FileStream.REPLY, JSONObject().put("ok", true))
            }
            "delete" -> {
                val file = resolve(ctx, req.optString("path")) ?: throw IOException("Not available")
                if (!deleteRecursively(file)) throw IOException("Couldn't delete")
                stream.writeJson(FileStream.REPLY, JSONObject().put("ok", true))
            }
            else -> throw IOException("Unknown operation")
        }
    }

    private fun relativeOf(ctx: Context, f: File): List<String> {
        val root = roots(ctx).firstOrNull { f.path.startsWith(it.base.path) } ?: return emptyList()
        return f.path.removePrefix(root.base.path).split('/').filter { it.isNotEmpty() }
    }

    private fun deleteRecursively(f: File): Boolean {
        if (f.isDirectory) f.listFiles()?.forEach { deleteRecursively(it) }
        return !f.exists() || f.delete()
    }
}
