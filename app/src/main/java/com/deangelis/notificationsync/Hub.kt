package com.deangelis.notificationsync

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
import com.deangelis.notificationsync.ui.OneUiGroup
import com.deangelis.notificationsync.ui.OneUiRow
import com.deangelis.notificationsync.ui.OneUiScreen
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
    Mirroring(
        "mirroring", "Screen mirroring", R.drawable.ic_screen_mirroring,
        "Show a device's whole screen on another one, with its sound, and control it from there by " +
            "touch. Works in both directions between your paired devices.",
        available = true,
    ),
    Casting(
        "casting", "App casting", R.drawable.ic_app_casting,
        "Send one of this device's apps to another device and use it there, on its own screen, " +
            "while the rest of this device stays free. Needs root or Shizuku. Works in both directions.",
        available = true,
    ),
    SecondScreen(
        "second_screen", "Second screen", R.drawable.ic_second_screen,
        "Use this device as a wireless display for your PC or phone, like Samsung's Second Screen: extend " +
            "or duplicate their screen onto it over Miracast. Or show this device's own desktop on a TV, a " +
            "monitor or your tablet. Needs root or Shizuku.",
        available = true,
    ),
}

@Composable
internal fun Chevron() {
    Icon(painterResource(R.drawable.ic_chevron), null, tint = OneUi.colors.textSecondary, modifier = Modifier.size(20.dp))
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
internal fun HomeScreen(tick: Int, onOpen: (Service) -> Unit, onOpenGeneral: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val link = rememberLinkStatus()
    val paired = remember(tick, link) { SyncPrefs.secret(ctx) != null }
    val setupMissing = remember(tick) { PermissionState.read(ctx).missing().isNotEmpty() }
    val sending = remember(tick) { SyncPrefs.syncEnabled(ctx) }
    val mirrorSharing by ScreenMirror.sharing.collectAsState()
    val mirrorViewing by ScreenMirror.viewing.collectAsState()
    val castCasting by AppCast.casting.collectAsState()
    val secondScreen by SecondScreen.local.collectAsState()
    val receiver by MiracastReceiver.state.collectAsState()
    val castViewing by AppCast.viewing.collectAsState()
    val rooted = remember(tick) { Privileged.enabled(ctx) }
    val paused = SyncEngine.status.collectAsState().value.paused

    OneUiScreen(
        title = "Better Ecosystem Services",
        logo = if (isSystemInDarkTheme()) R.drawable.logo_dark else R.drawable.logo_light,
        subtitle = { LinkSubtitle(link) },
    ) {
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

        sectionHeader("Services")
        item(key = "services") {
            OneUiGroup {
                Service.entries.forEachIndexed { i, s ->
                    if (i > 0) GroupDivider(start = 80.dp)
                    val (summary, color) = when (s) {
                        Service.Notifications -> when {
                            setupMissing -> "Finish setup to start syncing" to c.warning
                            !paired -> "Not paired" to c.textSecondary
                            !sending -> "Receiving only · not sending this device's notifications" to c.textSecondary
                            else -> "On" to c.primary
                        }
                        Service.Mirroring -> when {
                            mirrorSharing != null -> "Sharing this screen with ${mirrorSharing!!.peerName}" to c.success
                            mirrorViewing != null -> "Watching ${mirrorViewing!!.peerName}" to c.success
                            !paired -> "Not paired" to c.textSecondary
                            else -> "Ready" to c.primary
                        }
                        Service.Casting -> when {
                            castCasting != null && !SecondScreen.isDesktop(castCasting) -> "Casting ${castCasting!!.appLabel} to ${castCasting!!.peerName}" to c.success
                            castViewing != null -> "Using ${castViewing!!.appLabel} from ${castViewing!!.peerName}" to c.success
                            !paired -> "Not paired" to c.textSecondary
                            !rooted -> "Needs Shizuku (Settings → App casting) or root" to c.textSecondary
                            else -> "Ready" to c.primary
                        }
                        Service.SecondScreen -> when {
                            receiver is MiracastReceiver.State.Showing -> "Showing ${(receiver as MiracastReceiver.State.Showing).source}" to c.success
                            receiver !is MiracastReceiver.State.Off -> "Ready as a wireless display" to c.primary
                            castCasting != null && SecondScreen.isDesktop(castCasting) -> "On ${castCasting!!.peerName}" to c.success
                            secondScreen != null -> secondScreen!!.status to (if (secondScreen!!.connected) c.success else c.warning)
                            !rooted -> "Needs Shizuku (Settings → Second screen) or root" to c.textSecondary
                            else -> "Ready" to c.primary
                        }
                    }
                    OneUiRow(
                        title = s.title,
                        summary = summary,
                        summaryColor = color,
                        leading = { ServiceIcon(s.icon, enabled = s.available) },
                        onClick = { onOpen(s) },
                        trailing = { Chevron() },
                    )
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

/** The page of a service that isn't built yet: what it will do. */
@Composable
internal fun UpcomingServiceScreen(service: Service, onBack: () -> Unit) {
    val c = OneUi.colors
    OneUiScreen(
        title = service.title,
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { Text("Coming soon", style = MaterialTheme.typography.bodyMedium, color = c.textSecondary) },
    ) {
        serviceIntro(service)
        sectionHeader("Status")
        item(key = "status") {
            OneUiGroup {
                OneUiRow(
                    title = "Not available yet",
                    summary = "${service.title} arrives in a future update, using the pairing you already have",
                    leading = { StatusDot(c.textSecondary) },
                )
            }
        }
        footnote(
            "Android asks for permission each time a screen or app starts being shared, and protected content " +
                "(like streaming video) shows as black. With Shizuku or root, the permission prompt can be skipped.",
            key = "upcoming-footer",
        )
    }
}

// ------------------------------------------------------------------ settings

/** The Settings tab: general settings, then one page per service. */
@Composable
internal fun SettingsHomeScreen(onOpenGeneral: () -> Unit, onOpen: (Service) -> Unit) {
    OneUiScreen(title = "Settings") {
        item(key = "general") {
            OneUiGroup(Modifier.padding(top = 8.dp)) {
                OneUiRow(
                    title = "General",
                    summary = "Pairing, devices, app lock, internet sync",
                    leading = { ServiceIcon(R.drawable.ic_settings) },
                    onClick = onOpenGeneral,
                    trailing = { Chevron() },
                )
            }
        }
        sectionHeader("Services")
        item(key = "service-settings") {
            OneUiGroup {
                Service.entries.forEachIndexed { i, s ->
                    if (i > 0) GroupDivider(start = 80.dp)
                    OneUiRow(
                        title = s.title,
                        summary = when (s) {
                            Service.Notifications -> "Replies, media controls, sharing"
                            Service.Mirroring -> "Picture quality, sound, remote control, Shizuku"
                            Service.Casting -> "Picture quality, Shizuku"
                            Service.SecondScreen -> "Picture quality, Shizuku"
                        },
                        enabled = s.available,
                        leading = { ServiceIcon(s.icon, enabled = s.available) },
                        onClick = { onOpen(s) },
                        trailing = { Chevron() },
                    )
                }
            }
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
                        "Makes your devices work together: notifications from one show up on the others, and " +
                            "screen mirroring and app casting are on the way. Everything travels directly " +
                            "between your devices over Wi-Fi or Wi-Fi Direct, or through Firebase when they're apart, always " +
                            "encrypted with your pairing code.",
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
            }
        }
    }
}

// ------------------------------------------------------------------ developer options

/** The Developer tab: general options, then one page per service. */
@Composable
internal fun DeveloperHomeScreen(onOpenGeneral: () -> Unit, onOpen: (Service) -> Unit, onDisable: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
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
        sectionHeader("Services")
        item(key = "dev-services") {
            OneUiGroup {
                Service.entries.forEachIndexed { i, s ->
                    if (i > 0) GroupDivider(start = 80.dp)
                    OneUiRow(
                        title = s.title,
                        summary = when (s) {
                            Service.Notifications -> "Notification access"
                            else -> "Root access"
                        },
                        leading = { ServiceIcon(s.icon, enabled = s.available) },
                        onClick = { onOpen(s) },
                        trailing = { Chevron() },
                    )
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

/** Developer options of screen mirroring or app casting: privileged access through root. */
@Composable
internal fun RootDevScreen(service: Service, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val scope = rememberCoroutineScope()
    var useRoot by remember { mutableStateOf(SyncPrefs.useRoot(ctx)) }
    var checking by remember { mutableStateOf(false) }
    var refused by remember { mutableStateOf(false) }

    OneUiScreen(
        title = service.title,
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { Text("Developer options", style = MaterialTheme.typography.bodyMedium, color = c.textSecondary) },
    ) {
        sectionHeader("Privileged access")
        item(key = "root") {
            OneUiGroup {
                OneUiRow(
                    title = "Use root access",
                    summary = when {
                        checking -> "Waiting for your root manager…"
                        useRoot -> "Granted · shared by screen mirroring and app casting"
                        refused -> "Not granted. Allow Better Ecosystem Services in KernelSU or Magisk, then try again"
                        else -> "Off"
                    },
                    summaryColor = when {
                        useRoot -> c.success
                        refused -> c.error
                        else -> c.textSecondary
                    },
                    enabled = !checking,
                    onClick = {
                        if (useRoot) {
                            useRoot = false
                            SyncPrefs.setUseRoot(ctx, false)
                        } else {
                            checking = true
                            refused = false
                            scope.launch {
                                val ok = Privileged.checkRoot()
                                checking = false
                                refused = !ok
                                useRoot = ok
                                SyncPrefs.setUseRoot(ctx, ok)
                            }
                        }
                    },
                    trailing = { OneUiSwitch(useRoot) },
                )
            }
        }
        footnote(
            "Root gives the same access as Shizuku (Settings → ${service.title}) without having to start " +
                "anything after a restart. It comes from your root manager and is used whenever it's on.",
            key = "root-footer",
        )
    }
}

/**
 * "Use Shizuku" for Settings → Screen mirroring and App casting (one setting shared by both):
 * privileged access without root. Root stays in Developer options.
 */
internal fun LazyListScope.shizukuSection() {
    sectionHeader("Privileged access")
    item(key = "shizuku") { ShizukuRow() }
    footnote(
        "Without privileged access, Android asks for permission every time a screen starts being shared, " +
            "touches from your other device go through an accessibility service, and apps can't be cast. " +
            "With it, sharing starts without the prompt and a cast app runs on its own virtual display, so " +
            "this device stays free. Shizuku has to be started again through Wireless debugging after every " +
            "restart. Shared by screen mirroring and app casting.",
        key = "shizuku-footer",
    )
}

@Composable
private fun ShizukuRow() {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val scope = rememberCoroutineScope()
    val useRoot = remember { SyncPrefs.useRoot(ctx) }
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

    OneUiGroup {
        OneUiRow(
            title = "Use Shizuku",
            summary = when {
                shizukuAsking -> "Waiting for Shizuku…"
                shizukuProblem != null -> shizukuProblem
                useShizuku && useRoot -> "On · root is used while it's on too"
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
}
