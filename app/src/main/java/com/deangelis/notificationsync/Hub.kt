package com.deangelis.notificationsync

import android.content.Intent
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.deangelis.bes.plugin.api.BesPluginContract
import com.deangelis.bes.ui.R as UiR
import com.deangelis.notificationsync.ui.GroupDivider
import com.deangelis.notificationsync.ui.OneUiAction
import com.deangelis.notificationsync.ui.OneUiDialog
import com.deangelis.notificationsync.ui.OneUiGroup
import com.deangelis.notificationsync.ui.OneUiProgressRow
import com.deangelis.notificationsync.ui.OneUiRow
import com.deangelis.notificationsync.ui.OneUiScreen
import com.deangelis.notificationsync.ui.OneUiSearchLink
import com.deangelis.notificationsync.ui.OneUiTextAction
import com.deangelis.notificationsync.ui.StatusDot
import com.deangelis.notificationsync.ui.footnote
import com.deangelis.notificationsync.ui.sectionHeader
import com.deangelis.notificationsync.ui.theme.OneUi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The 7 standalone plugin services managed by Better Ecosystem Services Core. */
enum class Service(
    val key: String,
    val title: String,
    @DrawableRes val icon: Int,
    val settingsSummary: String,
) {
    Notifications("notifications", "Notification sync", UiR.drawable.ic_notification_sync, "Replies, media controls, sharing"),
    Calendar("calendar", "Smart Calendar Sync", UiR.drawable.ic_calendar, "What your PC gets, calendar access"),
    Sharing("sharing", "Screen sharing", UiR.drawable.ic_screen_mirroring, "Picture quality, sound, remote control"),
    SecondScreen("second_screen", "Second screen", UiR.drawable.ic_second_screen, "Resolution, scaling, picture"),
    Files("files", "Storage", UiR.drawable.ic_devices, "Share this device, browse others"),
    ConnectedDevices("connected_devices", "Connected devices", UiR.drawable.ic_connected_devices, "Battery sharing, Bluetooth accessories"),
    Intelligence("intelligence", "Intelligence sync", UiR.drawable.ic_devices, "People, nighttime index & Pair compute"),
}

/** One UI 9 omits trailing chevrons on standard drill-down list rows. */
@Composable
internal fun Chevron() {
    // Intentionally empty per One UI 9 spec.
}

/** A service's icon in a tinted circle, as on Home and Settings. */
@Composable
private fun ServiceIcon(@DrawableRes icon: Int, enabled: Boolean = true, size: Int = 40) {
    val c = OneUi.colors
    Box(
        Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background((if (enabled) c.primary else c.textSecondary).copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), null, tint = if (enabled) c.primary else c.textSecondary, modifier = Modifier.size((size * 0.55f).dp))
    }
}

/** Where the devices stand, shown under the title on Home and Settings → General. */
internal data class LinkStatus(val color: Color, val text: String)

@Composable
internal fun rememberLinkStatus(): LinkStatus {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val status by SyncEngine.status.collectAsState()
    val peers by SyncEngine.peers.collectAsState()
    val connected = peers.values.filter { it.active && status.via(it.id) != SyncEngine.Via.Offline }
    return when {
        status.paused -> LinkStatus(c.textSecondary, "Connections paused")
        SyncPrefs.secret(ctx) == null -> LinkStatus(c.textSecondary, "Not paired")
        connected.size == 1 -> LinkStatus(c.success, "Connected to ${connected[0].name}")
        connected.isNotEmpty() -> LinkStatus(c.success, "Connected to ${connected.size} devices")
        else -> LinkStatus(c.warning, "Looking for your devices…")
    }
}

@Composable
internal fun LinkSubtitle(link: LinkStatus) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        StatusDot(link.color)
        Spacer(Modifier.width(8.dp))
        Text(link.text, style = MaterialTheme.typography.bodyMedium, color = OneUi.colors.textSecondary)
    }
}

