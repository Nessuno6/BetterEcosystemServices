package com.deangelis.bes.plugin.notifications

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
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
import com.deangelis.notificationsync.ui.OneUiTextAction
import com.deangelis.notificationsync.ui.OneUiTextField
import com.deangelis.notificationsync.ui.StatusDot
import com.deangelis.notificationsync.ui.footnote
import com.deangelis.notificationsync.ui.sectionHeader
import com.deangelis.notificationsync.ui.theme.OneUi

private const val PERM_ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

private fun hasLocalNetworkPermission(ctx: Context): Boolean =
    Build.VERSION.SDK_INT < 37 ||
        ContextCompat.checkSelfPermission(ctx, PERM_ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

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
    var pairingWatchName by rememberSaveable { mutableStateOf("") }
    var pairingCode by rememberSaveable { mutableStateOf("") }
    var manualEntry by rememberSaveable { mutableStateOf(false) }
    var manualAddress by rememberSaveable { mutableStateOf("") }
    var localNetGranted by remember { mutableStateOf(hasLocalNetworkPermission(ctx)) }
    var pendingStartAfterPerm by remember { mutableStateOf(false) }

    val localNetLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        localNetGranted = granted || hasLocalNetworkPermission(ctx)
        if (localNetGranted && pendingStartAfterPerm && pairingNodeId != null) {
            pendingStartAfterPerm = false
            WatchInstaller.startPairing(ctx)
        } else {
            pendingStartAfterPerm = false
        }
    }

    LaunchedEffect(Unit) {
        WatchInstaller.refresh(ctx)
    }
    DisposableEffect(Unit) {
        onDispose { WatchInstaller.stopPairing() }
    }

    fun beginInstall(watch: WatchEntry) {
        pairingNodeId = watch.nodeId
        pairingWatchName = watch.name
        pairingCode = ""
        manualEntry = false
        manualAddress = ""
        localNetGranted = hasLocalNetworkPermission(ctx)
        if (localNetGranted) {
            WatchInstaller.startPairing(ctx)
        } else {
            pendingStartAfterPerm = true
            localNetLauncher.launch(PERM_ACCESS_LOCAL_NETWORK)
        }
    }

    OneUiScreen(
        title = "Galaxy Watch",
        navigationIcon = UiR.drawable.ic_back,
        onNavigate = {
            if (pairingNodeId != null) {
                WatchInstaller.resetPairing()
                pairingNodeId = null
                pairingCode = ""
                manualEntry = false
            } else {
                WatchInstaller.resetPairing()
                onBack()
            }
        },
        subtitle = {
            Text(
                if (pairingNodeId != null) pairingWatchName.ifBlank { "Wireless install" }
                else "Now Bar icons & playback controls",
                style = MaterialTheme.typography.bodyMedium,
                color = c.textSecondary,
            )
        },
    ) {
        val activePairNode = pairingNodeId
        if (activePairNode != null) {
            val showStepsFirst = localNetGranted && (pairingState is WatchPairingState.Idle || pairingState is WatchPairingState.Searching)
            if (showStepsFirst) {
                sectionHeader("Steps on your watch")
                item(key = "pair-steps") {
                    OneUiGroup {
                        StepRow(1, "Connect your watch to the same Wi-Fi network as this phone")
                        GroupDivider(start = 52.dp)
                        StepRow(2, "Open Settings → Developer options → Wireless debugging")
                        GroupDivider(start = 52.dp)
                        StepRow(3, "Tap Pair new device to show the 6-digit pairing code")
                    }
                }
            }

            sectionHeader("Connect to ${pairingWatchName.ifBlank { "watch" }}")
            item(key = "pair-flow") {
                OneUiGroup {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        if (!localNetGranted) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                StatusDot(c.warning)
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "Local network permission needed",
                                        style = OneUi.type.listPrimary,
                                        color = c.text,
                                    )
                                    Text(
                                        "Allow BES · Notification sync to find your watch on Wi-Fi without the system device picker.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = c.textSecondary,
                                    )
                                }
                            }
                            OneUiButton(
                                text = "Allow local network",
                                onClick = {
                                    pendingStartAfterPerm = true
                                    localNetLauncher.launch(PERM_ACCESS_LOCAL_NETWORK)
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else when (val ps = pairingState) {
                            WatchPairingState.Idle,
                            WatchPairingState.Searching -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(20.dp),
                                        strokeWidth = 2.2.dp,
                                        color = c.primary,
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            "Waiting for ${pairingWatchName.ifBlank { "watch" }}…",
                                            style = OneUi.type.listPrimary,
                                            color = c.text,
                                        )
                                        Text(
                                            "Tap Pair new device on your watch",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = c.textSecondary,
                                        )
                                    }
                                }
                                if (manualEntry) {
                                    ManualPairInputs(
                                        address = manualAddress,
                                        onAddressChange = { manualAddress = it },
                                        code = pairingCode,
                                        onCodeChange = { pairingCode = it.filter(Char::isDigit).take(6) },
                                        onSubmit = { host, port ->
                                            WatchInstaller.pairAndInstall(ctx, activePairNode, pairingCode, host, port)
                                        },
                                    )
                                } else {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                        OneUiTextAction("Enter IP & port manually") { manualEntry = true }
                                    }
                                }
                            }
                            is WatchPairingState.Found -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    StatusDot(c.success)
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            "${pairingWatchName.ifBlank { "Watch" }} ready to pair",
                                            style = OneUi.type.listPrimary,
                                            color = c.text,
                                        )
                                        Text(
                                            "${ps.host}:${ps.port}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = c.textSecondary,
                                        )
                                    }
                                }
                                OneUiTextField(
                                    value = pairingCode,
                                    onValueChange = { pairingCode = it.filter(Char::isDigit).take(6) },
                                    placeholder = "6-digit pairing code",
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Number,
                                        imeAction = ImeAction.Done,
                                    ),
                                    keyboardActions = KeyboardActions(
                                        onDone = {
                                            if (pairingCode.length == 6) {
                                                WatchInstaller.pairAndInstall(ctx, activePairNode, pairingCode)
                                            }
                                        },
                                    ),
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
                                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.2.dp, color = c.primary)
                                    Text("Pairing with ${pairingWatchName.ifBlank { "watch" }}…", style = OneUi.type.listPrimary, color = c.text)
                                }
                            }
                            WatchPairingState.Installing -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.2.dp, color = c.primary)
                                    Text("Installing BES Sync on watch…", style = OneUi.type.listPrimary, color = c.text)
                                }
                            }
                            WatchPairingState.Installed -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    StatusDot(c.success)
                                    Column(Modifier.weight(1f)) {
                                        Text("Installed on ${pairingWatchName.ifBlank { "watch" }}", style = OneUi.type.listPrimary, color = c.success)
                                        Text(
                                            "Synced media and ongoing items will now show their app icon in the Watch Now Bar.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = c.textSecondary,
                                        )
                                    }
                                }
                                OneUiButton(
                                    text = "Done",
                                    onClick = {
                                        pairingNodeId = null
                                        pairingCode = ""
                                        manualEntry = false
                                        WatchInstaller.resetPairing()
                                        Mirror.republishOngoingToWatch(ctx)
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            is WatchPairingState.Failed -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    StatusDot(c.error)
                                    Column(Modifier.weight(1f)) {
                                        Text("Install failed", style = OneUi.type.listPrimary, color = c.error)
                                        Text(ps.reason, style = MaterialTheme.typography.bodySmall, color = c.textSecondary)
                                    }
                                }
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
                    }
                }
            }
            item(key = "pair-back") {
                Spacer(Modifier.height(12.dp))
                OneUiButton(
                    text = "Cancel",
                    filled = false,
                    onClick = {
                        WatchInstaller.resetPairing()
                        pairingNodeId = null
                        pairingCode = ""
                        manualEntry = false
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            return@OneUiScreen
        }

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
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.2.dp, color = c.primary)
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
                                    onInstall = { beginInstall(watch) },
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

@Composable
private fun StepRow(number: Int, text: String) {
    val c = OneUi.colors
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(c.primary.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                number.toString(),
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = c.primary,
            )
        }
        Text(text, style = MaterialTheme.typography.bodyMedium, color = c.text)
    }
}

