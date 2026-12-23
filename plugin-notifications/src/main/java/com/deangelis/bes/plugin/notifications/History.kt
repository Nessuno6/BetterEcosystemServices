package com.deangelis.bes.plugin.notifications

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

object History {
    private const val TAG = "History"
    private const val FILE = "history.json"
    private const val MAX_ENTRIES = 500
    private const val MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000
    private const val MAX_TEXT = 2000

    enum class Direction { Received, Sent }

    data class Entry(
        val time: Long,
        val direction: Direction,
        val deviceId: String?,
        val device: String?,
        val pkg: String,
        val app: String,
        val title: String,
        val text: String,
        val signature: Int,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("time", time).put("dir", direction.name)
            .put("deviceId", deviceId ?: JSONObject.NULL).put("device", device ?: JSONObject.NULL)
            .put("pkg", pkg).put("app", app).put("title", title).put("text", text).put("sig", signature)

        companion object {
            fun fromJson(j: JSONObject) = Entry(
                time = j.optLong("time"),
                direction = runCatching { Direction.valueOf(j.optString("dir")) }.getOrDefault(Direction.Received),
                deviceId = j.optString("deviceId").takeIf { !j.isNull("deviceId") && it.isNotEmpty() },
                device = j.optString("device").takeIf { !j.isNull("device") && it.isNotEmpty() },
                pkg = j.optString("pkg"),
                app = j.optString("app"),
                title = j.optString("title"),
                text = j.optString("text"),
                signature = j.optInt("sig"),
            )
        }
    }

    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries

    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var loaded = false

    private fun file(ctx: Context) = AtomicFile(File(ctx.applicationContext.filesDir, FILE))

    fun load(ctx: Context) {
        if (loaded) return
        worker.execute { ensureLoaded(ctx) }
    }

    private fun ensureLoaded(ctx: Context) {
        if (loaded) return
        val list = runCatching {
            val a = JSONArray(String(file(ctx).readFully()))
            (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(Entry::fromJson) }
        }.getOrDefault(emptyList())
        _entries.value = prune(list)
        loaded = true
    }

    fun record(ctx: Context, direction: Direction, deviceId: String?, device: String?, m: JSONObject) {
        if (m.optBoolean("ongoing") || !NotifPrefs.keepHistory(ctx)) return
        val title = m.optString("title")
        val text = m.optString("big").takeIf { m.has("big") && !m.isNull("big") && it.isNotBlank() } ?: m.optString("text")
        if (title.isBlank() && text.isBlank()) return
        val signature = listOf(direction.name, deviceId, m.optString("key"), title, text).hashCode()
        val entry = Entry(
            time = System.currentTimeMillis(),
            direction = direction,
            deviceId = deviceId,
            device = device,
            pkg = m.optString("pkg"),
            app = m.optString("app", m.optString("pkg")),
            title = title.take(MAX_TEXT),
            text = text.take(MAX_TEXT),
            signature = signature,
        )
        val app = ctx.applicationContext
        worker.execute {
            ensureLoaded(app)
            val current = _entries.value
            if (current.any { it.signature == signature }) return@execute
            _entries.value = prune(listOf(entry) + current)
            save(app)
        }
    }

    fun clear(ctx: Context) {
        val app = ctx.applicationContext
        worker.execute {
            _entries.value = emptyList()
            loaded = true
            file(app).delete()
        }
    }

    private fun prune(list: List<Entry>): List<Entry> {
        val cutoff = System.currentTimeMillis() - MAX_AGE_MS
        return list.filter { it.time >= cutoff }.sortedByDescending { it.time }.take(MAX_ENTRIES)
    }

    private fun save(ctx: Context) {
        val f = file(ctx)
        val out = runCatching { f.startWrite() }.getOrElse { Log.w(TAG, "save failed", it); return }
        try {
            out.write(JSONArray(_entries.value.map { it.toJson() }).toString().toByteArray())
            f.finishWrite(out)
        } catch (e: Exception) {
            f.failWrite(out)
            Log.w(TAG, "save failed", e)
        }
    }
}
