package com.deangelis.notificationsync

import com.deangelis.bes.plugin.api.BesPluginContract
import com.deangelis.bes.plugin.api.PluginSearchEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Keeps Core settings search in step with Core's screens: every Core result must lead somewhere
 * that exists, every Core switch must be findable, and dynamic plugin search entries must rank cleanly.
 */
class SettingsSearchTest {
    private val sources: Map<String, String> =
        File("src/main/java/com/deangelis/notificationsync").walkTopDown()
            .filter { it.extension == "kt" }
            .associate { it.name to it.readText() }
    private val all = sources.values.joinToString("\n")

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
        val missing = switchTitles() - searchable
        assertTrue(
            "These Core switches aren't in SettingsSearch.entries: $missing",
            missing.isEmpty(),
        )
    }

    @Test
    fun findsCoreSettingsByNameKeywordsAndTypos() {
        fun top(q: String) = SettingsSearch.search(q, developer = false).firstOrNull()?.id
        assertEquals("app_lock", top("app lock"))
        assertEquals("app_lock", top("App Lock"))
        assertEquals("trusted_networks", top("wifi di casa"))
        assertEquals("pairing_code", top("pairing"))
        assertEquals("internet_sync", top("firebase"))
        assertEquals("app_lock", top("blocco"))
    }

    @Test
    fun understandsSentences() {
        fun top3(q: String) = SettingsSearch.search(q, developer = false).take(3).map { it.id }
        assertTrue(top3("how do I lock the app").toString(), "app_lock" in top3("how do I lock the app"))
        assertTrue(top3("come bloccare l'app con l'impronta").toString(), "app_lock" in top3("come bloccare l'app con l'impronta"))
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
        assertEquals("Settings → General", path("trusted_networks"))
        assertEquals("Developer options → General", path("dev_wifi_direct"))
    }

    @Test
    fun marksMatchesInTitles() {
        assertEquals(listOf(0..2, 4..7), SettingsSearch.matchSpans("App lock", "app lock"))
        assertEquals(listOf(0..3), SettingsSearch.matchSpans("Pairing code", "pair"))
        assertEquals(emptyList<IntRange>(), SettingsSearch.matchSpans("App lock", "zzz"))
    }

    @Test
    fun searchesDynamicPluginEntries() {
        val items = listOf(
            PluginBus.PluginSearchItem(
                plugin = BesPluginContract.Plugin.Notifications,
                entry = PluginSearchEntry(
                    title = "AI reply suggestions",
                    path = "Notification sync → Settings",
                    route = "settings",
                    keywords = "risposte, gemini, reply",
                ),
            ),
            PluginBus.PluginSearchItem(
                plugin = BesPluginContract.Plugin.Intelligence,
                entry = PluginSearchEntry(
                    title = "Pair compute offload",
                    path = "Intelligence sync → Settings",
                    route = "settings",
                    keywords = "offload, charging, 5g",
                ),
            ),
        )
        val res1 = SettingsSearch.searchPlugins("risposte", items)
        assertEquals(1, res1.size)
        assertEquals(BesPluginContract.Plugin.Notifications, res1[0].plugin)

        val res2 = SettingsSearch.searchPlugins("offload", items)
        assertEquals(1, res2.size)
        assertEquals(BesPluginContract.Plugin.Intelligence, res2[0].plugin)
    }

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

    private fun literalTitle(args: String): String? {
        val m = Regex("""^\s*(?:title\s*=\s*)?"((?:[^"\\$]|\\.)*)"\s*[,)\n]""").find(args)
            ?: Regex("""\btitle\s*=\s*"((?:[^"\\$]|\\.)*)"\s*[,\n]""").find(args)
        return m?.groupValues?.get(1)
    }

    private fun matchingParen(src: String, open: Int): Int {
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
                        frames.removeLast()
                    }
                }
            }
            i++
        }
        return -1
    }
}
