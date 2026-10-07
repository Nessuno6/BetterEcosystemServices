package com.deangelis.notificationsync

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.deangelis.notificationsync.ui.GroupDivider
import com.deangelis.notificationsync.ui.OneUiGroup
import com.deangelis.notificationsync.ui.OneUiRow
import com.deangelis.notificationsync.ui.OneUiScreen
import com.deangelis.notificationsync.ui.OneUiSegmented
import com.deangelis.notificationsync.ui.OneUiSwitch
import com.deangelis.notificationsync.ui.OneUiTextAction
import com.deangelis.notificationsync.ui.StatusDot
import com.deangelis.notificationsync.ui.footnote
import com.deangelis.notificationsync.ui.sectionHeader
import com.deangelis.notificationsync.ui.theme.OneUi

/** How a device can be reached for mirroring, for its row. */
private fun reachSummary(status: SyncEngine.Status, id: String): String = when (status.via(id)) {
    SyncEngine.Via.Lan -> "Same Wi-Fi"
    SyncEngine.Via.Direct -> "Wi-Fi Direct"
    SyncEngine.Via.Internet -> "Only over the internet · needs the same Wi-Fi or Wi-Fi Direct"
    SyncEngine.Via.Offline -> "Not connected"
}

/**
 * The Screen sharing service page: the whole screen (mirroring) or a single app (casting), picked at
 * the top. It opens on whichever one is running.
 */
@Composable
internal fun ScreenSharingScreen(tick: Int, onBack: () -> Unit, onOpenSettings: () -> Unit) {
    var mode by rememberSaveable {
        mutableIntStateOf(if (AppCast.casting.value != null || AppCast.viewing.value != null || AppCast.waiting.value != null) 1 else 0)
    }
    if (mode == 0) MirroringScreen(onBack, onOpenSettings) { mode = it }
    else CastingScreen(tick, onBack, onOpenSettings) { mode = it }
}

/** Everything screen sharing has going on, for the page's subtitle and its "Now" section. */
internal class SharingNow(
    val sharing: ScreenMirror.Session?,
    val viewing: ScreenMirror.Session?,
    val waiting: ScreenMirror.Session?,
    val mirrorError: String?,
    val casting: AppCast.Session?,
    val castViewing: AppCast.Session?,
    val castWaiting: AppCast.Session?,
    val castError: String?,
) {
    val summary get() = when {
        sharing != null -> "Sharing this screen with ${sharing.peerName}"
        viewing != null -> "Watching ${viewing.peerName}"
        casting != null -> "Casting ${casting.appLabel} to ${casting.peerName}"
        castViewing != null -> "Using ${castViewing.appLabel} from ${castViewing.peerName}"
        waiting != null -> "Waiting for ${waiting.peerName}…"
        castWaiting != null -> "Waiting for ${castWaiting.peerName}…"
        else -> "Ready"
    }
}

@Composable
internal fun rememberSharingNow(): SharingNow {
    val sharing by ScreenMirror.sharing.collectAsState()
    val viewing by ScreenMirror.viewing.collectAsState()
    val waiting by ScreenMirror.waiting.collectAsState()
    val mirrorError by ScreenMirror.error.collectAsState()
    val casting by AppCast.casting.collectAsState()
    val castViewing by AppCast.viewing.collectAsState()
    val castWaiting by AppCast.waiting.collectAsState()
    val castError by AppCast.error.collectAsState()
    return SharingNow(sharing, viewing, waiting, mirrorError, casting, castViewing, castWaiting, castError)
}

