package com.deangelis.notificationsync

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import com.deangelis.notificationsync.ui.GroupDivider
import com.deangelis.notificationsync.ui.OneUiGroup
import com.deangelis.notificationsync.ui.OneUiRow
import com.deangelis.notificationsync.ui.OneUiScreen
import com.deangelis.notificationsync.ui.OneUiSegmented
import com.deangelis.notificationsync.ui.OneUiSwitch
import com.deangelis.notificationsync.ui.footnote
import com.deangelis.notificationsync.ui.sectionHeader
import com.deangelis.notificationsync.ui.theme.OneUi

/** The Second screen service page: this device as a wireless display for a PC. */
@Composable
internal fun SecondScreenScreen(tick: Int, onBack: () -> Unit, onOpenSettings: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val rx by MiracastReceiver.state.collectAsState()
    val rxError by MiracastReceiver.error.collectAsState()
    val privileged = remember(tick) { Privileged.enabled(ctx) }
    val on = rx !is MiracastReceiver.State.Off
    val mode = remember(tick) { ReceiverConfig.mode(ctx) }
    val scale = remember(tick) { SyncPrefs.receiverScale(ctx) }

    // Connections are only accepted while this page is on screen.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, privileged) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, e ->
            when (e) {
                androidx.lifecycle.Lifecycle.Event.ON_START -> MiracastReceiver.pageShown(ctx)
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> MiracastReceiver.pageHidden(ctx)
                else -> {}
            }
        }
        lifecycle.addObserver(observer) // replays ON_START if the page is already showing
        onDispose {
            lifecycle.removeObserver(observer)
            MiracastReceiver.pageHidden(ctx)
        }
    }

    OneUiScreen(
        title = "Second screen",
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = {
            Text(
                when (val r = rx) {
                    MiracastReceiver.State.Off -> "Off"
                    is MiracastReceiver.State.Showing -> "Showing ${r.source}"
                    else -> "Ready"
                },
                style = MaterialTheme.typography.bodyMedium, color = c.textSecondary,
            )
        },
    ) {
        serviceIntro(Service.SecondScreen)

        sectionHeader("This device")
        item(key = "receiver") {
            OneUiGroup {
                OneUiRow(
                    "Wireless display",
                    summary = when (val r = rx) {
                        MiracastReceiver.State.Off -> rxError ?: if (privileged) "Starting…" else "Needs root or Shizuku"
                        MiracastReceiver.State.Starting -> "Starting…"
                        is MiracastReceiver.State.Waiting -> "Ready. On your PC press Win+K and choose ${r.name}"
                        is MiracastReceiver.State.Connecting -> "Connecting…"
                        is MiracastReceiver.State.Showing -> "Showing ${r.source} · ${r.width} × ${r.height}"
                    },
                    summaryColor = when {
                        rx is MiracastReceiver.State.Showing -> c.success
                        rx is MiracastReceiver.State.Off && rxError != null -> c.error
                        on -> c.primary
                        else -> c.textSecondary
                    },
                    enabled = privileged || on,
                    leading = {
                        com.deangelis.notificationsync.ui.StatusDot(
                            when (rx) {
                                is MiracastReceiver.State.Showing -> c.success
                                MiracastReceiver.State.Off -> c.textSecondary
                                else -> c.primary
                            },
                        )
                    },
                )
                if (rx is MiracastReceiver.State.Showing) {
                    GroupDivider()
                    OneUiRow("Disconnect", summary = "Stop showing ${(rx as MiracastReceiver.State.Showing).source}",
                        onClick = { MiracastReceiver.disconnect() })
                }
            }
        }
        if (!privileged) {
            footnote("Needs Shizuku (Settings → Second screen) or root (Developer options) on this device.", key = "need")
        }
        footnote(
            "On a Windows PC press Win+K and choose this device, then pick Extend, Duplicate or Second screen only. " +
                "This device can only be found while this page is open; a connection keeps going when you leave it. " +
                "Meanwhile Wi-Fi Direct between your devices pauses.",
            key = "how",
        )

        item(key = "settings") {
            OneUiGroup(Modifier.padding(top = 16.dp)) {
                OneUiRow("Second screen settings", summary = "${mode.label} · $scale% scaling",
                    onClick = onOpenSettings, trailing = { Chevron() })
            }
        }
    }
}

/** Settings → Second screen: the resolution and scaling the PC uses, how the picture fills the screen, Shizuku. */
@Composable
internal fun ReceiverSettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val modes = remember { ReceiverConfig.available(ctx) }
    val native = remember { ReceiverConfig.native(ctx) }
    var mode by remember { mutableIntStateOf(modes.indexOf(ReceiverConfig.mode(ctx))) }
    var scale by remember { mutableIntStateOf(SyncPrefs.receiverScale(ctx)) }
    var fill by remember { mutableStateOf(SyncPrefs.receiverFill(ctx)) }

    OneUiScreen(
        title = "Second screen",
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { Text("Settings", style = MaterialTheme.typography.bodyMedium, color = c.textSecondary) },
    ) {
        sectionHeader("Resolution")
        item(key = "modes") {
            OneUiGroup {
                modes.forEachIndexed { i, m ->
                    if (i > 0) GroupDivider()
                    OneUiRow(
                        m.label,
                        summary = when {
                            m == native -> "This screen's own resolution: sharpest"
                            i == 0 -> "Works with every PC; smoothest over Wi-Fi"
                            else -> null
                        },
                        onClick = { mode = i; SyncPrefs.setReceiverMode(ctx, if (m == native) -1 else i) },
                        trailing = {
                            if (i == mode) Icon(painterResource(R.drawable.ic_check), null, tint = c.primary, modifier = Modifier.size(22.dp))
                        },
                    )
                }
            }
        }
        footnote(
            "The resolution this screen asks for. Samsung DeX and phones use 1080p; Windows so far also picks " +
                "1080p, and you can change its desktop's resolution in Windows' display settings. Applies from the " +
                "next connection.",
            key = "mode-note",
        )

        sectionHeader("Scaling on the PC")
        item(key = "scale") {
            OneUiSegmented(ReceiverConfig.scales.map { "$it%" }, ReceiverConfig.scales.indexOf(scale).coerceAtLeast(0), {
                scale = ReceiverConfig.scales[it]; SyncPrefs.setReceiverScale(ctx, scale)
            }, Modifier.padding(top = 4.dp))
        }
        footnote(
            "How large Windows draws text and apps on this screen. Windows sets it the first time it sees this " +
                "screen with these settings; you can still change it in Windows' display settings.",
            key = "scale-note",
        )

        sectionHeader("Picture")
        item(key = "fill") {
            OneUiGroup {
                OneUiRow(
                    "Fill the screen",
                    summary = if (fill) "A picture of another shape is stretched to the edges"
                    else "A picture of another shape keeps its shape, with black bars",
                    onClick = { fill = !fill; SyncPrefs.setReceiverFill(ctx, fill) },
                    trailing = { OneUiSwitch(fill) },
                )
            }
        }
        shizukuSection()
    }
}
