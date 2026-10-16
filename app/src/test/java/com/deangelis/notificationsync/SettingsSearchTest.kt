package com.deangelis.notificationsync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Keeps the settings search in step with the screens: every result must lead somewhere that exists,
 * and every switch in the app must be findable. Reads the app's sources, so a renamed row or route
 * fails here instead of quietly sending a result nowhere.
 */
class SettingsSearchTest {
    private val sources: Map<String, String> =
        File("src/main/java/com/deangelis/notificationsync").walkTopDown()
            .filter { it.extension == "kt" }
            .associate { it.name to it.readText() }
    private val all = sources.values.joinToString("\n")

    /** Switches that are deliberately not in the search, with why. */
    private val notSearchable = setOf(
        "Your device", // a device you're sharing notifications with, only shown while one is
        "Group chat", "Read it right away", // options of the developer test conversation, not settings
    )

    /** Routes `App()` can show: the keys of its `Screen()` table, plus the tabs. */
    private fun routes(): Set<String> {
        val src = sources.getValue("MainActivity.kt")
        val table = src.substringAfter("fun Screen(s: String)").substringBefore("else -> HomeScreen(")
        return Regex("""^\s*"([a-z_]+)" ->""", RegexOption.MULTILINE).findAll(table).map { it.groupValues[1] }.toSet() +
            setOf("home", "settings", "about", "developer")
    }

    @Test
    fun everyResultLeadsToAScreenThatExists() {
        val routes = routes()
        for (e in SettingsSearch.entries) {
            assertTrue("${e.id}: no screen \"${e.route}\" in App()", e.route in routes)
        }
        for (r in routes) {
            assertTrue("screen \"$r\" has no title for search paths", r in SettingsSearch.screenTitles)
        }
    }

    @Test
    fun idsAreUnique() {
        val dupes = SettingsSearch.entries.groupBy { it.id }.filterValues { it.size > 1 }.keys
        assertTrue("duplicate ids: $dupes", dupes.isEmpty())
    }

    @Test
    fun everyItemAndRowExists() {
        val keys = Regex("""item\(key = "([^"$]+)"\)""").findAll(all).map { it.groupValues[1] }.toSet()
        for (e in SettingsSearch.entries) {
            e.item?.let { assertTrue("${e.id}: no item(key = \"$it\") in the screens", it in keys) }
            for (row in e.rows) {
                assertTrue("${e.id}: no row titled \"$row\" in the screens", "\"$row\"" in all)
            }
        }
    }

    @Test
    fun everySwitchCanBeFound() {
        val searchable = SettingsSearch.entries.flatMap { it.rows }.toSet()
        val missing = switchTitles() - searchable - notSearchable
        assertTrue(
            "These switches aren't in the settings search: $missing. Add them to SettingsSearch.entries " +
                "(or to notSearchable here, with why).",
            missing.isEmpty(),
        )
    }

    @Test
    fun findsSettingsByNameKeywordsAndTypos() {
        fun top(q: String) = SettingsSearch.search(q, developer = false).firstOrNull()?.id
        assertEquals("app_lock", top("app lock"))
        assertEquals("app_lock", top("App Lock"))
        assertEquals("clipboard", top("clipboard"))
        assertEquals("clipboard", top("clipbaord"))
        assertEquals("clipboard", top("appunti"))
        assertEquals("clipboard", top("copia incolla"))
        assertEquals("picture_quality", top("qualità"))
        assertEquals("picture_quality", top("qualita"))
        assertEquals("remote_volume", top("volume"))
        assertEquals("trusted_networks", top("wifi di casa"))
        assertEquals("ai_replies", top("risposte"))
        assertEquals("pairing_code", top("pairing"))
        assertEquals("history", top("cronologia"))
        assertEquals("use_shizuku", top("shizuku"))
        // While typing.
        assertEquals("clipboard", top("clipb"))
        assertEquals("app_lock", top("blocco"))
    }

    @Test
    fun understandsSomeSentencesWithoutTheAi() {
        fun top3(q: String) = SettingsSearch.search(q, developer = false).take(3).map { it.id }
        assertTrue(top3("how do I lock the app").toString(), "app_lock" in top3("how do I lock the app"))
        assertTrue(top3("come bloccare l'app con l'impronta").toString(), "app_lock" in top3("come bloccare l'app con l'impronta"))
        assertTrue(top3("copy on my phone and paste on the pc").toString(), "clipboard" in top3("copy on my phone and paste on the pc"))
    }

    @Test
    fun developerOptionsStayHiddenUntilTurnedOn() {
        assertTrue(SettingsSearch.search("wi-fi direct status", developer = false).none { SettingsSearch.isDeveloper(it) })
        assertEquals("dev_wifi_direct", SettingsSearch.search("wi-fi direct status", developer = true).first().id)
    }

    @Test
    fun emptyQueriesFindNothing() {
        assertTrue(SettingsSearch.search("", developer = true).isEmpty())
        assertTrue(SettingsSearch.search("  ,. ", developer = true).isEmpty())
    }

