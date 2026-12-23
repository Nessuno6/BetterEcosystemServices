package com.deangelis.bes.plugin.sharing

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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.deangelis.bes.plugin.api.BesCoreClient
import com.deangelis.bes.plugin.api.CoreLinkState
import com.deangelis.bes.plugin.api.PeerVia
import com.deangelis.bes.plugin.api.RemotePeer
import com.deangelis.bes.ui.pluginServiceIntro
import com.deangelis.bes.ui.R as UiR
import com.deangelis.notificationsync.ui.GroupDivider
import com.deangelis.notificationsync.ui.OneUiGroup
import com.deangelis.notificationsync.ui.OneUiRow
import com.deangelis.notificationsync.ui.OneUiScreen
import com.deangelis.notificationsync.ui.OneUiSegmented
import com.deangelis.notificationsync.ui.OneUiSwitch
import com.deangelis.notificationsync.ui.OneUiSwitchRow
import com.deangelis.notificationsync.ui.OneUiTextAction
import com.deangelis.notificationsync.ui.StatusDot
import com.deangelis.notificationsync.ui.footnote
import com.deangelis.notificationsync.ui.sectionHeader
import com.deangelis.notificationsync.ui.theme.OneUi
import kotlinx.coroutines.launch

@Composable
internal fun Chevron() {
    Icon(painterResource(UiR.drawable.ic_chevron), null, tint = OneUi.colors.textSecondary, modifier = Modifier.size(18.dp))
}

internal fun peerIcon(p: RemotePeer): Int = if (p.pc) UiR.drawable.ic_pc else UiR.drawable.ic_devices

private fun reachSummary(core: CoreLinkState, id: String): String = when (core.via(id)) {
    PeerVia.Lan -> "Same Wi-Fi"
    PeerVia.Direct -> "Wi-Fi Direct"
    PeerVia.Internet -> "Only over the internet · needs the same Wi-Fi or Wi-Fi Direct"
    PeerVia.Offline -> "Not connected"
}

@Composable
internal fun ScreenSharingScreen(tick: Int, onBack: () -> Unit, onOpenSettings: () -> Unit, onOpenCoreGeneral: () -> Unit) {
    var mode by rememberSaveable {
        mutableIntStateOf(if (AppCast.casting.value != null || AppCast.viewing.value != null || AppCast.waiting.value != null) 1 else 0)
    }
    if (mode == 0) MirroringScreen(onBack, onOpenSettings, onOpenCoreGeneral) { mode = it }
    else CastingScreen(tick, onBack, onOpenSettings, onOpenCoreGeneral) { mode = it }
}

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

internal fun LazyListScope.sharingTop(n: SharingNow, mode: Int, onMode: (Int) -> Unit) {
    pluginServiceIntro(
        key = "sharing",
        icon = UiR.drawable.ic_screen_mirroring,
        about = "Mirror your whole screen or cast a single app on its own virtual display to another paired device, with low-latency audio and touch control.",
    )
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
                        trailing = { OneUiTextAction("Cancel") { ScreenMirror.cancelWaiting(ctx) } })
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
                        trailing = { OneUiTextAction("Cancel") { AppCast.cancelWaiting(ctx) } })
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

internal fun LazyListScope.sharingSettingsLink(onOpenSettings: () -> Unit) {
    item(key = "settings") {
        OneUiGroup(Modifier.padding(top = 16.dp)) {
            OneUiRow("Screen sharing settings", summary = "Picture quality, sound, remote control, root / Shizuku", onClick = onOpenSettings, trailing = { Chevron() })
        }
    }
}

