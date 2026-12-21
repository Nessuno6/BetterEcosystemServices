package com.deangelis.notificationsync

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.os.PowerManager
import android.widget.Toast
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.BackEventCompat
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import com.deangelis.notificationsync.ui.LocalHazeState
import com.deangelis.notificationsync.ui.OneUiDuration
import com.deangelis.notificationsync.ui.OneUiEasing
import dev.chrisbanes.haze.HazeState
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.CoroutineStart
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.deangelis.notificationsync.ui.BottomBarSpace
import com.deangelis.notificationsync.ui.GroupDivider
import com.deangelis.notificationsync.ui.LocalBottomBarInset
import com.deangelis.notificationsync.ui.LocalScrollTarget
import com.deangelis.notificationsync.ui.OneUiBottomBar
import com.deangelis.notificationsync.ui.OneUiNavIconMotion
import com.deangelis.notificationsync.ui.OneUiNavRail
import com.deangelis.notificationsync.ui.OneUiTab
import com.deangelis.notificationsync.ui.OneUiButton
import com.deangelis.notificationsync.ui.OneUiCheckboxRow
import com.deangelis.notificationsync.ui.OneUiDialog
import com.deangelis.notificationsync.ui.OneUiProgressRow
import com.deangelis.notificationsync.ui.OneUiGroup
import com.deangelis.notificationsync.ui.OneUiIconButton
import com.deangelis.notificationsync.ui.OneUiRow
import com.deangelis.notificationsync.ui.OneUiScreen
import com.deangelis.notificationsync.ui.OneUiSearchField
import com.deangelis.notificationsync.ui.OneUiSegmented
import com.deangelis.notificationsync.ui.OneUiSwitch
import com.deangelis.notificationsync.ui.OneUiSwitchRow
import com.deangelis.notificationsync.ui.OneUiTextAction
import com.deangelis.notificationsync.ui.OneUiTextField
import com.deangelis.notificationsync.ui.ScrollTarget
import com.deangelis.notificationsync.ui.StatusDot
import com.deangelis.notificationsync.ui.footnote
import com.deangelis.notificationsync.ui.groupShape
import com.deangelis.notificationsync.ui.rememberTick
import com.deangelis.notificationsync.ui.sectionHeader
import com.deangelis.notificationsync.ui.theme.NotificationSyncTheme
import com.deangelis.notificationsync.ui.theme.OneUi
import com.google.mlkit.genai.common.FeatureStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.text.format.DateUtils
import java.text.DateFormat
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.Calendar
import java.util.Date

class MainActivity : ComponentActivity() {
    /** Bumped on every resume so the UI re-reads permission state after visiting Settings. */
    private val resumeTick = mutableIntStateOf(0)

    companion object {
        /** A screen to open ("summaries"), from a notification. */
        const val EXTRA_PAGE = "page"
        val requestedPage = MutableStateFlow<String?>(null)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_PAGE)?.let { requestedPage.value = it }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) intent.getStringExtra(EXTRA_PAGE)?.let { requestedPage.value = it }
        enableEdgeToEdge()
        // One UI 9 high refresh rate (120Hz) + touch boost.
        display?.supportedModes?.maxByOrNull { it.refreshRate }?.let { mode ->
            window.attributes = window.attributes.apply {
                preferredDisplayModeId = mode.modeId
                preferredRefreshRate = mode.refreshRate
            }
        }
        window.frameRateBoostOnTouchEnabled = true
        val lockOn = SyncPrefs.appLock(this)
        if (!lockOn) AppLock.unlock()
        // With the lock on, the recents preview mustn't show what's behind it.
        setRecentsScreenshotEnabled(!lockOn)
        SyncEngine.start(this)
        History.load(this)
        PluginManager.refresh(this)
        setContent {
            NotificationSyncTheme {
                val locked by AppLock.locked.collectAsState()
                // First launch: explain how the app works before anything else.
                var introSeen by remember { mutableStateOf(SyncPrefs.introSeen(this)) }
                when {
                    locked -> LockScreen(resumeTick.intValue)
                    !introSeen -> IntroScreen(onDone = {
                        SyncPrefs.setIntroSeen(this)
                        introSeen = true
                    })
                    else -> App(resumeTick.intValue)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumeTick.intValue++
        PluginManager.refresh(this)
        SyncEngine.wake() // look for devices again while the app is on screen
    }

    override fun onStart() {
        super.onStart()
        if (SyncPrefs.appLock(this)) AppLock.onForeground(SyncPrefs.lockDelayMs(this))
    }

    override fun onStop() {
        super.onStop()
        if (isChangingConfigurations) return
        if (SyncPrefs.appLock(this)) AppLock.onBackground(SyncPrefs.lockDelayMs(this))
        // The hidden folder never survives the app leaving the screen.
        Sharing.lockFolder()
    }
}

/** Shown instead of the app while it's locked; asks for authentication as soon as it's on screen. */
@Composable
private fun LockScreen(tick: Int) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    fun prompt() {
        // The fingerprint/face/screen lock was removed since: nothing left to check against.
        if (!AppLock.available(ctx)) {
            SyncPrefs.setAppLock(ctx, false)
            (ctx as Activity).setRecentsScreenshotEnabled(true)
            AppLock.unlock()
            return
        }
        AppLock.authenticate(ctx as Activity, "Unlock Better Ecosystem Services") { ok -> if (ok) AppLock.unlock() }
    }
    LaunchedEffect(tick) { if (!AppLock.autoPrompted) prompt() }

    Column(
        Modifier
            .fillMaxSize()
            .background(c.background)
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(
            painterResource(if (isSystemInDarkTheme()) R.drawable.logo_dark else R.drawable.logo_light),
            contentDescription = null,
            modifier = Modifier.size(72.dp),
        )
        Spacer(Modifier.height(24.dp))
        Text("Better Ecosystem Services is locked", style = MaterialTheme.typography.titleLarge, color = c.text)
        Spacer(Modifier.height(8.dp))
        Text(
            "Use your fingerprint, face or screen lock to open it",
            style = MaterialTheme.typography.bodyMedium,
            color = c.textSecondary,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(32.dp))
        OneUiButton("Unlock", onClick = ::prompt, modifier = Modifier.width(200.dp))
    }
}

/**
 * Top-level destinations, reached from the bottom bar: Settings on the left, Home (the services),
 * About. Each service, and each service's settings, is a detail screen below these.
 */
private val Tabs = listOf(
    OneUiTab("home", "Home", R.drawable.ic_home, R.drawable.ic_home_filled, OneUiNavIconMotion.Pop),
    OneUiTab("settings", "Settings", R.drawable.ic_settings, iconMotion = OneUiNavIconMotion.Rotate),
    OneUiTab("about", "About", R.drawable.ic_about, R.drawable.ic_about_filled, OneUiNavIconMotion.DirectionalNudge),
)

/** Extra tab shown in the bottom bar once developer options are unlocked. */
private val DeveloperTab = OneUiTab("developer", "Developer", R.drawable.ic_developer, iconMotion = OneUiNavIconMotion.Tilt)

/** How the screen stack is moving: deeper, back up, or sideways between tabs. */
private enum class MoveKind { Forward, Back, Tab }

/** A navigation being animated, [from] the screen being left [to] the one being shown. */
private data class Move(val from: String, val to: String, val kind: MoveKind, val tabDir: Float = 1f)

