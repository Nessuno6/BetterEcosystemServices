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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.deangelis.bes.plugin.api.BesPluginContract
import com.deangelis.bes.ui.R as UiR
import com.deangelis.notificationsync.ui.GroupDivider
import com.deangelis.notificationsync.ui.OneUiGroup
import com.deangelis.notificationsync.ui.OneUiSearchScreen
import com.deangelis.notificationsync.ui.footnote
import com.deangelis.notificationsync.ui.rememberTick
import com.deangelis.notificationsync.ui.sectionHeader
import com.deangelis.notificationsync.ui.theme.OneUi

/**
 * Settings search across BES Core and all installed standalone plugins (dynamically collected via
 * [PluginBus.searchItems]). Tapping a Core result jumps inside Core; tapping a plugin result opens
 * that standalone plugin at its target route.
 */
@Composable
internal fun SearchScreen(devOptions: Boolean, onBack: () -> Unit, onOpen: (SearchEntry) -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val keyboard = LocalSoftwareKeyboardController.current
    var query by rememberSaveable { mutableStateOf("") }

    val pluginSearchItems by PluginBus.searchItems.collectAsState()
    val coreResults = remember(query, devOptions) {
        SettingsSearch.search(query, devOptions)
    }
    val pluginResults = remember(query, pluginSearchItems) {
        SettingsSearch.searchPlugins(query, pluginSearchItems)
    }

    val openCore: (SearchEntry) -> Unit = { keyboard?.hide(); onOpen(it) }
    val openPlugin: (PluginBus.PluginSearchItem) -> Unit = { item ->
        keyboard?.hide()
        PluginManager.openPlugin(ctx, item.plugin, item.entry.route)
    }

    OneUiSearchScreen(query, { query = it }, "Search settings", onBack) {
        if (query.isBlank()) {
            footnote(
                "Find any setting in Core or your installed plugins by name or what it does, in English or Italian.",
                key = "hint",
            )
            return@OneUiSearchScreen
        }
        if (coreResults.isNotEmpty()) {
            if (pluginResults.isNotEmpty()) sectionHeader("Core")
            item(key = "results") {
                OneUiGroup {
                    coreResults.forEachIndexed { i, e ->
                        if (i > 0) GroupDivider(start = 64.dp)
                        ResultRow(
                            icon = iconForCore(e.route),
                            title = e.title,
                            path = SettingsSearch.path(e),
                            query = query,
                            onClick = { openCore(e) },
                        )
                    }
                }
            }
        }
        if (pluginResults.isNotEmpty()) {
            sectionHeader("Plugins")
            item(key = "plugin-results") {
                OneUiGroup {
                    pluginResults.forEachIndexed { i, item ->
                        if (i > 0) GroupDivider(start = 64.dp)
                        ResultRow(
                            icon = iconForPlugin(item.plugin),
                            title = item.entry.title,
                            path = item.entry.path.ifBlank { item.plugin.displayName },
                            query = query,
                            onClick = { openPlugin(item) },
                        )
                    }
                }
            }
        }
        if (coreResults.isEmpty() && pluginResults.isEmpty()) {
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

@Composable
private fun ResultRow(
    @DrawableRes icon: Int,
    title: String,
    path: String,
    query: String,
    onClick: () -> Unit,
) {
    val c = OneUi.colors
    val tick = rememberTick()
    val styledTitle = remember(title, query, c.primary) {
        buildAnnotatedString {
            append(title)
            for (r in SettingsSearch.matchSpans(title, query)) {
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
        Icon(painterResource(icon), null, tint = c.primary, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(styledTitle, style = MaterialTheme.typography.bodyLarge, color = c.text)
            Spacer(Modifier.height(2.dp))
            Text(path, style = MaterialTheme.typography.bodyMedium, color = c.textSecondary)
        }
    }
}

@DrawableRes
private fun iconForCore(route: String): Int {
    var r = route
    repeat(8) {
        when (r) {
            "about" -> return UiR.drawable.ic_about
            "developer" -> return UiR.drawable.ic_developer
            "settings", "home" -> return UiR.drawable.ic_settings
        }
        r = parentRoute(r)
    }
    return UiR.drawable.ic_settings
}

@DrawableRes
private fun iconForPlugin(plugin: BesPluginContract.Plugin): Int = when (plugin) {
    BesPluginContract.Plugin.Notifications -> UiR.drawable.ic_notification_sync
    BesPluginContract.Plugin.Calendar -> UiR.drawable.ic_calendar
    BesPluginContract.Plugin.Sharing -> UiR.drawable.ic_screen_mirroring
    BesPluginContract.Plugin.SecondScreen -> UiR.drawable.ic_second_screen
    BesPluginContract.Plugin.Storage -> UiR.drawable.ic_devices
    BesPluginContract.Plugin.ConnectedDevices -> UiR.drawable.ic_connected_devices
    BesPluginContract.Plugin.Intelligence -> UiR.drawable.ic_devices
}
