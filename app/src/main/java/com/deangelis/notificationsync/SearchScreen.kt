package com.deangelis.notificationsync

import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.deangelis.notificationsync.ui.GroupDivider
import com.deangelis.notificationsync.ui.OneUiGroup
import com.deangelis.notificationsync.ui.OneUiSearchScreen
import com.deangelis.notificationsync.ui.footnote
import com.deangelis.notificationsync.ui.rememberTick
import com.deangelis.notificationsync.ui.sectionHeader
import com.deangelis.notificationsync.ui.theme.OneUi
import com.google.mlkit.genai.common.FeatureStatus
import kotlinx.coroutines.delay

/**
 * Settings search, like One UI's: results show as you type (by name, keywords, typos forgiven), and
 * after a pause Gemini Nano, if it's on, reads the search as plain language and moves the settings
 * it means to the top. Tapping a result opens its screen at that row.
 */
@Composable
internal fun SearchScreen(devOptions: Boolean, onBack: () -> Unit, onOpen: (SearchEntry) -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val keyboard = LocalSoftwareKeyboardController.current
    var query by rememberSaveable { mutableStateOf("") }
    val aiOn = remember { SyncPrefs.aiSearch(ctx) }
    val aiStatus by SmartReplies.status.collectAsState()
    LaunchedEffect(Unit) { if (aiOn) SmartReplies.refreshStatus(ctx) }

    val installedPlugins by PluginManager.plugins.collectAsState()
    val results = remember(query, devOptions, installedPlugins) {
        SettingsSearch.search(query, devOptions).filter { PluginManager.isRouteAvailable(it.route) }
    }

    // Gemini Nano's picks, kept with the query they're for so coming back from a result doesn't ask again.
    var pickIds by rememberSaveable { mutableStateOf("") }
    var pickedFor by rememberSaveable { mutableStateOf<String?>(null) }
    var thinking by remember { mutableStateOf(false) }
    val ask = aiOn && SearchAi.worthAsking(query, results)
    LaunchedEffect(query, aiStatus) {
        if (pickedFor == query) return@LaunchedEffect
        pickIds = ""
        pickedFor = null
        if (!ask) return@LaunchedEffect
        if (aiStatus == FeatureStatus.DOWNLOADABLE) SearchAi.ensureModel(ctx)
        if (aiStatus != FeatureStatus.AVAILABLE) return@LaunchedEffect
        delay(600) // wait for a pause in typing
        val candidates = SettingsSearch.candidates(query, devOptions).filter { PluginManager.isRouteAvailable(it.route) }
        if (candidates.size < 2) return@LaunchedEffect // nothing to choose between
        thinking = true
        try {
            val picks = SearchAi.pick(query, candidates) ?: return@LaunchedEffect
            pickIds = picks.joinToString(",") { it.id }
            pickedFor = query
        } finally {
            thinking = false
        }
    }
    val picks = remember(pickIds, installedPlugins) {
        pickIds.split(",").mapNotNull { id -> SettingsSearch.entries.find { it.id == id } }
            .filter { PluginManager.isRouteAvailable(it.route) }
    }
    val rest = results.filter { it !in picks }
    val open: (SearchEntry) -> Unit = { keyboard?.hide(); onOpen(it) }

    OneUiSearchScreen(query, { query = it }, "Search settings", onBack) {
        if (query.isBlank()) {
            footnote(
                "Find any setting by its name or by what it does, in English or Italian." +
                    if (aiOn && aiStatus != FeatureStatus.UNAVAILABLE) " You can also ask, like \"how do I stop " +
                        "sending notifications to my tablet\"." else "",
                key = "hint",
            )
            return@OneUiSearchScreen
        }
        when {
            thinking -> aiNote("Finding the setting you mean…")
            ask && aiStatus == FeatureStatus.DOWNLOADING ->
                aiNote("Getting Gemini Nano ready. Once it's downloaded, search understands questions too.")
        }
        if (picks.isNotEmpty()) {
            sectionHeader("Best match")
            item(key = "picks") { ResultGroup(picks, query, open) }
            if (rest.isNotEmpty()) sectionHeader("Other results")
        }
        if (rest.isNotEmpty()) {
            item(key = "results") { ResultGroup(rest, query, open) }
        } else if (picks.isEmpty() && !thinking) {
            item(key = "none") {
                Text(
                    "No results for “${query.trim()}”",
                    style = MaterialTheme.typography.bodyLarge,
                    color = c.textSecondary,
                    modifier = Modifier.padding(start = 24.dp, top = 20.dp, end = 24.dp),
                )
            }
        }
    }
}

/** A line about what Gemini Nano is doing, above the results. */
private fun LazyListScope.aiNote(text: String) {
    item(key = "ai") {
        val c = OneUi.colors
        Row(Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_sparkle), null, tint = c.primary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Text(text, style = MaterialTheme.typography.bodySmall, color = c.textSecondary)
        }
    }
}

@Composable
private fun ResultGroup(entries: List<SearchEntry>, query: String, onOpen: (SearchEntry) -> Unit) {
    OneUiGroup {
        entries.forEachIndexed { i, e ->
            if (i > 0) GroupDivider(start = 64.dp)
            ResultRow(e, query) { onOpen(e) }
        }
    }
}

/** A result: the service's icon, the title with the typed words in bold, and where it is. */
@Composable
private fun ResultRow(e: SearchEntry, query: String, onClick: () -> Unit) {
    val c = OneUi.colors
    val tick = rememberTick()
    val title = remember(e, query, c.primary) {
        buildAnnotatedString {
            append(e.title)
            for (r in SettingsSearch.matchSpans(e.title, query)) {
                addStyle(SpanStyle(color = c.primary, fontWeight = FontWeight.SemiBold), r.first, r.last + 1)
            }
        }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { tick(); onClick() }
            .heightIn(min = 64.dp)
            .padding(horizontal = 24.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(iconFor(e.route)), null, tint = c.primary, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = c.text)
            Spacer(Modifier.height(2.dp))
            Text(SettingsSearch.path(e), style = MaterialTheme.typography.bodyMedium, color = c.textSecondary)
        }
    }
}

/** The icon of the service (or tab) a screen belongs to. */
@DrawableRes
private fun iconFor(route: String): Int {
    var r = route
    repeat(8) {
        when (r) {
            "notifications", "set_notifications", "dev_notifications" -> return R.drawable.ic_notification_sync
            "calendar", "set_calendar", "dev_calendar" -> return R.drawable.ic_calendar
            "sharing", "set_sharing" -> return R.drawable.ic_screen_mirroring
            "second_screen", "set_second_screen" -> return R.drawable.ic_second_screen
            "files", "set_files" -> return R.drawable.ic_devices
            "about" -> return R.drawable.ic_about
            "developer" -> return R.drawable.ic_developer
            "settings", "home" -> return R.drawable.ic_settings
        }
        r = parentRoute(r)
    }
    return R.drawable.ic_settings
}