// ------------------------------------------------------------------ home

/** The Home tab: connection status, updates, installed plugins (with live Binder subtitles), and available plugins. */
@Composable
internal fun HomeScreen(tick: Int, onOpen: (Service) -> Unit, onOpenGeneral: () -> Unit, onOpenSearch: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val link = rememberLinkStatus()
    val paired = remember(tick, link) { SyncPrefs.secret(ctx) != null }
    val status by SyncEngine.status.collectAsState()
    val paused = status.paused
    val installedPlugins by PluginManager.plugins.collectAsState()
    val pluginSubtitles by PluginBus.subtitles.collectAsState()
    val updater by GitHubUpdater.state.collectAsState()
    val scope = rememberCoroutineScope()
    var installPrompt by remember { mutableStateOf<Service?>(null) }

    LaunchedEffect(Unit) {
        PluginBus.refreshMetadata(ctx)
        if (!updater.checking) {
            GitHubUpdater.checkIfDue(ctx)
        }
    }

    fun installPlugin(service: Service) {
        val desc = PluginManager.descriptorFor(service)
        scope.launch {
            val rel = GitHubUpdater.state.value.release ?: GitHubUpdater.checkForUpdates(ctx)
            val asset = rel?.plugins?.get(desc)
            if (asset == null) {
                Toast.makeText(ctx, "Couldn't find ${desc.displayName} plugin on GitHub Releases", Toast.LENGTH_LONG).show()
                return@launch
            }
            if (GitHubUpdater.requiresCoreUpdateFirst(GitHubUpdater.currentCoreVersionCode(ctx), asset.minCoreVersionCode)) {
                Toast.makeText(ctx, "Update Better Ecosystem Services Core first", Toast.LENGTH_LONG).show()
                return@launch
            }
            val err = GitHubUpdater.downloadAndInstall(ctx, asset, desc.displayName)
            if (err != null) Toast.makeText(ctx, err, Toast.LENGTH_LONG).show()
        }
    }

    installPrompt?.let { svc ->
        OneUiDialog(
            title = "Install ${svc.title}?",
            confirmText = "Install",
            onConfirm = {
                installPrompt = null
                installPlugin(svc)
            },
            onDismiss = { installPrompt = null },
        ) {
            Text(
                "${svc.title} is an optional standalone plugin downloaded from Better Ecosystem Services on GitHub Releases.",
                style = MaterialTheme.typography.bodyMedium,
                color = c.textSecondary,
            )
        }
    }

    OneUiScreen(
        title = "Better Ecosystem Services",
        logo = if (isSystemInDarkTheme()) UiR.drawable.logo_dark else UiR.drawable.logo_light,
        subtitle = { LinkSubtitle(link) },
        actions = listOf(OneUiAction(UiR.drawable.ic_search, "Search settings", onOpenSearch)),
        showActionsInHero = false,
    ) {
        item(key = "search") { OneUiSearchLink("Search settings", onOpenSearch) }
        updater.activeDownload?.let { label ->
            item(key = "downloading") {
                OneUiGroup(Modifier.padding(top = 8.dp)) {
                    OneUiProgressRow(
                        title = "Downloading $label",
                        value = "${(updater.downloadProgress * 100).toInt()}%",
                        fraction = updater.downloadProgress,
                    )
                }
            }
        }
        val coreUpdate = updater.release?.core?.takeIf { GitHubUpdater.hasCoreUpdate(ctx) }
        if (coreUpdate != null && updater.activeDownload == null) {
            item(key = "core-update") {
                OneUiGroup(Modifier.padding(top = 8.dp)) {
                    OneUiRow(
                        title = "Update available (${coreUpdate.versionName})",
                        summary = "Download and install the latest Better Ecosystem Services from GitHub",
                        summaryColor = c.primary,
                        leading = { StatusDot(c.primary) },
                        onClick = {
                            scope.launch {
                                val err = GitHubUpdater.downloadAndInstall(ctx, coreUpdate, "Better Ecosystem Services ${coreUpdate.versionName}")
                                if (err != null) Toast.makeText(ctx, err, Toast.LENGTH_LONG).show()
                            }
                        },
                        trailing = {
                            OneUiTextAction("Update") {
                                scope.launch {
                                    val err = GitHubUpdater.downloadAndInstall(ctx, coreUpdate, "Better Ecosystem Services ${coreUpdate.versionName}")
                                    if (err != null) Toast.makeText(ctx, err, Toast.LENGTH_LONG).show()
                                }
                            }
                        },
                    )
                }
            }
        }
        if (paused) {
            item(key = "paused") {
                OneUiGroup(Modifier.padding(top = 8.dp)) {
                    OneUiRow(
                        title = "Connections paused",
                        summary = "Nothing syncs until you turn them back on. Tap here, or use the Device links tile in the quick panel",
                        summaryColor = c.primary,
                        leading = { StatusDot(c.warning) },
                        onClick = { SyncEngine.setPaused(ctx, false) },
                    )
                }
            }
        }
        if (!paired) {
            item(key = "pair") {
                OneUiGroup(Modifier.padding(top = 8.dp)) {
                    OneUiRow(
                        title = "Pair your devices",
                        summary = "Every plugin uses the same pairing. Set it up once in Settings → General",
                        summaryColor = c.primary,
                        leading = { StatusDot(c.warning) },
                        onClick = onOpenGeneral,
                        trailing = { Chevron() },
                    )
                }
            }
        }

        val installedList = Service.entries.filter { installedPlugins[PluginManager.descriptorFor(it)]?.installed == true }
        val availableList = Service.entries.filter { installedPlugins[PluginManager.descriptorFor(it)]?.installed != true }

        @Composable
        fun ServiceRow(s: Service, pluginInstalled: Boolean) {
            val pluginDesc = PluginManager.descriptorFor(s)
            val st = installedPlugins[pluginDesc]
            val pluginUpdate = updater.release?.plugins?.get(pluginDesc)?.takeIf { GitHubUpdater.hasPluginUpdate(pluginDesc) }
            val liveSubtitle = pluginSubtitles[pluginDesc]?.takeIf { it.isNotBlank() }
            val (summary, color) = when {
                !pluginInstalled -> "Plugin not installed · install from GitHub" to c.textSecondary
                st?.signatureValid == false -> "Signature mismatch · tap Update to reinstall" to c.warning
                paused -> "Connections paused" to c.textSecondary
                !paired && s != Service.SecondScreen -> "Not paired" to c.textSecondary
                liveSubtitle != null -> liveSubtitle to c.primary
                else -> "Ready" to c.primary
            }
            OneUiRow(
                title = s.title,
                summary = summary,
                summaryColor = color,
                leading = { ServiceIcon(s.icon, enabled = pluginInstalled) },
                onClick = { if (pluginInstalled) onOpen(s) else installPrompt = s },
                trailing = when {
                    !pluginInstalled -> { { OneUiTextAction("Install") { installPlugin(s) } } }
                    pluginUpdate != null -> { { OneUiTextAction("Update") { installPlugin(s) } } }
                    else -> null
                },
            )
        }

        if (installedList.isNotEmpty()) {
            sectionHeader("Services")
            item(key = "services") {
                OneUiGroup {
                    installedList.forEachIndexed { i, s ->
                        if (i > 0) GroupDivider(start = 72.dp)
                        ServiceRow(s, pluginInstalled = true)
                    }
                }
            }
        }
        if (availableList.isNotEmpty()) {
            sectionHeader("Available plugins")
            item(key = if (installedList.isEmpty()) "services" else "available-plugins") {
                OneUiGroup {
                    availableList.forEachIndexed { i, s ->
                        if (i > 0) GroupDivider(start = 72.dp)
                        ServiceRow(s, pluginInstalled = false)
                    }
                }
            }
        }
        footnote(
            "Everything travels directly between your devices over Wi-Fi or Wi-Fi Direct, or through Firebase " +
                "when they're apart, always end-to-end encrypted with your pairing code.",
            key = "home-footer",
        )
    }
}