    @Test
    fun pathsReadLikeTheScreens() {
        fun path(id: String) = SettingsSearch.path(SettingsSearch.entries.first { it.id == id })
        assertEquals("Settings → General", path("app_lock"))
        assertEquals("Settings", path("general"))
        assertEquals("Home → Notification sync", path("apps_to_sync"))
        assertEquals("Settings → General", path("trusted_networks"))
        assertEquals("Developer options → General", path("dev_wifi_direct"))
    }

    @Test
    fun marksMatchesInTitles() {
        assertEquals(listOf(0..2, 4..7), SettingsSearch.matchSpans("App lock", "app lock"))
        assertEquals(listOf(8..11), SettingsSearch.matchSpans("Picture quality", "qual"))
        assertEquals(emptyList<IntRange>(), SettingsSearch.matchSpans("App lock", "zzz"))
    }

    @Test
    fun theAiGetsAShortListAndItsAnswerIsReadSafely() {
        val q = "come faccio a non mandare le notifiche al tablet"
        val candidates = SettingsSearch.candidates(q, developer = false)
        assertTrue(candidates.size in 2..20)
        val prompt = SearchAi.prompt(q, candidates)
        assertTrue(prompt.contains("1. ${candidates[0].title}"))
        // Roughly 4 characters a token: well inside Gemini Nano's ~4,000-token input.
        assertTrue("prompt is ${prompt.length} characters", prompt.length < 6_000)

        assertEquals(listOf(candidates[2], candidates[0]), SearchAi.parse("3, 1", candidates))
        assertEquals(listOf(candidates[1]), SearchAi.parse("Setting 2.", candidates))
        assertEquals(emptyList<SearchEntry>(), SearchAi.parse("0", candidates))
        assertEquals(emptyList<SearchEntry>(), SearchAi.parse("99, none", candidates))
        assertEquals(3, SearchAi.parse("1, 2, 3, 4, 2", candidates).size)
    }

    @Test
    fun theAiIsOnlyAskedAboutPhrasesOrMisses() {
        assertTrue(!SearchAi.worthAsking("lock", SettingsSearch.search("lock", false)))
        assertTrue(SearchAi.worthAsking("stop sending notifications", SettingsSearch.search("stop sending notifications", false)))
        assertTrue(SearchAi.worthAsking("batteria", emptyList()))
        assertTrue(!SearchAi.worthAsking("ab", emptyList()))
    }

    // ------------------------------------------------------------------ reading switches from the sources

    /** Literal titles of every row with a switch: OneUiSwitchRow, and OneUiRow with a OneUiSwitch in it. */
    private fun switchTitles(): Set<String> {
        val titles = mutableSetOf<String>()
        for (src in sources.values) {
            for (m in Regex("""\bOneUi(Switch)?Row\(""").findAll(src)) {
                val open = m.range.last
                val close = matchingParen(src, open)
                if (close < 0) continue
                val args = src.substring(open + 1, close)
                if (m.groupValues[1].isEmpty() && "OneUiSwitch(" !in args) continue
                literalTitle(args)?.let { titles += it }
            }
        }
        return titles
    }

    /** The row's title when it's a plain string: `title = "…"` or the first argument. */
    private fun literalTitle(args: String): String? {
        val m = Regex("""^\s*(?:title\s*=\s*)?"((?:[^"\\$]|\\.)*)"\s*[,)\n]""").find(args)
            ?: Regex("""\btitle\s*=\s*"((?:[^"\\$]|\\.)*)"\s*[,\n]""").find(args)
        return m?.groupValues?.get(1)
    }

    /** Index of the ")" closing the "(" at [open], skipping strings, templates, chars and comments. */
    private fun matchingParen(src: String, open: Int): Int {
        // A stack of contexts: code (counting brackets) or a string literal.
        class Frame(val string: Boolean, var depth: Int)
        val frames = ArrayDeque(listOf(Frame(false, 0)))
        var i = open
        while (i < src.length) {
            val f = frames.last()
            val ch = src[i]
            if (f.string) {
                when {
                    ch == '\\' -> i++
                    ch == '"' -> frames.removeLast()
                    ch == '$' && src.getOrNull(i + 1) == '{' -> { frames.addLast(Frame(false, 1)); i++ }
                }
            } else when {
                src.startsWith("//", i) -> i = src.indexOf('\n', i).let { if (it < 0) src.length else it }
                src.startsWith("/*", i) -> i = src.indexOf("*/", i) + 1
                src.startsWith("\"\"\"", i) -> i = src.indexOf("\"\"\"", i + 3) + 2
                ch == '"' -> frames.addLast(Frame(true, 0))
                ch == '\'' -> i = src.indexOf('\'', i + if (src[i + 1] == '\\') 3 else 2)
                ch == '(' || ch == '{' || ch == '[' -> f.depth++
                ch == ')' || ch == '}' || ch == ']' -> {
                    f.depth--
                    if (f.depth == 0) {
                        if (frames.size == 1) return i
                        frames.removeLast() // end of a ${…} template, back in its string
                    }
                }
            }
            i++
        }
        return -1
    }
}
