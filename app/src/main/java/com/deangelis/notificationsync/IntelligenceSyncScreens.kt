package com.deangelis.notificationsync

import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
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

@Composable
internal fun IntelligenceSyncScreen(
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
    val syncState by IntelligenceSync.state.collectAsState()
    val siInstalled = remember(tick) { IntelligenceSync.isSystemIntelligenceInstalled(ctx) }
    var permGranted by remember(tick) { mutableStateOf(IntelligenceSync.hasSystemPermission(ctx)) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permGranted = granted || IntelligenceSync.hasSystemPermission(ctx)
    }

    OneUiScreen(
        title = Service.Intelligence.title,
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { LinkSubtitle(link) },
        actions = listOf(OneUiAction(R.drawable.ic_settings, "Settings", onOpenSettings)),
    ) {
        serviceIntro(Service.Intelligence)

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
            sectionHeader("System Intelligence")
            item(key = "si-status") {
                OneUiGroup {
                    OneUiRow(
                        title = "System Intelligence app",
                        summary = when {
                            !siInstalled -> "Not installed on this device"
                            !permGranted -> "Tap Allow to grant Access indexed files permission"
                            syncState.lastError.isNotBlank() -> syncState.lastError
                            syncState.lastSummary.isNotBlank() -> syncState.lastSummary
                            else -> "Ready to sync people, scanned index & overnight embeddings"
                        },
                        summaryColor = when {
                            !siInstalled || !permGranted || syncState.lastError.isNotBlank() -> c.warning
                            else -> c.primary
                        },
                        leading = {
                            StatusDot(
                                when {
                                    !siInstalled || !permGranted || syncState.lastError.isNotBlank() -> c.warning
                                    else -> c.success
                                },
                            )
                        },
                        trailing = {
                            when {
                                !siInstalled -> Unit
                                !permGranted -> OneUiTextAction("Allow") {
                                    permLauncher.launch(IntelligenceSync.SI_PERMISSION)
                                }
                                syncState.lastError.contains("Privacy", ignoreCase = true) -> {
                                    OneUiTextAction("Open SI") {
                                        IntelligenceSync.openSystemIntelligence(ctx)
                                    }
                                }
                                !status.paused -> OneUiTextAction(if (syncState.isSyncing) "Syncing…" else "Sync now") {
                                    if (!syncState.isSyncing) IntelligenceSync.syncNow(ctx)
                                }
                            }
                        },
                    )
                    if (siInstalled && permGranted && syncState.lastSyncAtMs > 0L) {
                        GroupDivider(start = 20.dp)
                        val relTime = DateUtils.getRelativeTimeSpanString(
                            syncState.lastSyncAtMs,
                            System.currentTimeMillis(),
                            DateUtils.MINUTE_IN_MILLIS,
                        ).toString()
                        OneUiRow(
                            title = "Last synced",
                            summary = if (syncState.lastPeerName.isNotBlank()) {
                                "$relTime · ${syncState.lastPeerName}"
                            } else {
                                relTime
                            },
                        )
                    }
                }
            }

            if (siInstalled && permGranted) {
                sectionHeader("Nighttime Pair compute")
                item(key = "si-pair-compute") {
                    val chargingPeers = syncState.peerCapabilities.values.filter { it.charging && it.siReady }
                    val pairSummary = when {
                        syncState.isOffloading -> syncState.lastOffloadSummary.ifBlank { "Offloading raw items to charging peer…" }
                        syncState.isServingPeerCompute -> syncState.lastOffloadSummary.ifBlank { "Analyzing items for paired device…" }
                        syncState.lastOffloadSummary.isNotBlank() -> syncState.lastOffloadSummary
                        chargingPeers.isNotEmpty() ->
                            "${chargingPeers.joinToString(", ") { it.peerName }} charging & ready on local Wi-Fi"
                        else -> "When one device is unplugged at night and a paired device is charging, raw items are analyzed by the charging peer and returned automatically"
                    }
                    OneUiGroup {
                        OneUiRow(
                            title = "Distributed peer analysis",
                            summary = pairSummary,
                            summaryColor = if (syncState.isOffloading || syncState.isServingPeerCompute || chargingPeers.isNotEmpty()) c.primary else c.textSecondary,
                            leading = {
                                StatusDot(
                                    when {
                                        syncState.isOffloading || syncState.isServingPeerCompute -> c.primary
                                        chargingPeers.isNotEmpty() -> c.success
                                        else -> c.textSecondary
                                    },
                                )
                            },
                            trailing = {
                                if (!status.paused) {
                                    OneUiTextAction(if (syncState.isOffloading) "Working…" else "Offload now") {
                                        if (!syncState.isOffloading) IntelligenceSync.offloadNow(ctx)
                                    }
                                }
                            },
                        )
                        if (syncState.peerCapabilities.isNotEmpty()) {
                            syncState.peerCapabilities.values.forEach { cap ->
                                GroupDivider(start = 20.dp)
                                val viaLabel = when (status.via(cap.peerId)) {
                                    SyncEngine.Via.Lan -> "Wi-Fi"
                                    SyncEngine.Via.Direct -> "Wi-Fi Direct"
                                    SyncEngine.Via.Internet -> "Internet"
                                    SyncEngine.Via.Offline -> "Offline"
                                }
                                val powerLabel = if (cap.charging) "Charging (${cap.batteryPct}%)" else "Battery (${cap.batteryPct}%)"
                                val llmLabel = if (cap.localLlmReady) " · Local LLM" else ""
                                OneUiRow(
                                    title = cap.peerName,
                                    summary = "$powerLabel · $viaLabel$llmLabel",
                                    leading = { StatusDot(if (cap.charging && cap.siReady) c.success else c.textSecondary) },
                                )
                            }
                        }
                    }
                }
            }

            if (siInstalled) {
                sectionHeader("Quick actions")
                item(key = "si-actions") {
                    OneUiGroup {
                        OneUiRow(
                            title = "Open System Intelligence",
                            summary = "Approve Better Ecosystem Services in Privacy → Keep index private",
                            onClick = { IntelligenceSync.openSystemIntelligence(ctx) },
                        )
                    }
                }
            }
        }

        footnote(
            "Overnight scanned data syncs end-to-end encrypted with your BES pairing key. Raw Pair compute offloading runs strictly over local Wi-Fi or Wi-Fi Direct, processes in RAM without storing peer photos on the worker device, and sends back only the finished analysis.",
            key = "intel-footer",
        )
    }
}