// ------------------------------------------------------------------ settings

/** The Settings tab: Core general settings, then direct shortcuts into each installed plugin's settings. */
@Composable
internal fun SettingsHomeScreen(onOpenGeneral: () -> Unit, onOpen: (Service) -> Unit, onOpenSearch: () -> Unit) {
    val installedPlugins by PluginManager.plugins.collectAsState()
    val installedServices = Service.entries.filter { installedPlugins[PluginManager.descriptorFor(it)]?.installed == true }

    OneUiScreen(
        title = "Settings",
        actions = listOf(OneUiAction(UiR.drawable.ic_search, "Search settings", onOpenSearch)),
        showActionsInHero = false,
    ) {
        item(key = "search") { OneUiSearchLink("Search settings", onOpenSearch) }
        item(key = "general") {
            OneUiGroup(Modifier.padding(top = 8.dp)) {
                OneUiRow(
                    title = "General",
                    summary = "Pairing, devices, app lock, internet sync",
                    leading = { ServiceIcon(UiR.drawable.ic_settings) },
                    onClick = onOpenGeneral,
                    trailing = { Chevron() },
                )
            }
        }
        if (installedServices.isNotEmpty()) {
            sectionHeader("Plugins")
            item(key = "service-settings") {
                OneUiGroup {
                    installedServices.forEachIndexed { i, s ->
                        if (i > 0) GroupDivider(start = 72.dp)
                        OneUiRow(
                            title = s.title,
                            summary = s.settingsSummary,
                            leading = { ServiceIcon(s.icon, enabled = true) },
                            onClick = { onOpen(s) },
                            trailing = { Chevron() },
                        )
                    }
                }
            }
        } else {
            footnote("Install plugins from Home to configure their settings here.", key = "no-plugins-settings")
        }
    }
}

