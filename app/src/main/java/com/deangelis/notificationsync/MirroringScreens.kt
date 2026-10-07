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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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

/** The Screen mirroring service page: what's running, and the devices to mirror to or from. */
@Composable
internal fun MirroringScreen(tick: Int, onBack: () -> Unit, onOpenSettings: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val status by SyncEngine.status.collectAsState()
    val peers by SyncEngine.peers.collectAsState()
    val sharing by ScreenMirror.sharing.collectAsState()
    val viewing by ScreenMirror.viewing.collectAsState()
    val waiting by ScreenMirror.waiting.collectAsState()
    val error by ScreenMirror.error.collectAsState()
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

    OneUiScreen(
        title = "Screen mirroring",
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = {
            Text(
                when {
                    sharing != null -> "Sharing this screen with ${sharing!!.peerName}"
                    viewing != null -> "Watching ${viewing!!.peerName}"
                    waiting != null -> "Waiting for ${waiting!!.peerName}…"
                    else -> "Ready"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = c.textSecondary,
            )
        },
    ) {
        serviceIntro(Service.Mirroring)

        // What's running right now
        val active = sharing != null || viewing != null || waiting != null || error != null
        if (active) {
            sectionHeader("Now")
            item(key = "now") {
                OneUiGroup {
                    sharing?.let { s ->
                        OneUiRow(
                            title = "Sharing this screen",
                            summary = "With ${s.peerName}",
                            leading = { StatusDot(c.success) },
                            trailing = { OneUiTextAction("Stop") { ScreenMirror.stopSharing(ctx) } },
                        )
                    }
                    viewing?.let { s ->
                        OneUiRow(
                            title = "Watching ${s.peerName}",
                            summary = "Its screen is open in its own window",
                            leading = { StatusDot(c.success) },
                        )
                    }
                    waiting?.let { s ->
                        OneUiRow(
                            title = "Waiting for ${s.peerName}",
                            summary = "It needs to allow screen sharing over there",
                            leading = { StatusDot(c.warning) },
                            trailing = { OneUiTextAction("Cancel") { ScreenMirror.cancelWaiting() } },
                        )
                    }
                    if (error != null && sharing == null && viewing == null && waiting == null) {
                        OneUiRow(title = "Didn't start", summary = error, summaryColor = c.error)
                    }
                }
            }
        }

        sectionHeader("Show this screen on")
        deviceList(devices, status, enabled = sharing == null, key = "share") { p ->
            tryDevice(p) { ScreenMirror.share(ctx, p.id, p.name) }
        }

        sectionHeader("Show another screen here")
        deviceList(devices, status, enabled = viewing == null && waiting == null, key = "view") { p ->
            tryDevice(p) { ScreenMirror.requestView(p.id, p.name) }
        }
        footnote(
            "Mirroring needs both devices on the same Wi-Fi, or linked over Wi-Fi Direct; it never goes over " +
                "the internet. Android asks before a screen is shared (unless Shizuku or root is on), " +
                "and protected content like streaming video shows as black.",
            key = "mirror-footer",
        )

        sectionHeader("On this device")
        item(key = "setup") {
            OneUiGroup {
                RemoteControlRow(tick)
                GroupDivider()
                SoundRow(tick)
                GroupDivider()
                OneUiRow(
                    title = "Mirroring settings",
                    summary = "Picture quality and more",
                    onClick = onOpenSettings,
                    trailing = { Chevron() },
                )
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.deviceList(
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

/** Settings → Screen mirroring. */
@Composable
internal fun MirroringSettingsScreen(tick: Int, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    var quality by remember { mutableIntStateOf(SyncPrefs.mirrorQuality(ctx)) }
    OneUiScreen(
        title = "Screen mirroring",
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
            "For this screen when it's shared. 1080p is sharp and smooth on most Wi-Fi; Full uses the screen's own " +
                "resolution and needs a fast link; 720p suits Wi-Fi Direct over a distance or busy networks.",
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
            "Remote control only replays what you do on the device showing this screen, while it's being shown. " +
                "Sound is captured from apps, not the microphone; apps that block recording stay silent.",
            key = "this-footer",
        )
        wifiDirectSection()
        shizukuSection()
        viewerWindowSection()
    }
}

/**
 * Wi-Fi Direct, shared by screen mirroring and app casting: the only things that use it. It needs
 * Android's Nearby devices permission; without it they stream over the Wi-Fi instead.
 */
internal fun androidx.compose.foundation.lazy.LazyListScope.wifiDirectSection() {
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
                summary = if (permitted) "Allowed · mirroring and casting link directly to your other device"
                else "Allow it so mirroring and casting can link directly to your other device",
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
        "Screen mirroring and app casting link over Wi-Fi Direct while they run, and the link closes when " +
            "they end. Notifications never use it: they sync on the same Wi-Fi or over the internet.",
        key = "direct-footer",
    )
}
