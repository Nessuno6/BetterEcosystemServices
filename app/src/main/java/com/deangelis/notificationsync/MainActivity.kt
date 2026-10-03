package com.deangelis.notificationsync

import android.Manifest
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.core.net.toUri
import com.deangelis.notificationsync.ui.BottomBarSpace
import com.deangelis.notificationsync.ui.GroupDivider
import com.deangelis.notificationsync.ui.LocalBottomBarInset
import com.deangelis.notificationsync.ui.OneUiBottomBar
import com.deangelis.notificationsync.ui.OneUiTab
import com.deangelis.notificationsync.ui.OneUiButton
import com.deangelis.notificationsync.ui.OneUiCheckboxRow
import com.deangelis.notificationsync.ui.OneUiDialog
import com.deangelis.notificationsync.ui.OneUiGroup
import com.deangelis.notificationsync.ui.OneUiIconButton
import com.deangelis.notificationsync.ui.OneUiRow
import com.deangelis.notificationsync.ui.OneUiScreen
import com.deangelis.notificationsync.ui.OneUiSearchField
import com.deangelis.notificationsync.ui.OneUiSwitch
import com.deangelis.notificationsync.ui.OneUiSwitchRow
import com.deangelis.notificationsync.ui.OneUiTextAction
import com.deangelis.notificationsync.ui.OneUiTextField
import com.deangelis.notificationsync.ui.StatusDot
import com.deangelis.notificationsync.ui.footnote
import com.deangelis.notificationsync.ui.groupShape
import com.deangelis.notificationsync.ui.sectionHeader
import com.deangelis.notificationsync.ui.theme.NotificationSyncTheme
import com.deangelis.notificationsync.ui.theme.OneUi
import com.google.mlkit.genai.common.FeatureStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

class MainActivity : ComponentActivity() {
    /** Bumped on every resume so the UI re-reads permission state after visiting Settings. */
    private val resumeTick = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        SyncEngine.start(this)
        setContent {
            NotificationSyncTheme {
                App(resumeTick.intValue)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumeTick.intValue++
    }
}

/** Top-level destinations, reached from the bottom bar. Everything else is a detail screen. */
private val Tabs = listOf(
    OneUiTab("main", "Sync", R.drawable.ic_stat_sync),
    OneUiTab("settings", "Settings", R.drawable.ic_settings),
)

@Composable
private fun App(tick: Int) {
    var screen by rememberSaveable { mutableStateOf("main") }
    val topLevel = Tabs.any { it.key == screen }
    BackHandler(enabled = screen != "main") { screen = "main" }
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalBottomBarInset provides if (topLevel) BottomBarSpace else 0.dp) {
            AnimatedContent(
                targetState = screen,
                transitionSpec = {
                    val tabSwitch = Tabs.any { it.key == initialState } && Tabs.any { it.key == targetState }
                    if (tabSwitch) {
                        fadeIn() togetherWith fadeOut()
                    } else {
                        val forward = Tabs.none { it.key == targetState }
                        (slideInHorizontally { w -> if (forward) w / 4 else -w / 4 } + fadeIn()) togetherWith
                            (slideOutHorizontally { w -> if (forward) -w / 4 else w / 4 } + fadeOut())
                    }
                },
                label = "screen",
            ) { s ->
                when (s) {
                    "apps" -> AppsScreen(onBack = { screen = "main" })
                    "persistent" -> PersistentScreen(tick, onBack = { screen = "main" })
                    "settings" -> SettingsScreen(tick)
                    else -> MainScreen(tick, onOpenApps = { screen = "apps" }, onOpenPersistent = { screen = "persistent" })
                }
            }
        }
        AnimatedVisibility(
            visible = topLevel,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it },
        ) {
            OneUiBottomBar(Tabs, selected = screen, onSelect = { screen = it })
        }
    }
}

// ------------------------------------------------------------------ settings