@Composable
private fun ManualPairInputs(
    address: String,
    onAddressChange: (String) -> Unit,
    code: String,
    onCodeChange: (String) -> Unit,
    onSubmit: (String, Int) -> Unit,
) {
    val parsed = remember(address) {
        val parts = address.trim().split(':')
        if (parts.size == 2) {
            val host = parts[0].trim()
            val port = parts[1].trim().toIntOrNull()
            if (host.isNotEmpty() && port != null && port in 1..65535) host to port else null
        } else {
            null
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OneUiTextField(
            value = address,
            onValueChange = onAddressChange,
            placeholder = "Watch IP:port (e.g. 192.168.1.50:37219)",
        )
        OneUiTextField(
            value = code,
            onValueChange = onCodeChange,
            placeholder = "6-digit pairing code",
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        OneUiButton(
            text = "Pair & Install",
            enabled = parsed != null && code.length == 6,
            onClick = { parsed?.let { (h, p) -> onSubmit(h, p) } },
            modifier = Modifier.fillMaxWidth(),
        )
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
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                painterResource(UiR.drawable.ic_connected_devices),
                contentDescription = null,
                tint = c.primary,
                modifier = Modifier.size(28.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(watch.name, style = OneUi.type.listPrimary, color = c.text)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    StatusDot(dotColor, size = 8.dp)
                    Text(
                        statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (watch.status == WatchAppStatus.UP_TO_DATE) c.success else c.textSecondary,
                    )
                }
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
