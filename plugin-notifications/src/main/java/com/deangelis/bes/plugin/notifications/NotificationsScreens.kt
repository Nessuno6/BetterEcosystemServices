package com.deangelis.bes.plugin.notifications

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import com.deangelis.bes.plugin.api.BesCoreClient
import com.deangelis.bes.plugin.api.RemotePeer
import com.deangelis.bes.ui.PluginLinkSubtitle
import com.deangelis.bes.ui.R as UiR
import com.deangelis.bes.ui.pluginServiceIntro
import com.deangelis.bes.ui.rememberPluginLinkStatus
import com.deangelis.notificationsync.ui.GroupDivider
import com.deangelis.notificationsync.ui.OneUiButton
import com.deangelis.notificationsync.ui.OneUiCheckboxRow
import com.deangelis.notificationsync.ui.OneUiDialog
import com.deangelis.notificationsync.ui.OneUiGroup
import com.deangelis.notificationsync.ui.OneUiIconButton
import com.deangelis.notificationsync.ui.OneUiRow
import com.deangelis.notificationsync.ui.OneUiScreen
import com.deangelis.notificationsync.ui.OneUiSearchField
import com.deangelis.notificationsync.ui.OneUiSegmented
import com.deangelis.notificationsync.ui.OneUiSwitch
import com.deangelis.notificationsync.ui.OneUiSwitchRow
import com.deangelis.notificationsync.ui.StatusDot
import com.deangelis.notificationsync.ui.footnote
import com.deangelis.notificationsync.ui.groupShape
import com.deangelis.notificationsync.ui.rememberTick
import com.deangelis.notificationsync.ui.sectionHeader
import com.deangelis.notificationsync.ui.theme.OneUi
import com.google.mlkit.genai.common.FeatureStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

@Composable
private fun Chevron() {
    Icon(painterResource(UiR.drawable.ic_chevron), null, tint = OneUi.colors.textSecondary, modifier = Modifier.size(20.dp))
}

private fun RemotePeer.iconRes(): Int = when {
    pc -> UiR.drawable.ic_pc
    tablet -> UiR.drawable.ic_tablet
    else -> UiR.drawable.ic_phone
}

@Composable
fun ShareRequestPrompt() {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val requests by NotifHub.pendingShareRequests.collectAsState()
    val (id, name) = requests.entries.firstOrNull()?.toPair() ?: return

    OneUiDialog(
        title = "Share your notifications?",
        confirmText = "Allow",
        dismissText = "Deny",
        onDismiss = { NotifHub.denyShare(ctx, id) },
        onConfirm = {
            Sharing.authenticate(ctx as Activity, "Allow $name to see your notifications") { ok ->
                if (ok) NotifHub.grantShare(ctx, id) else NotifHub.denyShare(ctx, id)
            }
        },
    ) {
        Text(
            "$name wants to see all notifications on this device, including apps you haven't chosen to sync. " +
                "This is meant for notification sharing.",
            style = MaterialTheme.typography.bodyMedium,
            color = c.text,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "While it's on, this device shows a notification that it's sharing, and you can stop it any time " +
                "in Notification sync settings. Allowing needs your fingerprint, face or screen lock.",
            style = MaterialTheme.typography.bodyMedium,
            color = c.textSecondary,
        )
    }
}

// ------------------------------------------------------------------ permissions

private enum class NotifPerm(val title: String, val summary: String) {
    Listener("Notification access", "Needed to read notifications on this device"),
    Post("Show notifications", "Needed to show notifications from your other device");

    fun fix(ctx: Context, request: (Array<String>) -> Unit) {
        when (this) {
            Listener -> ctx.startActivity(
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                    Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                    ComponentName(ctx, MirrorListenerService::class.java).flattenToString(),
                )
            )
            Post -> request(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        }
    }
}

private fun missingNotifPerms(ctx: Context): List<NotifPerm> {
    val nm = ctx.getSystemService(NotificationManager::class.java)
    return buildList {
        if (!nm.isNotificationListenerAccessGranted(ComponentName(ctx, MirrorListenerService::class.java))) add(NotifPerm.Listener)
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) add(NotifPerm.Post)
    }
}

// ------------------------------------------------------------------ main screen