@Composable
private fun App(tick: Int) {
    val ctx = LocalContext.current
    var screen by rememberSaveable { mutableStateOf("home") }
    // Explicit back stack so cross-tab navigation (e.g. Home → Notifications → Pair) returns cleanly.
    var backStack by rememberSaveable { mutableStateOf(emptyList<String>()) }
    // Opened from a notification for a particular screen.
    val requested by MainActivity.requestedPage.collectAsState()
    LaunchedEffect(requested) {
        requested?.let { screen = it; MainActivity.requestedPage.value = null }
    }
    // Developer options add their own tab to the pill while enabled.
    var devOptions by remember { mutableStateOf(SyncPrefs.devOptions(ctx)) }
    val tabs = remember(devOptions) { if (devOptions) Tabs + DeveloperTab else Tabs }
    fun isTab(s: String) = tabs.any { it.key == s }
    val topLevel = isTab(screen)
    // Search goes back to the tab it was opened from. A screen opened from its results goes back to
    // them, as in One UI's settings search, until you leave for a tab; [scrollTarget] is the row it
    // was opened for, pointed out once.
    var searchFrom by rememberSaveable { mutableStateOf("settings") }
    var searchResult by rememberSaveable { mutableStateOf<String?>(null) }
    var scrollTarget by remember { mutableStateOf<Pair<String, ScrollTarget>?>(null) }
    // Detail screens return to the previous screen on the back stack, falling back to parentRoute().
    fun parentOf(s: String) = backStack.lastOrNull() ?: when (s) {
        "search" -> searchFrom
        searchResult -> "search"
        else -> parentRoute(s)
    }
    fun isAncestor(a: String, of: String): Boolean {
        var s = of
        repeat(8) {
            if (s == "home") return a == "home"
            s = parentOf(s)
            if (s == a) return true
        }
        return false
    }

    // Each screen keeps its own state (scroll position, fields) while it's in the back stack, so
    // going back lands exactly where you left it. Screens opened anew start fresh.
    val holder = rememberSaveableStateHolder()
    var move by remember { mutableStateOf<Move?>(null) }
    // Progress of the running move (0→1), and of the back gesture while a finger is down.
    val moveProgress = remember { Animatable(0f) }
    val gesture = remember { Animatable(0f) }
    var edge by remember { mutableIntStateOf(BackEventCompat.EDGE_LEFT) }
    var touchYStart by remember { mutableStateOf<Float?>(null) }
    val gestureShiftY = remember { Animatable(0f) }
    val navScope = rememberCoroutineScope()
    var moveJob by remember { mutableStateOf<Job?>(null) }

    fun finish(m: Move, durationMs: Int) {
        moveJob = navScope.launch(start = CoroutineStart.UNDISPATCHED) {
            moveProgress.animateTo(1f, tween(durationMs, easing = OneUiEasing.Default))
            if (move == m) move = null
            gesture.snapTo(0f)
            gestureShiftY.snapTo(0f)
            touchYStart = null
        }
    }

    fun navigate(to: String) {
        val from = screen
        if (to == from) return
        val kind = when {
            isTab(from) && isTab(to) -> MoveKind.Tab
            to == backStack.lastOrNull() || isAncestor(to, from) -> MoveKind.Back
            else -> MoveKind.Forward
        }
        backStack = when (kind) {
            MoveKind.Tab -> emptyList()
            MoveKind.Forward -> backStack + from
            MoveKind.Back -> if (backStack.lastOrNull() == to) backStack.dropLast(1) else emptyList()
        }
        if (kind == MoveKind.Forward) holder.removeState(to)
        if (to == "search" && kind == MoveKind.Forward) searchFrom = from
        moveJob?.cancel()
        val tabDir = if (kind == MoveKind.Tab) {
            val fromIdx = tabs.indexOfFirst { it.key == from }
            val toIdx = tabs.indexOfFirst { it.key == to }
            if (toIdx >= fromIdx) 1f else -1f
        } else 1f
        val m = Move(from, to, kind, tabDir)
        edge = BackEventCompat.EDGE_LEFT
        move = m
        screen = to
        val duration = when (kind) {
            MoveKind.Tab -> OneUiDuration.TabSwitch
            MoveKind.Forward -> OneUiDuration.PushEnter
            MoveKind.Back -> OneUiDuration.PopExit
        }
        val easing = if (kind == MoveKind.Forward) OneUiEasing.Push else OneUiEasing.Default
        // Undispatched, so the reset lands before the next frame draws the new move.
        moveJob = navScope.launch(start = CoroutineStart.UNDISPATCHED) {
            moveProgress.snapTo(0f)
            gesture.snapTo(0f)
            gestureShiftY.snapTo(0f)
            touchYStart = null
            moveProgress.animateTo(1f, tween(duration, easing = easing))
            if (move == m) move = null
        }
    }
    fun back() = navigate(parentOf(screen))

    fun openResult(e: SearchEntry) {
        searchResult = e.route.takeUnless { isTab(it) }
        scrollTarget = e.item?.let { e.route to ScrollTarget(it, e.rows) }
        navigate(e.route)
    }

    // However the screen changed (a tap, the back gesture), drop what only applied to the one before.
    LaunchedEffect(screen) {
        if (isTab(screen)) searchResult = null
        if (scrollTarget?.first != screen) scrollTarget = null
    }

    // The hidden folder re-locks the moment you leave it, however you leave (back, gesture, tab).
    LaunchedEffect(screen) { if (screen != "sharedfolder") Sharing.lockFolder() }

    // One UI 9 predictive back: top screen scales down to 0.90 with 26dp card corners and tracks
    // the thumb horizontally + slightly vertically while uncovering the previous screen (-33.3% → 0).
    // Releasing glides off in 400ms (OneUiEasing.Default); cancelling settles smoothly back in 250ms.
    PredictiveBackHandler(enabled = screen != "home") { events ->
        val from = screen
        val target = parentOf(from)
        if (target == from) return@PredictiveBackHandler
        val kind = if (isTab(from) && isTab(target)) MoveKind.Tab else MoveKind.Back
        val tabDir = if (kind == MoveKind.Tab) {
            val fromIdx = tabs.indexOfFirst { it.key == from }
            val toIdx = tabs.indexOfFirst { it.key == target }
            if (toIdx >= fromIdx) 1f else -1f
        } else 1f
        val m = Move(from, target, kind, tabDir)
        moveJob?.cancel()
        moveProgress.snapTo(0f)
        gesture.snapTo(0f)
        gestureShiftY.snapTo(0f)
        touchYStart = null
        move = m
        try {
            events.collect { e ->
                edge = e.swipeEdge
                val startY = touchYStart ?: e.touchY.also { touchYStart = it }
                gesture.snapTo(e.progress.coerceIn(0f, 1f))
                gestureShiftY.snapTo((e.touchY - startY).coerceIn(-120f, 120f) * 0.2f)
            }
            screen = m.to
            if (backStack.lastOrNull() == m.to) backStack = backStack.dropLast(1)
            else if (isTab(m.to)) backStack = emptyList()
            // Predictive back already moved the card partway, so commit settles in 250ms (default easing).
            finish(m, if (kind == MoveKind.Tab) OneUiDuration.TabSwitch else OneUiDuration.Switch)
        } catch (e: CancellationException) {
            moveJob = navScope.launch {
                launch { gestureShiftY.animateTo(0f, tween(OneUiDuration.Switch, easing = OneUiEasing.Default)) }
                gesture.animateTo(0f, tween(OneUiDuration.Switch, easing = OneUiEasing.Default))
                touchYStart = null
                if (move == m) move = null
            }
            throw e
        }
    }

    @Composable
    fun Screen(s: String) {
        when (s) {
            // Services
            "notifications" -> NotificationSyncScreen(
                tick,
                onBack = ::back,
                onOpenApps = { navigate("apps") },
                onOpenPersistent = { navigate("persistent") },
                onOpenHistory = { navigate("history") },
                onOpenGeneral = { navigate("set_general") },
            )
            "apps" -> AppsScreen(onBack = ::back)
            "persistent" -> PersistentScreen(tick, onBack = ::back)
            "history" -> HistoryScreen(onBack = ::back)
            "calendar" -> SmartCalendarScreen(
                tick,
                onBack = ::back,
                onOpenReview = { navigate("review") },
                onOpenSummaries = { navigate("summaries") },
                onOpenAsk = { navigate("ask") },
                onOpenSettings = { navigate("set_calendar") },
                onOpenGeneral = { navigate("set_general") },
            )
            "summaries" -> SummariesScreen(onBack = ::back)
            "review" -> ReviewScreen(onBack = ::back)
            "ask" -> AskScreen(onBack = ::back)
            "sharing" -> ScreenSharingScreen(tick, onBack = ::back, onOpenSettings = { navigate("set_sharing") })
            "second_screen" -> SecondScreenScreen(tick, onBack = ::back, onOpenSettings = { navigate("set_second_screen") })
            "files" -> FilesScreen(tick, onBack = ::back, onOpenSettings = { navigate("set_files") })
            "connected_devices" -> ConnectedDevicesScreen(
                tick,
                onBack = ::back,
                onOpenSettings = { navigate("set_connected_devices") },
                onOpenGeneral = { navigate("set_general") },
            )
            "intelligence" -> IntelligenceSyncScreen(
                tick,
                onBack = ::back,
                onOpenSettings = { navigate("set_intelligence") },
                onOpenGeneral = { navigate("set_general") },
            )

            // Settings
            "search" -> SearchScreen(devOptions, onBack = ::back, onOpen = ::openResult)
            "settings" -> SettingsHomeScreen(
                onOpenSearch = { navigate("search") },
                onOpenGeneral = { navigate("set_general") },
                onOpen = {
                    when (it) {
                        Service.Notifications -> navigate("set_notifications")
                        Service.Calendar -> navigate("set_calendar")
                        Service.Sharing -> navigate("set_sharing")
                        Service.SecondScreen -> navigate("set_second_screen")
                        Service.Files -> navigate("set_files")
                        Service.ConnectedDevices -> navigate("set_connected_devices")
                        Service.Intelligence -> navigate("set_intelligence")
                    }
                },
            )
            "set_general" -> GeneralSettingsScreen(
                tick,
                onBack = ::back,
                onOpenDevices = { navigate("devices") },
                onOpenNetworks = { navigate("networks") },
            )
            "set_notifications" -> NotificationSettingsScreen(tick, onBack = ::back)
            "set_calendar" -> CalendarSettingsScreen(tick, onBack = ::back)
            "set_sharing" -> SharingSettingsScreen(tick, onBack = ::back)
            "set_second_screen" -> ReceiverSettingsScreen(onBack = ::back)
            "set_files" -> FilesSettingsScreen(tick, onBack = ::back)
            "set_connected_devices" -> ConnectedDevicesSettingsScreen(tick, onBack = ::back)
            "set_intelligence" -> IntelligenceSyncSettingsScreen(tick, onBack = ::back)
            "devices" -> DevicesScreen(onBack = ::back, onOpenPairing = { navigate("set_general") })
            "networks" -> TrustedNetworksScreen(tick, onBack = ::back)

            // About
            "about" -> AboutScreen(
                devOptions = devOptions,
                onOpenIntro = { navigate("intro") },
                onOpenChangelog = { navigate("changelog") },
                onDevOptionsEnabled = { devOptions = true },
            )
            "intro" -> IntroScreen(onDone = ::back, onBack = ::back)
            "changelog" -> ChangelogScreen(onBack = ::back)

            // Developer options
            "developer" -> DeveloperHomeScreen(
                onOpenGeneral = { navigate("dev_general") },
                onOpenNotifications = { navigate("dev_notifications") },
                onOpenCalendar = { navigate("dev_calendar") },
                onDisable = { navigate("about"); devOptions = false },
            )
            "dev_general" -> DevGeneralScreen(onBack = ::back)
            "dev_notifications" -> DevNotificationsScreen(onBack = ::back, onOpenNotifAccess = { navigate("notifaccess") })
            "dev_calendar" -> DevCalendarScreen(onBack = ::back)
            "notifaccess" -> NotifAccessScreen(onBack = ::back, onOpenFolder = { navigate("sharedfolder") })
            "sharedfolder" -> SharedFolderScreen(onBack = ::back)

            else -> HomeScreen(
                tick,
                onOpen = { navigate(it.key) },
                onOpenGeneral = { navigate("set_general") },
                onOpenSearch = { navigate("search") },
            )
        }
    }

    val hazeState = remember { HazeState() }

    // The screen stack, shared by both layouts: the screen being left and the one being shown,
    // lower one first. A screen stays composed while it moves between the two, so nothing reloads.
    @Composable
    fun Screens(wide: Boolean) {
        val m = move
        val layers = when {
            m == null -> listOf(screen)
            m.kind == MoveKind.Back -> listOf(m.to, m.from).distinct()
            else -> listOf(m.from, m.to).distinct()
        }
        Box(Modifier.fillMaxSize().background(OneUi.colors.background)) {
            layers.forEach { s ->
                key(s) {
                    val isOutgoing = m != null && s == m.from
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer { placeLayer(m, s, moveProgress.value, gesture.value, gestureShiftY.value, edge, wide) }
                    ) {
                        CompositionLocalProvider(
                            LocalHazeState provides if (isOutgoing) null else hazeState,
                            LocalBottomBarInset provides if (isTab(s) && !wide) BottomBarSpace else 0.dp,
                            LocalScrollTarget provides scrollTarget?.takeIf { it.first == s }?.second,
                        ) {
                            holder.SaveableStateProvider(s) { Screen(s) }
                        }
                        // Subtle dim on underlying screen that clears as it is uncovered.
                        if (m?.kind == MoveKind.Back && s == m.to) {
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .graphicsLayer { alpha = 0.14f * (1f - backReveal(moveProgress.value, gesture.value)) }
                                    .background(Color.Black)
                            )
                        }
                    }
                }
            }
        }
    }

    // Adaptive navigation (Rule 12 / 09 §1): <600dp = floating bottom glass capsule,
    // 600–839dp = left collapsible rail, ≥840dp = left collapsible drawer.
    CompositionLocalProvider(LocalHazeState provides hazeState) {
        BoxWithConstraints(Modifier.fillMaxSize().background(OneUi.colors.background)) {
            val useSideNav = maxWidth >= 600.dp
            val expandedDrawer = maxWidth >= 840.dp
            if (useSideNav) {
                val m = move
                val navVisible = topLevel || (m?.kind == MoveKind.Back && isTab(m.to))
                Row(Modifier.fillMaxSize()) {
                    AnimatedVisibility(
                        visible = navVisible,
                        enter = fadeIn(tween(OneUiDuration.Default, easing = OneUiEasing.Default)) +
                            slideInHorizontally(tween(OneUiDuration.Default, easing = OneUiEasing.Default)) { -it },
                        exit = fadeOut(tween(OneUiDuration.Short, easing = OneUiEasing.Exit)) +
                            slideOutHorizontally(tween(OneUiDuration.Short, easing = OneUiEasing.Exit)) { -it },
                    ) {
                        OneUiNavRail(
                            tabs = tabs,
                            selected = m?.to ?: screen,
                            onSelect = { if (topLevel) navigate(it) },
                            expandedDefault = expandedDrawer,
                        )
                    }
                    Box(Modifier.weight(1f).fillMaxHeight().clipToBounds()) { Screens(wide = true) }
                }
            } else {
                Box(Modifier.fillMaxSize()) {
                    Screens(wide = false)
                    AnimatedVisibility(
                        visible = topLevel,
                        modifier = Modifier.align(Alignment.BottomCenter),
                        enter = fadeIn(tween(OneUiDuration.Default, easing = OneUiEasing.Default)) +
                            slideInVertically(tween(OneUiDuration.Default, easing = OneUiEasing.Default)) { it },
                        exit = fadeOut(tween(OneUiDuration.Short, easing = OneUiEasing.Exit)) +
                            slideOutVertically(tween(OneUiDuration.Short, easing = OneUiEasing.Exit)) { it },
                    ) {
                        OneUiBottomBar(tabs, selected = screen, onSelect = ::navigate)
                    }
                }
            }
        }
    }

    ShareRequestPrompt()
}