/** The top of the Screen sharing page, the same in both modes: what it does, what's running, and the mode. */
internal fun LazyListScope.sharingTop(n: SharingNow, mode: Int, onMode: (Int) -> Unit) {
    serviceIntro(Service.Sharing)
    val idleMirror = n.sharing == null && n.viewing == null && n.waiting == null
    val idleCast = n.casting == null && n.castViewing == null && n.castWaiting == null
    if (!idleMirror || !idleCast || n.mirrorError != null || n.castError != null) {
        sectionHeader("Now")
        item(key = "now") {
            val ctx = LocalContext.current
            val c = OneUi.colors
            OneUiGroup {
                n.sharing?.let { s ->
                    OneUiRow("Sharing this screen", summary = "With ${s.peerName}", leading = { StatusDot(c.success) },
                        trailing = { OneUiTextAction("Stop") { ScreenMirror.stopSharing(ctx) } })
                }
                n.viewing?.let { s ->
                    OneUiRow("Watching ${s.peerName}", summary = "Its screen is open in its own window", leading = { StatusDot(c.success) })
                }
                n.waiting?.let { s ->
                    OneUiRow("Waiting for ${s.peerName}", summary = "It needs to allow screen sharing over there",
                        leading = { StatusDot(c.warning) },
                        trailing = { OneUiTextAction("Cancel") { ScreenMirror.cancelWaiting() } })
                }
                n.casting?.let { s ->
                    OneUiRow("Casting ${s.appLabel}", summary = "Running on ${s.peerName}", leading = { StatusDot(c.success) },
                        trailing = { OneUiTextAction("Stop") { AppCast.stopCasting(ctx) } })
                }
                n.castViewing?.let { s ->
                    OneUiRow("Using ${s.appLabel}", summary = "From ${s.peerName} · open in its own window", leading = { StatusDot(c.success) })
                }
                n.castWaiting?.let { s ->
                    OneUiRow("Waiting for ${s.peerName}", summary = "It needs root or Shizuku to cast the app",
                        leading = { StatusDot(c.warning) },
                        trailing = { OneUiTextAction("Cancel") { AppCast.cancelWaiting() } })
                }
                if (idleMirror && n.mirrorError != null) OneUiRow("Didn't start", summary = n.mirrorError, summaryColor = c.error)
                if (idleCast && n.castError != null) OneUiRow("Didn't start", summary = n.castError, summaryColor = c.error)
            }
        }
    }
    item(key = "mode") {
        OneUiSegmented(listOf("Whole screen", "One app"), mode, onMode, Modifier.padding(top = 16.dp))
    }
}

/** The link to Settings → Screen sharing at the bottom of the page. */
internal fun LazyListScope.sharingSettingsLink(onOpenSettings: () -> Unit) {
    item(key = "settings") {
        OneUiGroup(Modifier.padding(top = 16.dp)) {
            OneUiRow("Screen sharing settings", summary = "Picture quality, sound, remote control", onClick = onOpenSettings, trailing = { Chevron() })
        }
    }
}

/** Screen sharing, whole screen: the devices to mirror to or from. */
@Composable
private fun MirroringScreen(onBack: () -> Unit, onOpenSettings: () -> Unit, onMode: (Int) -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val status by SyncEngine.status.collectAsState()
    val peers by SyncEngine.peers.collectAsState()
    val sharing by ScreenMirror.sharing.collectAsState()
    val viewing by ScreenMirror.viewing.collectAsState()
    val waiting by ScreenMirror.waiting.collectAsState()
    val devices = peers.values.filter { it.active }.sortedWith(
        compareBy({ !ScreenMirror.canReach(it.id) }, { it.name.lowercase() })
    )

    fun tryDevice(p: PeerInfo, action: () -> Unit) {
        if (ScreenMirror.canReach(p.id)) action()
        else {
            // Not on the same Wi-Fi: try linking over Wi-Fi Direct first.
            SyncEngine.linkForStreaming(p.id)
            Toast.makeText(ctx, "Looking for ${p.name} nearby over Wi-Fi Direct… try again in a moment", Toast.LENGTH_LONG).show()
        }
    }

    val now = rememberSharingNow()
    OneUiScreen(
        title = Service.Sharing.title,
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { Text(now.summary, style = MaterialTheme.typography.bodyMedium, color = c.textSecondary) },
    ) {
        sharingTop(now, mode = 0, onMode = onMode)

        sectionHeader("Show this screen on")
        deviceList(devices, status, enabled = sharing == null, key = "share") { p ->
            tryDevice(p) { ScreenMirror.share(ctx, p.id, p.name) }
        }

        sectionHeader("Show another screen here")
        deviceList(devices, status, enabled = viewing == null && waiting == null, key = "view") { p ->
            tryDevice(p) { ScreenMirror.requestView(p.id, p.name) }
        }
        footnote(
            "Needs both devices on the same Wi-Fi or near each other. Protected content like streaming video " +
                "shows as black.",
            key = "mirror-footer",
        )
        sharingSettingsLink(onOpenSettings)
    }
}

private fun LazyListScope.deviceList(
    devices: List<PeerInfo>,
    status: SyncEngine.Status,
    enabled: Boolean,
    key: String,
    onPick: (PeerInfo) -> Unit,
) {
    item(key = "devices-$key") {
        val c = OneUi.colors
        OneUiGroup {
            if (devices.isEmpty()) {
                OneUiRow(title = "No devices yet", summary = "Pair a device in Settings → General")
            }
            devices.forEachIndexed { i, p ->
                if (i > 0) GroupDivider(start = 68.dp)
                val reachable = ScreenMirror.canReach(p.id)
                OneUiRow(
                    title = p.name,
                    summary = reachSummary(status, p.id),
                    summaryColor = if (reachable) c.primary else c.textSecondary,
                    enabled = enabled,
                    leading = {
                        Icon(
                            painterResource(if (p.tablet) R.drawable.ic_tablet else R.drawable.ic_phone), null,
                            tint = if (reachable) c.primary else c.textSecondary, modifier = Modifier.size(28.dp),
                        )
                    },
                    onClick = { onPick(p) },
                )
            }
        }
    }
}

