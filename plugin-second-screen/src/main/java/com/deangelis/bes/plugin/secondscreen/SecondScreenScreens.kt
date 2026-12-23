package com.deangelis.bes.plugin.secondscreen

import android.widget.Toast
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.deangelis.bes.ui.pluginServiceIntro
import com.deangelis.bes.ui.R as UiR
import com.deangelis.notificationsync.ui.GroupDivider
import com.deangelis.notificationsync.ui.OneUiGroup
import com.deangelis.notificationsync.ui.OneUiRow
import com.deangelis.notificationsync.ui.OneUiScreen
import com.deangelis.notificationsync.ui.OneUiSegmented
import com.deangelis.notificationsync.ui.OneUiSwitch
import com.deangelis.notificationsync.ui.OneUiSwitchRow
import com.deangelis.notificationsync.ui.StatusDot
import com.deangelis.notificationsync.ui.footnote
import com.deangelis.notificationsync.ui.sectionHeader
import com.deangelis.notificationsync.ui.theme.OneUi
import kotlinx.coroutines.launch

@Composable
private fun Chevron() {
    Icon(painterResource(UiR.drawable.ic_chevron), null, tint = OneUi.colors.textSecondary, modifier = Modifier.size(18.dp))
}

@Composable
internal fun SecondScreenScreen(tick: Int, onBack: () -> Unit, onOpenSettings: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val rx by MiracastReceiver.state.collectAsState()
    val rxError by MiracastReceiver.error.collectAsState()
    val privileged = remember(tick) { Privileged.enabled(ctx) }
    val on = rx !is MiracastReceiver.State.Off
    val mode = remember(tick) { ReceiverConfig.mode(ctx) }
    val scale = remember(tick) { SecondScreenPrefs.receiverScale(ctx) }

    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, privileged) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, e ->
            when (e) {
                androidx.lifecycle.Lifecycle.Event.ON_START -> MiracastReceiver.pageShown(ctx)
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> MiracastReceiver.pageHidden(ctx)
                else -> {}
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            MiracastReceiver.pageHidden(ctx)
        }
    }

    OneUiScreen(
        title = "Second screen",
        navigationIcon = UiR.drawable.ic_back,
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
        pluginServiceIntro(
            key = "second_screen",
            icon = UiR.drawable.ic_second_screen,
            about = "Use this device as a wireless display (Miracast) for a Windows PC (Win+K) or Galaxy phone, with touch input back to the source.",
        )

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
                        StatusDot(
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
            footnote("Turn on Root or Shizuku in Second screen settings below.", key = "need")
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

@Composable
internal fun ReceiverSettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val scope = rememberCoroutineScope()
    val modes = remember { ReceiverConfig.available(ctx) }
    val native = remember { ReceiverConfig.native(ctx) }
    var mode by remember { mutableIntStateOf(modes.indexOf(ReceiverConfig.mode(ctx))) }
    var scale by remember { mutableIntStateOf(SecondScreenPrefs.receiverScale(ctx)) }
    var fill by remember { mutableStateOf(SecondScreenPrefs.receiverFill(ctx)) }
    var useRoot by remember { mutableStateOf(SecondScreenPrefs.useRoot(ctx)) }
    var useShizuku by remember { mutableStateOf(SecondScreenPrefs.useShizuku(ctx)) }
    var busyPriv by remember { mutableStateOf(false) }

    OneUiScreen(
        title = "Second screen",
        navigationIcon = UiR.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { Text("Settings", style = MaterialTheme.typography.bodyMedium, color = c.textSecondary) },
    ) {
        sectionHeader("Privileged access")
        item(key = "priv") {
            OneUiGroup {
                OneUiSwitchRow(
                    title = "Root access",
                    summary = "Run the wireless display helper as root (Magisk / KernelSU)",
                    checked = useRoot,
                    onCheckedChange = { want ->
                        if (busyPriv) return@OneUiSwitchRow
                        if (!want) {
                            useRoot = false
                            SecondScreenPrefs.setUseRoot(ctx, false)
                        } else {
                            busyPriv = true
                            scope.launch {
                                val ok = Privileged.checkRoot()
                                busyPriv = false
                                useRoot = ok
                                SecondScreenPrefs.setUseRoot(ctx, ok)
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
                            SecondScreenPrefs.setUseShizuku(ctx, false)
                        } else {
                            busyPriv = true
                            scope.launch {
                                val res = Privileged.requestShizuku()
                                busyPriv = false
                                val ok = res == true
                                useShizuku = ok
                                SecondScreenPrefs.setUseShizuku(ctx, ok)
                                if (res == null) Toast.makeText(ctx, "Start Shizuku first", Toast.LENGTH_SHORT).show()
                                else if (!ok) Toast.makeText(ctx, "Shizuku permission denied", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                )
            }
        }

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
                        onClick = { mode = i; SecondScreenPrefs.setReceiverMode(ctx, if (m == native) -1 else i) },
                        trailing = {
                            if (i == mode) Icon(painterResource(UiR.drawable.ic_check), null, tint = c.primary, modifier = Modifier.size(22.dp))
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
                scale = ReceiverConfig.scales[it]; SecondScreenPrefs.setReceiverScale(ctx, scale)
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
                    onClick = { fill = !fill; SecondScreenPrefs.setReceiverFill(ctx, fill) },
                    trailing = { OneUiSwitch(fill) },
                )
            }
        }
    }
}
