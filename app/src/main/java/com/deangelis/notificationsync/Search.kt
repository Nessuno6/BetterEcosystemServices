package com.deangelis.notificationsync

import java.text.Normalizer
import kotlin.math.ceil
import kotlin.math.min

/**
 * Something the settings search can find: a screen ([item] null), or a row on one. [route] is the
 * screen's key in `App()`'s route table, [item] the key of the list item holding the row and [rows]
 * the titles that row can show (some change with state, e.g. "Unpair" / "Tap again to unpair"); with
 * no titles, or none on screen, the whole item is pointed out. [keywords] are other ways people say
 * it, in English and Italian. Pure Kotlin, so it can be unit tested on the JVM.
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

/** Detail screens and the screen each one returns to; the tabs (home, settings, about, developer) have none. */
internal fun parentRoute(s: String): String = when (s) {
    "notifications", "calendar", "sharing", "second_screen", "files", "connected_devices", "intelligence" -> "home"
    "apps", "persistent", "history" -> "notifications"
    "summaries", "review", "ask" -> "calendar"
    "set_general", "set_notifications", "set_calendar", "set_sharing", "set_second_screen", "set_files", "set_connected_devices", "set_intelligence" -> "settings"
    "devices", "networks" -> "set_general"
    "intro", "changelog" -> "about"
    "dev_general", "dev_notifications", "dev_calendar" -> "developer"
    "notifaccess" -> "dev_notifications"
    "sharedfolder" -> "notifaccess"
    else -> "home"
}

/**
 * Finds settings as you type: by title, keywords (English and Italian) and summary, ignoring case
 * and accents, forgiving a typo or two, and ranking title matches above keyword matches above the rest.
 */
internal object SettingsSearch {