/** How far a back move has uncovered the screen below: a little while dragging, all of it once let go. */
private fun backReveal(moveProgress: Float, gesture: Float) = 0.25f * gesture + (1f - 0.25f * gesture) * moveProgress

/**
 * Places screen [s] for the running move [m]. Going deeper, the new screen slides in from the right
 * over the old one; between tabs they cross-fade. Going back follows Android's predictive back:
 * the screen scales to 90%, rounds its corners and shifts toward the swipe while the finger is
 * down ([gesture]), then slides off that way once it's let go ([moveProgress]); the back button
 * and back arrows play just the slide.
 */
private fun GraphicsLayerScope.placeLayer(
    m: Move?,
    s: String,
    moveProgress: Float,
    gesture: Float,
    shiftY: Float,
    edge: Int,
    wide: Boolean = false,
) {
    if (m == null) return
    val w = size.width
    when (m.kind) {
        MoveKind.Tab -> {
            // One UI 9 menu-to-menu switch: directional glide + subtle scale + fast-out/smooth-in fade.
            // Horizontal glide on bottom-bar phones; vertical glide on left-rail tablets.
            val t = (gesture * 0.4f + moveProgress).coerceIn(0f, 1f)
            val dir = m.tabDir
            if (s == m.to) {
                val enterShift = dir * 36.dp.toPx() * (1f - t)
                if (wide) translationY = enterShift else translationX = enterShift
                val sc = 0.985f + 0.015f * t
                scaleX = sc
                scaleY = sc
                alpha = ((t - 0.08f) / 0.62f).coerceIn(0f, 1f)
            } else {
                val exitShift = -dir * 28.dp.toPx() * t
                if (wide) translationY = exitShift else translationX = exitShift
                val sc = 1f - 0.015f * t
                scaleX = sc
                scaleY = sc
                alpha = (1f - t * 2.4f).coerceIn(0f, 1f)
            }
        }
        MoveKind.Forward -> if (s == m.to) {
            // One UI 9 page push: new page X 100%→0 (450ms, Push easing).
            translationX = w * (1f - moveProgress)
        } else {
            // Old page slides to -33.3% and fades out over the first 150ms (1/3 of 450ms).
            translationX = -w * 0.333f * moveProgress
            alpha = (1f - moveProgress * 3f).coerceIn(0f, 1f)
        }
        MoveKind.Back -> {
            // Native One UI 9 / Android 17 predictive back:
            // - Foreground card shrinks to 0.90 with 28dp rounded corners, staying at least 8dp inside
            //   BOTH left and right edges so all 4 corners remain visible while dragging.
            // - Underlying screen stays full-bleed (no blank edge gap) and gently scales 0.96 → 1.0.
            // - On release, the card glides away and fades out cleanly in 250ms (OneUiEasing.Default).
            val g = OneUiEasing.Default.transform(gesture.coerceIn(0f, 1f))
            val dir = if (edge == BackEventCompat.EDGE_RIGHT) -1f else 1f
            if (s == m.from) {
                if (g > 0f) {
                    val scale = 1f - 0.10f * g
                    val maxDragShift = (w * 0.05f - 8.dp.toPx()).coerceAtLeast(0f)
                    val dragX = dir * maxDragShift * g
                    val exitX = dir * w * 0.35f
                    translationX = dragX + (exitX - dragX) * moveProgress
                    translationY = shiftY.coerceIn(-16.dp.toPx(), 16.dp.toPx()) * (1f - moveProgress)
                    val finalScale = scale - 0.04f * moveProgress
                    scaleX = finalScale
                    scaleY = finalScale
                    shadowElevation = (12.dp.toPx() * g) * (1f - moveProgress)
                    shape = RoundedCornerShape(28.dp * g)
                    clip = true
                    alpha = (1f - moveProgress * 1.4f).coerceIn(0f, 1f)
                } else {
                    // Tap Back button / top-left back arrow: One UI 9 pop exit (0 → 100%, 400ms Default).
                    translationX = w * moveProgress
                }
            } else {
                val reveal = backReveal(moveProgress, g)
                if (g > 0f) {
                    // Stay full-bleed (zero blank gap on either edge) with subtle depth zoom 0.96 → 1.0.
                    val underScale = 0.96f + 0.04f * reveal
                    scaleX = underScale
                    scaleY = underScale
                } else {
                    // Tap Back: One UI 9 pop enter (-33.3% → 0, 400ms Default).
                    translationX = -w * 0.333f * (1f - moveProgress)
                }
            }
        }
    }
}

/** When another device asks to see all notifications here, prompt the user; granting needs biometric auth. */
@Composable
private fun ShareRequestPrompt() {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val requests by SyncEngine.pendingShareRequests.collectAsState()
    val (id, name) = requests.entries.firstOrNull()?.toPair() ?: return

    OneUiDialog(
        title = "Share your notifications?",
        confirmText = "Allow",
        dismissText = "Deny",
        onDismiss = { SyncEngine.denyShare(id) },
        onConfirm = {
            // Confirm it's really you before any notification leaves this device.
            AppLock.authenticate(ctx as Activity, "Allow your devices to see your notifications") { ok ->
                if (ok) SyncEngine.grantShare(id) else SyncEngine.denyShare(id)
            }
        },
    ) {
        Text(
            "your other device wants to see all notifications on this device, including apps you haven't chosen to sync. " +
                "This is meant for notification sharing.",
            style = MaterialTheme.typography.bodyMedium,
            color = c.text,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "While it's on, this device shows a notification that it's sharing, and you can stop it any time " +
                "in Settings → Notification sync. Allowing needs your fingerprint, face or screen lock.",
            style = MaterialTheme.typography.bodyMedium,
            color = c.textSecondary,
        )
    }
}

