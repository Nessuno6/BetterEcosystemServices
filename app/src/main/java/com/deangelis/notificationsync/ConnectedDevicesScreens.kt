package com.deangelis.notificationsync

import android.Manifest
import android.content.Intent
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.deangelis.notificationsync.ui.GroupDivider
import com.deangelis.notificationsync.ui.OneUiAction
import com.deangelis.notificationsync.ui.OneUiGroup
import com.deangelis.notificationsync.ui.OneUiRow
import com.deangelis.notificationsync.ui.OneUiScreen
import com.deangelis.notificationsync.ui.OneUiSwitch
import com.deangelis.notificationsync.ui.OneUiTextAction
import com.deangelis.notificationsync.ui.StatusDot
import com.deangelis.notificationsync.ui.footnote
import com.deangelis.notificationsync.ui.sectionHeader
import com.deangelis.notificationsync.ui.theme.OneUi

/**
 * Connected devices service screen: shows live battery levels and connected accessories
 * from every paired device, plus this device's own outgoing snapshot.
 */
@Composable
internal fun ConnectedDevicesScreen(
    tick: Int,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenGeneral: () -> Unit,
) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val link = rememberLinkStatus()
    val paired = remember(tick, link) { SyncPrefs.secret(ctx) != null }
    val status by SyncEngine.status.collectAsState()
    val localSnap by ConnectedDevices.local.collectAsState()
    val remoteMap by ConnectedDevices.remote.collectAsState()
    val sharing = remember(tick) { SyncPrefs.connectedDevicesShare(ctx) }
    val remoteSnapshots = remember(remoteMap, status) { ConnectedDevices.activeRemoteSnapshots() }

    LaunchedEffect(Unit) {
        if (paired && !status.paused) {
            ConnectedDevices.requestAll(ctx, force = true)
        }
    }

    OneUiScreen(
        title = Service.ConnectedDevices.title,
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { LinkSubtitle(link) },
        actions = listOf(OneUiAction(R.drawable.ic_settings, "Settings", onOpenSettings)),
    ) {
        serviceIntro(Service.ConnectedDevices)

        if (!paired) {
            item(key = "pair") {
                OneUiGroup(Modifier.padding(top = 8.dp)) {
                    OneUiRow(
                        title = "Pair your devices",
                        summary = "Set up pairing once in Settings → General",
                        summaryColor = c.primary,
                        leading = { StatusDot(c.warning) },
                        onClick = onOpenGeneral,
                    )
                }
            }
        } else {
            sectionHeader("Other devices")
            if (remoteSnapshots.isEmpty()) {
                item(key = "remote-empty") {
                    OneUiGroup {
                        OneUiRow(
                            title = if (status.paused) "Connections paused" else "No devices reporting yet",
                            summary = if (status.paused) {
                                "Turn connections back on to see your other devices' batteries"
                            } else {
                                "Install Connected devices on your other paired device to see its battery and accessories here"
                            },
                            trailing = {
                                if (!status.paused) {
                                    OneUiTextAction("Refresh") {
                                        ConnectedDevices.requestAll(ctx, force = true)
                                    }
                                }
                            },
                        )
                    }
                }
            } else {
                remoteSnapshots.forEach { snap ->
                    item(key = "peer:${snap.peerId}") {
                        val via = status.via(snap.peerId)
                        val viaLabel = when (via) {
                            SyncEngine.Via.Lan -> "Wi-Fi"
                            SyncEngine.Via.Direct -> "Wi-Fi Direct"
                            SyncEngine.Via.Internet -> "Internet"
                            SyncEngine.Via.Offline -> "Offline"
                        }
                        val updated = DateUtils.getRelativeTimeSpanString(
                            snap.updatedAt,
                            System.currentTimeMillis(),
                            DateUtils.MINUTE_IN_MILLIS,
                            DateUtils.FORMAT_ABBREV_RELATIVE,
                        ).toString()
                        OneUiGroup(Modifier.padding(top = 8.dp)) {
                            OneUiRow(
                                title = snap.peerName,
                                summary = "$viaLabel · Updated $updated",
                                leading = {
                                    StatusDot(if (via == SyncEngine.Via.Offline) c.textSecondary else c.success)
                                },
                                trailing = {
                                    OneUiTextAction("Refresh") {
                                        ConnectedDevices.requestAll(ctx, force = true)
                                    }
                                },
                            )
                            snap.self?.let { self ->
                                GroupDivider()
                                BatteryEntryRow(self, labelOverride = kindLabel(self.kind))
                            }
                            snap.peripherals.forEach { p ->
                                GroupDivider()
                                BatteryEntryRow(p)
                            }
                        }
                    }
                }
            }

            sectionHeader("This device")
            item(key = "this-device") {
                val snap = localSnap
                OneUiGroup {
                    OneUiRow(
                        title = "Share this device's batteries",
                        summary = when {
                            !sharing -> "Off · your other devices can't see this device's batteries"
                            ConnectedDevices.hasRecentExternalPush -> "On · enhanced with BentoBar"
                            !ConnectedDevices.hasBluetoothPermission(ctx) -> "On · grant Nearby devices in Settings to also read Bluetooth accessories"
                            else -> "On · sharing with your paired devices"
                        },
                        summaryColor = if (sharing && ConnectedDevices.hasRecentExternalPush) c.primary else c.textSecondary,
                        onClick = onOpenSettings,
                    )
                    if (snap != null) {
                        snap.self?.let { self ->
                            GroupDivider()
                            BatteryEntryRow(self, labelOverride = self.name)
                        }
                        snap.peripherals.forEach { p ->
                            GroupDivider()
                            BatteryEntryRow(p)
                        }
                    }
                }
            }
        }

        footnote(
            "Battery levels travel directly over your Wi-Fi, Wi-Fi Direct, or Firebase when apart, " +
                "end-to-end encrypted with your pairing code. Companion apps such as BentoBar automatically " +
                "read these batteries and contribute Buds and Galaxy Watch levels.",
            key = "connected-devices-footer",
        )
    }
}