@Composable
private fun SettingsScreen(tick: Int) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val version = remember {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?"
    }
    var aiReplies by remember { mutableStateOf(SyncPrefs.aiReplies(ctx)) }
    var remoteVolume by remember { mutableStateOf(SyncPrefs.remoteVolume(ctx)) }
    val aiStatus by SmartReplies.status.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(tick) { SmartReplies.refreshStatus(ctx) }

    OneUiScreen(title = "Settings") {
        // Replying from mirrored chats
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
                    leading = { Icon(painterResource(R.drawable.ic_sparkle), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                    onClick = {
                        aiReplies = !aiReplies
                        SyncPrefs.setAiReplies(ctx, aiReplies)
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

        // Players mirrored from the other device
        sectionHeader("Media")
        item(key = "media") {
            OneUiGroup {
                OneUiSwitchRow(
                    title = "Control the other device's volume",
                    summary = "Volume buttons here change the volume over there while its music or video is the active player",
                    checked = remoteVolume,
                    onCheckedChange = {
                        remoteVolume = it
                        SyncPrefs.setRemoteVolume(ctx, it)
                        MediaMirror.applyVolumeSetting(ctx)
                    },
                )
            }
        }
        footnote(
            "Turn it off to keep the volume buttons on this device. Play, pause and seek on the mirrored player work either way.",
            key = "media-footer",
        )

        sectionHeader("About")
        item(key = "about") {
            OneUiGroup {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Image(
                        painterResource(if (isSystemInDarkTheme()) R.drawable.logo_dark else R.drawable.logo_light),
                        contentDescription = null,
                        modifier = Modifier.size(56.dp),
                    )
                    Text("Notification Sync", style = MaterialTheme.typography.titleLarge, color = c.text)
                    Text(
                        "Keeps your devices in step: notifications from one show up on the other, " +
                            "including live and persistent ones, and you can reply to chats from either. " +
                            "Everything travels directly between your devices over Wi-Fi, encrypted with " +
                            "your pairing code. No cloud, no account.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = c.textSecondary,
                    )
                }
                GroupDivider()
                OneUiRow(title = "Version", summary = version)
                GroupDivider()
                OneUiRow(title = "Author", summary = "Claude (Anthropic)")
                GroupDivider()
                OneUiRow(title = "Co-author", summary = "Francesco De Angelis")
            }
        }
    }
}

// ------------------------------------------------------------------ main screen

@Composable
private fun MainScreen(tick: Int, onOpenApps: () -> Unit, onOpenPersistent: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val status by SyncEngine.status.collectAsState()

    var permTick by remember { mutableIntStateOf(0) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permTick++
    }
    val perms = remember(tick, permTick) { PermissionState.read(ctx) }
    var secret by remember { mutableStateOf(SyncPrefs.secret(ctx)) }
    var syncEnabled by remember { mutableStateOf(SyncPrefs.syncEnabled(ctx)) }
    val allowedCount = remember(tick) { SyncPrefs.allowed(ctx).size }
    val ongoingKinds = remember(tick) { SyncPrefs.ongoingKinds(ctx) }
    fun savePairing(s: String?) {
        SyncPrefs.setSecret(ctx, s)
        secret = s
        SyncEngine.restart(ctx)
    }

    val (dotColor, statusText) = when {
        secret == null -> c.textSecondary to "Not paired"
        status.peer != null -> c.success to "Connected to ${status.peer!!.name}"
        else -> c.warning to "Looking for your other device…"
    }

    OneUiScreen(
        title = "Notification Sync",
        logo = if (isSystemInDarkTheme()) R.drawable.logo_dark else R.drawable.logo_light,
        subtitle = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(dotColor)
                Spacer(Modifier.width(8.dp))
                Text(statusText, style = MaterialTheme.typography.bodyMedium, color = c.textSecondary)
            }
        },
    ) {
        // Setup: only shows what is still missing.
        val missing = perms.missing()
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
            if (Permission.Listener in missing) {
                footnote("If the switch is greyed out: App info → ⋮ → Allow restricted settings, then try again.")
            }
        }

        // Connection
        sectionHeader("Connection")
        item(key = "connection") {
            OneUiGroup {
                val peer = status.peer
                OneUiRow(
                    title = when {
                        secret == null -> "Not paired"
                        peer != null -> peer.name
                        else -> "Searching…"
                    },
                    summary = when {
                        secret == null -> "Pair below to start syncing"
                        peer != null -> buildString {
                            append(peer.host.hostAddress)
                            if (peer.lastSeen > 0) append(" · last contact ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(peer.lastSeen))}")
                        }
                        else -> "Make sure both devices are on the same Wi-Fi"
                    },
                    leading = { StatusDot(dotColor, 12.dp) },
                )
                status.lastError?.let {
                    GroupDivider()
                    OneUiRow(title = "Last error", summary = it, summaryColor = c.error)
                }
                if (secret != null) {
                    GroupDivider()
                    OneUiRow(
                        title = "Send test notification",
                        titleColor = c.primary,
                        enabled = status.peer != null,
                        onClick = { SyncEngine.sendTest() },
                        trailing = {
                            Icon(painterResource(R.drawable.ic_send), null, tint = c.primary, modifier = Modifier.size(22.dp))
                        },
                    )
                }
            }
        }

        // Pairing
        sectionHeader("Pairing")
        item(key = "pairing") {
            val s = secret
            if (s != null) PairedGroup(s, onUnpair = { savePairing(null) })
            else UnpairedGroup(onPair = ::savePairing)
        }

        // What to send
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
                    trailing = {
                        Icon(painterResource(R.drawable.ic_chevron), null, tint = c.textSecondary, modifier = Modifier.size(20.dp))
                    },
                )
                GroupDivider()
                OneUiSwitchRow(
                    title = "Send notifications",
                    summary = "Share this device's notifications with your other device",
                    checked = syncEnabled,
                    onCheckedChange = {
                        syncEnabled = it
                        SyncPrefs.setSyncEnabled(ctx, it)
                        SyncEngine.resync()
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
                    trailing = {
                        Icon(painterResource(R.drawable.ic_chevron), null, tint = c.textSecondary, modifier = Modifier.size(20.dp))
                    },
                )
            }
        }

        footnote(
            "Notifications travel directly between your devices over Wi-Fi and are encrypted with your pairing code.",
            key = "footer",
        )
    }
}