    /** Every screen's title, for the path shown under each result ("Settings → General"). */
    val screenTitles = mapOf(
        "home" to "Home",
        "settings" to "Settings",
        "about" to "About",
        "developer" to "Developer options",
        "notifications" to "Notification sync",
        "calendar" to "Smart Calendar Sync",
        "sharing" to "Screen sharing",
        "second_screen" to "Second screen",
        "files" to "Storage",
        "connected_devices" to "Connected devices",
        "intelligence" to "Intelligence sync",
        "apps" to "Apps to sync",
        "persistent" to "Persistent notifications",
        "history" to "History",
        "summaries" to "Summaries",
        "review" to "To review",
        "ask" to "Ask about your plans",
        "set_general" to "General",
        "set_notifications" to "Notification sync",
        "set_calendar" to "Smart Calendar Sync",
        "set_sharing" to "Screen sharing",
        "set_second_screen" to "Second screen",
        "set_files" to "Storage",
        "set_connected_devices" to "Connected devices",
        "set_intelligence" to "Intelligence sync",
        "devices" to "Devices",
        "networks" to "Trusted networks",
        "intro" to "How it works",
        "changelog" to "Changelog",
        "dev_general" to "General",
        "dev_notifications" to "Notification sync",
        "dev_calendar" to "Smart Calendar Sync",
        "notifaccess" to "Notification access",
        "sharedfolder" to "Hidden folder",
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
        // Home: the services
        entry("notification_sync", "Notification sync", "notifications",
            summary = "Show the notifications of the apps you choose on your other devices",
            keywords = "notifications, notification mirroring, mirror notifications, sync notifications, notifiche, " +
                "sincronizza notifiche, sincronizzazione notifiche, inoltra notifiche, vedere le notifiche sull'altro dispositivo"),
        entry("smart_calendar", "Smart Calendar Sync", "calendar",
            summary = "Your PC finds the plans in your chats and adds them to your calendar",
            keywords = "calendar, events, plans, appointments, AI, PC, calendario, eventi, appuntamenti, impegni, agenda"),
        entry("screen_sharing", "Screen sharing", "sharing",
            summary = "Show this screen or one app on another device, and use it there",
            keywords = "screen mirroring, mirror screen, cast, share screen, smart view, share an app, condivisione schermo, " +
                "condividi schermo, mostra schermo, duplica schermo, trasmetti, proietta, condividi un'app"),
        entry("second_screen", "Second screen", "second_screen",
            summary = "Use this device as a wireless display for your PC",
            keywords = "wireless display, monitor, extend desktop, external display, miracast, win+k, secondo schermo, " +
                "secondo monitor, schermo esterno, estendi desktop, display wireless"),
        entry("storage", "Storage", "files",
            summary = "Browse another device's files and move them either way",
            keywords = "files, file manager, browse files, transfer files, documents, folders, file, archivio, memoria, " +
                "sfoglia file, trasferisci file, documenti, cartelle"),
        entry("connected_devices_service", "Connected devices", "connected_devices",
            summary = "See battery levels of your paired devices and their accessories",
            keywords = "battery, batteries, earbuds, buds, watch, accessories, bluetooth, bentobar, batteria, batterie, " +
                "auricolari, orologio, dispositivi connessi"),

        // Notification sync
        entry("apps_to_sync", "Apps to sync", "apps",
            summary = "Choose which apps' notifications are sent",
            keywords = "apps, choose apps, select apps, which apps, app, scegli app, quali app, seleziona app, app da sincronizzare"),
        entry("system_apps", "Show system apps", "apps", item = "system",
            summary = "Also list built-in apps and services in Apps to sync",
            keywords = "system apps, hidden apps, built-in apps, app di sistema, mostra app di sistema, app nascoste"),
        entry("send_notifications", "Send notifications", "notifications", item = "sync",
            summary = "Share this device's notifications with your other devices",
            keywords = "send, stop sending, receive only, invia notifiche, inviare, smetti di inviare, non inviare, " +
                "solo ricezione, condividi notifiche"),
        entry("test_notification", "Send test notification", "notifications", item = "more",
            summary = "Check that your other device gets notifications",
            keywords = "test, try, check connection, prova, notifica di prova, verifica, controlla connessione"),
        entry("persistent", "Persistent notifications", "persistent",
            summary = "Choose which ongoing notifications are sent",
            keywords = "ongoing, permanent, sticky, foreground, notifiche persistenti, notifiche permanenti, notifiche in corso"),
        entry("live_notifications", "Live notifications", "persistent", item = "live",
            rows = listOf("Shown live", "Live notifications are off"),
            summary = "Notifications live on your other device stay live here",
            keywords = "now bar, status bar chip, live updates, notifiche live, aggiornamenti live, barra di stato"),
        entry("ongoing_media", "Media playback", "persistent", item = "kinds",
            summary = "Music, podcasts and video players, as persistent notifications",
            keywords = "music, player, podcast, musica, riproduzione, lettore"),
        entry("ongoing_video", "Video playback", "persistent", item = "kinds",
            summary = "YouTube, streaming and video players, as persistent notifications",
            keywords = "youtube, streaming, video, riproduzione video"),
        entry("ongoing_calls", "Calls", "persistent", item = "kinds",
            summary = "Ongoing voice and video calls, as persistent notifications",
            keywords = "phone call, voice call, video call, chiamate, telefonate, chiamata in corso"),
        entry("ongoing_navigation", "Navigation", "persistent", item = "kinds",
            summary = "Turn-by-turn directions, as persistent notifications",
            keywords = "maps, directions, gps, navigatore, mappe, indicazioni"),
        entry("ongoing_progress", "Downloads & uploads", "persistent", item = "kinds",
            summary = "Transfers, installs and backups, as persistent notifications",
            keywords = "download, upload, progress, backup, install, scaricamenti, caricamenti, installazioni"),
        entry("ongoing_activity", "Workouts & location sharing", "persistent", item = "kinds",
            summary = "Fitness tracking and live location, as persistent notifications",
            keywords = "fitness, workout, live location, allenamento, posizione in tempo reale, condivisione posizione"),
        entry("ongoing_timers", "Timers & stopwatches", "persistent", item = "kinds",
            summary = "Running timers, alarms and stopwatches, as persistent notifications",
            keywords = "timer, stopwatch, alarm, cronometro, sveglia, conto alla rovescia"),
        entry("ongoing_other", "Everything else", "persistent", item = "kinds",
            summary = "Background services, VPNs and charging, as persistent notifications",
            keywords = "vpn, background services, charging, servizi in background, ricarica, altro"),
        entry("history", "History", "history",
            summary = "Notifications received and sent in the last 30 days",
            keywords = "notification history, log, past notifications, received, sent, cronologia, storico, " +
                "notifiche passate, notifiche ricevute, notifiche inviate"),
        entry("save_history", "Save history", "history", item = "history-options",
            summary = "Keep 30 days of notifications on this device",
            keywords = "keep history, salva cronologia, conserva cronologia, registra"),
        entry("clear_history", "Clear history", "history", item = "history-options",
            summary = "Delete the saved notifications",
            keywords = "delete history, erase history, cancella cronologia, elimina cronologia, svuota cronologia"),

        // Smart Calendar Sync
        entry("review", "To review", "review",
            summary = "Confirm or dismiss the events your PC found in your chats",
            keywords = "review events, confirm events, dismiss, proposed events, eventi da confermare, conferma eventi, " +
                "rivedi eventi, eventi proposti"),
        entry("ask", "Ask about your plans", "ask",
            summary = "Ask your PC's AI about your events, chats and summaries",
            keywords = "assistant, ai, chat, question, what am i doing, plans, agenda, assistente, domanda, chiedi, " +
                "cosa faccio, programmi, impegni, piani"),
        entry("update_calendar", "Update calendar now", "calendar", item = "calendar",
            summary = "Your PC reads the new chats for plans now",
            keywords = "run now, refresh calendar, sync calendar, aggiorna calendario, aggiorna ora, esegui ora"),
        entry("past_summaries", "Past summaries", "summaries",
            summary = "The daily summaries from your PC, kept on this device",
            keywords = "daily summary, digest, recap, riassunti, riepilogo, sommario, riassunti giornalieri"),
        entry("summary_now", "Daily summary now", "calendar", item = "summary",
            summary = "Your PC sums up the day and sends it here",
            keywords = "digest, recap, summary of today, riassunto, riepilogo di oggi, riassunto ora, riassunto giornaliero"),

        // Settings → General
        entry("general", "General", "set_general",
            summary = "Pairing, devices, app lock, internet sync, root, search",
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
        entry("search_ai", "Understand plain language", "set_general", item = "search",
            summary = "Gemini Nano reads your search as a question and picks the best match",
            keywords = "search, smart search, natural language, gemini, nano, AI, ricerca, cerca, linguaggio naturale, " +
                "ricerca intelligente, IA"),
        entry("use_root", "Use root", "set_general", item = "privileged",
            summary = "Privileged access on rooted devices, for one-app sharing and Second screen",
            keywords = "root, superuser, magisk, kernelsu, privileged access, accesso privilegiato, permessi root"),
        entry("use_shizuku", "Use Shizuku", "set_general", item = "privileged",
            summary = "Privileged access without root, through Wireless debugging",
            keywords = "shizuku, adb, wireless debugging, privileged access, debug wireless, accesso privilegiato, senza root"),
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

        // Settings → each service
        entry("set_notifications", "Notification sync", "set_notifications",
            summary = "Replies, media controls, sharing",
            keywords = "notification settings, impostazioni notifiche"),
        entry("ai_replies", "AI reply suggestions", "set_notifications", item = "replies",
            summary = "Gemini Nano drafts replies to chats from your other device",
            keywords = "reply, replies, suggest, smart reply, gemini, nano, AI, artificial intelligence, rispondi, " +
                "risposte, suggerimenti, risposte intelligenti, intelligenza artificiale, IA"),
        entry("remote_volume", "Control the other device's volume", "set_notifications", item = "media",
            summary = "Volume buttons here change the volume over there",
            keywords = "volume, volume buttons, media, music, player, tasti volume, volume musica, telecomando"),
        entry("set_calendar", "Smart Calendar Sync", "set_calendar",
            summary = "What your PC gets, calendar access",
            keywords = "calendar settings, impostazioni calendario"),
        entry("all_to_pcs", "All notifications to your PCs", "set_calendar", item = "all",
            summary = "Every app goes to your PCs to read for plans and the summary",
            keywords = "all apps, every app, send everything to pc, tutte le notifiche, tutte le app, al pc, computer"),
        entry("calendar_access", "Calendar access", "set_calendar", item = "access",
            summary = "Let your PC add events to this phone's calendars",
            keywords = "calendar permission, samsung calendar, permesso calendario, accesso al calendario"),
        entry("set_sharing", "Screen sharing", "set_sharing",
            summary = "Picture quality, sound, remote control",
            keywords = "screen sharing settings, impostazioni condivisione schermo"),
        entry("picture_quality", "Picture quality", "set_sharing", item = "quality", rows = emptyList(),
            summary = "720p, 1080p or Full, for this device's screen when it's shared",
            keywords = "quality, resolution, 720p, 1080p, full hd, sharpness, qualità, qualità immagine, risoluzione, nitidezza"),
        entry("share_sound", "Share sound", "set_sharing", item = "this",
            summary = "Hear this device's sound on the one showing its screen",
            keywords = "audio, sound, music, condividi audio, suono, musica"),
        entry("remote_control", "Let your devices control this one", "set_sharing", item = "this",
            summary = "Touches on the device showing this screen work here",
            keywords = "remote control, touch, accessibility, controllo remoto, comandare, tocco, accessibilità"),
        entry("nearby_devices", "Nearby devices", "set_sharing", item = "direct",
            summary = "Lets screen sharing link straight to your other device over Wi-Fi Direct",
            keywords = "wifi direct, nearby, permission, dispositivi nelle vicinanze, vicini, permesso"),
        entry("popup_window", "Open in a pop-up window", "set_sharing", item = "windowed",
            summary = "A shared screen or app opens in a window you can move and resize",
            keywords = "pop-up, popup, window, floating, freeform, full screen, finestra, finestra pop-up, finestra mobile, " +
                "schermo intero"),
        entry("wireless_display", "Wireless display", "second_screen", item = "receiver",
            summary = "Be found by your PC when you press Win+K",
            keywords = "miracast, win+k, cast to, project, proietta, proiezione"),
        entry("set_second_screen", "Second screen", "set_second_screen",
            summary = "Resolution, scaling, picture",
            keywords = "second screen settings, impostazioni secondo schermo"),
        entry("resolution", "Resolution", "set_second_screen", item = "modes", rows = emptyList(),
            summary = "The resolution this screen asks your PC for",
            keywords = "resolution, 1080p, 1440p, native, sharpest, risoluzione, nativa"),
        entry("scaling", "Scaling on the PC", "set_second_screen", item = "scale", rows = emptyList(),
            summary = "How large Windows draws text and apps on this screen",
            keywords = "scaling, scale, dpi, text size, zoom, ridimensionamento, scala, dimensione testo, ingrandimento"),
        entry("fill_screen", "Fill the screen", "set_second_screen", item = "fill",
            summary = "Stretch the picture to the edges, or keep black bars",
            keywords = "stretch, aspect ratio, black bars, letterbox, riempi lo schermo, adatta, bande nere, proporzioni"),
        entry("set_files", "Storage", "set_files",
            summary = "Share this device, browse others",
            keywords = "storage settings, impostazioni archivio"),
        entry("share_storage", "Let your devices browse this one", "set_files", item = "share",
            summary = "Your other devices can browse this device's files",
            keywords = "share storage, share files, file sharing, condividi archivio, condividi file, condivisione file"),
        entry("all_files", "All files access", "set_files", item = "share",
            summary = "Needed to share this device's files",
            keywords = "all files, storage permission, manage files, accesso a tutti i file, permesso archivio"),
        entry("set_connected_devices", "Connected devices", "set_connected_devices",
            summary = "Battery sharing, Bluetooth accessories",
            keywords = "connected devices settings, battery sharing settings, impostazioni dispositivi connessi, batteria"),
        entry("share_connected_devices", "Share this device's batteries", "set_connected_devices", item = "share",
            summary = "Share this device's battery and connected accessories with paired devices",
            keywords = "share battery, battery sync, buds battery, watch battery, condividi batteria, batterie"),
        entry("set_intelligence", "Intelligence sync", "set_intelligence",
            summary = "People, nighttime scanned index & Pair compute offload",
            keywords = "system intelligence, faces, people sync, embeddings, arcface, pair compute, offload, nighttime, volti, persone, sincronizzazione intelligenza"),
        entry("auto_intelligence_sync", "Auto-sync people & embeddings", "set_intelligence", item = "intel-settings",
            summary = "Exchange people, relationships, hidden faces & 512-dim face centroids automatically",
            keywords = "intelligence sync, people sync, faces sync, auto sync, sincronizza persone, volti"),
        entry("night_index_sync", "Nighttime scanned data sync", "set_intelligence", item = "intel-settings",
            summary = "Sync scanned items, descriptions, NPU embeddings & proposals across paired devices overnight",
            keywords = "nighttime sync, scanned data, index sync, overnight sync, embeddings, sincronizzazione notturna, dati scansionati"),
        entry("pair_compute_offload", "Pair compute offload", "set_intelligence", item = "intel-settings",
            summary = "Send raw items over local Wi-Fi to a charging paired device for analysis and receive the results back",
            keywords = "pair compute, nvidia pair, offload, charging peer, tablet analysis, distributed ai, elaborazione distribuita, ricarica"),

        // About
        entry("how_it_works", "How it works", "intro",
            summary = "Pairing, syncing on Wi-Fi and over the internet, and privacy",
            keywords = "help, guide, tutorial, introduction, privacy, encryption, aiuto, guida, come funziona, introduzione, " +
                "crittografia"),
        entry("changelog", "Changelog", "changelog",
            summary = "What's new in each version",
            keywords = "what's new, release notes, updates, versions, novità, cosa c'è di nuovo, aggiornamenti, versioni"),
        entry("version", "Version", "about", item = "version",
            summary = "The installed version",
            keywords = "build, about, versione, info, informazioni"),

        // Developer options (found only while they're on)
        entry("dev_wifi_direct", "Wi-Fi Direct status", "dev_general", item = "direct-status", rows = listOf("Status"),
            summary = "Whether this device is linked over Wi-Fi Direct",
            keywords = "wifi direct, p2p, stato"),
        entry("dev_limit", "Internet sync limit", "dev_general", item = "limit", rows = listOf("Estimated traffic"),
            summary = "The 7.5 GB monthly limit, and unlocking it",
            keywords = "limit, unlock, quota, limite, sblocca"),
        entry("dev_notif_access", "Notification access", "dev_notifications", item = "notifaccess",
            summary = "See all of another device's notifications, for debugging",
            keywords = "debug, all notifications, accesso notifiche, debug notifiche"),
        entry("dev_test_conversation", "Test conversation", "dev_calendar", item = "caltest", rows = emptyList(),
            summary = "Try Smart Calendar Sync on your PC with a made-up chat",
            keywords = "test, calendar test, conversazione di prova, prova calendario"),
        entry("dev_off", "Turn off developer options", "developer", item = "dev-off",
            summary = "Hide the Developer tab",
            keywords = "disable developer options, hide developer, disattiva opzioni sviluppatore"),
    )

    /** The screens above [route], top first, then [route] itself. */
    private fun chain(route: String): List<String> {
        val up = mutableListOf(route)
        var s = route
        while (s !in tabs && up.size < 8) {
            s = parentRoute(s)
            up.add(0, s)
        }
        return up
    }

    /** Where [e] is: "Settings → General" for a row there, "Settings" for the General screen itself. */
    fun path(e: SearchEntry): String {
        val c = chain(e.route)
        return (if (e.item != null) c else c.dropLast(1)).joinToString(" → ") { screenTitles[it] ?: it }
    }

    fun isDeveloper(e: SearchEntry) = "developer" in chain(e.route)

    // ------------------------------------------------------------------ matching

    private val stopwords = setOf(
        // English
        "a", "an", "the", "to", "of", "in", "on", "for", "my", "me", "i", "how", "do", "does", "can", "what", "where",
        "is", "it", "and", "or", "with", "from", "this", "that", "want", "is", "are", "be", "so", "there", "here",
        // Italian
        "il", "lo", "la", "gli", "le", "un", "una", "uno", "di", "da", "con", "su", "per", "tra", "fra", "e", "o",
        "come", "dove", "mio", "mia", "miei", "mie", "che", "cosa", "voglio", "posso", "si", "del", "della", "dei",
        "delle", "dello", "al", "alla", "allo", "ai", "agli", "alle", "nel", "nella", "nei", "nelle", "sul", "sulla",
        "l", "d", "c", "faccio", "fare", "mi", "ti", "ci", "ho", "hai", "ha", "sono", "quanto", "quanta", "quanti", "quante",
    )

    /** One character folded for matching: lower case, accent dropped ("È" → "e"). Keeps positions 1:1. */
    private fun fold(ch: Char): Char {
        if (ch.code < 128) return ch.lowercaseChar()
        return Normalizer.normalize(ch.toString(), Normalizer.Form.NFD)[0].lowercaseChar()
    }

    private val separators = Regex("[^\\p{L}\\p{N}]+")

    /** Folded words of [s]. */
    fun words(s: String): List<String> =
        s.map(::fold).joinToString("").split(separators).filter { it.isNotEmpty() }

    /** The query's words worth matching: without "how", "the", "come", "di"… unless that's all there is. */
    fun queryWords(query: String): List<String> {
        val all = words(query)
        return all.filter { it !in stopwords }.ifEmpty { all }
    }

    /** How a field's words are matched: its words plus each pair run together ("wi fi" → "wifi"). */
    private class Field(text: String, val weight: Double) {
        val tokens: List<String> = words(text).let { w -> w + w.zipWithNext { a, b -> a + b } }
    }

    private class Indexed(val entry: SearchEntry, val title: String, val fields: List<Field>, val phrases: List<String>)

    private val index: List<Indexed> = entries.map { e ->
        Indexed(
            e,
            title = words(e.title).joinToString(" "),
            fields = listOf(
                Field(e.title, 3.0),
                Field(e.keywords.joinToString(" "), 2.0),
                Field(e.summary, 1.0),
                Field(path(e), 0.5),
            ),
            phrases = e.keywords.map { words(it).joinToString(" ") },
        )
    }

    /** How well query word [q] matches word [t], 0..1. */
    private fun quality(q: String, t: String): Double {
        if (t == q) return 1.0
        if (t.startsWith(q)) return if (q.length == 1) 0.5 else 0.85
        if (t.length >= 4 && q.startsWith(t)) return 0.75 // "notifications" for "notification"
        if (q.length >= 3 && t.contains(q)) return 0.6
        if (q.length >= 4) {
            val allowed = if (q.length <= 5) 1 else 2
            if (editDistance(q, t) <= allowed) return 0.65
            // Still typing the word: compare with its start (from five letters, or "lock" finds "location").
            if (q.length >= 5 && t.length > q.length && editDistance(q, t.substring(0, q.length)) <= allowed) return 0.55
        }
        return 0.0
    }

    /** Edits (insert, delete, replace, swap two neighbours) between [a] and [b]. */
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

    private class Scored(val entry: SearchEntry, val score: Double, val matched: Int)

    private fun score(x: Indexed, qWords: List<String>, phrase: String): Scored {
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
        return Scored(x.entry, total * matched / qWords.size, matched)
    }

    private fun ranked(query: String, developer: Boolean, relaxed: Boolean): List<SearchEntry> {
        val q = queryWords(query)
        if (q.isEmpty()) return emptyList()
        val phrase = words(query).joinToString(" ")
        // Short queries must match every word; a sentence at least half of them.
        val needed = if (relaxed) 1 else if (q.size <= 2) q.size else ceil(q.size * 0.5).toInt()
        return index
            .filter { developer || !isDeveloper(it.entry) }
            .map { score(it, q, phrase) }
            .filter { it.matched >= needed && it.score > 0 }
            .sortedWith(compareByDescending<Scored> { it.score }.thenBy { it.entry.title.length })
            .map { it.entry }
    }

    /** Results for [query] as typed, best first. Developer options only count while [developer] is on. */
    fun search(query: String, developer: Boolean): List<SearchEntry> = ranked(query, developer, relaxed = false)

    /** A wider net for the AI to choose from: anything sharing a word with [query], best first. */
    fun candidates(query: String, developer: Boolean, max: Int = 20): List<SearchEntry> =
        ranked(query, developer, relaxed = true).take(max)

    /** Where the query's words appear in [title], to show them in bold. Typos aren't marked. */
    fun matchSpans(title: String, query: String): List<IntRange> {
        val folded = title.map(::fold).joinToString("")
        return words(query).mapNotNull { q ->
            if (q in stopwords && q.length < 3) return@mapNotNull null
            // Prefer the start of a word.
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
