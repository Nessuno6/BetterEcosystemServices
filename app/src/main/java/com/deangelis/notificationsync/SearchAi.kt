package com.deangelis.notificationsync

import android.content.Context
import android.util.Log
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * The plain-language layer of the settings search: Gemini Nano, on this device, reads what was typed
 * and picks the settings that do it from the closest keyword matches. The prompt holds at most ~20
 * of them, well inside the model's ~4,000-token input; it never gets the whole list. Like reply
 * suggestions, it only runs while the app is in front, which a search always is.
 */
internal object SearchAi {
    private const val TAG = "SearchAi"
    private const val PICKS = 3

    private val model by lazy { Generation.getClient() }

    // The one-time model download keeps going after the search page closes.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var downloading: Job? = null

    /** Starts the Gemini Nano download (shared with reply suggestions), unless it's already running. */
    fun ensureModel(ctx: Context) {
        if (downloading?.isActive == true) return
        val app = ctx.applicationContext
        downloading = scope.launch { SmartReplies.download(app) }
    }

    /** Whether [query] is worth the model's time: a phrase, or words the keyword search found nothing for. */
    fun worthAsking(query: String, found: List<SearchEntry>): Boolean {
        val words = SettingsSearch.queryWords(query)
        return query.trim().length >= 3 && words.isNotEmpty() && (words.size >= 2 || found.isEmpty())
    }

    /** The [candidates] that do what [query] asks, best first; empty if none fits, null if the model failed. */
    suspend fun pick(query: String, candidates: List<SearchEntry>): List<SearchEntry>? {
        val raw = try {
            model.generateContent(
                generateContentRequest(TextPart(prompt(query, candidates))) {
                    temperature = 0f
                    topK = 1
                    candidateCount = 1
                    maxOutputTokens = 20
                }
            ).candidates.firstOrNull()?.text.orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "generateContent failed", e)
            return null
        }
        return parse(raw, candidates)
    }

    fun prompt(query: String, candidates: List<SearchEntry>): String = buildString {
        appendLine("You are the search box in the settings of an Android app that connects a person's phone, tablet and PC.")
        appendLine("Find the settings that do what the person typed. It may be in English or Italian, and may be a question,")
        appendLine("a wish or a description rather than the setting's name.")
        appendLine()
        appendLine("Search: \"${query.trim()}\"")
        appendLine()
        appendLine("Settings:")
        candidates.forEachIndexed { i, e -> appendLine("${i + 1}. ${e.title} (in ${SettingsSearch.path(e)}): ${e.summary}") }
        appendLine()
        appendLine("Answer with the numbers of the settings that match, best first, at most $PICKS, separated by commas, for example: 4, 1")
        append("If none of them match, answer 0.")
    }

    /** "4, 1" → those candidates; anything that isn't one of their numbers is ignored. */
    fun parse(raw: String, candidates: List<SearchEntry>): List<SearchEntry> =
        Regex("\\d+").findAll(raw)
            .mapNotNull { it.value.toIntOrNull() }
            .filter { it in 1..candidates.size }
            .distinct()
            .take(PICKS)
            .map { candidates[it - 1] }
            .toList()
}