// ------------------------------------------------------------------ about

/** The About tab: app info, changelog, updates, developer-options easter egg, and Plugins Manager. */
@Composable
internal fun AboutScreen(
    devOptions: Boolean,
    onOpenIntro: () -> Unit,
    onOpenChangelog: () -> Unit,
    onDevOptionsEnabled: () -> Unit,
) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val scope = rememberCoroutineScope()
    var versionTaps by remember { mutableIntStateOf(0) }
    var lastVersionTap by remember { mutableStateOf(0L) }
    var tapTimeout by remember { mutableStateOf<Job?>(null) }
    val toast = remember { arrayOfNulls<Toast>(1) }
    fun say(text: String) {
        toast[0]?.cancel()
        toast[0] = Toast.makeText(ctx, text, Toast.LENGTH_SHORT).also { it.show() }
    }
    val version = remember { GitHubUpdater.currentCoreVersionName(ctx) }
    val updater by GitHubUpdater.state.collectAsState()
    val installedPlugins by PluginManager.plugins.collectAsState()

    OneUiScreen(title = "About") {
        item(key = "app") {
            OneUiGroup(Modifier.padding(top = 8.dp)) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Image(
                        painterResource(if (isSystemInDarkTheme()) UiR.drawable.logo_dark else UiR.drawable.logo_light),
                        contentDescription = null,
                        modifier = Modifier.size(56.dp),
                    )
                    Text("Better Ecosystem Services", style = MaterialTheme.typography.titleLarge, color = c.text)
                    Text(
                        "Connects your Galaxy devices and Windows PC over one end-to-end encrypted link. " +
                            "Core handles pairing, transport, and plugin updates; each feature runs in its own " +
                            "standalone plugin with only the permissions it needs.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = c.textSecondary,
                    )
                }
                GroupDivider()
                OneUiRow(
                    title = "How it works",
                    summary = "Pairing, syncing on Wi-Fi and over the internet, and privacy",
                    onClick = onOpenIntro,
                    trailing = { Chevron() },
                )
                GroupDivider()
                OneUiRow(
                    title = "Changelog",
                    summary = "What's new in each version",
                    onClick = onOpenChangelog,
                    trailing = { Chevron() },
                )
            }
        }
        item(key = "version") {
            OneUiGroup(Modifier.padding(top = 16.dp)) {
                OneUiRow(
                    title = "Version",
                    summary = version,
                    onClick = {
                        val now = System.currentTimeMillis()
                        if (now - lastVersionTap > 2000) versionTaps = 0
                        lastVersionTap = now
                        versionTaps++
                        tapTimeout?.cancel()
                        when {
                            devOptions && versionTaps >= 2 -> say("No need, you are already a developer.")
                            versionTaps >= 7 -> {
                                SyncPrefs.setDevOptions(ctx, true)
                                onDevOptionsEnabled()
                                versionTaps = 0
                                say("You are now a developer!")
                            }
                            versionTaps >= 3 -> {
                                val left = 7 - versionTaps
                                say("You are now $left ${if (left == 1) "step" else "steps"} away from being a developer.")
                            }
                        }
                        tapTimeout = scope.launch {
                            delay(450)
                            if (versionTaps == 1) onOpenChangelog()
                        }
                    },
                )
                GroupDivider()
                OneUiRow(title = "Author", summary = "Francesco De Angelis")
                GroupDivider()
                OneUiRow(title = "Co-authors", summary = "Antigravity (Google DeepMind) & Claude (Anthropic)")
                GroupDivider()
                val updateSummary = when {
                    updater.checking -> "Checking GitHub Releases…"
                    updater.activeDownload != null -> "Downloading ${updater.activeDownload} (${(updater.downloadProgress * 100).toInt()}%)"
                    GitHubUpdater.hasCoreUpdate(ctx) -> "Version ${updater.release?.core?.versionName} available · tap to install"
                    updater.error != null -> "Couldn't check: ${updater.error}"
                    updater.release != null -> "Up to date (${updater.release?.tagName})"
                    else -> "Check GitHub Releases for Core and plugin updates"
                }
                OneUiRow(
                    title = "Check for updates",
                    summary = updateSummary,
                    summaryColor = if (GitHubUpdater.hasCoreUpdate(ctx)) c.primary else c.textSecondary,
                    onClick = {
                        scope.launch {
                            val core = updater.release?.core
                            if (core != null && GitHubUpdater.hasCoreUpdate(ctx)) {
                                val err = GitHubUpdater.downloadAndInstall(ctx, core, "Better Ecosystem Services ${core.versionName}")
                                if (err != null) say(err)
                            } else {
                                val rel = GitHubUpdater.checkForUpdates(ctx)
                                if (rel != null && !GitHubUpdater.hasCoreUpdate(ctx)) say("Up to date (${rel.tagName})")
                            }
                        }
                    },
                )
                GroupDivider()
                OneUiRow(
                    title = "GitHub repository",
                    summary = BesPluginContract.GITHUB_REPO_URL,
                    onClick = {
                        runCatching {
                            ctx.startActivity(Intent(Intent.ACTION_VIEW, BesPluginContract.GITHUB_REPO_URL.toUri()))
                        }
                    },
                )
            }
        }
        sectionHeader("Plugins")
        item(key = "plugins") {
            OneUiGroup {
                BesPluginContract.Plugin.entries.forEachIndexed { i, p ->
                    if (i > 0) GroupDivider()
                    val st = installedPlugins[p]
                    val installed = st?.installed == true
                    val hasUpdate = GitHubUpdater.hasPluginUpdate(p)
                    val remote = updater.release?.plugins?.get(p)
                    val summary = when {
                        !installed -> "Not installed · tap Install to get from GitHub"
                        st?.signatureValid == false -> "Signature mismatch · tap Update"
                        hasUpdate -> "Installed (${st?.versionName}) · ${remote?.versionName ?: "update"} available"
                        else -> "Installed (${st?.versionName ?: "4.0.0"})"
                    }
                    OneUiRow(
                        title = p.displayName,
                        summary = summary,
                        summaryColor = if (hasUpdate) c.primary else c.textSecondary,
                        onClick = { if (installed) PluginManager.openPlugin(ctx, p, "main") },
                        trailing = {
                            if (!installed || hasUpdate) {
                                OneUiTextAction(if (hasUpdate) "Update" else "Install") {
                                    scope.launch {
                                        val rel = GitHubUpdater.state.value.release ?: GitHubUpdater.checkForUpdates(ctx)
                                        val asset = rel?.plugins?.get(p)
                                        if (asset == null) {
                                            say("Plugin not found in latest GitHub release")
                                        } else if (GitHubUpdater.requiresCoreUpdateFirst(GitHubUpdater.currentCoreVersionCode(ctx), asset.minCoreVersionCode)) {
                                            say("Update Better Ecosystem Services Core first")
                                        } else {
                                            GitHubUpdater.downloadAndInstall(ctx, asset, p.displayName)?.let(::say)
                                        }
                                    }
                                }
                            } else {
                                OneUiTextAction("Uninstall") { PluginManager.uninstall(ctx, p) }
                            }
                        },
                    )
                }
            }
        }
    }
}