@Composable
private fun PairedGroup(secret: String, onUnpair: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    var copied by remember { mutableStateOf(false) }
    var confirmUnpair by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(2000); copied = false } }
    LaunchedEffect(confirmUnpair) { if (confirmUnpair) { delay(4000); confirmUnpair = false } }

    OneUiGroup {
        OneUiRow(
            title = "Pairing code",
            summary = Crypto.format(secret),
            summaryColor = c.primary,
            summaryStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
            trailing = {
                OneUiIconButton(
                    icon = if (copied) R.drawable.ic_check else R.drawable.ic_copy,
                    contentDescription = "Copy code",
                    tint = if (copied) c.success else c.primary,
                    onClick = { copyToClipboard(ctx, Crypto.format(secret)); copied = true },
                )
            },
        )
        GroupDivider()
        OneUiRow(
            title = if (confirmUnpair) "Tap again to unpair" else "Unpair",
            titleColor = c.error,
            onClick = { if (confirmUnpair) onUnpair() else confirmUnpair = true },
        )
    }
}

@Composable
private fun UnpairedGroup(onPair: (String) -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    var input by remember { mutableStateOf("") }

    OneUiGroup {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Set up the first device", style = MaterialTheme.typography.bodyLarge, color = c.text)
            Text(
                "Generate a code here, copy it, then enter it on your other device.",
                style = MaterialTheme.typography.bodyMedium, color = c.textSecondary,
            )
            OneUiButton("Generate code", onClick = { onPair(Crypto.generateSecret()) }, modifier = Modifier.fillMaxWidth())
        }
        GroupDivider()
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Already have a code?", style = MaterialTheme.typography.bodyLarge, color = c.text)
            OneUiTextField(
                value = input,
                onValueChange = { input = it },
                placeholder = "Enter pairing code",
                textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false),
                trailing = {
                    OneUiTextAction("Paste") { pasteFromClipboard(ctx)?.let { input = it } }
                },
            )
            OneUiButton(
                "Pair",
                onClick = { onPair(Crypto.normalize(input)) },
                enabled = Crypto.isValid(input),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private fun copyToClipboard(ctx: Context, text: String) {
    val clip = ClipData.newPlainText("Pairing code", text).apply {
        // Hides the code from the clipboard preview / keyboard suggestions.
        description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    }
    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}

private fun pasteFromClipboard(ctx: Context): String? =
    ctx.getSystemService(ClipboardManager::class.java).primaryClip
        ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()

// ------------------------------------------------------------------ persistent notifications screen

@Composable
private fun PersistentScreen(tick: Int, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    var kinds by remember { mutableStateOf(SyncPrefs.ongoingKinds(ctx)) }
    val canLive = remember(tick) { ctx.getSystemService(NotificationManager::class.java).canPostPromotedNotifications() }

    // Debounced like the apps screen: re-sync once the user stops toggling.
    var dirty by remember { mutableStateOf(false) }
    LaunchedEffect(kinds) {
        if (!dirty) return@LaunchedEffect
        delay(700)
        SyncEngine.resync()
    }

    OneUiScreen(
        title = "Persistent notifications",
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = {
            Text(
                "Choose which ongoing notifications to send",
                style = MaterialTheme.typography.bodyMedium,
                color = c.textSecondary,
            )
        },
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
                            SyncPrefs.setOngoingKind(ctx, kind, on)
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

// ------------------------------------------------------------------ permissions

private const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

private enum class Permission(val title: String, val summary: String) {
    Listener("Notification access", "Needed to read notifications on this device"),
    Post("Show notifications", "Needed to show notifications from your other device"),
    LocalNetwork("Local network", "Needed to talk to your other device"),
    Battery("Run in background", "Set battery usage to Unrestricted so sync keeps working");

    fun fix(ctx: Context, request: (Array<String>) -> Unit) {
        when (this) {
            Listener -> ctx.startActivity(
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                    Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                    ComponentName(ctx, MirrorListenerService::class.java).flattenToString(),
                )
            )
            Post -> request(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            LocalNetwork -> request(arrayOf(LOCAL_NETWORK))
            Battery -> ctx.startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${ctx.packageName}".toUri())
            )
        }
    }
}

private data class PermissionState(
    val listener: Boolean,
    val postNotifications: Boolean,
    val battery: Boolean,
    val localNetwork: Boolean,
) {
    fun missing(): List<Permission> = buildList {
        if (!listener) add(Permission.Listener)
        if (!postNotifications) add(Permission.Post)
        if (!localNetwork) add(Permission.LocalNetwork)
        if (!battery) add(Permission.Battery)
    }

    companion object {
        fun read(ctx: Context): PermissionState {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            val pm = ctx.getSystemService(PowerManager::class.java)
            return PermissionState(
                listener = nm.isNotificationListenerAccessGranted(ComponentName(ctx, MirrorListenerService::class.java)),
                postNotifications = granted(ctx, Manifest.permission.POST_NOTIFICATIONS),
                battery = pm.isIgnoringBatteryOptimizations(ctx.packageName),
                // The permission only exists from Android 17.
                localNetwork = Build.VERSION.SDK_INT < 37 || granted(ctx, LOCAL_NETWORK),
            )
        }

        private fun granted(ctx: Context, p: String) =
            ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
    }
}

// ------------------------------------------------------------------ apps screen

private data class AppEntry(val pkg: String, val label: String)

/** Launcher apps plus anything that has posted a notification here; with [system], every installed package. */
private fun loadApps(ctx: Context, system: Boolean): List<AppEntry> =
    (SyncPrefs.launcherPackages(ctx) + SyncPrefs.seen(ctx) + SyncPrefs.allowed(ctx) +
        (if (system) SyncPrefs.installedPackages(ctx) else emptySet()))
        .filter { it != ctx.packageName }
        .map { AppEntry(it, Mirror.appLabel(ctx, it)) }
        .sortedBy { it.label.lowercase() }

@Composable
private fun AppsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    var showSystem by rememberSaveable { mutableStateOf(SyncPrefs.showSystemApps(ctx)) }
    val apps by produceState<List<AppEntry>?>(null, showSystem) {
        value = withContext(Dispatchers.IO) { loadApps(ctx, showSystem) }
    }
    // Grouping is fixed when the screen opens so rows don't jump around while toggling.
    val initiallyAllowed = remember { SyncPrefs.allowed(ctx) }
    var allowed by remember { mutableStateOf(initiallyAllowed) }
    var query by rememberSaveable { mutableStateOf("") }
    var dirty by remember { mutableStateOf(false) }
    val peer by SyncEngine.peerApps.collectAsState()
    val peerName = peer.name ?: "your other device"
    var confirming by remember { mutableStateOf<AppEntry?>(null) }
    var options by remember { mutableStateOf<AppEntry?>(null) }
    var keep by remember { mutableStateOf(SyncPrefs.keepOnDismiss(ctx)) }

    // The peer can switch apps on for us (from its own dialog) while this screen is open.
    val remoteVersion by SyncEngine.localAllowedVersion.collectAsState()
    LaunchedEffect(remoteVersion) { allowed = SyncPrefs.allowed(ctx) }

    // Debounced: tell the peer once the user stops toggling.
    LaunchedEffect(allowed) {
        if (!dirty) return@LaunchedEffect
        delay(700)
        SyncEngine.resync()
    }

    fun apply(pkg: String, on: Boolean) {
        SyncPrefs.setAllowed(ctx, pkg, on)
        allowed = if (on) allowed + pkg else allowed - pkg
        dirty = true
    }

    fun toggle(app: AppEntry, on: Boolean) {
        // Same app on the other device → warn about duplicates before enabling.
        if (on && app.pkg in peer.installed) confirming = app else apply(app.pkg, on)
    }

    confirming?.let { app ->
        val alreadyThere = app.pkg in peer.allowed || peer.pending[app.pkg] == true
        var alsoRemote by remember(app.pkg) { mutableStateOf(false) }
        OneUiDialog(
            title = "Turn on ${app.label}?",
            confirmText = "Turn on",
            onDismiss = { confirming = null },
            onConfirm = {
                apply(app.pkg, true)
                if (alsoRemote && !alreadyThere) SyncEngine.requestRemoteAllow(app.pkg, true)
                confirming = null
            },
        ) {
            Text(
                "${app.label} is also installed on $peerName. If you're signed in there too, " +
                    "you may get duplicate notifications: one from the app itself and one synced from this device.",
                style = MaterialTheme.typography.bodyMedium,
                color = c.textSecondary,
            )
            Spacer(Modifier.height(8.dp))
            if (alreadyThere) {
                Text(
                    "It's already being synced from $peerName.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = c.text,
                )
            } else {
                OneUiCheckboxRow(
                    text = "Also turn on ${app.label} on $peerName",
                    checked = alsoRemote,
                    onCheckedChange = { alsoRemote = it },
                )
            }
        }
    }

    options?.let { app ->
        var clearBoth by remember(app.pkg) { mutableStateOf(app.pkg !in keep) }
        OneUiDialog(
            title = app.label,
            confirmText = "Done",
            onDismiss = { options = null },
            onConfirm = {
                SyncPrefs.setKeepOnDismiss(ctx, app.pkg, !clearBoth)
                keep = SyncPrefs.keepOnDismiss(ctx)
                SyncEngine.resync() // the peer learns the new choice with the next sync
                options = null
            },
        ) {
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
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = {
            Text(
                if (allowed.isEmpty()) "Only the apps you turn on are sent" else "${allowed.size} selected",
                style = MaterialTheme.typography.bodyMedium,
                color = c.textSecondary,
            )
        },
    ) {
        item(key = "search") {
            OneUiSearchField(query, { query = it }, "Search apps")
        }
        item(key = "system") {
            OneUiGroup(Modifier.padding(top = 8.dp)) {
                OneUiSwitchRow(
                    title = "Show system apps",
                    summary = "Also list built-in apps and services without an icon",
                    checked = showSystem,
                    onCheckedChange = {
                        showSystem = it
                        SyncPrefs.setShowSystemApps(ctx, it)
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
                            peerHint(app.pkg, peer, peerName),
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

/** "Also on Galaxy Tab · syncing there" style hint for apps the peer has too. */
private fun peerHint(pkg: String, peer: SyncEngine.PeerApps, peerName: String): String? {
    if (pkg !in peer.installed) return null
    val state = when (peer.pending[pkg]) {
        true -> " · turning on there…"
        false -> " · turning off there…"
        null -> if (pkg in peer.allowed) " · syncing there" else ""
    }
    return "Also on $peerName$state"
}

@Composable
private fun AppRow(app: AppEntry, checked: Boolean, hint: String?, onOptions: (() -> Unit)?, onToggle: (Boolean) -> Unit) {
    val c = OneUi.colors
    val ctx = LocalContext.current
    val icon by produceState<ImageBitmap?>(null, app.pkg) {
        value = withContext(Dispatchers.IO) {
            Mirror.appIcon(ctx, app.pkg)?.toBitmap(120, 120)?.asImageBitmap()
        }
    }
    OneUiRow(
        title = app.label,
        summary = hint ?: if (app.label == app.pkg) null else app.pkg,
        summaryColor = if (hint != null) OneUi.colors.primary else OneUi.colors.textSecondary,
        summaryStyle = MaterialTheme.typography.bodySmall,
        // One UI split row: an app that's on opens its options; the switch on the right toggles it.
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
                        .clickable { onToggle(!checked) }
                        .padding(8.dp)
                ) { OneUiSwitch(checked) }
            } else {
                OneUiSwitch(checked)
            }
        },
    )
}