@Composable
internal fun IntelligenceSyncSettingsScreen(
    tick: Int,
    onBack: () -> Unit,
) {
    val ctx = LocalContext.current
    var autoSync by remember(tick) { mutableStateOf(SyncPrefs.intelligenceSync(ctx)) }
    var nightIndex by remember(tick) { mutableStateOf(SyncPrefs.intelligenceNightIndexSync(ctx)) }
    var peerCompute by remember(tick) { mutableStateOf(SyncPrefs.intelligencePeerCompute(ctx)) }

    OneUiScreen(
        title = Service.Intelligence.title,
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
    ) {
        sectionHeader("Sync behavior")
        item(key = "intel-settings") {
            OneUiGroup {
                OneUiRow(
                    title = "Auto-sync people & embeddings",
                    summary = "Exchange people, relationships, hidden faces & 512-dim face centroids automatically",
                    onClick = {
                        autoSync = !autoSync
                        SyncPrefs.setIntelligenceSync(ctx, autoSync)
                    },
                    trailing = { OneUiSwitch(autoSync) },
                )
                GroupDivider(start = 20.dp)
                OneUiRow(
                    title = "Nighttime scanned data sync",
                    summary = "Sync scanned items, descriptions, NPU embeddings & proposals across paired devices overnight",
                    onClick = {
                        nightIndex = !nightIndex
                        SyncPrefs.setIntelligenceNightIndexSync(ctx, nightIndex)
                    },
                    trailing = { OneUiSwitch(nightIndex) },
                )
                GroupDivider(start = 20.dp)
                OneUiRow(
                    title = "Pair compute offload",
                    summary = "If this device isn't charging at night, send raw items over local Wi-Fi to a charging paired device for analysis and receive the results back (and vice versa)",
                    onClick = {
                        peerCompute = !peerCompute
                        SyncPrefs.setIntelligencePeerCompute(ctx, peerCompute)
                    },
                    trailing = { OneUiSwitch(peerCompute) },
                )
            }
        }
        footnote(
            "Requires Better Ecosystem Services to be approved inside System Intelligence → Privacy on each device.",
            key = "intel-settings-footer",
        )
    }
}
