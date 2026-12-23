package com.deangelis.notificationsync

import java.text.Normalizer
import kotlin.math.ceil
import kotlin.math.min

/**
 * A Core setting searchable from BES Core's search bar. Feature settings live in each installed
 * standalone plugin and are indexed dynamically via [PluginBus.searchItems].
 */
internal class SearchEntry(
    val id: String,
    val title: String,
    val route: String,
    val item: String?,
    val rows: List<String>,
    val summary: String,
    val keywords: List<String>,
) {
    override fun toString() = id
}

/** Detail screens in BES Core and the screen each one returns to. */
internal fun parentRoute(s: String): String = when (s) {
    "set_general" -> "settings"
    "devices", "networks" -> "set_general"
    "intro", "changelog" -> "about"
    "dev_general" -> "developer"
    else -> "home"
}

/**
 * Finds Core settings and dynamically registered plugin settings as you type: by title, keywords
 * (English and Italian) and summary, ignoring case and accents, forgiving typos.
 */
internal object SettingsSearch {

    val screenTitles = mapOf(
        "home" to "Home",
        "settings" to "Settings",
        "about" to "About",
        "developer" to "Developer options",
        "set_general" to "General",
        "devices" to "Devices",
        "networks" to "Trusted networks",
        "intro" to "How it works",
        "changelog" to "Changelog",
        "dev_general" to "General",
        "search" to "Search",
    )

    private val tabs = setOf("home", "settings", "about", "developer")

    private fun entry(
        id: String,
        title: String,
        route: String,
        item: String? = null,
        rows: List<String> = if (item != null) listOf(title) else emptyList(),
        summary: String,
        keywords: String,
    ) = SearchEntry(id, title, route, item, rows, summary, keywords.split(",").map { it.trim() }.filter { it.isNotEmpty() })

    val entries: List<SearchEntry> = listOf(
        // Settings → General
        entry("general", "General", "set_general",
            summary = "Pairing, devices, app lock, internet sync",
            keywords = "general settings, impostazioni generali, generale"),
        entry("pairing_code", "Pairing code", "set_general", item = "pairing",
            summary = "Pair your devices, or see the code to add another one",
            keywords = "pair, pairing, connect devices, add device, link devices, secret, abbina, abbinamento, associa, " +
                "accoppia, collega dispositivi, aggiungi dispositivo, codice di abbinamento"),
        entry("unpair", "Unpair", "set_general", item = "pairing",
            rows = listOf("Unpair", "Tap again to unpair"),
            summary = "Disconnect this device from your others",
            keywords = "remove pairing, disconnect, forget, reset pairing, disaccoppia, scollega, rimuovi abbinamento, dissocia"),
        entry("devices", "Devices", "devices",
            summary = "Every device with your pairing code; turn one off",
            keywords = "paired devices, my devices, connected devices, phone, tablet, pc, dispositivi, " +
                "dispositivi abbinati, dispositivi connessi, telefono, computer"),
        entry("app_lock", "App lock", "set_general", item = "security",
            summary = "Ask for your fingerprint, face or screen lock to open the app",
            keywords = "lock, biometric, fingerprint, face unlock, pin, password, privacy, protect, blocco app, blocca app, " +
                "bloccare, impronta, impronta digitale, riconoscimento facciale, sblocco, proteggi, lucchetto"),
        entry("lock_delay", "Lock automatically", "set_general", item = "security",
            summary = "How soon the app locks again after you leave it",
            keywords = "lock delay, timeout, auto lock, blocco automatico, blocca automaticamente, ritardo blocco"),
        entry("sign_in", "Sign in with Google", "set_general", item = "cloud",
            rows = listOf("Sign in with Google", "Signing in…"),
            summary = "Keep syncing when your devices are on different networks",
            keywords = "google account, login, log in, accedi, accesso, account google"),
        entry("internet_sync", "Internet sync", "set_general", item = "cloud",
            rows = listOf("Internet sync", "Sync over the internet"),
            summary = "Sync through Firebase when your devices aren't on the same Wi-Fi",
            keywords = "cloud, firebase, relay, remote, away from home, mobile data, different networks, " +
                "sincronizzazione internet, sincronizza via internet, fuori casa, dati mobili, reti diverse, rete mobile"),
        entry("auto_internet", "Automatic internet sync", "set_general", item = "cloud",
            rows = listOf("Automatic"),
            summary = "Off on your trusted Wi-Fi networks, on everywhere else",
            keywords = "automatic, auto, automatico, automatica, sincronizzazione automatica"),
        entry("google_account", "Google account", "set_general", item = "cloud",
            rows = listOf("Signed in"),
            summary = "The account internet sync uses; sign out",
            keywords = "sign out, log out, logout, account, esci, disconnetti, esci dall'account"),
        entry("trusted_networks", "Trusted networks", "networks",
            summary = "Wi-Fi where your devices sync directly",
            keywords = "trusted wifi, home wifi, wifi, networks, ssid, reti attendibili, reti fidate, wifi di casa, rete di casa"),
        entry("traffic", "Traffic this month", "set_general", item = "quota",
            summary = "Internet sync traffic against the free Firebase quota",
            keywords = "firebase quota, usage, data used, traffic, limit, consumo, traffico, dati usati, quota, limite"),

        // About
        entry("how_it_works", "How it works", "intro",
            summary = "Pairing, syncing on Wi-Fi and over the internet, and privacy",
            keywords = "help, guide, tutorial, introduction, privacy, encryption, aiuto, guida, come funziona, introduzione, " +
                "crittografia"),
        entry("changelog", "Changelog", "changelog",
            summary = "What's new in each version",
            keywords = "what's new, release notes, updates, versions, novità, cosa c'è di nuovo, aggiornamenti, versioni"),
        entry("version", "Version", "about", item = "version",
            summary = "The installed version, updates and plugins",
            keywords = "build, about, versione, info, informazioni, update, aggiorna, plugins"),

        // Developer options (found only while they're on)
        entry("dev_wifi_direct", "Wi-Fi Direct status", "dev_general", item = "direct-status", rows = listOf("Status"),
            summary = "Whether this device is linked over Wi-Fi Direct",
            keywords = "wifi direct, p2p, stato"),
        entry("dev_limit", "Internet sync limit", "dev_general", item = "limit", rows = listOf("Estimated traffic"),
            summary = "The 7.5 GB monthly limit, and unlocking it",
            keywords = "limit, unlock, quota, limite, sblocca"),
        entry("dev_off", "Turn off developer options", "developer", item = "dev-off",
            summary = "Hide the Developer tab",
            keywords = "disable developer options, hide developer, disattiva opzioni sviluppatore"),
    )

