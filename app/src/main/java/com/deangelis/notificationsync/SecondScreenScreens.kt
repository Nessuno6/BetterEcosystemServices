package com.deangelis.notificationsync

import android.content.Intent
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.deangelis.notificationsync.ui.GroupDivider
import com.deangelis.notificationsync.ui.OneUiGroup
import com.deangelis.notificationsync.ui.OneUiRow
import com.deangelis.notificationsync.ui.OneUiScreen
import com.deangelis.notificationsync.ui.OneUiTextAction
import com.deangelis.notificationsync.ui.StatusDot
import com.deangelis.notificationsync.ui.footnote
import com.deangelis.notificationsync.ui.sectionHeader
import com.deangelis.notificationsync.ui.theme.OneUi

/** The Second screen service page: pick where this device's second desktop is shown. */
@Composable
internal fun SecondScreenScreen(tick: Int, onBack: () -> Unit, onOpenSettings: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val peers by SyncEngine.peers.collectAsState()
    val casting by AppCast.casting.collectAsState()
    val local by SecondScreen.local.collectAsState()
    val error by SecondScreen.error.collectAsState()
    val castError by AppCast.error.collectAsState()
    val receivers by Miracast.receivers.collectAsState()
    val scanning by Miracast.scanning.collectAsState()
    val chromecasts by Chromecast.devices.collectAsState()
    val privileged = remember(tick) { Privileged.enabled(ctx) }

    // Look for TVs while this page is open.
    DisposableEffect(privileged) {
        Chromecast.startDiscovery(ctx)
        if (privileged) Miracast.scan(ctx)
        onDispose { Chromecast.stopDiscovery() }
    }

    val onDevice = casting?.takeIf { SecondScreen.isDesktop(it) }
    val busy = onDevice != null || local != null
    val devices = peers.values.filter { it.active }.sortedWith(compareBy({ !AppCast.canReach(it.id) }, { it.name.lowercase() }))

    OneUiScreen(
        title = "Second screen",
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = {
            Text(
                when {
                    onDevice != null -> "On ${onDevice.peerName}"
                    local != null -> local!!.status
                    else -> "Off"
                },
                style = MaterialTheme.typography.bodyMedium, color = c.textSecondary,
            )
        },
    ) {
        serviceIntro(Service.SecondScreen)

        sectionHeader("Use this device as a second screen")
        item(key = "receiver") {
            val rx by MiracastReceiver.state.collectAsState()
            val rxError by MiracastReceiver.error.collectAsState()
            val on = rx !is MiracastReceiver.State.Off
            OneUiGroup {
                OneUiRow(
                    "Wireless display",
                    summary = when (val r = rx) {
                        MiracastReceiver.State.Off -> rxError ?: "Off"
                        MiracastReceiver.State.Starting -> "Starting…"
                        is MiracastReceiver.State.Waiting -> "Ready. On your PC press Win+K and choose ${r.name}"
                        is MiracastReceiver.State.Connecting -> "Connecting…"
                        is MiracastReceiver.State.Showing -> "Showing ${r.source} · ${r.width}×${r.height}"
                    },
                    summaryColor = when {
                        rx is MiracastReceiver.State.Showing -> c.success
                        rx is MiracastReceiver.State.Off && rxError != null -> c.error
                        on -> c.primary
                        else -> c.textSecondary
                    },
                    enabled = privileged || on,
                    onClick = { if (on) MiracastReceiver.stop(ctx) else MiracastReceiver.start(ctx) },
                    trailing = { com.deangelis.notificationsync.ui.OneUiSwitch(on) },
                )
                if (rx is MiracastReceiver.State.Showing) {
                    GroupDivider()
                    OneUiRow("Disconnect", summary = "Stop showing ${(rx as MiracastReceiver.State.Showing).source}",
                        onClick = { MiracastReceiver.disconnect() })
                }
            }
        }
        footnote(
            "Like Samsung's Second Screen, without Samsung's: a Windows PC (Win+K, then Win+P to extend or " +
                "duplicate) or any phone with Miracast can use this device as its screen. Accept the connection here " +
                "if asked. While it's on, Wi-Fi Direct between your devices pauses.",
            key = "receiver-note",
        )

        sectionHeader("Show this device's desktop elsewhere")

        val err = error ?: castError?.takeIf { onDevice == null && local == null }
        if (busy || err != null) {
            sectionHeader("Now")
            item(key = "now") {
                OneUiGroup {
                    onDevice?.let { s ->
                        OneUiRow("On ${s.peerName}", summary = "Use it there by touch",
                            leading = { StatusDot(c.success) },
                            trailing = { OneUiTextAction("Stop") { SecondScreen.stop(ctx) } })
                    }
                    local?.let { l ->
                        OneUiRow(l.output.name, summary = l.status,
                            leading = { StatusDot(if (l.connected) c.success else c.warning) },
                            trailing = { OneUiTextAction("Stop") { SecondScreen.stop(ctx) } })
                        if (l.connected) {
                            GroupDivider()
                            OneUiRow("Control from this device", summary = "Touch a live picture of the second screen",
                                onClick = { ctx.startActivity(Intent(ctx, SecondScreenRemoteActivity::class.java)) },
                                trailing = { Chevron() })
                        }
                    }
                    if (err != null && !busy) OneUiRow("Didn't start", summary = err, summaryColor = c.error)
                }
            }
        }

        if (!privileged) {
            footnote("Second screen needs Shizuku (Settings → Second screen) or root (Developer options) on this device.", key = "need")
        }

        sectionHeader("Your devices")
        item(key = "devices") {
            OneUiGroup {
                if (devices.isEmpty()) OneUiRow("No devices yet", summary = "Pair a device in Settings → General")
                devices.forEachIndexed { i, p ->
                    if (i > 0) GroupDivider(start = 68.dp)
                    val reach = AppCast.canReach(p.id)
                    OneUiRow(
                        p.name,
                        summary = if (reach) "Opens in a window there, controlled by touch" else "Needs the same Wi-Fi or Wi-Fi Direct",
                        enabled = reach && privileged && !busy,
                        leading = {
                            Icon(painterResource(if (p.tablet) R.drawable.ic_tablet else R.drawable.ic_phone), null,
                                tint = c.primary, modifier = Modifier.size(28.dp))
                        },
                        onClick = { SecondScreen.start(ctx, SecondScreen.Output.Device(p.id, p.name)) },
                    )
                }
            }
        }

        sectionHeader("Miracast")
        item(key = "miracast") {
            OneUiGroup {
                receivers.forEachIndexed { i, r ->
                    if (i > 0) GroupDivider(start = 68.dp)
                    OneUiRow(
                        r.name,
                        summary = if (r.available) "Miracast" else "Busy or out of reach",
                        enabled = r.available && privileged && !busy,
                        leading = { Icon(painterResource(R.drawable.ic_second_screen), null, tint = c.primary, modifier = Modifier.size(28.dp)) },
                        onClick = { SecondScreen.start(ctx, SecondScreen.Output.Miracast(r.address, r.name)) },
                    )
                }
                if (receivers.isNotEmpty()) GroupDivider()
                OneUiRow(
                    if (scanning) "Looking for displays…" else if (receivers.isEmpty()) "No displays found" else "Look again",
                    summary = if (scanning) null else "Search again for Miracast displays",
                    enabled = privileged && !scanning,
                    onClick = { Miracast.scan(ctx) },
                    trailing = { if (scanning) CircularProgressIndicator(Modifier.size(20.dp), color = c.primary, strokeWidth = 2.dp) },
                )
            }
        }
        footnote(
            "TVs and adapters with Miracast (Screen Mirroring), a Windows PC set to \"Project to this PC\", or a " +
                "Galaxy tablet with Second Screen on. The display may ask you to accept. While it's connected, Wi-Fi " +
                "Direct between your devices pauses.",
            key = "miracast-note",
        )

        sectionHeader("Chromecast")
        item(key = "chromecast") {
            OneUiGroup {
                if (chromecasts.isEmpty()) {
                    OneUiRow("Looking for Chromecasts…", summary = "On the same Wi-Fi as this device",
                        trailing = { CircularProgressIndicator(Modifier.size(20.dp), color = c.primary, strokeWidth = 2.dp) })
                }
                chromecasts.forEachIndexed { i, d ->
                    if (i > 0) GroupDivider(start = 68.dp)
                    OneUiRow(
                        d.name,
                        summary = d.model,
                        enabled = privileged && !busy,
                        leading = { Icon(painterResource(R.drawable.ic_second_screen), null, tint = c.primary, modifier = Modifier.size(28.dp)) },
                        onClick = { SecondScreen.start(ctx, SecondScreen.Output.Chromecast(d)) },
                    )
                }
            }
        }
        footnote(
            "A Chromecast plays the second screen as a live video, a few seconds behind: fine for showing things, " +
                "slow for typing. Control it from this device. Sound stays on this device.",
            key = "chromecast-note",
        )
        item(key = "settings") {
            OneUiGroup(Modifier.padding(top = 16.dp)) {
                OneUiRow("Second screen settings", summary = "Picture quality, Shizuku", onClick = onOpenSettings, trailing = { Chevron() })
            }
        }
        footnote(
            "Apps open in windows. Use the taskbar along the bottom to open apps, switch between them, and to " +
                "maximize, snap, close or send a window back to this device (long-press its icon). Home opens the apps list.",
            key = "footer",
        )
    }
}