@Composable
private fun MirroringScreen(onBack: () -> Unit, onOpenSettings: () -> Unit, onOpenCoreGeneral: () -> Unit, onMode: (Int) -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val core by BesCoreClient.state.collectAsState()
    val sharing by ScreenMirror.sharing.collectAsState()
    val viewing by ScreenMirror.viewing.collectAsState()
    val waiting by ScreenMirror.waiting.collectAsState()
    val devices = core.peers.values.filter { it.active }.sortedWith(
        compareBy({ !it.isLocalLink }, { it.name.lowercase() })
    )

    fun tryDevice(p: RemotePeer, action: () -> Unit) {
        if (ScreenMirror.canReach(ctx, p.id)) action()
        else {
            BesCoreClient.setDirectStreamSession(ctx, "sharing:probe", p.id, true)
            Toast.makeText(ctx, "Looking for ${p.name} nearby over Wi-Fi Direct… try again in a moment", Toast.LENGTH_LONG).show()
        }
    }

    val now = rememberSharingNow()
    OneUiScreen(
        title = "Screen sharing",
        navigationIcon = UiR.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { Text(now.summary, style = MaterialTheme.typography.bodyMedium, color = c.textSecondary) },
    ) {
        sharingTop(now, mode = 0, onMode = onMode)

        sectionHeader("Show this screen on")
        deviceList(devices, core, enabled = sharing == null, key = "share", onOpenCoreGeneral = onOpenCoreGeneral) { p ->
            tryDevice(p) { ScreenMirror.share(ctx, p.id, p.name) }
        }

        sectionHeader("Show another screen here")
        deviceList(devices, core, enabled = viewing == null && waiting == null, key = "view", onOpenCoreGeneral = onOpenCoreGeneral) { p ->
            tryDevice(p) { ScreenMirror.requestView(ctx, p.id, p.name) }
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
    devices: List<RemotePeer>,
    core: CoreLinkState,
    enabled: Boolean,
    key: String,
    onOpenCoreGeneral: () -> Unit,
    onPick: (RemotePeer) -> Unit,
) {
    item(key = "devices-$key") {
        val c = OneUi.colors
        OneUiGroup {
            if (devices.isEmpty()) {
                OneUiRow(
                    title = "No devices yet",
                    summary = "Pair a device in BES Core → Settings → General",
                    summaryColor = c.primary,
                    onClick = onOpenCoreGeneral,
                    trailing = { Chevron() },
                )
            }
            devices.forEachIndexed { i, p ->
                if (i > 0) GroupDivider(start = 68.dp)
                val reachable = p.isLocalLink
                OneUiRow(
                    title = p.name,
                    summary = reachSummary(core, p.id),
                    summaryColor = if (reachable) c.primary else c.textSecondary,
                    enabled = enabled,
                    leading = {
                        Icon(
                            painterResource(peerIcon(p)), null,
                            tint = if (reachable) c.primary else c.textSecondary, modifier = Modifier.size(28.dp),
                        )
                    },
                    onClick = { onPick(p) },
                )
            }
        }
    }
}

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

@Composable
private fun SoundRow(tick: Int) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    var on by remember { mutableStateOf(SharingPrefs.mirrorAudio(ctx)) }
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
            SharingPrefs.setMirrorAudio(ctx, on)
            if (on && !permitted) launcher.launch(Manifest.permission.RECORD_AUDIO)
        },
        trailing = {
            if (on && !permitted) OneUiTextAction("Allow") { launcher.launch(Manifest.permission.RECORD_AUDIO) }
            else OneUiSwitch(on)
        },
    )
}

@Composable
internal fun SharingSettingsScreen(tick: Int, onBack: () -> Unit, onOpenCoreGeneral: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val scope = rememberCoroutineScope()
    val core by BesCoreClient.state.collectAsState()
    var quality by remember { mutableIntStateOf(SharingPrefs.mirrorQuality(ctx)) }
    var useRoot by remember { mutableStateOf(SharingPrefs.useRoot(ctx)) }
    var useShizuku by remember { mutableStateOf(SharingPrefs.useShizuku(ctx)) }
    var busyPriv by remember { mutableStateOf(false) }

    OneUiScreen(
        title = "Screen sharing",
        navigationIcon = UiR.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { Text("Settings", style = MaterialTheme.typography.bodyMedium, color = c.textSecondary) },
    ) {
        sectionHeader("Picture quality")
        item(key = "quality") {
            OneUiSegmented(listOf("720p", "1080p", "Full"), quality, {
                quality = it
                SharingPrefs.setMirrorQuality(ctx, it)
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
        sectionHeader("Privileged access (App casting & auto-approve)")
        item(key = "priv") {
            OneUiGroup {
                OneUiSwitchRow(
                    title = "Root access",
                    summary = "Skip Android's capture prompt and enable App casting via root",
                    checked = useRoot,
                    onCheckedChange = { want ->
                        if (busyPriv) return@OneUiSwitchRow
                        if (!want) {
                            useRoot = false
                            SharingPrefs.setUseRoot(ctx, false)
                        } else {
                            busyPriv = true
                            scope.launch {
                                val ok = Privileged.checkRoot()
                                busyPriv = false
                                useRoot = ok
                                SharingPrefs.setUseRoot(ctx, ok)
                                if (!ok) Toast.makeText(ctx, "Root access denied", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                )
                GroupDivider()
                OneUiSwitchRow(
                    title = "Shizuku",
                    summary = if (Privileged.shizukuReady()) "Ready" else "Use Shizuku (ADB shell) instead of root",
                    checked = useShizuku,
                    onCheckedChange = { want ->
                        if (busyPriv) return@OneUiSwitchRow
                        if (!want) {
                            useShizuku = false
                            SharingPrefs.setUseShizuku(ctx, false)
                        } else {
                            busyPriv = true
                            scope.launch {
                                val res = Privileged.requestShizuku()
                                busyPriv = false
                                val ok = res == true
                                useShizuku = ok
                                SharingPrefs.setUseShizuku(ctx, ok)
                                if (res == null) Toast.makeText(ctx, "Start Shizuku first", Toast.LENGTH_SHORT).show()
                                else if (!ok) Toast.makeText(ctx, "Shizuku permission denied", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                )
            }
        }
        sectionHeader("Wi-Fi Direct")
        item(key = "direct") {
            OneUiGroup {
                OneUiRow(
                    title = "Nearby devices (BES Core)",
                    summary = if (core.wifiDirectCanLink) "Allowed · screen sharing links directly to your other device"
                    else "Allow Nearby devices in BES Core so screen sharing can use Wi-Fi Direct",
                    summaryColor = if (core.wifiDirectCanLink) c.textSecondary else c.primary,
                    leading = { Icon(painterResource(UiR.drawable.ic_wifi_direct), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                    onClick = onOpenCoreGeneral,
                    trailing = { Chevron() },
                )
            }
        }
        footnote(
            "Screen sharing links over Wi-Fi Direct while it runs. Managed by BES Core.",
            key = "direct-footer",
        )
        viewerWindowSection()
    }
}