    private fun chain(route: String): List<String> {
        val up = mutableListOf(route)
        var s = route
        while (s !in tabs && up.size < 8) {
            s = parentRoute(s)
            up.add(0, s)
        }
        return up
    }

    fun path(e: SearchEntry): String {
        val c = chain(e.route)
        return (if (e.item != null) c else c.dropLast(1)).joinToString(" → ") { screenTitles[it] ?: it }
    }

    fun isDeveloper(e: SearchEntry) = "developer" in chain(e.route)

    // ------------------------------------------------------------------ matching

    private val stopwords = setOf(
        "a", "an", "the", "to", "of", "in", "on", "for", "my", "me", "i", "how", "do", "does", "can", "what", "where",
        "is", "it", "and", "or", "with", "from", "this", "that", "want", "are", "be", "so", "there", "here",
        "il", "lo", "la", "gli", "le", "un", "una", "uno", "di", "da", "con", "su", "per", "tra", "fra", "e", "o",
        "come", "dove", "mio", "mia", "miei", "mie", "che", "cosa", "voglio", "posso", "si", "del", "della", "dei",
        "delle", "dello", "al", "alla", "allo", "ai", "agli", "alle", "nel", "nella", "nei", "nelle", "sul", "sulla",
        "l", "d", "c", "faccio", "fare", "mi", "ti", "ci", "ho", "hai", "ha", "sono", "quanto", "quanta", "quanti", "quante",
    )

    private fun fold(ch: Char): Char {
        if (ch.code < 128) return ch.lowercaseChar()
        return Normalizer.normalize(ch.toString(), Normalizer.Form.NFD)[0].lowercaseChar()
    }

    private val separators = Regex("[^\\p{L}\\p{N}]+")

    fun words(s: String): List<String> =
        s.map(::fold).joinToString("").split(separators).filter { it.isNotEmpty() }

    fun queryWords(query: String): List<String> {
        val all = words(query)
        return all.filter { it !in stopwords }.ifEmpty { all }
    }

    private class Field(text: String, val weight: Double) {
        val tokens: List<String> = words(text).let { w -> w + w.zipWithNext { a, b -> a + b } }
    }

    private class Indexed<T>(val value: T, val title: String, val titleLength: Int, val fields: List<Field>, val phrases: List<String>)

    private val index: List<Indexed<SearchEntry>> = entries.map { e ->
        Indexed(
            value = e,
            title = words(e.title).joinToString(" "),
            titleLength = e.title.length,
            fields = listOf(
                Field(e.title, 3.0),
                Field(e.keywords.joinToString(" "), 2.0),
                Field(e.summary, 1.0),
                Field(path(e), 0.5),
            ),
            phrases = e.keywords.map { words(it).joinToString(" ") },
        )
    }

