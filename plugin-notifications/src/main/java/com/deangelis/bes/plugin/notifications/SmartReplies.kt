package com.deangelis.bes.plugin.notifications

import android.content.Context
import android.util.Log
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.takeWhile
import org.json.JSONObject

object SmartReplies {
    private const val TAG = "SmartReplies"
    private const val COUNT = 3

    sealed interface State {
        data object Loading : State
        data object Downloading : State
        data class Ready(val replies: List<String>) : State
        data class Failed(val message: String) : State
    }

    private val model by lazy { Generation.getClient() }

    private val _status = MutableStateFlow<Int?>(null)
    val status: StateFlow<Int?> = _status

    fun offered(ctx: Context): Boolean =
        NotifPrefs.aiReplies(ctx) && NotifPrefs.aiStatus(ctx).let { it != -1 && it != FeatureStatus.UNAVAILABLE }

    suspend fun refreshStatus(ctx: Context): Int {
        val s = runCatching { model.checkStatus() }
            .onFailure { Log.w(TAG, "checkStatus failed", it) }
            .getOrDefault(FeatureStatus.UNAVAILABLE)
        NotifPrefs.setAiStatus(ctx, s)
        _status.value = s
        return s
    }

    suspend fun download(ctx: Context): Boolean {
        _status.value = FeatureStatus.DOWNLOADING
        runCatching {
            model.download()
                .takeWhile { it !is DownloadStatus.DownloadCompleted && it !is DownloadStatus.DownloadFailed }
                .collect {}
        }.onFailure { Log.w(TAG, "download failed", it) }
        return refreshStatus(ctx) == FeatureStatus.AVAILABLE
    }

    fun suggest(ctx: Context, m: JSONObject): Flow<State> = flow {
        emit(State.Loading)
        var s = refreshStatus(ctx)
        if (s == FeatureStatus.DOWNLOADABLE || s == FeatureStatus.DOWNLOADING) {
            emit(State.Downloading)
            if (download(ctx)) s = FeatureStatus.AVAILABLE
        }
        if (s != FeatureStatus.AVAILABLE) {
            emit(State.Failed("AI suggestions aren't available on this device right now."))
            return@flow
        }
        emit(State.Loading)
        val result = runCatching {
            model.generateContent(
                generateContentRequest(TextPart(prompt(m))) {
                    temperature = 0.7f
                    topK = 16
                    candidateCount = 1
                    maxOutputTokens = 160
                }
            ).candidates.firstOrNull()?.text.orEmpty()
        }
        result.onFailure { Log.w(TAG, "generateContent failed", it) }
        val replies = parse(result.getOrDefault(""))
        emit(if (replies.isEmpty()) State.Failed("Couldn't come up with suggestions. Try again.") else State.Ready(replies))
    }

    private fun prompt(m: JSONObject): String {
        val app = m.optString("app")
        val conv = m.optJSONObject("conv")
        val title = conv?.optString("title")?.takeIf { !conv.isNull("title") && it.isNotBlank() }
        val where = when {
            conv?.optBoolean("group") == true && title != null -> "the group chat \"$title\" on $app"
            else -> "a chat with ${title ?: m.optString("title")} on $app"
        }
        return buildString {
            appendLine("You help someone reply quickly to messages on their phone.")
            appendLine("Here is the end of $where. Lines starting with \"Me:\" were written by the user.")
            appendLine()
            appendLine(transcript(m))
            appendLine()
            appendLine("Write $COUNT different short replies the user could send next.")
            appendLine("Use the same language, tone and level of formality as the conversation.")
            appendLine("Keep each reply under 15 words. Vary them (e.g. positive, negative, a question).")
            append("Output only the $COUNT replies, one per line, with no numbering, quotes or explanations.")
        }
    }

    fun transcript(m: JSONObject, limit: Int = 10): String {
        val msgs = m.optJSONObject("conv")?.optJSONArray("msgs")
        if (msgs != null && msgs.length() > 0) {
            return (0 until msgs.length()).map { msgs.getJSONObject(it) }.takeLast(limit).joinToString("\n") { msg ->
                val who = if (msg.isNull("who")) "Me" else msg.optString("who").ifBlank { "Them" }
                "$who: ${msg.optString("text")}"
            }
        }
        val body = m.optString("big").takeIf { !m.isNull("big") && it.isNotBlank() } ?: m.optString("text")
        return "${m.optString("title")}: $body"
    }

    private fun parse(raw: String): List<String> =
        raw.lines()
            .map { it.trim().replace(Regex("^([-*•]|\\d+[.)])\\s*"), "").trim().trim('"', '“', '”').trim() }
            .filter { it.isNotEmpty() && !it.endsWith(":") }
            .distinct()
            .take(COUNT)
}
