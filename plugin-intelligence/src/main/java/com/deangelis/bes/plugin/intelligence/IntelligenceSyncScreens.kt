package com.deangelis.bes.plugin.intelligence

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
import com.deangelis.bes.plugin.api.BesCoreClient
import com.deangelis.bes.plugin.api.BesPluginContract
import com.deangelis.bes.plugin.api.PeerVia
import com.deangelis.bes.ui.PluginLinkSubtitle
import com.deangelis.bes.ui.R as UiR
import com.deangelis.bes.ui.pluginServiceIntro
import com.deangelis.bes.ui.rememberPluginLinkStatus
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
    val link = rememberPluginLinkStatus()
    val core by BesCoreClient.state.collectAsState()
    val syncState by IntelligenceSync.state.collectAsState()
    val mcSyncState by CollectionSync.state.collectAsState()
    val siInstalled = remember(tick) { IntelligenceSync.isSystemIntelligenceInstalled(ctx) }
    val mcInstalled = remember(tick) { CollectionSync.isMyCollectionInstalled(ctx) }
    var permGranted by remember(tick) { mutableStateOf(IntelligenceSync.hasSystemPermission(ctx)) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permGranted = granted || IntelligenceSync.hasSystemPermission(ctx)
    }

    OneUiScreen(
        title = BesPluginContract.Plugin.Intelligence.displayName,
        navigationIcon = UiR.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { PluginLinkSubtitle(link) },
        actions = listOf(OneUiAction(UiR.drawable.ic_settings, "Settings", onOpenSettings)),
    ) {
        pluginServiceIntro(
            key = "intelligence",
            icon = UiR.drawable.ic_devices,
            about = "Sync System Intelligence people, embeddings, and nighttime index across your devices, " +
                "and offload on-demand screenshot analysis to a charging paired device over Wi-Fi or 5G.",
        )

        if (!core.paired) {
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
                                if (!siInstalled || !permGranted || syncState.lastError.isNotBlank()) c.warning else c.success,
                            )
                        },
                        trailing = {
                            when {
                                !siInstalled -> Unit
                                !permGranted -> OneUiTextAction("Allow") {
                                    permLauncher.launch(IntelligenceSync.SI_PERMISSION)
                                }
                                syncState.lastError.contains("Privacy", ignoreCase = true) -> {
                                    OneUiTextAction("Open SI") { IntelligenceSync.openSystemIntelligence(ctx) }
                                }
                                !core.paused -> OneUiTextAction(if (syncState.isSyncing) "Syncing…" else "Sync now") {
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
                            summary = if (syncState.lastPeerName.isNotBlank()) "$relTime · ${syncState.lastPeerName}" else relTime,
                        )
                    }
                }
            }

            if (siInstalled && permGranted) {
                sectionHeader("Pair compute offload")
                item(key = "si-pair-compute") {
                    val reachableChargingPeers = syncState.peerCapabilities.values.filter {
                        it.charging && it.siReady && core.via(it.peerId) != PeerVia.Offline
                    }
                    val pairSummary = when {
                        syncState.isOffloading -> syncState.lastOffloadSummary.ifBlank { "Offloading analysis to charging peer…" }
                        syncState.isServingPeerCompute -> syncState.lastOffloadSummary.ifBlank { "Analyzing items for paired device…" }
                        syncState.lastOffloadSummary.isNotBlank() -> syncState.lastOffloadSummary
                        reachableChargingPeers.isNotEmpty() -> {
                            val names = reachableChargingPeers.joinToString(", ") { cap ->
                                val via = when (core.via(cap.peerId)) {
                                    PeerVia.Lan -> "Wi-Fi"
                                    PeerVia.Direct -> "Wi-Fi Direct"
                                    PeerVia.Internet -> "5G / Internet"
                                    PeerVia.Offline -> "Offline"
                                }
                                "${cap.peerName} ($via)"
                            }
                            "$names charging & ready for on-demand & nighttime offload"
                        }
                        else -> "Offload My Collection screenshot analysis on demand over Wi-Fi or 5G, and batch nighttime indexing over local Wi-Fi, to any charging paired device"
                    }
                    OneUiGroup {
                        OneUiRow(
                            title = "On-demand & nighttime offload",
                            summary = pairSummary,
                            summaryColor = if (syncState.isOffloading || syncState.isServingPeerCompute || reachableChargingPeers.isNotEmpty()) c.primary else c.textSecondary,
                            leading = {
                                StatusDot(
                                    when {
                                        syncState.isOffloading || syncState.isServingPeerCompute -> c.primary
                                        reachableChargingPeers.isNotEmpty() -> c.success
                                        else -> c.textSecondary
                                    },
                                )
                            },
                            trailing = {
                                if (!core.paused) {
                                    OneUiTextAction(if (syncState.isOffloading) "Working…" else "Offload now") {
                                        if (!syncState.isOffloading) IntelligenceSync.offloadNow(ctx)
                                    }
                                }
                            },
                        )
                        if (syncState.totalOnDemandOffloads > 0 || syncState.totalAnalyzedForPeers > 0) {
                            GroupDivider(start = 20.dp)
                            OneUiRow(
                                title = "Offload activity",
                                summary = buildString {
                                    if (syncState.totalOnDemandOffloads > 0) append("${syncState.totalOnDemandOffloads} on-demand offloaded")
                                    if (syncState.totalOnDemandOffloads > 0 && syncState.totalAnalyzedForPeers > 0) append(" · ")
                                    if (syncState.totalAnalyzedForPeers > 0) append("${syncState.totalAnalyzedForPeers} analyzed for peers")
                                },
                            )
                        }
                        if (syncState.peerCapabilities.isNotEmpty()) {
                            syncState.peerCapabilities.values.forEach { cap ->
                                GroupDivider(start = 20.dp)
                                val viaLabel = when (core.via(cap.peerId)) {
                                    PeerVia.Lan -> "Wi-Fi"
                                    PeerVia.Direct -> "Wi-Fi Direct"
                                    PeerVia.Internet -> "5G / Internet"
                                    PeerVia.Offline -> "Offline"
                                }
                                val powerLabel = if (cap.charging) "Charging (${cap.batteryPct}%)" else "Battery (${cap.batteryPct}%)"
                                val llmLabel = if (cap.localLlmReady) " · Local LLM" else ""
                                OneUiRow(
                                    title = cap.peerName,
                                    summary = "$powerLabel · $viaLabel$llmLabel",
                                    leading = {
                                        StatusDot(
                                            if (cap.charging && cap.siReady && core.via(cap.peerId) != PeerVia.Offline) c.success else c.textSecondary,
                                        )
                                    },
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
                            summary = "Approve BES · Intelligence sync in Privacy → Keep index private",
                            onClick = { IntelligenceSync.openSystemIntelligence(ctx) },
                        )
                    }
                }
            }

            sectionHeader("My Collection")
            item(key = "mc-sync") {
                OneUiGroup {
                    OneUiRow(
                        title = "My Collection sync",
                        summary = when {
                            !mcInstalled -> "My Collection is not installed on this device"
                            mcSyncState.lastError.isNotBlank() -> mcSyncState.lastError
                            mcSyncState.isSyncing -> "Syncing saved items & attachments…"
                            mcSyncState.lastSummary.isNotBlank() -> mcSyncState.lastSummary
                            else -> "Auto-syncs every saved screenshot, note, voice memo, link & collection across paired devices"
                        },
                        summaryColor = when {
                            !mcInstalled || mcSyncState.lastError.isNotBlank() -> c.warning
                            else -> c.primary
                        },
                        leading = {
                            StatusDot(
                                if (!mcInstalled || mcSyncState.lastError.isNotBlank()) c.warning else c.success,
                            )
                        },
                        trailing = {
                            if (mcInstalled && !core.paused) {
                                OneUiTextAction(if (mcSyncState.isSyncing) "Syncing…" else "Sync now") {
                                    if (!mcSyncState.isSyncing) CollectionSync.syncNow(ctx)
                                }
                            }
                        },
                        onClick = if (mcInstalled) ({ CollectionSync.openMyCollection(ctx) }) else null,
                    )
                    if (mcInstalled && mcSyncState.lastSyncAtMs > 0L) {
                        GroupDivider(start = 20.dp)
                        val relTime = DateUtils.getRelativeTimeSpanString(
                            mcSyncState.lastSyncAtMs,
                            System.currentTimeMillis(),
                            DateUtils.MINUTE_IN_MILLIS,
                        ).toString()
                        OneUiRow(
                            title = "Last collection sync",
                            summary = if (mcSyncState.lastPeerName.isNotBlank()) "$relTime · ${mcSyncState.lastPeerName}" else relTime,
                        )
                    }
                }
            }
        }

        footnote(
            "All Intelligence sync traffic is end-to-end encrypted with your BES pairing key. " +
                "On-demand screenshot offload sends only lightweight OCR text over Wi-Fi or 5G to a charging paired device, " +
                "processes purely in RAM without saving peer items, and returns the finished analysis.",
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
    var autoSync by remember(tick) { mutableStateOf(IntelligencePrefs.autoSync(ctx)) }
    var nightIndex by remember(tick) { mutableStateOf(IntelligencePrefs.nightIndexSync(ctx)) }
    var peerCompute by remember(tick) { mutableStateOf(IntelligencePrefs.peerCompute(ctx)) }
    var collectionSync by remember(tick) { mutableStateOf(IntelligencePrefs.collectionSync(ctx)) }

    OneUiScreen(
        title = BesPluginContract.Plugin.Intelligence.displayName,
        navigationIcon = UiR.drawable.ic_back,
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
                        IntelligencePrefs.setAutoSync(ctx, autoSync)
                    },
                    trailing = { OneUiSwitch(autoSync) },
                )
                GroupDivider(start = 20.dp)
                OneUiRow(
                    title = "Nighttime scanned data sync",
                    summary = "Sync scanned items, descriptions, NPU embeddings & proposals across paired devices overnight",
                    onClick = {
                        nightIndex = !nightIndex
                        IntelligencePrefs.setNightIndexSync(ctx, nightIndex)
                    },
                    trailing = { OneUiSwitch(nightIndex) },
                )
                GroupDivider(start = 20.dp)
                OneUiRow(
                    title = "Pair compute offload",
                    summary = "Allow this device (when charging) to analyze on-demand screenshots over Wi-Fi/5G and overnight batches over Wi-Fi for paired devices",
                    onClick = {
                        peerCompute = !peerCompute
                        IntelligencePrefs.setPeerCompute(ctx, peerCompute)
                    },
                    trailing = { OneUiSwitch(peerCompute) },
                )
                GroupDivider(start = 20.dp)
                OneUiRow(
                    title = "Sync My Collection items",
                    summary = "Automatically sync every saved screenshot, note, voice memo, link, attachment, and deletion across paired devices",
                    onClick = {
                        collectionSync = !collectionSync
                        IntelligencePrefs.setCollectionSync(ctx, collectionSync)
                    },
                    trailing = { OneUiSwitch(collectionSync) },
                )
            }
        }
        footnote(
            "Requires BES · Intelligence sync to be approved inside System Intelligence → Privacy on each device.",
            key = "intel-settings-footer",
        )
    }
}