// ------------------------------------------------------------------ developer options

/** The Developer tab: Core general developer options, plus direct links into plugin developer screens. */
@Composable
internal fun DeveloperHomeScreen(
    onOpenGeneral: () -> Unit,
    onDisable: () -> Unit,
) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val installedPlugins by PluginManager.plugins.collectAsState()
    val hasNotif = installedPlugins[BesPluginContract.Plugin.Notifications]?.installed == true
    val hasCal = installedPlugins[BesPluginContract.Plugin.Calendar]?.installed == true
    OneUiScreen(title = "Developer options") {
        item(key = "general") {
            OneUiGroup(Modifier.padding(top = 8.dp)) {
                OneUiRow(
                    title = "General",
                    summary = "Wi-Fi Direct status, internet sync limit",
                    leading = { ServiceIcon(UiR.drawable.ic_developer) },
                    onClick = onOpenGeneral,
                    trailing = { Chevron() },
                )
            }
        }
        if (hasNotif || hasCal) {
            sectionHeader("Plugins")
            item(key = "dev-services") {
                OneUiGroup {
                    if (hasNotif) {
                        OneUiRow(
                            title = Service.Notifications.title,
                            summary = "Notification access",
                            leading = { ServiceIcon(Service.Notifications.icon) },
                            onClick = { PluginManager.openPlugin(ctx, BesPluginContract.Plugin.Notifications, "notifaccess") },
                            trailing = { Chevron() },
                        )
                    }
                    if (hasNotif && hasCal) GroupDivider(start = 72.dp)
                    if (hasCal) {
                        OneUiRow(
                            title = Service.Calendar.title,
                            summary = "Test conversation",
                            leading = { ServiceIcon(Service.Calendar.icon) },
                            onClick = { PluginManager.openPlugin(ctx, BesPluginContract.Plugin.Calendar, "dev") },
                            trailing = { Chevron() },
                        )
                    }
                }
            }
        }
        item(key = "dev-off") {
            OneUiGroup(Modifier.padding(top = 16.dp)) {
                OneUiRow(
                    title = "Turn off developer options",
                    titleColor = c.error,
                    onClick = {
                        SyncPrefs.setDevOptions(ctx, false)
                        onDisable()
                    },
                )
            }
        }
    }
}
