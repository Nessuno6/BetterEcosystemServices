package com.deangelis.notificationsync

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * Notifications that should have gone to a PC but couldn't (it was off, or out of reach), kept on
 * this device until it's back: then they go to it as a "backlog", oldest first, so Smart Calendar
 * Sync and the daily summary there still see the whole day. Only for PCs (phones and tablets show
 * what's current, old notifications are no use to them), only what the PC uses (no icons or art),
 * for [MAX_AGE_MS] at most and [MAX_PER_PC] per PC. Never in Firebase: only in this app's files.
 */
object PcOutbox {
    private const val TAG = "PcOutbox"
    private const val FILE = "pc_outbox.json"
    const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
    const val MAX_PER_PC = 3000
    /** Each "backlog" message stays well under the PC's 2 MB frame limit. */
    const val CHUNK_BYTES = 300_000

    /** What the PC reads of a notification; icons, art and the rest stay here. */
    private val KEEP = setOf("t", "key", "pkg", "app", "title", "text", "big", "sub", "when", "ongoing", "conv")

    data class Entry(val time: Long, val payload: JSONObject)

    private val worker = Executors.newSingleThreadExecutor()
    private val queues = mutableMapOf<String, MutableList<Entry>>()
    private val flushing = mutableSetOf<String>()
    @Volatile private var loaded = false

    private val _waiting = MutableStateFlow(0)
    /** How many notifications are waiting for a PC, all PCs together. */
    val waiting: StateFlow<Int> = _waiting

    private fun file(ctx: Context) = AtomicFile(File(ctx.applicationContext.filesDir, FILE))

    // ------------------------------------------------------------- the rules (pure, tested)

    /** The notification as the PC needs it. */
    internal fun strip(payload: JSONObject): JSONObject {
        val out = JSONObject()
        KEEP.forEach { k -> if (payload.has(k)) out.put(k, payload.get(k)) }
        return out
    }

    /** Without what's too old, and the newest [MAX_PER_PC] at most. */
    internal fun prune(entries: List<Entry>, now: Long): List<Entry> =
        entries.filter { now - it.time < MAX_AGE_MS }.takeLast(MAX_PER_PC)

    /** How many of the oldest entries go in the next message: as many as fit in [maxBytes], at least one. */
    internal fun nextChunk(entries: List<Entry>, maxBytes: Int): Int {
        var size = 0
        entries.forEachIndexed { i, e ->
            size += e.payload.toString().length + 2
            if (size > maxBytes) return maxOf(i, 1)
        }
        return entries.size
    }

    // ------------------------------------------------------------- keeping and sending

    /** [payload] (a "post") didn't reach PCs [pcs]: keep it for them. */
    fun missed(ctx: Context, pcs: Set<String>, payload: JSONObject) {
        if (pcs.isEmpty()) return
        val slim = strip(payload)
        val app = ctx.applicationContext
        worker.execute {
            load(app)
            val now = System.currentTimeMillis()
            pcs.forEach { pc ->
                val q = queues.getOrPut(pc) { mutableListOf() }
                q += Entry(now, slim)
                val kept = prune(q, now)
                q.clear()
                q += kept
            }
            save(app)
        }
    }

    /** PC [pcId] is reachable again: send it what it missed, a chunk at a time. */
    fun flush(ctx: Context, pcId: String) {
        val app = ctx.applicationContext
        worker.execute {
            load(app)
            if (pcId in flushing) return@execute
            val q = queues[pcId]
            if (q.isNullOrEmpty()) return@execute
            q.retainAll(prune(q, System.currentTimeMillis()).toSet())
            flushing += pcId
            Log.i(TAG, "sending ${q.size} missed notifications to $pcId")
            sendNext(app, pcId)
        }
    }

    /** On the worker: the next chunk, and when it's handed over, the one after. */
    private fun sendNext(app: Context, pcId: String) {
        val q = queues[pcId]
        if (q.isNullOrEmpty()) {
            flushing -= pcId
            queues.remove(pcId)
            save(app)
            return
        }
        val n = nextChunk(q, CHUNK_BYTES)
        val batch = q.take(n)
        val msg = JSONObject().put("t", "backlog").put("items", JSONArray(batch.map { it.payload }))
        SyncEngine.sendTo(pcId, msg) { ok ->
            worker.execute {
                if (!ok) {
                    // Gone again: the rest waits for the next time it's back.
                    flushing -= pcId
                    return@execute
                }
                queues[pcId]?.let { cur -> repeat(minOf(n, cur.size)) { cur.removeAt(0) } }
                save(app)
                sendNext(app, pcId)
            }
        }
    }

    /** Everything kept for [pcId] goes (it was forgotten or unpaired). */
    fun forget(ctx: Context, pcId: String) {
        val app = ctx.applicationContext
        worker.execute {
            load(app)
            if (queues.remove(pcId) != null) save(app)
        }
    }

    // ------------------------------------------------------------- storage

    private fun load(app: Context) {
        if (loaded) return
        runCatching {
            val root = JSONObject(String(file(app).readFully()))
            root.keys().forEach { pc ->
                val a = root.optJSONArray(pc) ?: return@forEach
                queues[pc] = (0 until a.length()).mapNotNull { a.optJSONObject(it) }
                    .mapNotNull { e -> e.optJSONObject("p")?.let { Entry(e.optLong("time"), it) } }
                    .toMutableList()
            }
        }
        loaded = true
        _waiting.value = queues.values.sumOf { it.size }
    }

    private fun save(app: Context) {
        _waiting.value = queues.values.sumOf { it.size }
        val root = JSONObject()
        queues.forEach { (pc, q) -> if (q.isNotEmpty()) root.put(pc, JSONArray(q.map { JSONObject().put("time", it.time).put("p", it.payload) })) }
        val f = file(app)
        val out = runCatching { f.startWrite() }.getOrElse { Log.w(TAG, "save", it); return }
        try {
            out.write(root.toString().toByteArray())
            f.finishWrite(out)
        } catch (e: Exception) {
            f.failWrite(out)
            Log.w(TAG, "save", e)
        }
    }
}