    private fun quality(q: String, t: String): Double {
        if (t == q) return 1.0
        if (t.startsWith(q)) return if (q.length == 1) 0.5 else 0.85
        if (t.length >= 4 && q.startsWith(t)) return 0.75
        if (q.length >= 3 && t.contains(q)) return 0.6
        if (q.length >= 4) {
            val allowed = if (q.length <= 5) 1 else 2
            if (editDistance(q, t) <= allowed) return 0.65
            if (q.length >= 5 && t.length > q.length && editDistance(q, t.substring(0, q.length)) <= allowed) return 0.55
        }
        return 0.0
    }

    private fun editDistance(a: String, b: String): Int {
        if (kotlin.math.abs(a.length - b.length) > 2) return 3
        val d = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) d[i][0] = i
        for (j in 0..b.length) d[0][j] = j
        for (i in 1..a.length) for (j in 1..b.length) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            d[i][j] = min(min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost)
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) d[i][j] = min(d[i][j], d[i - 2][j - 2] + 1)
        }
        return d[a.length][b.length]
    }

    private class Scored<T>(val value: T, val titleLength: Int, val score: Double, val matched: Int)

    private fun <T> score(x: Indexed<T>, qWords: List<String>, phrase: String): Scored<T> {
        var total = 0.0
        var matched = 0
        for (q in qWords) {
            var best = 0.0
            for (f in x.fields) for (t in f.tokens) {
                val s = f.weight * quality(q, t)
                if (s > best) best = s
            }
            if (best > 0) matched++
            total += best
        }
        if (matched > 0) {
            when {
                x.title == phrase -> total += 4.0
                x.title.startsWith(phrase) -> total += 2.0
                phrase.length >= 3 && x.title.contains(phrase) -> total += 1.0
            }
            when {
                x.phrases.any { it == phrase } -> total += 3.0
                x.phrases.any { it.startsWith(phrase) } -> total += 1.5
            }
        }
        return Scored(x.value, x.titleLength, total * matched / qWords.size, matched)
    }

    /** Results for [query] in Core settings, best first. Developer options only count while [developer] is on. */
    fun search(query: String, developer: Boolean): List<SearchEntry> {
        val q = queryWords(query)
        if (q.isEmpty()) return emptyList()
        val phrase = words(query).joinToString(" ")
        val needed = if (q.size <= 2) q.size else ceil(q.size * 0.5).toInt()
        return index
            .filter { developer || !isDeveloper(it.value) }
            .map { score(it, q, phrase) }
            .filter { it.matched >= needed && it.score > 0 }
            .sortedWith(compareByDescending<Scored<SearchEntry>> { it.score }.thenBy { it.titleLength })
            .map { it.value }
    }

    /** Searches dynamically registered standalone plugin settings returned over Binder. */
    fun searchPlugins(query: String, items: List<PluginBus.PluginSearchItem>): List<PluginBus.PluginSearchItem> {
        val q = queryWords(query)
        if (q.isEmpty() || items.isEmpty()) return emptyList()
        val phrase = words(query).joinToString(" ")
        val needed = if (q.size <= 2) q.size else ceil(q.size * 0.5).toInt()
        return items.map { item ->
            val e = item.entry
            val kwList = e.keywords.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            Indexed(
                value = item,
                title = words(e.title).joinToString(" "),
                titleLength = e.title.length,
                fields = listOf(
                    Field(e.title, 3.0),
                    Field(e.keywords, 2.0),
                    Field(e.path, 1.0),
                    Field(item.plugin.displayName, 1.0),
                ),
                phrases = kwList.map { words(it).joinToString(" ") },
            )
        }
            .map { score(it, q, phrase) }
            .filter { it.matched >= needed && it.score > 0 }
            .sortedWith(compareByDescending<Scored<PluginBus.PluginSearchItem>> { it.score }.thenBy { it.titleLength })
            .map { it.value }
    }

    /** Where the query's words appear in [title], to show them in bold. Typos aren't marked. */
    fun matchSpans(title: String, query: String): List<IntRange> {
        val folded = title.map(::fold).joinToString("")
        return words(query).mapNotNull { q ->
            if (q in stopwords && q.length < 3) return@mapNotNull null
            var at = -1
            var from = 0
            while (true) {
                val i = folded.indexOf(q, from)
                if (i < 0) break
                if (i == 0 || !folded[i - 1].isLetterOrDigit()) { at = i; break }
                if (at < 0 && q.length >= 3) at = i
                from = i + 1
            }
            if (at < 0) null else at until at + q.length
        }.sortedBy { it.first }
    }
}