@Composable
fun NotificationSyncScreen(
    tick: Int,
    onBack: () -> Unit,
    onOpenApps: () -> Unit,
    onOpenPersistent: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenWatch: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenGeneral: () -> Unit,
) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val core by BesCoreClient.state.collectAsState()
    val history by History.entries.collectAsState()

    var permTick by remember { mutableIntStateOf(0) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permTick++ }
    val missing = remember(tick, permTick) { missingNotifPerms(ctx) }
    var syncEnabled by remember { mutableStateOf(NotifPrefs.syncEnabled(ctx)) }
    val allowedCount = remember(tick) { NotifPrefs.allowed(ctx).size }
    val ongoingKinds = remember(tick) { NotifPrefs.ongoingKinds(ctx) }
    val connected = core.onlinePeers().size

    OneUiScreen(
        title = "Notification sync",
        navigationIcon = UiR.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { PluginLinkSubtitle(rememberPluginLinkStatus()) },
        actions = listOf(com.deangelis.notificationsync.ui.OneUiAction(UiR.drawable.ic_settings, "Settings", onClick = onOpenSettings)),
    ) {
        pluginServiceIntro(
            key = "notifications",
            icon = UiR.drawable.ic_notification_sync,
            about = "Mirror notifications, Samsung Now Bar timers, media controls, and inline AI-assisted replies across your paired devices.",
        )

        if (!core.paired) {
            item(key = "pair") {
                OneUiGroup(Modifier.padding(top = 16.dp)) {
                    OneUiRow(
                        title = "Pair your devices",
                        summary = "Set up pairing in Better Ecosystem Services → General",
                        summaryColor = c.primary,
                        leading = { StatusDot(c.warning) },
                        onClick = onOpenGeneral,
                        trailing = { Chevron() },
                    )
                }
            }
        }

        if (missing.isNotEmpty()) {
            sectionHeader("Finish setup")
            item(key = "setup") {
                OneUiGroup {
                    missing.forEachIndexed { i, p ->
                        if (i > 0) GroupDivider()
                        OneUiRow(
                            title = p.title,
                            summary = p.summary,
                            summaryColor = c.primary,
                            leading = { StatusDot(c.warning) },
                            onClick = { p.fix(ctx, permLauncher::launch) },
                        )
                    }
                }
            }
            if (NotifPerm.Listener in missing) {
                footnote("If the switch is greyed out: App info → ⋮ → Allow restricted settings, then try again.")
            }
        }

        sectionHeader("Sync")
        item(key = "sync") {
            OneUiGroup {
                OneUiRow(
                    title = "Apps to sync",
                    summary = when (allowedCount) {
                        0 -> "None selected — nothing will be sent"
                        1 -> "1 app selected"
                        else -> "$allowedCount apps selected"
                    },
                    summaryColor = if (allowedCount == 0) c.warning else c.primary,
                    onClick = onOpenApps,
                    trailing = { Chevron() },
                )
                GroupDivider()
                OneUiSwitchRow(
                    title = "Send notifications",
                    summary = "Share this device's notifications with your other device",
                    checked = syncEnabled,
                    onCheckedChange = {
                        syncEnabled = it
                        NotifPrefs.setSyncEnabled(ctx, it)
                        NotifHub.resync(ctx)
                    },
                )
                GroupDivider()
                OneUiRow(
                    title = "Persistent notifications",
                    summary = when (ongoingKinds.size) {
                        0 -> "Not sent"
                        OngoingKind.entries.size -> "All kinds sent"
                        else -> OngoingKind.entries.filter { it in ongoingKinds }.joinToString(", ") { it.title }
                    },
                    summaryColor = if (ongoingKinds.isEmpty()) c.textSecondary else c.primary,
                    onClick = onOpenPersistent,
                    trailing = { Chevron() },
                )
            }
        }

        sectionHeader("More")
        item(key = "more") {
            OneUiGroup {
                OneUiRow(
                    title = "Galaxy Watch companion",
                    summary = "Show synced app icons & media controls in Watch Now Bar",
                    leading = { Icon(painterResource(UiR.drawable.ic_connected_devices), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                    onClick = onOpenWatch,
                    trailing = { Chevron() },
                )
                GroupDivider()
                OneUiRow(
                    title = "History",
                    summary = when (history.size) {
                        0 -> "Received and sent notifications, saved on this device"
                        1 -> "1 notification in the last 30 days"
                        else -> "${history.size} notifications in the last 30 days"
                    },
                    leading = { Icon(painterResource(UiR.drawable.ic_history), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                    onClick = onOpenHistory,
                    trailing = { Chevron() },
                )
                GroupDivider()
                OneUiRow(
                    title = "Send test notification",
                    titleColor = c.primary,
                    enabled = connected > 0,
                    onClick = { NotifHub.sendTest(ctx) },
                    trailing = { Icon(painterResource(UiR.drawable.ic_send), null, tint = c.primary, modifier = Modifier.size(22.dp)) },
                )
            }
        }

        footnote(
            "Replies, media controls and notification sharing are in Settings above. " +
                "Pairing, devices and internet sync are managed in Better Ecosystem Services.",
            key = "footer",
        )
    }
}

// ------------------------------------------------------------------ settings screen

@Composable
fun NotificationSettingsScreen(
    tick: Int,
    onBack: () -> Unit,
    onOpenNotifAccess: () -> Unit,
    onOpenWatch: () -> Unit,
) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    var aiReplies by remember { mutableStateOf(NotifPrefs.aiReplies(ctx)) }
    var remoteVolume by remember { mutableStateOf(NotifPrefs.remoteVolume(ctx)) }
    var liveMedia by remember {
        mutableStateOf(
            NotifPrefs.liveMediaNotification(
                ctx,
                defaultValue = com.deangelis.bes.plugin.notifications.wear.WearBridge.isWatchCompanionReady(ctx),
            )
        )
    }
    val aiStatus by SmartReplies.status.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(tick) { SmartReplies.refreshStatus(ctx) }
    val core by BesCoreClient.state.collectAsState()
    val sharedWithIds by NotifHub.sharedWith.collectAsState()
    val activeShares by Sharing.active.collectAsState()
    val sharingWith = remember(sharedWithIds, core.peers) {
        sharedWithIds.map { id -> id to (core.peers[id]?.name ?: "Device") }
    }

    OneUiScreen(
        title = "Notification sync",
        navigationIcon = UiR.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { Text("Settings", style = MaterialTheme.typography.bodyMedium, color = c.textSecondary) },
    ) {
        sectionHeader("Replies")
        item(key = "replies") {
            OneUiGroup {
                val unsupported = aiStatus == FeatureStatus.UNAVAILABLE
                OneUiRow(
                    title = "AI reply suggestions",
                    summary = when (aiStatus) {
                        null -> "Checking this device…"
                        FeatureStatus.UNAVAILABLE -> "Not supported on this device"
                        FeatureStatus.DOWNLOADING -> "Downloading Gemini Nano…"
                        FeatureStatus.DOWNLOADABLE -> if (aiReplies) "Gemini Nano will download on first use" else "Needs a one-time Gemini Nano download"
                        else -> "Written on this device by Gemini Nano"
                    },
                    enabled = !unsupported && aiStatus != null,
                    leading = { Icon(painterResource(UiR.drawable.ic_sparkle), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                    onClick = {
                        aiReplies = !aiReplies
                        NotifPrefs.setAiReplies(ctx, aiReplies)
                        if (aiReplies && aiStatus == FeatureStatus.DOWNLOADABLE) scope.launch { SmartReplies.download(ctx) }
                    },
                    trailing = { OneUiSwitch(aiReplies && !unsupported) },
                )
            }
        }
        footnote(
            "Chats from your other device get a Reply button, and your reply is sent by the app over there. " +
                "With AI suggestions on, a Suggest button drafts replies privately on this device.",
            key = "replies-footer",
        )

        sectionHeader("Media")
        item(key = "media") {
            OneUiGroup {
                OneUiSwitchRow(
                    title = "Live Notification for media",
                    summary = "Show mirrored media with the app's icon instead of a MediaSession (removes the duplicate BES pill on Galaxy Watch)",
                    checked = liveMedia,
                    onCheckedChange = {
                        liveMedia = it
                        NotifPrefs.setLiveMediaNotification(ctx, it)
                        Mirror.republishOngoingToWatch(ctx)
                    },
                )
                GroupDivider()
                OneUiSwitchRow(
                    title = "Control the other device's volume",
                    summary = "Volume buttons here change the volume over there while its music or video is the active player",
                    checked = remoteVolume,
                    onCheckedChange = {
                        remoteVolume = it
                        NotifPrefs.setRemoteVolume(ctx, it)
                        MediaMirror.applyVolumeSetting(ctx)
                    },
                )
            }
        }
        footnote(
            "Turn it off to keep the volume buttons on this device. Play, pause and seek on the mirrored player work either way.",
            key = "media-footer",
        )

        sectionHeader("Galaxy Watch")
        item(key = "watch") {
            OneUiGroup {
                OneUiRow(
                    title = "Watch companion app",
                    summary = "Install or update on Wear OS for app icons in Watch Now Bar",
                    leading = { Icon(painterResource(UiR.drawable.ic_connected_devices), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                    onClick = onOpenWatch,
                    trailing = { Chevron() },
                )
            }
        }

        if (sharingWith.isNotEmpty()) {
            sectionHeader("Notification sharing")
            item(key = "sharing") {
                OneUiGroup {
                    sharingWith.forEachIndexed { i, (id, name) ->
                        if (i > 0) GroupDivider()
                        OneUiSwitchRow(
                            title = name,
                            summary = "Seeing all notifications on this device",
                            leading = { Icon(painterResource(UiR.drawable.ic_eye), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                            checked = true,
                            onCheckedChange = { NotifHub.stopSharing(ctx, id) },
                        )
                    }
                }
            }
            footnote(
                "You allowed these devices to see all your notifications. Turn one off to stop immediately. " +
                    "While any is on, this device shows an ongoing notification.",
                key = "sharing-footer",
            )
        }

        sectionHeader("Debugging")
        item(key = "notifaccess") {
            OneUiGroup {
                OneUiRow(
                    title = "Notification access",
                    summary = if (activeShares.isEmpty()) "Ask another device to let you see all its notifications"
                    else "Viewing ${activeShares.size} ${if (activeShares.size == 1) "device" else "devices"}",
                    summaryColor = if (activeShares.isEmpty()) c.textSecondary else c.success,
                    leading = { Icon(painterResource(UiR.drawable.ic_eye), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                    onClick = onOpenNotifAccess,
                    trailing = { Chevron() },
                )
            }
        }
    }
}

// ------------------------------------------------------------------ persistent notifications screen

@Composable
fun PersistentScreen(tick: Int, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    var kinds by remember { mutableStateOf(NotifPrefs.ongoingKinds(ctx)) }
    val canLive = remember(tick) { ctx.getSystemService(NotificationManager::class.java).canPostPromotedNotifications() }

    var dirty by remember { mutableStateOf(false) }
    LaunchedEffect(kinds) {
        if (!dirty) return@LaunchedEffect
        delay(700)
        NotifHub.resync(ctx)
    }

    OneUiScreen(
        title = "Persistent notifications",
        navigationIcon = UiR.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { Text("Choose which ongoing notifications to send", style = MaterialTheme.typography.bodyMedium, color = c.textSecondary) },
    ) {
        sectionHeader("Live notifications")
        item(key = "live") {
            OneUiGroup {
                OneUiRow(
                    title = if (canLive) "Shown live" else "Live notifications are off",
                    summary = if (canLive) "When one is live on your other device (status bar chip, Now Bar), it's live here too"
                    else "Tap to allow, so live notifications from your other device stay live here",
                    summaryColor = if (canLive) c.textSecondary else c.warning,
                    leading = { StatusDot(if (canLive) c.success else c.warning) },
                    onClick = {
                        ctx.startActivity(
                            Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                        )
                    },
                )
            }
        }

        sectionHeader("Send")
        item(key = "kinds") {
            OneUiGroup {
                OngoingKind.entries.forEachIndexed { i, kind ->
                    if (i > 0) GroupDivider()
                    OneUiSwitchRow(
                        title = kind.title,
                        summary = kind.summary,
                        leading = { Image(painterResource(kind.icon), null, Modifier.size(28.dp)) },
                        checked = kind in kinds,
                        onCheckedChange = { on ->
                            NotifPrefs.setOngoingKind(ctx, kind, on)
                            kinds = if (on) kinds + kind else kinds - kind
                            dirty = true
                        },
                    )
                }
            }
        }
        footnote(
            "These stay on your other device for as long as they're running here, each with its own category and icon. " +
                "They still only come from apps you've turned on in Apps to sync.",
            key = "persistent-footer",
        )
    }
}

// ------------------------------------------------------------------ apps screen

private data class AppEntry(val pkg: String, val label: String)

private fun loadApps(ctx: Context, system: Boolean): List<AppEntry> =
    (NotifPrefs.launcherPackages(ctx) + NotifPrefs.seen(ctx) + NotifPrefs.allowed(ctx) +
        (if (system) NotifPrefs.installedPackages(ctx) else emptySet()))
        .filter { it != ctx.packageName }
        .map { AppEntry(it, Mirror.appLabel(ctx, it)) }
        .sortedBy { it.label.lowercase() }

@Composable
fun AppsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    var showSystem by rememberSaveable { mutableStateOf(NotifPrefs.showSystemApps(ctx)) }
    val apps by produceState<List<AppEntry>?>(null, showSystem) {
        value = withContext(Dispatchers.IO) { loadApps(ctx, showSystem) }
    }
    val initiallyAllowed = remember { NotifPrefs.allowed(ctx) }
    var allowed by remember { mutableStateOf(initiallyAllowed) }
    var query by rememberSaveable { mutableStateOf("") }
    var dirty by remember { mutableStateOf(false) }
    val core by BesCoreClient.state.collectAsState()
    val peerApps by NotifHub.peerApps.collectAsState()
    val peers = core.peers.values.filter { it.active }.sortedBy { it.name.lowercase() }
    var confirming by remember { mutableStateOf<AppEntry?>(null) }
    var options by remember { mutableStateOf<AppEntry?>(null) }
    var keep by remember { mutableStateOf(NotifPrefs.keepOnDismiss(ctx)) }

    val remoteVersion by NotifHub.localAllowedVersion.collectAsState()
    LaunchedEffect(remoteVersion) { allowed = NotifPrefs.allowed(ctx) }

    LaunchedEffect(allowed) {
        if (!dirty) return@LaunchedEffect
        delay(700)
        NotifHub.resync(ctx)
    }

    fun apply(pkg: String, on: Boolean) {
        NotifPrefs.setAllowed(ctx, pkg, on)
        allowed = if (on) allowed + pkg else allowed - pkg
        dirty = true
    }

    fun toggle(app: AppEntry, on: Boolean) {
        if (on && peers.any { app.pkg in (peerApps[it.id]?.installed.orEmpty()) }) confirming = app else apply(app.pkg, on)
    }

    confirming?.let { app ->
        val holders = peers.filter { app.pkg in (peerApps[it.id]?.installed.orEmpty()) }
        val syncing = holders.filter { p ->
            val pa = peerApps[p.id]
            pa != null && (app.pkg in pa.allowed || pa.pending[app.pkg] == true)
        }
        val notYet = holders - syncing.toSet()
        var alsoRemote by remember(app.pkg) { mutableStateOf(false) }
        OneUiDialog(
            title = "Turn on ${app.label}?",
            confirmText = "Turn on",
            onDismiss = { confirming = null },
            onConfirm = {
                apply(app.pkg, true)
                if (alsoRemote) notYet.forEach { NotifHub.requestRemoteAllow(ctx, it.id, app.pkg, true) }
                confirming = null
            },
        ) {
            Text(
                "${app.label} is also installed on ${peerNames(holders)}. If you're signed in there too, " +
                    "you may get duplicate notifications: one from the app itself and one synced from this device.",
                style = MaterialTheme.typography.bodyMedium,
                color = c.textSecondary,
            )
            Spacer(Modifier.height(8.dp))
            if (syncing.isNotEmpty()) {
                Text("It's already being synced from ${peerNames(syncing)}.", style = MaterialTheme.typography.bodyMedium, color = c.text)
            }
            if (notYet.isNotEmpty()) {
                OneUiCheckboxRow(
                    text = "Also turn on ${app.label} on ${peerNames(notYet)}",
                    checked = alsoRemote,
                    onCheckedChange = { alsoRemote = it },
                )
            }
        }
    }

    options?.let { app ->
        var clearBoth by remember(app.pkg) { mutableStateOf(app.pkg !in keep) }
        val initialTargets = remember(app.pkg) { NotifPrefs.targetsFor(ctx, app.pkg) }
        val checkedDevices = remember(app.pkg) {
            mutableStateMapOf<String, Boolean>().apply {
                peers.forEach { put(it.id, initialTargets == null || it.id in initialTargets) }
            }
        }
        val anyDevice = peers.any { checkedDevices[it.id] == true }
        OneUiDialog(
            title = app.label,
            confirmText = "Done",
            onDismiss = { options = null },
            onConfirm = {
                NotifPrefs.setKeepOnDismiss(ctx, app.pkg, !clearBoth)
                if (peers.size > 1) {
                    val sel = peers.filter { checkedDevices[it.id] == true }.map { it.id }.toSet()
                    NotifPrefs.setAppTarget(ctx, app.pkg, if (sel.size == peers.size) null else sel)
                }
                keep = NotifPrefs.keepOnDismiss(ctx)
                NotifHub.resync(ctx)
                options = null
            },
        ) {
            if (peers.size > 1) {
                Text("Sync to", style = MaterialTheme.typography.bodyLarge, color = c.text)
                Spacer(Modifier.height(4.dp))
                peers.forEach { p ->
                    OneUiCheckboxRow(
                        text = p.name,
                        checked = checkedDevices[p.id] == true,
                        onCheckedChange = { checkedDevices[p.id] = it },
                    )
                }
                Text(
                    if (anyDevice) "Only the ticked devices receive ${app.label}."
                    else "No device ticked: ${app.label} won't be sent anywhere.",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (anyDevice) c.textSecondary else c.warning,
                )
                Spacer(Modifier.height(16.dp))
            }
            OneUiCheckboxRow(
                text = "Clear on both devices",
                checked = clearBoth,
                onCheckedChange = { clearBoth = it },
            )
            Text(
                if (clearBoth) "Dismissing a ${app.label} notification on one device removes it from the other too."
                else "Dismissing a ${app.label} notification on one device leaves it on the other. " +
                    "It still goes away everywhere if ${app.label} removes it itself, e.g. when you read the message.",
                style = MaterialTheme.typography.bodyMedium,
                color = c.textSecondary,
            )
        }
    }

    OneUiScreen(
        title = "Apps to sync",
        navigationIcon = UiR.drawable.ic_back,
        onNavigate = onBack,
        subtitle = {
            Text(
                if (allowed.isEmpty()) "Only the apps you turn on are sent" else "${allowed.size} selected",
                style = MaterialTheme.typography.bodyMedium,
                color = c.textSecondary,
            )
        },
    ) {
        item(key = "search") { OneUiSearchField(query, { query = it }, "Search apps") }
        item(key = "system") {
            OneUiGroup(Modifier.padding(top = 8.dp)) {
                OneUiSwitchRow(
                    title = "Show system apps",
                    summary = "Also list built-in apps and services without an icon",
                    checked = showSystem,
                    onCheckedChange = {
                        showSystem = it
                        NotifPrefs.setShowSystemApps(ctx, it)
                    },
                )
            }
        }
        val list = apps
        if (list == null) {
            item(key = "loading") {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text("Loading apps…", color = c.textSecondary)
                }
            }
            return@OneUiScreen
        }
        val filtered = list.filter {
            query.isBlank() || it.label.contains(query, ignoreCase = true) || it.pkg.contains(query, ignoreCase = true)
        }
        val selected = filtered.filter { it.pkg in initiallyAllowed }
        val others = filtered.filter { it.pkg !in initiallyAllowed }

        fun section(title: String, rows: List<AppEntry>) {
            if (rows.isEmpty()) return
            sectionHeader(title)
            itemsIndexed(rows, key = { _, a -> "$title:${a.pkg}" }) { i, app ->
                Column(
                    Modifier
                        .padding(top = if (i == 0) 4.dp else 0.dp)
                        .clip(groupShape(i, rows.size))
                        .background(c.surface)
                ) {
                    if (i > 0) GroupDivider()
                    val on = app.pkg in allowed
                    AppRow(
                        app, on,
                        hint = listOfNotNull(
                            if (on) routeHint(ctx, app.pkg, peers) else null,
                            peerHint(app.pkg, peers, peerApps),
                            if (on && app.pkg in keep) "Kept on the other device when dismissed" else null,
                        ).joinToString("\n").ifEmpty { null },
                        onOptions = if (on) ({ options = app }) else null,
                    ) { toggle(app, it) }
                }
            }
        }
        section("Selected", selected)
        section(if (selected.isEmpty()) "All apps" else "Other apps", others)
        if (filtered.isEmpty()) {
            footnote("No apps match “$query”.", key = "empty")
        }
    }
}

private fun routeHint(ctx: Context, pkg: String, peers: List<RemotePeer>): String? {
    val targets = NotifPrefs.targetsFor(ctx, pkg) ?: return null
    if (peers.size <= 1) return null
    val names = peers.filter { it.id in targets }.map { it.name }
    return if (names.isEmpty()) "Not synced to any device" else "Only to " + names.joinToString(", ")
}

private fun peerHint(pkg: String, peers: List<RemotePeer>, peerApps: Map<String, NotifPrefs.PeerApps>): String? {
    val holders = peers.filter { pkg in (peerApps[it.id]?.installed.orEmpty()) }
    if (holders.isEmpty()) return null
    return "Also on " + holders.joinToString(", ") { p ->
        val pa = peerApps[p.id]
        p.name + when (pa?.pending?.get(pkg)) {
            true -> " (turning on…)"
            false -> " (turning off…)"
            null -> if (pa != null && pkg in pa.allowed) " (syncing)" else ""
        }
    }
}

private fun peerNames(peers: List<RemotePeer>): String {
    val n = peers.map { it.name }
    return if (n.size <= 1) n.firstOrNull().orEmpty() else n.dropLast(1).joinToString(", ") + " and " + n.last()
}

@Composable
private fun AppRow(app: AppEntry, checked: Boolean, hint: String?, onOptions: (() -> Unit)?, onToggle: (Boolean) -> Unit) {
    val c = OneUi.colors
    val ctx = LocalContext.current
    val tick = rememberTick()
    val icon by produceState<ImageBitmap?>(null, app.pkg) {
        value = withContext(Dispatchers.IO) {
            Mirror.appIcon(ctx, app.pkg)?.toBitmap(120, 120)?.asImageBitmap()
        }
    }
    OneUiRow(
        title = app.label,
        summary = hint ?: if (app.label == app.pkg) null else app.pkg,
        summaryColor = if (hint != null) c.primary else c.textSecondary,
        summaryStyle = MaterialTheme.typography.bodySmall,
        onClick = onOptions ?: { onToggle(!checked) },
        leading = {
            val bmp = icon
            if (bmp != null) Image(bmp, null, Modifier.size(40.dp)) else Spacer(Modifier.size(40.dp))
        },
        trailing = {
            if (onOptions != null) {
                Box(Modifier.width(1.dp).height(32.dp).background(c.divider))
                Spacer(Modifier.width(4.dp))
                Box(
                    Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .clickable { tick(); onToggle(!checked) }
                        .padding(8.dp)
                ) { OneUiSwitch(checked) }
            } else {
                OneUiSwitch(checked)
            }
        },
    )
}

// ------------------------------------------------------------------ history screen

@Composable
fun HistoryScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val entries by History.entries.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var keep by remember { mutableStateOf(NotifPrefs.keepHistory(ctx)) }
    var confirmClear by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { History.load(ctx) }

    val direction = if (tab == 0) History.Direction.Received else History.Direction.Sent
    val shown = entries.filter { e ->
        e.direction == direction && (query.isBlank() ||
            listOf(e.title, e.text, e.app, e.device.orEmpty()).any { it.contains(query, ignoreCase = true) })
    }

    if (confirmClear) {
        OneUiDialog(
            title = "Clear history?",
            confirmText = "Clear",
            onDismiss = { confirmClear = false },
            onConfirm = {
                History.clear(ctx)
                confirmClear = false
            },
        ) {
            Text(
                "All ${entries.size} saved notifications will be deleted from this device. Notifications themselves aren't affected.",
                style = MaterialTheme.typography.bodyMedium,
                color = c.textSecondary,
            )
        }
    }

    OneUiScreen(
        title = "History",
        navigationIcon = UiR.drawable.ic_back,
        onNavigate = onBack,
        subtitle = {
            Text(
                when {
                    !keep -> "Not saving new notifications"
                    entries.isEmpty() -> "Synced notifications appear here"
                    else -> "${entries.size} in the last 30 days"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = c.textSecondary,
            )
        },
    ) {
        item(key = "segments") { OneUiSegmented(listOf("Received", "Sent"), tab, { tab = it }) }
        item(key = "search") { OneUiSearchField(query, { query = it }, "Search history") }
        if (shown.isEmpty()) {
            item(key = "empty") {
                OneUiGroup(Modifier.padding(top = 8.dp)) {
                    Column(
                        Modifier.fillMaxWidth().padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(painterResource(UiR.drawable.ic_history), null, tint = c.textSecondary, modifier = Modifier.size(36.dp))
                        Text(
                            when {
                                query.isNotBlank() -> "Nothing matches “$query”"
                                direction == History.Direction.Received -> "Notifications from your other devices will show up here"
                                else -> "Notifications this device sends will show up here"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = c.textSecondary,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        } else {
            shown.groupBy { dayStart(it.time) }.forEach { (day, rows) ->
                sectionHeader(dayLabel(day))
                itemsIndexed(rows, key = { _, e -> "entry:${e.direction}:${e.signature}:${e.time}" }) { i, e ->
                    Column(
                        Modifier
                            .padding(top = if (i == 0) 4.dp else 0.dp)
                            .clip(groupShape(i, rows.size))
                            .background(c.surface)
                    ) {
                        if (i > 0) GroupDivider()
                        HistoryRow(e)
                    }
                }
            }
        }

        sectionHeader("Options")
        item(key = "history-options") {
            OneUiGroup {
                OneUiSwitchRow(
                    title = "Save history",
                    summary = "Kept only on this device, for 30 days",
                    checked = keep,
                    onCheckedChange = {
                        keep = it
                        NotifPrefs.setKeepHistory(ctx, it)
                    },
                )
                GroupDivider()
                OneUiRow(
                    title = "Clear history",
                    titleColor = c.error,
                    enabled = entries.isNotEmpty(),
                    onClick = { confirmClear = true },
                )
            }
        }
        footnote("Persistent notifications like players, navigation and timers aren't saved.", key = "history-footer")
    }
}

@Composable
private fun HistoryRow(e: History.Entry) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    var expanded by remember { mutableStateOf(false) }
    val icon by produceState<ImageBitmap?>(null, e.pkg) {
        value = withContext(Dispatchers.IO) { Mirror.appIcon(ctx, e.pkg)?.toBitmap(120, 120)?.asImageBitmap() }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
            .padding(horizontal = 24.dp, vertical = 14.dp),
    ) {
        val bmp = icon
        if (bmp != null) {
            Image(bmp, null, Modifier.size(40.dp))
        } else {
            Box(
                Modifier.size(40.dp).clip(CircleShape).background(c.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Text(e.app.take(1).uppercase(), style = MaterialTheme.typography.titleMedium, color = c.textSecondary)
            }
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        e.direction == History.Direction.Received && e.device != null -> "${e.app} · from ${e.device}"
                        e.direction == History.Direction.Sent && e.device != null -> "${e.app} · to ${e.device}"
                        e.direction == History.Direction.Sent -> "${e.app} · not delivered"
                        else -> e.app
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = c.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(e.time)), style = MaterialTheme.typography.bodySmall, color = c.textSecondary)
            }
            if (e.title.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(e.title, style = MaterialTheme.typography.bodyLarge, color = c.text, maxLines = if (expanded) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis)
            }
            if (e.text.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(e.text, style = MaterialTheme.typography.bodyMedium, color = c.textSecondary, maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private fun dayStart(time: Long): Long = Calendar.getInstance().apply {
    timeInMillis = time
    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
}.timeInMillis

private fun dayLabel(day: Long): String {
    val today = dayStart(System.currentTimeMillis())
    return when {
        day == today -> "Today"
        day == dayStart(today - 1) -> "Yesterday"
        else -> DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(day))
    }
}

// ------------------------------------------------------------------ notification access & hidden folder

@Composable
fun NotifAccessScreen(onBack: () -> Unit, onOpenFolder: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val core by BesCoreClient.state.collectAsState()
    val pending by Sharing.pending.collectAsState()
    val active by Sharing.active.collectAsState()
    val items by Sharing.items.collectAsState()
    val byAccount = core.peers.values.filter { !it.pc }.sortedBy { it.name.lowercase() }.groupBy { it.account }
    val accounts = byAccount.keys.sortedWith(compareBy({ it == null }, { it ?: "" }))

    OneUiScreen(
        title = "Notification access",
        navigationIcon = UiR.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { Text("See another device's notifications, with its permission", style = MaterialTheme.typography.bodyMedium, color = c.textSecondary) },
    ) {
        if (core.peers.isEmpty()) {
            item(key = "none") {
                OneUiGroup(Modifier.padding(top = 8.dp)) {
                    OneUiRow(title = "No other devices", summary = "Pair a device to request its notifications")
                }
            }
        }
        accounts.forEach { account ->
            val group = byAccount.getValue(account)
            sectionHeader(account ?: "Not signed in")
            itemsIndexed(group, key = { _, p -> "req:${p.id}" }) { i, p ->
                val offline = !p.online
                val state = when {
                    p.id in active -> "Sharing with you · tap to stop"
                    p.id in pending -> "Waiting for it to allow…"
                    offline -> "Offline"
                    else -> "Tap to request"
                }
                Column(
                    Modifier
                        .padding(top = if (i == 0) 4.dp else 0.dp)
                        .clip(groupShape(i, group.size))
                        .background(c.surface)
                ) {
                    if (i > 0) GroupDivider()
                    OneUiRow(
                        title = p.name,
                        summary = state,
                        summaryColor = when {
                            p.id in active -> c.success
                            p.id in pending -> c.warning
                            offline -> c.textSecondary
                            else -> c.primary
                        },
                        enabled = !offline || p.id in active || p.id in pending,
                        leading = {
                            Icon(painterResource(p.iconRes()), null, tint = if (offline) c.textSecondary else c.primary, modifier = Modifier.size(28.dp))
                        },
                        onClick = {
                            if (p.id in active || p.id in pending) NotifHub.cancelShare(ctx, p.id)
                            else if (!offline) NotifHub.requestShare(ctx, p.id)
                        },
                    )
                }
            }
        }
        footnote(
            "Devices are grouped by the Google account they use for internet sync. The other device gets a " +
                "notification and must allow the request with its fingerprint, face or screen lock; it can stop " +
                "any time, and nothing is saved to this device.",
            key = "req-footer",
        )

        if (items.isNotEmpty()) {
            sectionHeader("Shared notifications")
            item(key = "folder") {
                OneUiGroup {
                    OneUiRow(
                        title = "Hidden folder",
                        summary = "${items.size} notifications · locked",
                        leading = { Icon(painterResource(UiR.drawable.ic_lock), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                        onClick = {
                            Sharing.authenticate(ctx as Activity, "Open the hidden folder") { ok ->
                                if (ok) { Sharing.unlockFolder(); onOpenFolder() }
                            }
                        },
                        trailing = { Chevron() },
                    )
                }
            }
            footnote(
                "Notifications shared from other devices are kept behind your fingerprint, face or screen lock, " +
                    "in this device's memory only, and are cleared when you close the app or stop sharing.",
                key = "folder-footer",
            )
        }
    }
}

@Composable
fun SharedFolderScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val items by Sharing.items.collectAsState()
    val unlocked by Sharing.unlocked.collectAsState()
    fun leave() { Sharing.lockFolder(); onBack() }

    OneUiScreen(
        title = "Hidden folder",
        navigationIcon = UiR.drawable.ic_back,
        onNavigate = ::leave,
        subtitle = { Text("Shared notifications, kept in memory on this device", style = MaterialTheme.typography.bodyMedium, color = c.textSecondary) },
    ) {
        if (!unlocked) {
            item(key = "locked") {
                OneUiGroup(Modifier.padding(top = 8.dp)) {
                    Column(
                        Modifier.fillMaxWidth().padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Icon(painterResource(UiR.drawable.ic_lock), null, tint = c.textSecondary, modifier = Modifier.size(36.dp))
                        Text("Locked", style = MaterialTheme.typography.titleMedium, color = c.text)
                        OneUiButton(
                            "Unlock",
                            onClick = {
                                Sharing.authenticate(ctx as Activity, "Open the hidden folder") { ok ->
                                    if (ok) Sharing.unlockFolder() else leave()
                                }
                            },
                            modifier = Modifier.width(200.dp),
                        )
                    }
                }
            }
            return@OneUiScreen
        }
        if (items.isEmpty()) {
            item(key = "empty") {
                OneUiGroup(Modifier.padding(top = 8.dp)) {
                    OneUiRow(title = "Empty", summary = "No shared notifications")
                }
            }
        } else {
            item(key = "clear") {
                OneUiGroup {
                    OneUiRow(
                        title = "Clear",
                        titleColor = c.primary,
                        summary = "${items.size} received · kept in memory only",
                        onClick = { Sharing.clearItems() },
                    )
                }
            }
            itemsIndexed(items, key = { _, e -> "shared:${e.deviceId}:${e.time}" }) { i, e ->
                Column(
                    Modifier
                        .padding(top = if (i == 0) 4.dp else 0.dp)
                        .clip(groupShape(i, items.size))
                        .background(c.surface)
                ) {
                    if (i > 0) GroupDivider()
                    SharedRow(e)
                }
            }
        }
    }
}

@Composable
private fun SharedRow(e: Sharing.Item) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val icon by produceState<ImageBitmap?>(null, e.pkg) {
        value = withContext(Dispatchers.IO) { Mirror.appIcon(ctx, e.pkg)?.toBitmap(120, 120)?.asImageBitmap() }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp)) {
        val bmp = icon
        if (bmp != null) {
            Image(bmp, null, Modifier.size(40.dp))
        } else {
            Box(
                Modifier.size(40.dp).clip(CircleShape).background(c.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) { Text(e.app.take(1).uppercase(), style = MaterialTheme.typography.titleMedium, color = c.textSecondary) }
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${e.app} · ${e.device}",
                    style = MaterialTheme.typography.bodySmall, color = c.textSecondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(e.time)), style = MaterialTheme.typography.bodySmall, color = c.textSecondary)
            }
            if (e.title.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(e.title, style = MaterialTheme.typography.bodyLarge, color = c.text)
            }
            if (e.text.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(e.text, style = MaterialTheme.typography.bodyMedium, color = c.textSecondary)
            }
        }
    }
}
