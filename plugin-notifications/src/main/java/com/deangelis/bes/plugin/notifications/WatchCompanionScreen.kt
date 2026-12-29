package com.deangelis.bes.plugin.notifications

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.deangelis.bes.plugin.notifications.wear.WatchAppStatus
import com.deangelis.bes.plugin.notifications.wear.WatchEntry
import com.deangelis.bes.plugin.notifications.wear.WatchInstaller
import com.deangelis.bes.plugin.notifications.wear.WatchPairingState
import com.deangelis.bes.plugin.notifications.wear.WatchUpdateState
import com.deangelis.bes.ui.R as UiR
import com.deangelis.notificationsync.ui.GroupDivider
import com.deangelis.notificationsync.ui.OneUiButton
import com.deangelis.notificationsync.ui.OneUiGroup
import com.deangelis.notificationsync.ui.OneUiRow
import com.deangelis.notificationsync.ui.OneUiScreen
import com.deangelis.notificationsync.ui.OneUiSwitchRow
import com.deangelis.notificationsync.ui.OneUiTextField
import com.deangelis.notificationsync.ui.StatusDot
import com.deangelis.notificationsync.ui.footnote
import com.deangelis.notificationsync.ui.sectionHeader
import com.deangelis.notificationsync.ui.theme.OneUi

