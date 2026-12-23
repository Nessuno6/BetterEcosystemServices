package com.deangelis.bes.plugin.calendar

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

object Summaries {
    private const val TAG = "Summaries"
    private const val FILE = "summaries.json"
    private const val MAX_ENTRIES = 90

    data class Entry(
        val time: Long,
        val device: String,
        val title: String,
        val headline: String,
        val lines: List<String>,
        val note: String?,
        val byAi: Boolean,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("time", time).put("device", device).put("title", title).put("headline", headline)
            .put("lines", JSONArray(lines)).put("note", note ?: JSONObject.NULL).put("byAi", byAi)

        companion object {
            fun fromJson(j: JSONObject) = Entry(
                time = j.optLong("time"),
                device = j.optString("device"),
                title = j.optString("title"),
                headline = j.optString("headline"),
                lines = j.optJSONArray("lines")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(),
                note = j.optString("note").takeIf { !j.isNull("note") && it.isNotBlank() },
                byAi = j.optBoolean("byAi"),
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
        _entries.value = runCatching {
            val a = JSONArray(String(file(ctx).readFully()))
            (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(Entry::fromJson) }
        }.getOrDefault(emptyList())
        loaded = true
    }

    fun add(ctx: Context, device: String, msg: JSONObject) = worker.execute {
        ensureLoaded(ctx)
        val entry = entryOf(device, msg, System.currentTimeMillis())
        if (isRepeat(_entries.value.firstOrNull(), entry)) return@execute
        _entries.value = (listOf(entry) + _entries.value).take(MAX_ENTRIES)
        save(ctx)
    }

    internal fun entryOf(device: String, msg: JSONObject, time: Long) = Entry(
        time = time,
        device = device,
        title = msg.optString("title").ifEmpty { "Your day" },
        headline = msg.optString("headline"),
        lines = msg.optJSONArray("lines")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(),
        note = msg.optString("note").takeIf { !msg.isNull("note") && it.isNotBlank() },
        byAi = msg.optBoolean("byAi"),
    )

    internal fun isRepeat(newest: Entry?, next: Entry): Boolean =
        newest != null && next.time - newest.time < 5 * 60_000 &&
            newest.device == next.device && newest.headline == next.headline && newest.lines == next.lines

    fun clear(ctx: Context) = worker.execute {
        _entries.value = emptyList()
        loaded = true
        save(ctx)
    }

    private fun save(ctx: Context) {
        val f = file(ctx)
        val out = runCatching { f.startWrite() }.getOrElse { Log.w(TAG, "save", it); return }
        try {
            out.write(JSONArray(_entries.value.map { it.toJson() }).toString().toByteArray())
            f.finishWrite(out)
        } catch (e: Exception) {
            f.failWrite(out)
            Log.w(TAG, "save", e)
        }
    }
}