// ------------------------------------------------------------------ settings

@Composable
private fun GeneralSettingsScreen(tick: Int, onBack: () -> Unit, onOpenDevices: () -> Unit, onOpenNetworks: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val status by SyncEngine.status.collectAsState()
    val peers by SyncEngine.peers.collectAsState()
    var secret by remember { mutableStateOf(SyncPrefs.secret(ctx)) }
    fun savePairing(s: String?) {
        SyncPrefs.setSecret(ctx, s)
        secret = s
        SyncEngine.restart(ctx)
    }
    val cloud by CloudSync.state.collectAsState()
    WatchQuota()
    var signingIn by remember { mutableStateOf(false) }
    var cloudError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var appLock by remember { mutableStateOf(SyncPrefs.appLock(ctx)) }
    val lockAvailable = remember(tick) { AppLock.available(ctx) }
    var lockDelay by remember { mutableIntStateOf(SyncPrefs.lockDelayMin(ctx)) }
    var showLockDelay by remember { mutableStateOf(false) }

    fun setAppLock(on: Boolean) {
        appLock = on
        SyncPrefs.setAppLock(ctx, on)
        (ctx as Activity).setRecentsScreenshotEnabled(!on)
    }

    if (showLockDelay) {
        LockDelayDialog(
            selected = lockDelay,
            onPick = {
                lockDelay = it
                SyncPrefs.setLockDelayMin(ctx, it)
            },
            onDismiss = { showLockDelay = false },
        )
    }

    // Devices we sync with that are reachable right now, on this network or through the relay.
    val connected = peers.values.filter { it.active && status.via(it.id) != SyncEngine.Via.Offline }.sortedBy { it.name.lowercase() }
    val dotColor = when {
        secret == null -> c.textSecondary
        connected.isNotEmpty() -> c.success
        else -> c.warning
    }

    OneUiScreen(
        title = "General",
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { LinkSubtitle(rememberLinkStatus()) },
    ) {
        // Devices: shared by every service
        sectionHeader("Devices")
        item(key = "connection") {
            OneUiGroup {
                OneUiRow(
                    title = when {
                        secret == null -> "Not paired"
                        connected.isNotEmpty() -> connected.joinToString(", ") { it.name }
                        else -> "Searching…"
                    },
                    summary = when {
                        secret == null -> "Pair below to connect your devices"
                        connected.size == 1 -> connectionSummary(connected[0], status) + " · tap to manage"
                        connected.isNotEmpty() -> "${connected.size} devices connected · tap to manage"
                        else -> "Make sure your devices are on the same Wi-Fi, or turn on internet sync below"
                    },
                    leading = { StatusDot(dotColor, 12.dp) },
                    onClick = if (secret != null) onOpenDevices else null,
                    trailing = if (secret != null) ({ Chevron() }) else null,
                )
                status.lastError?.let {
                    GroupDivider()
                    OneUiRow(title = "Last error", summary = it, summaryColor = c.error)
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
        if (secret != null) {
            footnote(
                "To add a device, enter this code on it. Every device with the code syncs with the others.",
                key = "pairing-footer",
            )
        }

        sectionHeader("Security")
        item(key = "security") {
            OneUiGroup {
                OneUiRow(
                    title = "App lock",
                    summary = if (lockAvailable) "Ask for your fingerprint, face or screen lock to open Better Ecosystem Services"
                    else "Set up a fingerprint, face or screen lock on this device first",
                    enabled = lockAvailable || appLock,
                    leading = { Icon(painterResource(R.drawable.ic_lock), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                    onClick = {
                        // Removed the screen lock since turning it on: let it go without a prompt.
                        if (!lockAvailable) setAppLock(false)
                        else AppLock.authenticate(ctx as Activity, if (appLock) "Turn off app lock" else "Turn on app lock") { ok ->
                            if (ok) setAppLock(!appLock)
                        }
                    },
                    trailing = { OneUiSwitch(appLock) },
                )
                if (appLock) {
                    GroupDivider()
                    OneUiRow(
                        title = "Lock automatically",
                        summary = lockDelayLabel(lockDelay),
                        onClick = { showLockDelay = true },
                        trailing = {
                            Icon(painterResource(R.drawable.ic_chevron), null, tint = c.textSecondary, modifier = Modifier.size(20.dp))
                        },
                    )
                }
            }
        }
        footnote(
            "Its preview is hidden in recent apps while locked. " +
                "Notifications from your other devices keep showing as usual.",
            key = "security-footer",
        )

        sectionHeader("Search")
        item(key = "search") {
            var aiSearch by remember { mutableStateOf(SyncPrefs.aiSearch(ctx)) }
            val aiStatus by SmartReplies.status.collectAsState()
            LaunchedEffect(tick) { SmartReplies.refreshStatus(ctx) }
            val unsupported = aiStatus == FeatureStatus.UNAVAILABLE
            OneUiGroup {
                OneUiRow(
                    title = "Understand plain language",
                    summary = when (aiStatus) {
                        null -> "Checking this device…"
                        FeatureStatus.UNAVAILABLE -> "Not supported on this device"
                        FeatureStatus.DOWNLOADING -> "Downloading Gemini Nano…"
                        FeatureStatus.DOWNLOADABLE -> if (aiSearch) "Gemini Nano downloads the first time a search needs it"
                        else "Needs a one-time Gemini Nano download"
                        else -> "Gemini Nano works out which setting you mean, on this device"
                    },
                    enabled = !unsupported && aiStatus != null,
                    leading = { Icon(painterResource(R.drawable.ic_sparkle), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                    onClick = {
                        aiSearch = !aiSearch
                        SyncPrefs.setAiSearch(ctx, aiSearch)
                        if (aiSearch && aiStatus == FeatureStatus.DOWNLOADABLE) SearchAi.ensureModel(ctx)
                    },
                    trailing = { OneUiSwitch(aiSearch && !unsupported) },
                )
            }
        }
        footnote(
            "Search, at the top of Settings and Home, finds settings by name and by what they do, in English and " +
                "Italian, on any device. With this on, Gemini Nano also reads questions like \"how do I stop sending " +
                "notifications to my tablet\" and puts the setting that does it first. It runs on this device: what " +
                "you type never leaves it.",
            key = "search-footer",
        )

        privilegedSection()

        // Internet relay through Firebase
        sectionHeader("Internet sync")
        item(key = "cloud") {
            OneUiGroup {
                if (!cloud.signedIn) {
                    OneUiRow(
                        title = if (signingIn) "Signing in…" else "Sign in with Google",
                        titleColor = c.primary,
                        summary = "Keep syncing when your devices are on different networks",
                        enabled = !signingIn,
                        onClick = {
                            signingIn = true
                            cloudError = null
                            scope.launch {
                                cloudError = CloudSync.signIn(ctx as Activity)
                                signingIn = false
                            }
                        },
                    )
                    cloudError?.let {
                        GroupDivider()
                        OneUiRow(title = "Couldn't sign in", summary = it, summaryColor = c.error)
                    }
                } else {
                    OneUiSwitchRow(
                        title = "Automatic",
                        summary = "Off on your trusted Wi-Fi networks (synced locally), on everywhere else",
                        checked = cloud.auto,
                        onCheckedChange = { CloudSync.setAuto(ctx, it) },
                    )
                    GroupDivider()
                    if (cloud.auto) {
                        val untrusted = cloud.network?.takeIf { cloud.onWifi && !cloud.trusted }
                        OneUiRow(
                            title = "Internet sync",
                            summary = when {
                                cloud.blocked -> "Paused: estimated traffic reached 7.5 GB this month"
                                cloud.trusted -> "Off · you're on ${cloud.network ?: "a trusted Wi-Fi"}"
                                untrusted != null -> "On · $untrusted isn't a trusted network"
                                cloud.onWifi -> "On · can't read this Wi-Fi's name"
                                cloud.connected -> "On · you're off Wi-Fi"
                                else -> "On · connecting…"
                            },
                            leading = {
                                StatusDot(
                                    when {
                                        cloud.trusted || cloud.blocked -> c.textSecondary
                                        cloud.connected -> c.success
                                        else -> c.warning
                                    }
                                )
                            },
                            // One tap to trust the network you're on (e.g. home, right after updating).
                            trailing = untrusted?.let { n ->
                                {
                                    OneUiTextAction("Trust") {
                                        SyncPrefs.setTrustedNetwork(ctx, n, true)
                                        SyncEngine.trustedNetworksChanged()
                                    }
                                }
                            },
                        )
                        GroupDivider()
                        val trustedCount = remember(tick, cloud.trusted, cloud.network) { SyncPrefs.trustedNetworks(ctx).size }
                        OneUiRow(
                            title = "Trusted Wi-Fi networks",
                            summary = when (trustedCount) {
                                0 -> "None yet · internet sync is used on every Wi-Fi"
                                1 -> "1 network"
                                else -> "$trustedCount networks"
                            },
                            leading = { Icon(painterResource(R.drawable.ic_wifi), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                            onClick = onOpenNetworks,
                            trailing = {
                                Icon(painterResource(R.drawable.ic_chevron), null, tint = c.textSecondary, modifier = Modifier.size(20.dp))
                            },
                        )
                    } else {
                        OneUiSwitchRow(
                            title = "Sync over the internet",
                            summary = when {
                                cloud.blocked -> "Turned off: estimated traffic reached 7.5 GB this month"
                                !cloud.enabled -> "Off · only syncs on the same Wi-Fi"
                                cloud.connected -> "Ready · used only when your devices aren't on the same network"
                                else -> "Connecting…"
                            },
                            checked = cloud.enabled,
                            onCheckedChange = { on ->
                                if (!CloudSync.setEnabled(ctx, on)) {
                                    Toast.makeText(ctx, "Monthly internet sync limit reached", Toast.LENGTH_SHORT).show()
                                }
                            },
                        )
                    }
                    GroupDivider()
                    OneUiRow(
                        title = cloud.email ?: "Signed in",
                        summary = "Google account",
                        trailing = { OneUiTextAction("Sign out") { scope.launch { CloudSync.signOut(ctx) } } },
                    )
                }
            }
        }
        footnote(
            "Sign in with the same Google account on both devices. With Automatic on, internet sync stays off " +
                "on your trusted Wi-Fi networks (where devices sync locally) and switches on anywhere else, " +
                "including public Wi-Fi, which usually keeps devices from seeing each other. " +
                "Notifications stay encrypted with your pairing code: Firebase only passes along data it can't read, " +
                "and never keeps it. Each one is deleted as soon as it arrives, or within 30 seconds.",
            key = "cloud-footer",
        )

        if (cloud.signedIn) {
            sectionHeader("Firebase quota")
            item(key = "quota") {
                OneUiGroup {
                    OneUiProgressRow(
                        title = "Traffic this month",
                        value = "${formatBytes(cloud.monthBytes)} of 10 GB",
                        fraction = cloud.monthBytes.toFloat() / CloudSync.FREE_BYTES_PER_MONTH,
                        summary = "A deliberately high estimate, counting only what goes through Firebase (not " +
                            "notifications synced over Wi-Fi); the Firebase console may show less. " +
                            if (cloud.unlimited) "The 7.5 GB automatic limit is unlocked for this account."
                            else "Internet sync turns off by itself at 7.5 GB.",
                    )
                    GroupDivider()
                    OneUiProgressRow(
                        title = "Devices online",
                        value = "${cloud.devicesOnline} of ${CloudSync.FREE_CONNECTIONS}",
                        fraction = cloud.devicesOnline.toFloat() / CloudSync.FREE_CONNECTIONS,
                    )
                }
            }
            footnote(
                "Estimated, for everyone using this app's Firebase project on the free plan. If a limit is " +
                    "reached, internet sync pauses until next month. Nothing is ever charged.",
                key = "quota-footer",
            )
        }

    }
}

@Composable
private fun NotificationSettingsScreen(tick: Int, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    var aiReplies by remember { mutableStateOf(SyncPrefs.aiReplies(ctx)) }
    var remoteVolume by remember { mutableStateOf(SyncPrefs.remoteVolume(ctx)) }
    val aiStatus by SmartReplies.status.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(tick) { SmartReplies.refreshStatus(ctx) }
    val peers by SyncEngine.peers.collectAsState()
    // Devices this one is actively sharing all notifications with; observed so toggling off updates at once.
    val sharedWithIds by SyncEngine.sharedWith.collectAsState()
    val sharingWith = remember(sharedWithIds, peers) {
        sharedWithIds.map { id -> id to (peers[id]?.name ?: "Device") }
    }

    OneUiScreen(
        title = "Notification sync",
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { Text("Settings", style = MaterialTheme.typography.bodyMedium, color = c.textSecondary) },
    ) {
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

        // Devices this one is sharing all notifications with (debug Notification access). Only the
        // devices the user granted, each revocable here; shown only while at least one is active.
        if (sharingWith.isNotEmpty()) {
            sectionHeader("Notification sharing")
            item(key = "sharing") {
                OneUiGroup {
                    sharingWith.forEachIndexed { i, (id, name) ->
                        if (i > 1) GroupDivider()
                        OneUiSwitchRow(
                            title = "Your device",
                            summary = "Seeing all notifications on this device",
                            leading = { Icon(painterResource(R.drawable.ic_eye), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                            checked = true,
                            onCheckedChange = { SyncEngine.stopSharing(id) },
                        )
                    }
                }
            }
            footnote(
                "You allowed your devices to see all your notifications. Turn one off to stop " +
                    "immediately. While any is on, this device shows an ongoing notification.",
                key = "sharing-footer",
            )
        }

    }
}

/** Keeps the Firebase quota counters live while the calling screen is showing and the app is in front. */
@Composable
private fun WatchQuota() {
    val lifecycle = (LocalContext.current as ComponentActivity).lifecycle
    DisposableEffect(lifecycle) {
        var watching = false
        fun watch(on: Boolean) {
            if (on == watching) return
            watching = on
            CloudSync.watchQuota(on)
        }
        val observer = LifecycleEventObserver { _, _ -> watch(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            watch(false)
        }
    }
}

// ------------------------------------------------------------------ trusted networks

@Composable
private fun TrustedNetworksScreen(tick: Int, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val cloud by CloudSync.state.collectAsState()
    var networks by remember { mutableStateOf(SyncPrefs.trustedNetworks(ctx)) }
    var newName by rememberSaveable { mutableStateOf("") }
    var permTick by remember { mutableIntStateOf(0) }
    val access = remember(tick, permTick) { LocationAccess.read(ctx) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        permTick++
        // Denied for good (no dialog any more): the only way left is the app's settings page.
        val refused = result.any { (p, ok) -> !ok && !(ctx as Activity).shouldShowRequestPermissionRationale(p) }
        if (refused) {
            ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${ctx.packageName}".toUri()))
        }
        SyncEngine.refreshNetwork()
    }
    fun setTrusted(name: String, on: Boolean) {
        SyncPrefs.setTrustedNetwork(ctx, name, on)
        networks = SyncPrefs.trustedNetworks(ctx)
        SyncEngine.trustedNetworksChanged()
    }

    OneUiScreen(
        title = "Trusted networks",
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = {
            Text("Wi-Fi where your devices sync directly", style = MaterialTheme.typography.bodyMedium, color = c.textSecondary)
        },
    ) {
        // Android hides the Wi-Fi's name without location access; ask for whatever is still missing.
        access.missing()?.let { step ->
            sectionHeader("Wi-Fi name")
            item(key = "access") {
                OneUiGroup {
                    OneUiRow(
                        title = step.title,
                        summary = step.summary,
                        summaryColor = c.primary,
                        leading = { StatusDot(c.warning) },
                        onClick = { step.fix(ctx, permLauncher::launch) },
                    )
                }
            }
            footnote(
                "Android only tells apps the name of the Wi-Fi you're on if they have location access. " +
                    "Better Ecosystem Services only reads the network's name: it never uses GPS or your location. " +
                    "Without it, every Wi-Fi counts as untrusted and internet sync stays on.",
                key = "access-footer",
            )
        }

        sectionHeader("Current network")
        item(key = "current") {
            OneUiGroup {
                val current = cloud.network
                OneUiRow(
                    title = current ?: if (cloud.onWifi) "Wi-Fi name hidden" else "Not on Wi-Fi",
                    summary = when {
                        current == null && cloud.onWifi -> "Allow location access to see it"
                        current == null -> "Connect to a Wi-Fi to add it"
                        current in networks -> "Trusted · your devices sync directly here"
                        else -> "Not trusted · notifications go through internet sync"
                    },
                    leading = { Icon(painterResource(R.drawable.ic_wifi), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                    trailing = current?.let { n ->
                        { OneUiTextAction(if (n in networks) "Remove" else "Trust") { setTrusted(n, n !in networks) } }
                    },
                )
            }
        }

        sectionHeader("Trusted")
        item(key = "trusted") {
            OneUiGroup {
                if (networks.isEmpty()) {
                    OneUiRow(title = "No trusted networks", summary = "Internet sync is used on every Wi-Fi")
                }
                networks.sortedBy { it.lowercase() }.forEachIndexed { i, n ->
                    if (i > 0) GroupDivider()
                    OneUiRow(title = n, trailing = { OneUiTextAction("Remove") { setTrusted(n, false) } })
                }
                GroupDivider()
                Column(Modifier.padding(horizontal = 24.dp, vertical = 16.dp)) {
                    OneUiTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        placeholder = "Add a network by name",
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None),
                        trailing = {
                            if (newName.isNotBlank()) OneUiTextAction("Add") {
                                setTrusted(newName.trim(), true)
                                newName = ""
                            }
                        },
                    )
                }
            }
        }
        footnote(
            "Trust the networks where your devices can reach each other, like your home Wi-Fi. On any other " +
                "Wi-Fi (cafés, hotels and airports usually keep devices apart), automatic internet sync switches " +
                "on. Devices that do see each other on the same network keep syncing directly either way. " +
                "Names must match exactly, including capitals.",
            key = "trusted-footer",
        )
    }
}

/** What's still needed for Android to tell us the Wi-Fi's name, in the order it has to be granted. */
private data class LocationAccess(val fine: Boolean, val background: Boolean, val locationOn: Boolean) {
    enum class Step(val title: String, val summary: String) {
        Location("Allow location access", "Needed to read the name of your Wi-Fi"),
        Background("Allow location all the time", "So the Wi-Fi is recognised while the app is closed"),
        TurnOn("Turn on location", "Android hides the Wi-Fi's name while location is off");

        fun fix(ctx: Context, request: (Array<String>) -> Unit) = when (this) {
            Location -> request(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            // Android opens the app's location page for this one, where "Allow all the time" is.
            Background -> request(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION))
            TurnOn -> ctx.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
        }
    }

    fun missing(): Step? = when {
        !fine -> Step.Location
        !background -> Step.Background
        !locationOn -> Step.TurnOn
        else -> null
    }

    companion object {
        fun read(ctx: Context) = LocationAccess(
            fine = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED,
            background = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED,
            locationOn = ctx.getSystemService(LocationManager::class.java).isLocationEnabled,
        )
    }
}

// ------------------------------------------------------------------ changelog

@Composable
private fun ChangelogScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val current = remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() }
    OneUiScreen(
        title = "Changelog",
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = {
            Text("What's new in each version", style = MaterialTheme.typography.bodyMedium, color = c.textSecondary)
        },
    ) {
        Changelog.releases.forEach { release ->
            sectionHeader(if (release.version == current) "Version ${release.version} · installed" else "Version ${release.version}")
            item(key = "release:${release.version}") {
                OneUiGroup {
                    Column(Modifier.padding(horizontal = 24.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        release.changes.forEach { change ->
                            Row {
                                Box(
                                    Modifier
                                        .padding(top = 9.dp)
                                        .size(6.dp)
                                        .clip(androidx.compose.foundation.shape.CircleShape)
                                        .background(c.primary)
                                )
                                Spacer(Modifier.width(14.dp))
                                Text(change, style = MaterialTheme.typography.bodyMedium, color = c.text)
                            }
                        }
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------------ developer options

/** Developer options of notification sync. */
@Composable
private fun DevNotificationsScreen(onBack: () -> Unit, onOpenNotifAccess: () -> Unit) {
    val c = OneUi.colors
    val activeShares by Sharing.active.collectAsState()

    OneUiScreen(
        title = "Notification sync",
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { Text("Developer options", style = MaterialTheme.typography.bodyMedium, color = c.textSecondary) },
    ) {
        sectionHeader("Debugging")
        item(key = "notifaccess") {
            OneUiGroup {
                OneUiRow(
                    title = "Notification access",
                    summary = if (activeShares.isEmpty()) "Ask another device to let you see all its notifications"
                    else "Viewing ${activeShares.size} ${if (activeShares.size == 1) "device" else "devices"}",
                    summaryColor = if (activeShares.isEmpty()) c.textSecondary else c.success,
                    leading = { Icon(painterResource(R.drawable.ic_eye), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                    onClick = onOpenNotifAccess,
                    trailing = {
                        Icon(painterResource(R.drawable.ic_chevron), null, tint = c.textSecondary, modifier = Modifier.size(20.dp))
                    },
                )
            }
        }
        footnote(
            "Request another device's notifications for debugging. The other device must allow it with " +
                "biometric authentication, and can stop it any time.",
            key = "notifaccess-footer",
        )
    }
}

/** Developer options shared by every service. */
@Composable
private fun DevGeneralScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val cloud by CloudSync.state.collectAsState()
    WatchQuota()
    var password by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    val direct by WifiDirect.state.collectAsState()

    OneUiScreen(
        title = "General",
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { Text("Developer options", style = MaterialTheme.typography.bodyMedium, color = c.textSecondary) },
    ) {
        sectionHeader("Wi-Fi Direct")
        item(key = "direct-status") {
            OneUiGroup {
                OneUiRow(
                    title = "Status",
                    summary = when (direct.phase) {
                        WifiDirect.Phase.Off -> "Off"
                        WifiDirect.Phase.NoPermission -> "Needs the Nearby devices permission"
                        WifiDirect.Phase.WifiOff -> "Wi-Fi is off"
                        WifiDirect.Phase.Idle -> "Not linked"
                        WifiDirect.Phase.Joining -> "Looking for the group to join…"
                        WifiDirect.Phase.Hosting ->
                            if (direct.members > 0) "Hosting · ${direct.members} linked" else "Hosting · waiting for devices…"
                        WifiDirect.Phase.Joined -> "Linked"
                        WifiDirect.Phase.Busy -> "Paused · another app is using Wi-Fi Direct"
                    } + (direct.error?.let { " · $it" } ?: ""),
                )
            }
        }
        footnote(
            "Only screen sharing uses Wi-Fi Direct, while it runs. Notifications never use it.",
            key = "direct-footer",
        )

        sectionHeader("Internet sync limit")
        item(key = "limit") {
            OneUiGroup {
                OneUiProgressRow(
                    title = "Estimated traffic",
                    value = "${formatBytes(cloud.monthBytes)} of 7.5 GB",
                    fraction = cloud.monthBytes.toFloat() / CloudSync.LIMIT_BYTES,
                )
                GroupDivider()
                when {
                    !cloud.signedIn -> OneUiRow(
                        title = "Sign in with Google first",
                        summary = "The unlock applies to one Google account",
                    )
                    cloud.unlimited -> OneUiRow(
                        title = "Unlocked for ${cloud.email}",
                        summary = "Internet sync keeps working past 7.5 GB on this account's devices",
                        summaryColor = c.success,
                        trailing = { OneUiTextAction("Lock") { CloudSync.relock() } },
                    )
                    else -> Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text("Unlock for ${cloud.email}", style = MaterialTheme.typography.bodyLarge, color = c.text)
                        OneUiTextField(
                            value = password,
                            onValueChange = { password = it; wrong = false },
                            placeholder = "Password",
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                            visualTransformation = PasswordVisualTransformation(),
                        )
                        if (wrong) Text("Wrong password", style = MaterialTheme.typography.bodyMedium, color = c.error)
                        OneUiButton(
                            "Unlock",
                            onClick = {
                                if (CloudSync.unlock(password)) {
                                    password = ""
                                    Toast.makeText(ctx, "Limit unlocked for this account", Toast.LENGTH_SHORT).show()
                                } else {
                                    wrong = true
                                }
                            },
                            enabled = password.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
        footnote(
            "Unlocking lifts the automatic 7.5 GB limit only for the signed-in Google account. The free " +
                "Firebase plan still stops at 10 GB a month, and nothing is ever charged.",
            key = "dev-footer",
        )
    }
}

// ------------------------------------------------------------------ notification access (debug)

@Composable
private fun NotifAccessScreen(onBack: () -> Unit, onOpenFolder: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val status by SyncEngine.status.collectAsState()
    val peers by SyncEngine.peers.collectAsState()
    val pending by Sharing.pending.collectAsState()
    val active by Sharing.active.collectAsState()
    val items by Sharing.items.collectAsState()
    // Every device we know, grouped by the Google account it's signed in with. Accounts first by
    // name; "Not signed in" (LAN-only devices) last.
    val byAccount = peers.values.filter { !it.pc }.sortedBy { it.name.lowercase() }.groupBy { it.account }
    val accounts = byAccount.keys.sortedWith(compareBy({ it == null }, { it ?: "" }))

    OneUiScreen(
        title = "Notification access",
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = {
            Text(
                "See another device's notifications, with its permission",
                style = MaterialTheme.typography.bodyMedium,
                color = c.textSecondary,
            )
        },
    ) {
        if (peers.isEmpty()) {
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
                val offline = status.via(p.id) == SyncEngine.Via.Offline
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
                            Icon(
                                painterResource(p.icon), null,
                                tint = if (offline) c.textSecondary else c.primary, modifier = Modifier.size(28.dp),
                            )
                        },
                        onClick = {
                            if (p.id in active || p.id in pending) SyncEngine.cancelShare(p.id)
                            else if (!offline) SyncEngine.requestShare(p.id)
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
                        leading = { Icon(painterResource(R.drawable.ic_lock), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                        onClick = {
                            AppLock.authenticate(ctx as Activity, "Open the hidden folder") { ok ->
                                if (ok) { Sharing.unlockFolder(); onOpenFolder() }
                            }
                        },
                        trailing = {
                            Icon(painterResource(R.drawable.ic_chevron), null, tint = c.textSecondary, modifier = Modifier.size(20.dp))
                        },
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

// ------------------------------------------------------------------ hidden folder (shared notifications)

@Composable
private fun SharedFolderScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val items by Sharing.items.collectAsState()
    val unlocked by Sharing.unlocked.collectAsState()
    // Leaving the folder (back, or the app going to the background) re-locks it.
    fun leave() { Sharing.lockFolder(); onBack() }

    OneUiScreen(
        title = "Hidden folder",
        navigationIcon = R.drawable.ic_back,
        onNavigate = ::leave,
        subtitle = {
            Text(
                "Shared notifications, kept in memory on this device",
                style = MaterialTheme.typography.bodyMedium,
                color = c.textSecondary,
            )
        },
    ) {
        if (!unlocked) {
            // A restored navigation state can land here locked: require a fresh check.
            item(key = "locked") {
                OneUiGroup(Modifier.padding(top = 8.dp)) {
                    Column(
                        Modifier.fillMaxWidth().padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_lock), null, tint = c.textSecondary, modifier = Modifier.size(36.dp))
                        Text("Locked", style = MaterialTheme.typography.titleMedium, color = c.text)
                        OneUiButton(
                            "Unlock",
                            onClick = {
                                AppLock.authenticate(ctx as Activity, "Open the hidden folder") { ok ->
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
                Modifier.size(40.dp).clip(androidx.compose.foundation.shape.CircleShape).background(c.surfaceVariant),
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
                Text(
                    DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(e.time)),
                    style = MaterialTheme.typography.bodySmall, color = c.textSecondary,
                )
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

private fun formatBytes(b: Long): String = when {
    b >= 1L shl 30 -> "%.2f GB".format(b / (1L shl 30).toDouble())
    b >= 1L shl 20 -> "%.1f MB".format(b / (1L shl 20).toDouble())
    b >= 1L shl 10 -> "%.0f KB".format(b / (1L shl 10).toDouble())
    else -> "$b B"
}

// ------------------------------------------------------------------ main screen

@Composable
private fun NotificationSyncScreen(
    tick: Int,
    onBack: () -> Unit,
    onOpenApps: () -> Unit,
    onOpenPersistent: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenGeneral: () -> Unit,
) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val status by SyncEngine.status.collectAsState()
    val peers by SyncEngine.peers.collectAsState()
    val history by History.entries.collectAsState()

    var permTick by remember { mutableIntStateOf(0) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permTick++
    }
    val perms = remember(tick, permTick) { PermissionState.read(ctx) }
    val paired = remember(tick) { SyncPrefs.secret(ctx) != null }
    var syncEnabled by remember { mutableStateOf(SyncPrefs.syncEnabled(ctx)) }
    val allowedCount = remember(tick) { SyncPrefs.allowed(ctx).size }
    val ongoingKinds = remember(tick) { SyncPrefs.ongoingKinds(ctx) }
    val connected = peers.values.count { it.active && status.via(it.id) != SyncEngine.Via.Offline }

    OneUiScreen(
        title = "Notification sync",
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { LinkSubtitle(rememberLinkStatus()) },
    ) {
        serviceIntro(Service.Notifications)

        if (!paired) {
            item(key = "pair") {
                OneUiGroup(Modifier.padding(top = 16.dp)) {
                    OneUiRow(
                        title = "Pair your devices",
                        summary = "Set up pairing in Settings → General",
                        summaryColor = c.primary,
                        leading = { StatusDot(c.warning) },
                        onClick = onOpenGeneral,
                        trailing = { Chevron() },
                    )
                }
            }
        }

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

        sectionHeader("More")
        item(key = "more") {
            OneUiGroup {
                OneUiRow(
                    title = "History",
                    summary = when (history.size) {
                        0 -> "Received and sent notifications, saved on this device"
                        1 -> "1 notification in the last 30 days"
                        else -> "${history.size} notifications in the last 30 days"
                    },
                    leading = { Icon(painterResource(R.drawable.ic_history), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                    onClick = onOpenHistory,
                    trailing = { Chevron() },
                )
                GroupDivider()
                OneUiRow(
                    title = "Send test notification",
                    titleColor = c.primary,
                    enabled = connected > 0,
                    onClick = { SyncEngine.sendTest() },
                    trailing = {
                        Icon(painterResource(R.drawable.ic_send), null, tint = c.primary, modifier = Modifier.size(22.dp))
                    },
                )
            }
        }

        footnote(
            "Replies, media controls and notification sharing are in Settings → Notification sync. " +
                "Pairing, devices and internet sync are in Settings → General.",
            key = "footer",
        )
    }
}

@Composable
private fun PairedGroup(secret: String, onUnpair: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    var copied by remember { mutableStateOf(false) }
    var revealed by remember { mutableStateOf(false) }
    var confirmUnpair by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(2000); copied = false } }
    // Shown only briefly, like a password.
    LaunchedEffect(revealed) { if (revealed) { delay(30_000); revealed = false } }
    LaunchedEffect(confirmUnpair) { if (confirmUnpair) { delay(4000); confirmUnpair = false } }

    OneUiGroup {
        OneUiRow(
            title = "Pairing code",
            summary = if (revealed) Crypto.format(secret) else maskCode(Crypto.format(secret)),
            summaryColor = c.primary,
            // A step smaller than before so the 24 characters still fit on one line next to two buttons.
            summaryStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, fontSize = 14.sp),
            trailing = {
                OneUiIconButton(
                    icon = if (revealed) R.drawable.ic_eye_off else R.drawable.ic_eye,
                    contentDescription = if (revealed) "Hide code" else "Show code",
                    tint = c.primary,
                    onClick = { revealed = !revealed },
                )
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
    var showInput by remember { mutableStateOf(false) }

    OneUiGroup {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Set up the first device", style = MaterialTheme.typography.bodyLarge, color = c.text)
            Text(
                "Generate a code here, copy it, then enter it on each of your other devices.",
                style = MaterialTheme.typography.bodyMedium, color = c.textSecondary,
            )
            OneUiButton("Generate code", onClick = { onPair(Crypto.generateSecret()) }, modifier = Modifier.fillMaxWidth())
        }
        GroupDivider()
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Enter or create a code", style = MaterialTheme.typography.bodyLarge, color = c.text)
            Text(
                "Type the code from another device, or make up your own. Suggest fills a strong random one.",
                style = MaterialTheme.typography.bodyMedium, color = c.textSecondary,
            )
            OneUiTextField(
                value = input,
                onValueChange = { input = it },
                placeholder = "Enter pairing code",
                textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Characters,
                    autoCorrectEnabled = false,
                    // Hidden: also keeps the keyboard from learning or suggesting it.
                    keyboardType = if (showInput) KeyboardType.Ascii else KeyboardType.Password,
                ),
                visualTransformation = if (showInput) VisualTransformation.None else PasswordVisualTransformation('*'),
                trailing = {
                    OneUiIconButton(
                        icon = if (showInput) R.drawable.ic_eye_off else R.drawable.ic_eye,
                        contentDescription = if (showInput) "Hide code" else "Show code",
                        tint = c.textSecondary,
                        onClick = { showInput = !showInput },
                    )
                    OneUiTextAction("Suggest") { input = Crypto.generateSecret(); showInput = true }
                    OneUiTextAction("Paste") { pasteFromClipboard(ctx)?.let { input = it } }
                },
            )
            if (Crypto.isValid(input) && Crypto.isWeak(input)) {
                Text(
                    "This code is short and easy to guess. Anyone on your Wi-Fi who tries it could read your " +
                        "notifications. Use at least ${Crypto.SAFE_LEN} characters, or tap Suggest.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.warning,
                )
            }
            OneUiButton(
                "Pair",
                onClick = { onPair(Crypto.normalize(input)) },
                enabled = Crypto.isValid(input),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** Delay options for the app lock, in minutes. */
private val LockDelays = listOf(0, 1, 30)

private fun lockDelayLabel(min: Int): String = when (min) {
    0 -> "Immediately when closed"
    1 -> "1 minute after closing"
    else -> "$min minutes after closing"
}

@Composable
private fun LockDelayDialog(selected: Int, onPick: (Int) -> Unit, onDismiss: () -> Unit) {
    val c = OneUi.colors
    OneUiDialog(
        title = "Lock automatically",
        confirmText = "Done",
        onConfirm = onDismiss,
        onDismiss = onDismiss,
    ) {
        LockDelays.forEach { min ->
            OneUiCheckboxRow(
                text = lockDelayLabel(min),
                checked = min == selected,
                onCheckedChange = { if (it) { onPick(min); onDismiss() } },
            )
        }
    }
}

/** "ABCD-EFGH-…" → "****-****-…": the shape of the code without the code. */
private fun maskCode(formatted: String): String = formatted.map { if (it == '-') it else '*' }.joinToString("")

/** "Same Wi-Fi · 192.168.1.20" / "Via internet · last contact 14:05" for a connected device. */
private fun connectionSummary(peer: PeerInfo, status: SyncEngine.Status): String {
    val link = status.links[peer.id]
    return when (status.via(peer.id)) {
        SyncEngine.Via.Lan -> "Same Wi-Fi · ${link?.host?.hostAddress}" + if (link?.direct != null) " · Wi-Fi Direct too" else ""
        SyncEngine.Via.Direct -> "Wi-Fi Direct · ${link?.direct?.hostAddress}"
        SyncEngine.Via.Internet -> "Via internet · last contact ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(link!!.cloudSeen))}"
        SyncEngine.Via.Offline -> "Not connected"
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

internal enum class Permission(val title: String, val summary: String) {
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

internal data class PermissionState(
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
    val allPeers by SyncEngine.peers.collectAsState()
    val peers = allPeers.values.filter { it.active }.sortedBy { it.name.lowercase() }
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
        // Same app on another device → warn about duplicates before enabling.
        if (on && peers.any { app.pkg in it.installed }) confirming = app else apply(app.pkg, on)
    }

    confirming?.let { app ->
        val holders = peers.filter { app.pkg in it.installed }
        val syncing = holders.filter { app.pkg in it.allowed || it.pending[app.pkg] == true }
        val notYet = holders - syncing.toSet()
        var alsoRemote by remember(app.pkg) { mutableStateOf(false) }
        OneUiDialog(
            title = "Turn on ${app.label}?",
            confirmText = "Turn on",
            onDismiss = { confirming = null },
            onConfirm = {
                apply(app.pkg, true)
                if (alsoRemote) notYet.forEach { SyncEngine.requestRemoteAllow(it.id, app.pkg, true) }
                confirming = null
            },
        ) {
            Text(
                "${app.label} is also installed on ${names(holders)}. If you're signed in there too, " +
                    "you may get duplicate notifications: one from the app itself and one synced from this device.",
                style = MaterialTheme.typography.bodyMedium,
                color = c.textSecondary,
            )
            Spacer(Modifier.height(8.dp))
            if (syncing.isNotEmpty()) {
                Text(
                    "It's already being synced from ${names(syncing)}.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = c.text,
                )
            }
            if (notYet.isNotEmpty()) {
                OneUiCheckboxRow(
                    text = "Also turn on ${app.label} on ${names(notYet)}",
                    checked = alsoRemote,
                    onCheckedChange = { alsoRemote = it },
                )
            }
        }
    }

    options?.let { app ->
        var clearBoth by remember(app.pkg) { mutableStateOf(app.pkg !in keep) }
        val initialTargets = remember(app.pkg) { SyncPrefs.targetsFor(ctx, app.pkg) }
        // Which devices this app syncs to; starts all-on when there's no restriction.
        val checkedDevices = remember(app.pkg) {
            androidx.compose.runtime.mutableStateMapOf<String, Boolean>().apply {
                peers.forEach { put(it.id, initialTargets == null || it.id in initialTargets) }
            }
        }
        val anyDevice = peers.any { checkedDevices[it.id] == true }
        OneUiDialog(
            title = app.label,
            confirmText = "Done",
            onDismiss = { options = null },
            onConfirm = {
                SyncPrefs.setKeepOnDismiss(ctx, app.pkg, !clearBoth)
                if (peers.size > 1) {
                    val sel = peers.filter { checkedDevices[it.id] == true }.map { it.id }.toSet()
                    // All selected = no restriction (also covers new devices added later).
                    SyncPrefs.setAppTarget(ctx, app.pkg, if (sel.size == peers.size) null else sel)
                }
                keep = SyncPrefs.keepOnDismiss(ctx)
                SyncEngine.resync() // the other devices learn the new choices with the next sync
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
                            if (on) routeHint(ctx, app.pkg, peers) else null,
                            peerHint(app.pkg, peers),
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

/** "Only to A17" when an app is pinned to specific devices (nothing when it goes to all, the default). */
private fun routeHint(ctx: Context, pkg: String, peers: List<PeerInfo>): String? {
    val targets = SyncPrefs.targetsFor(ctx, pkg) ?: return null
    if (peers.size <= 1) return null
    val names = peers.filter { it.id in targets }.map { it.name }
    return if (names.isEmpty()) "Not synced to any device" else "Only to " + names.joinToString(", ")
}

/** "Also on Galaxy Tab S11 (syncing), Galaxy Book" style hint for apps other devices have too. */
private fun peerHint(pkg: String, peers: List<PeerInfo>): String? {
    val holders = peers.filter { pkg in it.installed }
    if (holders.isEmpty()) return null
    return "Also on " + holders.joinToString(", ") { p ->
        p.name + when (p.pending[pkg]) {
            true -> " (turning on…)"
            false -> " (turning off…)"
            null -> if (pkg in p.allowed) " (syncing)" else ""
        }
    }
}

/** "Tab S11", "Tab S11 and Book4", "Tab S11, Book4 and Watch". */
private fun names(peers: List<PeerInfo>): String {
    val n = peers.map { it.name }
    return if (n.size <= 1) n.firstOrNull().orEmpty() else n.dropLast(1).joinToString(", ") + " and " + n.last()
}

// ------------------------------------------------------------------ devices screen

@Composable
private fun DevicesScreen(onBack: () -> Unit, onOpenPairing: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val status by SyncEngine.status.collectAsState()
    val peers by SyncEngine.peers.collectAsState()
    val paired = status.paired
    // Reachable ones first, then by name.
    val list = peers.values.sortedWith(compareBy({ status.via(it.id) == SyncEngine.Via.Offline }, { it.name.lowercase() }))
    val connected = list.count { it.active && status.via(it.id) != SyncEngine.Via.Offline }
    var options by remember { mutableStateOf<PeerInfo?>(null) }
    val tablet = remember { ctx.resources.configuration.smallestScreenWidthDp >= 600 }

    options?.let { peer ->
        OneUiDialog(
            title = peer.name,
            confirmText = "Forget",
            dismissText = "Close",
            onDismiss = { options = null },
            onConfirm = {
                SyncEngine.forgetPeer(peer.id)
                options = null
            },
        ) {
            Text(
                deviceSummary(peer, status),
                style = MaterialTheme.typography.bodyMedium,
                color = c.text,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "Forgetting removes it from this list and clears its notifications here. It comes back if it " +
                    "connects again with your pairing code: to remove a device for good, unpair and pair the " +
                    "others with a new code.",
                style = MaterialTheme.typography.bodyMedium,
                color = c.textSecondary,
            )
        }
    }

    OneUiScreen(
        title = "Devices",
        navigationIcon = R.drawable.ic_back,
        onNavigate = onBack,
        subtitle = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(if (connected > 0) c.success else if (paired) c.warning else c.textSecondary)
                Spacer(Modifier.width(8.dp))
                Text(
                    when {
                        !paired -> "Not paired"
                        connected == 0 -> "None connected"
                        connected == 1 -> "1 connected"
                        else -> "$connected connected"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = c.textSecondary,
                )
            }
        },
    ) {
        sectionHeader("This device")
        item(key = "self") {
            OneUiGroup {
                OneUiRow(
                    title = SyncPrefs.deviceName(ctx),
                    summary = if (paired) "Paired" else "Not paired yet",
                    leading = {
                        Icon(painterResource(if (tablet) R.drawable.ic_tablet else R.drawable.ic_phone), null, tint = c.primary, modifier = Modifier.size(28.dp))
                    },
                )
            }
        }

        sectionHeader("Other devices")
        if (!paired || list.isEmpty()) {
            item(key = "empty") {
                OneUiGroup {
                    OneUiRow(
                        title = if (paired) "No other devices yet" else "Pair to add devices",
                        summary = if (paired) "Enter your pairing code on another device to add it"
                        else "Generate or enter a pairing code in Settings → General",
                        titleColor = c.text,
                        summaryColor = c.primary,
                        onClick = onOpenPairing,
                    )
                }
            }
        } else {
            itemsIndexed(list, key = { _, p -> "device:${p.id}" }) { i, peer ->
                Column(
                    Modifier
                        .padding(top = if (i == 0) 4.dp else 0.dp)
                        .clip(groupShape(i, list.size))
                        .background(c.surface)
                ) {
                    if (i > 0) GroupDivider()
                    DeviceRow(peer, status, onOptions = { options = peer }) { on -> SyncEngine.setPeerEnabled(peer.id, on) }
                }
            }
        }
        footnote(
            "Every device with your pairing code shows up here. Turn one off to stop sending it notifications " +
                "and hide the ones it sends; it keeps the code, so you can turn it back on any time.",
            key = "devices-footer",
        )
    }
}

/** What a device is doing right now, for its row and options dialog. */
private fun deviceSummary(peer: PeerInfo, status: SyncEngine.Status): String {
    val link = status.links[peer.id]
    val last = maxOf(peer.lastSeen, link?.lanSeen ?: 0, link?.cloudSeen ?: 0)
    return when {
        !peer.enabled -> "Off · not syncing with this device"
        peer.blocksUs -> "Turned off on ${peer.name}"
        status.via(peer.id) != SyncEngine.Via.Offline -> "Connected · " + connectionSummary(peer, status)
        last > 0 -> "Last seen " + DateUtils.getRelativeTimeSpanString(last, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
        else -> "Not connected"
    }
}

@Composable
private fun DeviceRow(peer: PeerInfo, status: SyncEngine.Status, onOptions: () -> Unit, onToggle: (Boolean) -> Unit) {
    val c = OneUi.colors
    val tick = rememberTick()
    val online = peer.active && status.via(peer.id) != SyncEngine.Via.Offline
    OneUiRow(
        title = peer.name,
        summary = deviceSummary(peer, status),
        summaryColor = when {
            online -> c.success
            peer.enabled && peer.blocksUs -> c.warning
            else -> c.textSecondary
        },
        // Split row, like the apps list: the row opens its options, the switch turns it on/off.
        onClick = onOptions,
        leading = {
            Icon(
                painterResource(peer.icon), null,
                tint = if (peer.enabled) c.primary else c.textSecondary,
                modifier = Modifier.size(28.dp),
            )
        },
        trailing = {
            Box(Modifier.width(1.dp).height(32.dp).background(c.divider))
            Spacer(Modifier.width(4.dp))
            Box(
                Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { tick(); onToggle(!peer.enabled) }
                    .padding(8.dp)
            ) { OneUiSwitch(peer.enabled) }
        },
    )
}

// ------------------------------------------------------------------ history screen

@Composable
private fun HistoryScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val entries by History.entries.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var keep by remember { mutableStateOf(SyncPrefs.keepHistory(ctx)) }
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
        navigationIcon = R.drawable.ic_back,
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
        item(key = "segments") {
            OneUiSegmented(listOf("Received", "Sent"), tab, { tab = it })
        }
        item(key = "search") {
            OneUiSearchField(query, { query = it }, "Search history")
        }
        if (shown.isEmpty()) {
            item(key = "empty") {
                OneUiGroup(Modifier.padding(top = 8.dp)) {
                    Column(
                        Modifier.fillMaxWidth().padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_history), null, tint = c.textSecondary, modifier = Modifier.size(36.dp))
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
                        SyncPrefs.setKeepHistory(ctx, it)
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
        footnote(
            "Persistent notifications like players, navigation and timers aren't saved.",
            key = "history-footer",
        )
    }
}

@Composable
private fun HistoryRow(e: History.Entry) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    var expanded by remember { mutableStateOf(false) }
    val icon by produceState<ImageBitmap?>(null, e.pkg) {
        value = withContext(Dispatchers.IO) {
            Mirror.appIcon(ctx, e.pkg)?.toBitmap(120, 120)?.asImageBitmap()
        }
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
            // Not installed here: first letter of the app name, One UI style.
            Box(
                Modifier.size(40.dp).clip(androidx.compose.foundation.shape.CircleShape).background(c.surfaceVariant),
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
                Text(
                    DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(e.time)),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.textSecondary,
                )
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
        // Not 24 h earlier: DST days are 23 or 25 hours long.
        day == dayStart(today - 1) -> "Yesterday"
        else -> DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(day))
    }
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
                        .clickable { tick(); onToggle(!checked) }
                        .padding(8.dp)
                ) { OneUiSwitch(checked) }
            } else {
                OneUiSwitch(checked)
            }
        },
    )
}
