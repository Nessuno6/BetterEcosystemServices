package com.deangelis.notificationsync

import android.content.Intent
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.core.net.toUri
import com.deangelis.bes.plugin.api.BesPluginContract
import androidx.compose.runtime.LaunchedEffect
import com.deangelis.notificationsync.ui.OneUiDialog
import com.deangelis.notificationsync.ui.OneUiProgressRow
import com.deangelis.notificationsync.ui.OneUiTextAction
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.DisposableEffect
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
import com.deangelis.notificationsync.ui.GroupDivider
import com.deangelis.notificationsync.ui.OneUiAction
import com.deangelis.notificationsync.ui.OneUiGroup
import com.deangelis.notificationsync.ui.OneUiRow
import com.deangelis.notificationsync.ui.OneUiScreen
import com.deangelis.notificationsync.ui.OneUiSearchLink
import com.deangelis.notificationsync.ui.OneUiSwitch
import com.deangelis.notificationsync.ui.StatusDot
import com.deangelis.notificationsync.ui.footnote
import com.deangelis.notificationsync.ui.sectionHeader
import com.deangelis.notificationsync.ui.theme.OneUi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The services the app offers, each with its own page, settings and developer options. */
enum class Service(
    val key: String,
    val title: String,
    @DrawableRes val icon: Int,
    val about: String,
    val available: Boolean,
) {
    Notifications(
        "notifications", "Notification sync", R.drawable.ic_notification_sync,
        "Notifications from the apps you choose show up on your other devices, including live and " +
            "persistent ones. Reply to chats, control music and dismiss notifications from whichever " +
            "device is in your hand.",
        available = true,
    ),
    Calendar(
        "calendar", "Smart Calendar Sync", R.drawable.ic_calendar,
        "Your PC reads your chats with an AI that runs on it, finds the plans you make and puts them in " +
            "your calendar, and writes you a summary of each day. It runs in Better Ecosystem Services " +
            "on your PC; this phone sends it your notifications.",
        available = true,
    ),
    Sharing(
        "sharing", "Screen sharing", R.drawable.ic_screen_mirroring,
        "Show your whole screen, or just one app, on another of your devices and use it there by touch. " +
            "Works in both directions.",
        available = true,
    ),
    SecondScreen(
        "second_screen", "Second screen", R.drawable.ic_second_screen,
        "Use this device as a wireless display for your PC: on Windows press Win+K and choose it, then " +
            "extend or duplicate your desktop onto it. Needs root or Shizuku.",
        available = true,
    ),
    Files(
        "files", "Storage", R.drawable.ic_devices,
        "Browse another of your devices' files and move them either way, over your local Wi-Fi. You see " +
            "internal storage; app-private folders (Android/data and Android/obb) stay private.",
        available = true,
    ),
    ConnectedDevices(
        "connected_devices", "Connected devices", R.drawable.ic_connected_devices,
        "See your other devices' battery levels and connected accessories — earbuds, watches, mice and " +
            "keyboards — over the same encrypted link. Works automatically with BentoBar.",
        available = true,
    ),
    Intelligence(
        "intelligence", "Intelligence sync", R.drawable.ic_devices,
        "Sync System Intelligence people, relationships, hidden faces, and 512-dim ArcFace centroids " +
            "between your phone and tablet over your encrypted link — zero cloud, zero raw photos.",
        available = true,
    ),
}

/** One UI 9 omits trailing chevrons on standard drill-down list rows. */
@Composable
internal fun Chevron() {
    // Intentionally empty per One UI 9 spec (references/07, 13-review-checklist).
}

/** A service's icon in a tinted circle, as on Home and at the top of each service page. */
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

/** The top of a service page: what the service does, in plain words. */
internal fun LazyListScope.serviceIntro(service: Service) {
    item(key = "intro:${service.key}") {
        OneUiGroup(Modifier.padding(top = 8.dp)) {
            Row(Modifier.padding(24.dp), verticalAlignment = Alignment.Top) {
                ServiceIcon(service.icon, size = 44)
                Spacer(Modifier.width(18.dp))
                Text(service.about, style = MaterialTheme.typography.bodyMedium, color = OneUi.colors.text)
            }
        }
    }
}

/** Where the devices stand, shown under the title on Home and on the Notification sync page. */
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

