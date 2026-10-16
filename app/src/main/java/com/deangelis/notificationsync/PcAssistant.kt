package com.deangelis.notificationsync

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Ask about your plans: questions go to the PC ("calAsk"), whose AI looks through the messages it kept,
 * the calendar events, the proposals and the daily summaries, and answers ("calAnswer") with what the
 * answer is based on. The chat is kept while the app runs.
 */
object PcAssistant {

    /** What an answer is based on: [label] "M12" (a message), "E4" (an event), "D2026-10-15" (a summary). */
    data class Source(val label: String, val title: String, val detail: String) {
        val kind get() = when (label.firstOrNull()) { 'E' -> Kind.Event; 'D' -> Kind.Summary; else -> Kind.Message }
    }

    enum class Kind { Message, Event, Summary }

    data class Entry(
        val req: String,
        val question: String,
        val answer: String? = null,
        val sources: List<Source> = emptyList(),
        val error: String? = null,
        val pc: String? = null,
    ) {
        val waiting get() = answer == null && error == null
    }

    private val _chat = MutableStateFlow<List<Entry>>(emptyList())
    val chat: StateFlow<List<Entry>> = _chat

    /** The AI on the PC can take minutes (it thinks, and looks things up a few times). */
    private const val ANSWER_TIMEOUT_MS = 10 * 60_000L
    /** The earlier turns sent with a question. */
    private const val HISTORY_TURNS = 4

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var next = 0

    val busy get() = _chat.value.any { it.waiting }

    /** Sends [question] to the PCs with the earlier answered turns. */
    fun ask(question: String) {
        val q = question.trim()
        if (q.isEmpty() || busy) return
        val req = "a${System.currentTimeMillis()}-${next++}"
        val history = JSONArray()
        _chat.value.filter { it.answer != null }.takeLast(HISTORY_TURNS)
            .forEach { history.put(JSONObject().put("q", it.question).put("a", it.answer)) }
        _chat.value = _chat.value + Entry(req, q)
        SyncEngine.sendToPcs(JSONObject().put("t", "calAsk").put("req", req).put("question", q).put("history", history)) { sent ->
            if (!sent) finish(req) { it.copy(error = "No PC connected. Your PC needs to be on to answer.") }
        }
        main.postDelayed({
            finish(req) { it.copy(error = "Your PC didn't answer. Check it's on, up to date and its AI is running.") }
        }, ANSWER_TIMEOUT_MS)
    }

    /** Starts over; an answer still on its way is dropped. */
    fun clear() {
        _chat.value = emptyList()
    }

    /** "calAnswer" from PC [name]: the first answer to a question wins (with two PCs, both answer). */
    fun onAnswer(name: String, msg: JSONObject) {
        val parsed = parseAnswer(name, msg)
        finish(parsed.req) { parsed.copy(question = it.question) }
    }

    /** Changes the entry for [req] if it's still waiting. */
    private fun finish(req: String, change: (Entry) -> Entry) = synchronized(this) {
        _chat.value = _chat.value.map { if (it.req == req && it.waiting) change(it) else it }
    }

    /** The PC's "calAnswer" as an entry (without its question). */
    internal fun parseAnswer(name: String, msg: JSONObject): Entry {
        fun JSONObject.str(k: String) = optString(k).takeIf { !isNull(k) && it.isNotBlank() }
        val a = msg.optJSONArray("sources") ?: JSONArray()
        val error = msg.str("error")
        return Entry(
            req = msg.optString("req"),
            question = "",
            answer = if (error != null) null else msg.str("answer") ?: "",
            sources = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map {
                Source(it.optString("label"), it.optString("title"), it.optString("detail"))
            },
            error = error,
            pc = name,
        )
    }
}