@Composable
fun WatchCompanionScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    var wearSync by remember { mutableStateOf(NotifPrefs.wearCompanion(ctx)) }
    val bundled = remember(ctx) { WatchInstaller.available(ctx) }
    val watches by WatchInstaller.watches.collectAsState()
    val updateState by WatchInstaller.update.collectAsState()
    val pairingState by WatchInstaller.pairing.collectAsState()
    var pairingNodeId by rememberSaveable { mutableStateOf<String?>(null) }
    var pairingCode by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(Unit) {
        WatchInstaller.refresh(ctx)
    }
    DisposableEffect(Unit) {
        onDispose { WatchInstaller.stopPairing() }
    }

    OneUiScreen(
        title = "Galaxy Watch",
        navigationIcon = UiR.drawable.ic_back,
        onNavigate = {
            WatchInstaller.resetPairing()
            onBack()
        },
        subtitle = {
            Text(
                "Now Bar icons & playback controls",
                style = MaterialTheme.typography.bodyMedium,
                color = c.textSecondary,
            )
        },
    ) {
        sectionHeader("Watch Now Bar")
        item(key = "wear-toggle") {
            OneUiGroup {
                OneUiSwitchRow(
                    title = "Bridge to Watch companion",
                    summary = "Show the synced app's icon (like YouTube) and media controls in the Watch Now Bar",
                    checked = wearSync,
                    onCheckedChange = { on ->
                        wearSync = on
                        NotifPrefs.setWearCompanion(ctx, on)
                        Mirror.republishOngoingToWatch(ctx)
                    },
                )
            }
        }
        footnote(
            "When installed on your Wear OS watch, synced media and ongoing notifications appear in the Watch Now Bar " +
                "with the source app's icon instead of BES · Notification sync.",
            key = "wear-intro-footer",
        )

        val activePairNode = pairingNodeId
        if (activePairNode != null) {
            sectionHeader("Wireless debugging install")
            item(key = "pair-flow") {
                OneUiGroup {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            "On your watch, open Settings → Developer options → Wireless debugging → Pair new device (same Wi-Fi network).",
                            style = MaterialTheme.typography.bodyMedium,
                            color = c.textSecondary,
                        )
                        when (val ps = pairingState) {
                            WatchPairingState.Idle,
                            WatchPairingState.Searching -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = c.primary)
                                    Text("Searching for watch on Wi-Fi…", style = MaterialTheme.typography.bodyMedium, color = c.text)
                                }
                            }
                            is WatchPairingState.Found -> {
                                Text(
                                    "Watch found (${ps.host}). Enter the 6-digit pairing code:",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = c.text,
                                )
                                OneUiTextField(
                                    value = pairingCode,
                                    onValueChange = { pairingCode = it.filter(Char::isDigit).take(6) },
                                    placeholder = "6-digit pairing code",
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                )
                                OneUiButton(
                                    text = "Pair & Install",
                                    enabled = pairingCode.length == 6,
                                    onClick = { WatchInstaller.pairAndInstall(ctx, activePairNode, pairingCode) },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            WatchPairingState.Pairing -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = c.primary)
                                    Text("Pairing with watch…", style = MaterialTheme.typography.bodyMedium, color = c.text)
                                }
                            }
                            WatchPairingState.Installing -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = c.primary)
                                    Text("Installing BES Sync on watch…", style = MaterialTheme.typography.bodyMedium, color = c.text)
                                }
                            }
                            WatchPairingState.Installed -> {
                                Text(
                                    "Installed on your watch! Synced media and ongoing items will now show their app icon in the Watch Now Bar.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = c.success,
                                )
                                OneUiButton(
                                    text = "Done",
                                    onClick = {
                                        pairingNodeId = null
                                        pairingCode = ""
                                        WatchInstaller.resetPairing()
                                        Mirror.republishOngoingToWatch(ctx)
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            is WatchPairingState.Failed -> {
                                Text(
                                    "Install failed: ${ps.reason}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = c.error,
                                )
                                OneUiButton(
                                    text = "Try again",
                                    onClick = {
                                        pairingCode = ""
                                        WatchInstaller.startPairing(ctx)
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                        OneUiButton(
                            text = "Back",
                            filled = false,
                            onClick = {
                                WatchInstaller.resetPairing()
                                pairingNodeId = null
                                pairingCode = ""
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        } else {
            sectionHeader("Paired watches")
            item(key = "watches-list") {
                OneUiGroup {
                    if (!bundled) {
                        OneUiRow(
                            title = "Watch APK not bundled",
                            summary = "Rebuild with the :wear module enabled to install directly from this device",
                            summaryColor = c.warning,
                            leading = { StatusDot(c.warning) },
                        )
                    } else {
                        val list = watches
                        when {
                            list == null -> {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = c.primary)
                                    Text("Looking for paired Wear OS watches…", style = MaterialTheme.typography.bodyMedium, color = c.textSecondary)
                                }
                            }
                            list.isEmpty() -> {
                                OneUiRow(
                                    title = "No Wear OS watches connected",
                                    summary = "Make sure your Galaxy Watch is connected via Galaxy Wearable",
                                    leading = { StatusDot(c.textSecondary) },
                                )
                            }
                            else -> {
                                list.forEachIndexed { idx, watch ->
                                    if (idx > 0) GroupDivider()
                                    WatchEntryCard(
                                        watch = watch,
                                        updateState = updateState,
                                        onInstall = {
                                            pairingNodeId = watch.nodeId
                                            pairingCode = ""
                                            WatchInstaller.startPairing(ctx)
                                        },
                                        onUpdate = { WatchInstaller.sendUpdate(ctx, watch.nodeId) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            item(key = "refresh-btn") {
                Spacer(Modifier.height(12.dp))
                OneUiButton(
                    text = "Refresh watches",
                    filled = false,
                    onClick = { WatchInstaller.refresh(ctx) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            footnote(
                "First-time install uses Wireless debugging over Wi-Fi (no PC needed). Future updates transfer automatically over Bluetooth/Wi-Fi.",
                key = "wear-install-footer",
            )
        }
    }
}

@Composable
private fun WatchEntryCard(
    watch: WatchEntry,
    updateState: WatchUpdateState,
    onInstall: () -> Unit,
    onUpdate: () -> Unit,
) {
    val c = OneUi.colors
    val statusText = when {
        updateState is WatchUpdateState.Sending && updateState.nodeId == watch.nodeId -> "Sending update to watch…"
        updateState is WatchUpdateState.Sent && updateState.nodeId == watch.nodeId -> "Update sent — confirm on watch if prompted"
        updateState is WatchUpdateState.Failed && updateState.nodeId == watch.nodeId -> "Update failed: ${updateState.reason}"
        watch.status == WatchAppStatus.CHECKING -> "Checking companion app…"
        watch.status == WatchAppStatus.NOT_INSTALLED -> "Companion app not installed"
        watch.status == WatchAppStatus.UP_TO_DATE -> "Up to date${watch.versionName?.let { " (v$it)" }.orEmpty()}"
        else -> "Update available${watch.versionName?.let { " (installed v$it)" }.orEmpty()}"
    }
    val dotColor = when (watch.status) {
        WatchAppStatus.UP_TO_DATE -> c.success
        WatchAppStatus.UPDATE_AVAILABLE -> c.primary
        WatchAppStatus.NOT_INSTALLED -> c.warning
        WatchAppStatus.CHECKING -> c.textSecondary
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StatusDot(dotColor)
            Column(Modifier.weight(1f)) {
                Text(watch.name, style = OneUi.type.listPrimary, color = c.text)
                Text(
                    statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (watch.status == WatchAppStatus.UP_TO_DATE) c.success else c.textSecondary,
                )
            }
        }
        when (watch.status) {
            WatchAppStatus.NOT_INSTALLED -> {
                OneUiButton(
                    text = "Install on Watch",
                    onClick = onInstall,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            WatchAppStatus.UPDATE_AVAILABLE -> {
                OneUiButton(
                    text = "Update Watch App",
                    enabled = updateState !is WatchUpdateState.Sending,
                    onClick = onUpdate,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            else -> Unit
        }
    }
}