@Composable
private fun BatteryEntryRow(
    entry: ConnectedDevicesProtocol.Entry,
    labelOverride: String? = null,
) {
    val detail = buildString {
        if (entry.charging) {
            append(
                when (entry.speed) {
                    2 -> "Super fast charging"
                    1 -> "Fast charging"
                    else -> "Charging"
                },
            )
        } else {
            append(kindLabel(entry.kind))
        }
        entry.ears?.let { (l, r) ->
            val parts = buildList {
                if (l in 0..100) add("L $l%")
                if (r in 0..100) add("R $r%")
            }
            if (parts.isNotEmpty()) append(" · ").append(parts.joinToString("  "))
        }
        if (entry.kind != ConnectedDevicesProtocol.Kind.Case) {
            entry.casePercent?.takeIf { it in 0..100 }?.let { cp ->
                append(" · Case $cp%")
                if (entry.caseCharging) append(" ⚡")
            }
        }
    }
    val c = OneUi.colors
    val pct = entry.percent.coerceIn(0, 100)
    val fill = when {
        entry.charging -> c.success
        pct <= 15 -> c.error
        pct <= 20 -> c.warning
        else -> c.success
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 14.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                labelOverride ?: entry.name,
                style = MaterialTheme.typography.titleMedium,
                color = c.text,
            )
            Text(
                "$pct%",
                style = MaterialTheme.typography.titleMedium,
                color = fill,
            )
        }
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(c.divider),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(pct / 100f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(999.dp))
                    .background(fill),
            )
        }
        if (detail.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = c.textSecondary)
        }
    }
}

private fun kindLabel(kind: ConnectedDevicesProtocol.Kind): String = when (kind) {
    ConnectedDevicesProtocol.Kind.Phone -> "Phone"
    ConnectedDevicesProtocol.Kind.Tablet -> "Tablet"
    ConnectedDevicesProtocol.Kind.Pc -> "PC"
    ConnectedDevicesProtocol.Kind.Earbuds -> "Earbuds"
    ConnectedDevicesProtocol.Kind.Headphones -> "Headphones"
    ConnectedDevicesProtocol.Kind.Case -> "Charging case"
    ConnectedDevicesProtocol.Kind.Watch -> "Watch"
    ConnectedDevicesProtocol.Kind.Mouse -> "Mouse"
    ConnectedDevicesProtocol.Kind.Keyboard -> "Keyboard"
    ConnectedDevicesProtocol.Kind.Stylus -> "Stylus"
    ConnectedDevicesProtocol.Kind.Controller -> "Controller"
    ConnectedDevicesProtocol.Kind.Other -> "Accessory"
}

/** Connected devices settings: sharing toggle and optional Nearby devices permission. */
@Composable
internal fun ConnectedDevicesSettingsScreen(tick: Int, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    var share by remember { mutableStateOf(SyncPrefs.connectedDevicesShare(ctx)) }
    var btTick by remember { mutableStateOf(0) }
    val hasBt = remember(tick, btTick) { ConnectedDevices.hasBluetoothPermission(ctx) }
    val btLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        btTick++
        if (it) ConnectedDevices.requestAll(ctx, force = true)
    }

    OneUiScreen(
        title = Service.ConnectedDevices.title,
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { Text("Settings", style = MaterialTheme.typography.bodyMedium, color = c.textSecondary) },
    ) {
        sectionHeader("Share this device")
        item(key = "share") {
            OneUiGroup {
                OneUiRow(
                    title = "Share this device's batteries",
                    summary = if (share) {
                        "On · your paired devices can see this device's battery and connected accessories"
                    } else {
                        "Off · this device won't send its battery, but still sees other devices"
                    },
                    trailing = { OneUiSwitch(share) },
                    onClick = {
                        share = !share
                        SyncPrefs.setConnectedDevicesShare(ctx, share)
                        ConnectedDevices.onSharingChanged(ctx, share)
                    },
                )
                GroupDivider()
                OneUiRow(
                    title = "Nearby devices",
                    summary = if (hasBt) {
                        "Granted · Bluetooth accessories are read even without BentoBar"
                    } else {
                        "Optional · lets this app read Bluetooth accessories directly"
                    },
                    summaryColor = if (hasBt) c.textSecondary else c.primary,
                    onClick = {
                        if (hasBt) {
                            runCatching {
                                ctx.startActivity(
                                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${ctx.packageName}".toUri()),
                                )
                            }
                        } else {
                            btLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                        }
                    },
                    trailing = {
                        if (!hasBt) {
                            OneUiTextAction("Grant") {
                                btLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                            }
                        }
                    },
                )
            }
        }
        footnote(
            "Works automatically with BentoBar's Device batteries widget and status bar item.",
            key = "connected-devices-settings-footer",
        )
    }
}
