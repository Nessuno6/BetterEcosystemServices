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
                            else -> "Ready to sync people, relationships, hidden faces & embeddings"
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
            "Only your People identity graph (names, relationships, hidden flags, and 512-dim ArcFace centroids) is synced — never raw photos. Everything travels end-to-end encrypted with your BES pairing key.",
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

    OneUiScreen(
        title = Service.Intelligence.title,
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
    ) {
        sectionHeader("Sync behavior")
        item(key = "intel-settings") {
            OneUiGroup {
                OneUiRow(
                    title = "Auto-sync when devices connect",
                    summary = "Exchange people, relationships, hidden faces & face embeddings automatically over your encrypted link",
                    onClick = {
                        autoSync = !autoSync
                        SyncPrefs.setIntelligenceSync(ctx, autoSync)
                    },
                    trailing = { OneUiSwitch(autoSync) },
                )
            }
        }
        footnote(
            "Requires Better Ecosystem Services to be approved inside System Intelligence → Privacy on each device.",
            key = "intel-settings-footer",
        )
    }
}