/** Remote control on this device: the accessibility service (or root) that replays the other device's touches. */
@Composable
private fun RemoteControlRow(tick: Int) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val on = remember(tick) { RemoteControlService.enabled(ctx) }
    val root = remember(tick) { Privileged.enabled(ctx) }
    OneUiRow(
        title = "Let your devices control this one",
        summary = when {
            on -> "On · touches from the device showing this screen work here"
            root -> "Switched on automatically when mirroring starts (root or Shizuku)"
            else -> "Turn on Remote control in Accessibility settings · otherwise it's view only"
        },
        summaryColor = if (on || root) c.textSecondary else c.primary,
        onClick = { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
        trailing = { Chevron() },
    )
}

/** Sound from this device while its screen is mirrored; needs Android's audio-capture permission. */
@Composable
private fun SoundRow(tick: Int) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    var on by remember { mutableStateOf(SyncPrefs.mirrorAudio(ctx)) }
    var permTick by remember { mutableIntStateOf(0) }
    val permitted = remember(tick, permTick) {
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        permTick++
        if (!ok && !(ctx as Activity).shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${ctx.packageName}".toUri()))
        }
    }
    OneUiRow(
        title = "Share sound",
        summary = when {
            !on -> "Off · only the picture is shared"
            !permitted -> "Allow audio capture so the other device plays this one's sound"
            else -> "What apps play here is heard on the other device"
        },
        summaryColor = if (on && !permitted) c.primary else c.textSecondary,
        onClick = {
            on = !on
            SyncPrefs.setMirrorAudio(ctx, on)
            if (on && !permitted) launcher.launch(Manifest.permission.RECORD_AUDIO)
        },
        trailing = {
            if (on && !permitted) OneUiTextAction("Allow") { launcher.launch(Manifest.permission.RECORD_AUDIO) }
            else OneUiSwitch(on)
        },
    )
}

/** Settings → Screen sharing. */
@Composable
internal fun SharingSettingsScreen(tick: Int, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    var quality by remember { mutableIntStateOf(SyncPrefs.mirrorQuality(ctx)) }
    OneUiScreen(
        title = Service.Sharing.title,
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { Text("Settings", style = MaterialTheme.typography.bodyMedium, color = c.textSecondary) },
    ) {
        sectionHeader("Picture quality")
        item(key = "quality") {
            OneUiSegmented(listOf("720p", "1080p", "Full"), quality, {
                quality = it
                SyncPrefs.setMirrorQuality(ctx, it)
            }, Modifier.padding(top = 4.dp))
        }
        footnote(
            "For this device's screen or apps when they're shared. 720p suits a weak connection.",
            key = "quality-footer",
        )
        sectionHeader("This device")
        item(key = "this") {
            OneUiGroup {
                SoundRow(tick)
                GroupDivider()
                RemoteControlRow(tick)
            }
        }
        footnote(
            "Remote control only works while this screen is being shown on your other device.",
            key = "this-footer",
        )
        wifiDirectSection()
        viewerWindowSection()
    }
}

/**
 * Wi-Fi Direct, used only by screen sharing. It needs Android's Nearby devices permission; without
 * it, sharing streams over the Wi-Fi instead.
 */
internal fun LazyListScope.wifiDirectSection() {
    sectionHeader("Wi-Fi Direct")
    item(key = "direct") {
        val ctx = LocalContext.current
        val c = OneUi.colors
        var permTick by remember { mutableIntStateOf(0) }
        val permitted = remember(permTick) { WifiDirect.hasPermission(ctx) }
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            permTick++
            if (!ok && !(ctx as Activity).shouldShowRequestPermissionRationale(Manifest.permission.NEARBY_WIFI_DEVICES)) {
                // Denied for good: only the app's settings page can grant it now.
                ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${ctx.packageName}".toUri()))
            }
            SyncEngine.directSettingsChanged()
        }
        OneUiGroup {
            OneUiRow(
                title = "Nearby devices",
                summary = if (permitted) "Allowed · screen sharing links directly to your other device"
                else "Allow it so screen sharing can link directly to your other device",
                summaryColor = if (permitted) c.textSecondary else c.primary,
                leading = { Icon(painterResource(R.drawable.ic_wifi_direct), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                onClick = { if (!permitted) launcher.launch(Manifest.permission.NEARBY_WIFI_DEVICES) },
                trailing = {
                    if (!permitted) OneUiTextAction("Allow") { launcher.launch(Manifest.permission.NEARBY_WIFI_DEVICES) }
                },
            )
        }
    }
    footnote(
        "Screen sharing links over Wi-Fi Direct while it runs. Notifications never use it.",
        key = "direct-footer",
    )
}