/** The Home tab: every service, with what it's doing right now. */
@Composable
internal fun HomeScreen(tick: Int, onOpen: (Service) -> Unit, onOpenGeneral: () -> Unit, onOpenSearch: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val link = rememberLinkStatus()
    val paired = remember(tick, link) { SyncPrefs.secret(ctx) != null }
    val setupMissing = remember(tick) { PermissionState.read(ctx).missing().isNotEmpty() }
    val sending = remember(tick) { SyncPrefs.syncEnabled(ctx) }
    val mirrorSharing by ScreenMirror.sharing.collectAsState()
    val mirrorViewing by ScreenMirror.viewing.collectAsState()
    val castCasting by AppCast.casting.collectAsState()
    val receiver by MiracastReceiver.state.collectAsState()
    val castViewing by AppCast.viewing.collectAsState()
    val rooted = remember(tick) { Privileged.enabled(ctx) }
    val status by SyncEngine.status.collectAsState()
    val paused = status.paused
    val peers by SyncEngine.peers.collectAsState()
    val pcs = peers.values.filter { it.pc && it.active }
    val pcOnline = pcs.firstOrNull { status.via(it.id) != SyncEngine.Via.Offline }
    val waitingForPc by PcOutbox.waiting.collectAsState()
    val remoteBatteries by ConnectedDevices.remote.collectAsState()
    val installedPlugins by PluginManager.plugins.collectAsState()
    val updater by GitHubUpdater.state.collectAsState()
    val scope = rememberCoroutineScope()
    var installPrompt by remember { mutableStateOf<Service?>(null) }

    LaunchedEffect(Unit) {
        PluginManager.refresh(ctx)
        if (updater.release == null && !updater.checking) {
            GitHubUpdater.checkForUpdates(ctx)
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
                "${svc.title} is an optional plugin downloaded from Better Ecosystem Services on GitHub Releases.",
                style = MaterialTheme.typography.bodyMedium,
                color = c.textSecondary,
            )
        }
    }

    OneUiScreen(
        title = "Better Ecosystem Services",
        logo = if (isSystemInDarkTheme()) R.drawable.logo_dark else R.drawable.logo_light,
        subtitle = { LinkSubtitle(link) },
        actions = listOf(OneUiAction(R.drawable.ic_search, "Search settings", onOpenSearch)),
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
                        trailing = { OneUiTextAction("Update") {
                            scope.launch {
                                val err = GitHubUpdater.downloadAndInstall(ctx, coreUpdate, "Better Ecosystem Services ${coreUpdate.versionName}")
                                if (err != null) Toast.makeText(ctx, err, Toast.LENGTH_LONG).show()
                            }
                        } },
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
                        summary = "Every service uses the same pairing. Set it up once in Settings → General",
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
            val pluginUpdate = updater.release?.plugins?.get(pluginDesc)?.takeIf { GitHubUpdater.hasPluginUpdate(pluginDesc) }
            val (summary, color) = if (!pluginInstalled) {
                "Plugin not installed · install from GitHub" to c.textSecondary
            } else when (s) {
                Service.Notifications -> when {
                    setupMissing -> "Finish setup to start syncing" to c.warning
                    !paired -> "Not paired" to c.textSecondary
                    !sending -> "Receiving only · not sending this device's notifications" to c.textSecondary
                    else -> "On" to c.primary
                }
                Service.Calendar -> when {
                    !paired -> "Not paired" to c.textSecondary
                    pcs.isEmpty() -> "Runs on your PC · pair Better Ecosystem Services for Windows" to c.textSecondary
                    waitingForPc > 0 -> "$waitingForPc ${if (waitingForPc == 1) "notification" else "notifications"} waiting for your PC" to c.warning
                    pcOnline != null -> "On · with ${pcOnline.name}" to c.primary
                    else -> "Your PC is off or out of reach" to c.textSecondary
                }
                Service.Sharing -> when {
                    mirrorSharing != null -> "Sharing this screen with ${mirrorSharing!!.peerName}" to c.success
                    mirrorViewing != null -> "Watching ${mirrorViewing!!.peerName}" to c.success
                    castCasting != null -> "Casting ${castCasting!!.appLabel} to ${castCasting!!.peerName}" to c.success
                    castViewing != null -> "Using ${castViewing!!.appLabel} from ${castViewing!!.peerName}" to c.success
                    !paired -> "Not paired" to c.textSecondary
                    else -> "Ready" to c.primary
                }
                Service.SecondScreen -> when {
                    receiver is MiracastReceiver.State.Showing -> "Showing ${(receiver as MiracastReceiver.State.Showing).source}" to c.success
                    receiver !is MiracastReceiver.State.Off -> "Ready as a wireless display" to c.primary
                    rooted -> "Open to use this device as a screen for your PC" to c.primary
                    !rooted -> "Needs root or Shizuku (Settings → General)" to c.textSecondary
                    else -> "Ready" to c.primary
                }
                Service.Files -> when {
                    !paired -> "Not paired" to c.textSecondary
                    SyncPrefs.storageShare(ctx) && !FileServer.available() -> "Sharing on · needs All files access" to c.warning
                    SyncPrefs.storageShare(ctx) -> "Browse files · this device is shared" to c.primary
                    else -> "Browse files between your devices" to c.primary
                }
                Service.ConnectedDevices -> when {
                    !paired -> "Not paired" to c.textSecondary
                    paused -> "Connections paused" to c.textSecondary
                    remoteBatteries.isNotEmpty() -> {
                        val n = remoteBatteries.size
                        "$n ${if (n == 1) "device" else "devices"} reporting batteries" to c.primary
                    }
                    SyncPrefs.connectedDevicesShare(ctx) -> "On · sharing this device's batteries" to c.primary
                    else -> "Receiving only · not sharing this device's battery" to c.textSecondary
                }
                Service.Intelligence -> {
                    val intel = IntelligenceSync.state.value
                    when {
                        !paired -> "Not paired" to c.textSecondary
                        paused -> "Connections paused" to c.textSecondary
                        !IntelligenceSync.isSystemIntelligenceInstalled(ctx) -> "Install System Intelligence" to c.textSecondary
                        intel.lastError.isNotBlank() -> intel.lastError to c.warning
                        intel.lastSummary.isNotBlank() -> intel.lastSummary to c.primary
                        SyncPrefs.intelligenceSync(ctx) -> "On · auto-syncing people & embeddings" to c.primary
                        else -> "Manual sync only" to c.textSecondary
                    }
                }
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

/** The Settings tab: general settings, then one page per installed service plugin. */
@Composable
internal fun SettingsHomeScreen(onOpenGeneral: () -> Unit, onOpen: (Service) -> Unit, onOpenSearch: () -> Unit) {
    val installedPlugins by PluginManager.plugins.collectAsState()
    val installedServices = Service.entries.filter { installedPlugins[PluginManager.descriptorFor(it)]?.installed == true }

    OneUiScreen(
        title = "Settings",
        actions = listOf(OneUiAction(R.drawable.ic_search, "Search settings", onOpenSearch)),
        showActionsInHero = false,
    ) {
        item(key = "search") { OneUiSearchLink("Search settings", onOpenSearch) }
        item(key = "general") {
            OneUiGroup(Modifier.padding(top = 8.dp)) {
                OneUiRow(
                    title = "General",
                    summary = "Pairing, devices, app lock, internet sync, root, search",
                    leading = { ServiceIcon(R.drawable.ic_settings) },
                    onClick = onOpenGeneral,
                    trailing = { Chevron() },
                )
            }
        }
        if (installedServices.isNotEmpty()) {
            sectionHeader("Services")
            item(key = "service-settings") {
                OneUiGroup {
                    installedServices.forEachIndexed { i, s ->
                        if (i > 0) GroupDivider(start = 72.dp)
                        OneUiRow(
                            title = s.title,
                            summary = when (s) {
                                Service.Notifications -> "Replies, media controls, sharing"
                                Service.Calendar -> "What your PC gets, calendar access"
                                Service.Sharing -> "Picture quality, sound, remote control"
                                Service.SecondScreen -> "Resolution, scaling, picture"
                                Service.Files -> "Share this device, browse others"
                                Service.ConnectedDevices -> "Battery sharing, Bluetooth accessories"
                                Service.Intelligence -> "People, relationships, hidden faces & embeddings"
                            },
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

/** The About tab: what the app is, how it works, the changelog, and the developer-options easter egg. */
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
    val version = remember {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?"
    }
    val updater by GitHubUpdater.state.collectAsState()
    val installedPlugins by PluginManager.plugins.collectAsState()

    OneUiScreen(title = "About") {
        item(key = "app") {
            OneUiGroup(Modifier.padding(top = 8.dp)) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Image(
                        painterResource(if (isSystemInDarkTheme()) R.drawable.logo_dark else R.drawable.logo_light),
                        contentDescription = null,
                        modifier = Modifier.size(56.dp),
                    )
                    Text("Better Ecosystem Services", style = MaterialTheme.typography.titleLarge, color = c.text)
                    Text(
                        "Makes your devices work together: share notifications and screens between them, " +
                            "use one as a second screen for your PC, and let your PC turn your chats into " +
                            "calendar events and a daily summary. Everything between your devices is " +
                            "end-to-end encrypted with your pairing code.",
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
                        // Like Android's build number: quick repeated taps count down to developer
                        // options; a single tap opens the changelog once the taps stop.
                        val now = System.currentTimeMillis()
                        if (now - lastVersionTap > 2000) versionTaps = 0 // a pause starts over
                        lastVersionTap = now
                        versionTaps++
                        tapTimeout?.cancel()
                        when {
                            devOptions && versionTaps >= 2 -> say("No need, you are already a developer.")
                            versionTaps >= 7 -> {
                                SyncPrefs.setDevOptions(ctx, true)
                                onDevOptionsEnabled() // adds the Developer tab to the bottom bar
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
                OneUiRow(title = "Author", summary = "Claude (Anthropic)")
                GroupDivider()
                OneUiRow(title = "Co-author", summary = "Francesco De Angelis")
                GroupDivider()
                val updateSummary = when {
                    updater.checking -> "Checking GitHub Releases…"
                    updater.activeDownload != null -> "Downloading ${updater.activeDownload} (${(updater.downloadProgress * 100).toInt()}%)"
                    GitHubUpdater.hasCoreUpdate(ctx) -> "Version ${updater.release?.core?.versionName} available · tap to install"
                    updater.error != null -> "Couldn't check: ${updater.error}"
                    updater.release != null -> "Up to date (${updater.release?.tagName})"
                    else -> "Check GitHub Releases for app and plugin updates"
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
                    val summary = when {
                        !installed -> "Not installed · tap Install to get from GitHub"
                        hasUpdate -> "Installed (${st?.versionName}) · update available"
                        else -> "Installed (${st?.versionName ?: "3.0.0"})"
                    }
                    OneUiRow(
                        title = p.displayName,
                        summary = summary,
                        summaryColor = if (hasUpdate) c.primary else c.textSecondary,
                        onClick = { if (installed) PluginManager.openPluginInfo(ctx, p) },
                        trailing = {
                            if (!installed || hasUpdate) {
                                OneUiTextAction(if (hasUpdate) "Update" else "Install") {
                                    scope.launch {
                                        val rel = GitHubUpdater.state.value.release ?: GitHubUpdater.checkForUpdates(ctx)
                                        val asset = rel?.plugins?.get(p)
                                        if (asset == null) say("Plugin not found in latest GitHub release")
                                        else GitHubUpdater.downloadAndInstall(ctx, asset, p.displayName)?.let(::say)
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

/** The Developer tab: general options, then each service's that has any. */
@Composable
internal fun DeveloperHomeScreen(
    onOpenGeneral: () -> Unit,
    onOpenNotifications: () -> Unit,
    onOpenCalendar: () -> Unit,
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
                    leading = { ServiceIcon(R.drawable.ic_developer) },
                    onClick = onOpenGeneral,
                    trailing = { Chevron() },
                )
            }
        }
        if (hasNotif || hasCal) {
            sectionHeader("Services")
            item(key = "dev-services") {
                OneUiGroup {
                    if (hasNotif) {
                        OneUiRow(
                            title = Service.Notifications.title,
                            summary = "Notification access",
                            leading = { ServiceIcon(Service.Notifications.icon) },
                            onClick = onOpenNotifications,
                            trailing = { Chevron() },
                        )
                    }
                    if (hasNotif && hasCal) GroupDivider(start = 72.dp)
                    if (hasCal) {
                        OneUiRow(
                            title = Service.Calendar.title,
                            summary = "Test conversation",
                            leading = { ServiceIcon(Service.Calendar.icon) },
                            onClick = onOpenCalendar,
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
                        onDisable() // removes the Developer tab
                    },
                )
            }
        }
    }
}

/** "Privileged access" in Settings → General, for screen sharing and Second screen: root, or Shizuku without root. */
internal fun LazyListScope.privilegedSection() {
    sectionHeader("Privileged access")
    item(key = "privileged") {
        val ctx = LocalContext.current
        var useRoot by remember { mutableStateOf(SyncPrefs.useRoot(ctx)) }
        OneUiGroup {
            RootRow(useRoot) { useRoot = it }
            GroupDivider()
            ShizukuRow(useRoot)
        }
    }
    footnote(
        "Needed to share a single app and for Second screen. It also lets screen sharing start without " +
            "Android's prompt. Shizuku has to be started again after every restart.",
        key = "privileged-footer",
    )
}

@Composable
private fun RootRow(useRoot: Boolean, onChange: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var refused by remember { mutableStateOf(false) }
    OneUiRow(
        title = "Use root",
        summary = when {
            checking -> "Waiting for your root manager…"
            useRoot -> "Granted"
            refused -> "Not granted. Allow Better Ecosystem Services in KernelSU or Magisk, then try again"
            else -> "Off · for rooted devices"
        },
        summaryColor = when {
            useRoot -> c.success
            refused -> c.error
            else -> c.textSecondary
        },
        enabled = !checking,
        onClick = {
            if (useRoot) {
                onChange(false)
                SyncPrefs.setUseRoot(ctx, false)
            } else {
                checking = true
                refused = false
                scope.launch {
                    val ok = Privileged.checkRoot()
                    checking = false
                    refused = !ok
                    onChange(ok)
                    SyncPrefs.setUseRoot(ctx, ok)
                }
            }
        },
        trailing = { OneUiSwitch(useRoot) },
    )
}

@Composable
private fun ShizukuRow(useRoot: Boolean) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val scope = rememberCoroutineScope()
    var useShizuku by remember { mutableStateOf(SyncPrefs.useShizuku(ctx)) }
    var shizukuAsking by remember { mutableStateOf(false) }
    // null = fine, otherwise why Shizuku can't be used right now.
    var shizukuProblem by remember { mutableStateOf<String?>(null) }
    // Shizuku hands this app its connection a moment after it starts: look again then.
    var shizukuTick by remember { mutableIntStateOf(0) }
    DisposableEffect(Unit) {
        val l = rikka.shizuku.Shizuku.OnBinderReceivedListener { shizukuTick++; shizukuProblem = null }
        val d = rikka.shizuku.Shizuku.OnBinderDeadListener { shizukuTick++ }
        rikka.shizuku.Shizuku.addBinderReceivedListenerSticky(l)
        rikka.shizuku.Shizuku.addBinderDeadListener(d)
        onDispose {
            rikka.shizuku.Shizuku.removeBinderReceivedListener(l)
            rikka.shizuku.Shizuku.removeBinderDeadListener(d)
        }
    }
    val shizukuReady = remember(shizukuTick, useShizuku, shizukuAsking) { Privileged.shizukuReady() }
    val shizukuRunning = remember(shizukuTick, useShizuku, shizukuAsking) { Privileged.shizukuRunning() }

    OneUiRow(
            title = "Use Shizuku",
            summary = when {
                shizukuAsking -> "Waiting for Shizuku…"
                shizukuProblem != null -> shizukuProblem
                useShizuku && useRoot -> "On · root is used while it's on"
                useShizuku && shizukuReady ->
                    "Granted · running as " + (if (Privileged.shizukuIsRoot()) "root" else "the ADB shell")
                useShizuku && !shizukuRunning -> "Shizuku isn't running. Start it in the Shizuku app"
                useShizuku -> "Not granted. Allow Better Ecosystem Services in Shizuku"
                else -> "Off · works without root, through Wireless debugging"
            },
            summaryColor = when {
                shizukuProblem != null -> c.error
                useShizuku && shizukuReady -> c.success
                useShizuku -> c.warning
                else -> c.textSecondary
            },
            enabled = !shizukuAsking,
            onClick = {
                shizukuProblem = null
                if (useShizuku) {
                    useShizuku = false
                    SyncPrefs.setUseShizuku(ctx, false)
                } else {
                    shizukuAsking = true
                    scope.launch {
                        val ok = Privileged.requestShizuku()
                        shizukuAsking = false
                        shizukuProblem = when (ok) {
                            null -> "Shizuku isn't running. Install it and start it, then try again"
                            false -> "Not granted. Allow Better Ecosystem Services in Shizuku, then try again"
                            true -> null
                        }
                        useShizuku = ok == true
                        SyncPrefs.setUseShizuku(ctx, ok == true)
                    }
                }
            },
            trailing = { OneUiSwitch(useShizuku) },
        )
}
