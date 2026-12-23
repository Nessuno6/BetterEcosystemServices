package com.deangelis.notificationsync

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Bundle
import android.os.PersistableBundle
import android.provider.Settings
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.deangelis.bes.plugin.api.Crypto
import com.deangelis.bes.ui.R as UiR
import com.deangelis.notificationsync.ui.BottomBarSpace
import com.deangelis.notificationsync.ui.GroupDivider
import com.deangelis.notificationsync.ui.LocalBottomBarInset
import com.deangelis.notificationsync.ui.LocalHazeState
import com.deangelis.notificationsync.ui.LocalScrollTarget
import com.deangelis.notificationsync.ui.OneUiBottomBar
import com.deangelis.notificationsync.ui.OneUiButton
import com.deangelis.notificationsync.ui.OneUiCheckboxRow
import com.deangelis.notificationsync.ui.OneUiDialog
import com.deangelis.notificationsync.ui.OneUiDuration
import com.deangelis.notificationsync.ui.OneUiEasing
import com.deangelis.notificationsync.ui.OneUiGroup
import com.deangelis.notificationsync.ui.OneUiIconButton
import com.deangelis.notificationsync.ui.OneUiNavIconMotion
import com.deangelis.notificationsync.ui.OneUiNavRail
import com.deangelis.notificationsync.ui.OneUiProgressRow
import com.deangelis.notificationsync.ui.OneUiRow
import com.deangelis.notificationsync.ui.OneUiScreen
import com.deangelis.notificationsync.ui.OneUiSwitch
import com.deangelis.notificationsync.ui.OneUiSwitchRow
import com.deangelis.notificationsync.ui.OneUiTab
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
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException

class MainActivity : ComponentActivity() {
    /** Bumped on every resume so the UI re-reads permission and plugin state after returning from Settings. */
    private val resumeTick = mutableIntStateOf(0)

    companion object {
        /** A Core screen to open (e.g. "set_general" from a plugin's Pair banner). */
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
        display?.supportedModes?.maxByOrNull { it.refreshRate }?.let { mode ->
            window.attributes = window.attributes.apply {
                preferredDisplayModeId = mode.modeId
                preferredRefreshRate = mode.refreshRate
            }
        }
        window.frameRateBoostOnTouchEnabled = true
        val lockOn = SyncPrefs.appLock(this)
        if (!lockOn) AppLock.unlock()
        setRecentsScreenshotEnabled(!lockOn)
        SyncEngine.start(this)
        PluginBus.refreshMetadata(this)
        setContent {
            NotificationSyncTheme {
                val locked by AppLock.locked.collectAsState()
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
        PluginBus.refreshMetadata(this)
        SyncEngine.wake()
    }

    override fun onStart() {
        super.onStart()
        if (SyncPrefs.appLock(this)) AppLock.onForeground(SyncPrefs.lockDelayMs(this))
    }

    override fun onStop() {
        super.onStop()
        if (isChangingConfigurations) return
        if (SyncPrefs.appLock(this)) AppLock.onBackground(SyncPrefs.lockDelayMs(this))
    }
}

/** Shown instead of the app while it's locked; asks for authentication as soon as it's on screen. */
@Composable
private fun LockScreen(tick: Int) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    fun prompt() {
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
            painterResource(if (isSystemInDarkTheme()) UiR.drawable.logo_dark else UiR.drawable.logo_light),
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

private val Tabs = listOf(
    OneUiTab("home", "Home", UiR.drawable.ic_home, UiR.drawable.ic_home_filled, OneUiNavIconMotion.Pop),
    OneUiTab("settings", "Settings", UiR.drawable.ic_settings, iconMotion = OneUiNavIconMotion.Rotate),
    OneUiTab("about", "About", UiR.drawable.ic_about, UiR.drawable.ic_about_filled, OneUiNavIconMotion.DirectionalNudge),
)

private val DeveloperTab = OneUiTab("developer", "Developer", UiR.drawable.ic_developer, iconMotion = OneUiNavIconMotion.Tilt)

private enum class MoveKind { Forward, Back, Tab }
private data class Move(val from: String, val to: String, val kind: MoveKind, val tabDir: Float = 1f)

@Composable
private fun App(tick: Int) {
    val ctx = LocalContext.current
    var screen by rememberSaveable { mutableStateOf("home") }
    var backStack by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val requested by MainActivity.requestedPage.collectAsState()
    LaunchedEffect(requested) {
        requested?.let {
            if (it in SettingsSearch.screenTitles) screen = it
            MainActivity.requestedPage.value = null
        }
    }
    var devOptions by remember { mutableStateOf(SyncPrefs.devOptions(ctx)) }
    val tabs = remember(devOptions) { if (devOptions) Tabs + DeveloperTab else Tabs }
    fun isTab(s: String) = tabs.any { it.key == s }
    val topLevel = isTab(screen)

    var searchFrom by rememberSaveable { mutableStateOf("settings") }
    var searchResult by rememberSaveable { mutableStateOf<String?>(null) }
    var scrollTarget by remember { mutableStateOf<Pair<String, ScrollTarget>?>(null) }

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

    val holder = rememberSaveableStateHolder()
    var move by remember { mutableStateOf<Move?>(null) }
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

    LaunchedEffect(screen) {
        if (isTab(screen)) searchResult = null
        if (scrollTarget?.first != screen) scrollTarget = null
    }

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
            "search" -> SearchScreen(devOptions, onBack = ::back, onOpen = ::openResult)
            "settings" -> SettingsHomeScreen(
                onOpenSearch = { navigate("search") },
                onOpenGeneral = { navigate("set_general") },
                onOpen = { svc ->
                    val opened = PluginManager.openPlugin(ctx, PluginManager.descriptorFor(svc), "settings")
                    if (!opened) Toast.makeText(ctx, "Couldn't open ${svc.title} plugin", Toast.LENGTH_SHORT).show()
                },
            )
            "set_general" -> GeneralSettingsScreen(
                tick,
                onBack = ::back,
                onOpenDevices = { navigate("devices") },
                onOpenNetworks = { navigate("networks") },
            )
            "devices" -> DevicesScreen(onBack = ::back, onOpenPairing = { navigate("set_general") })
            "networks" -> TrustedNetworksScreen(tick, onBack = ::back)

            "about" -> AboutScreen(
                devOptions = devOptions,
                onOpenIntro = { navigate("intro") },
                onOpenChangelog = { navigate("changelog") },
                onDevOptionsEnabled = { devOptions = true },
            )
            "intro" -> IntroScreen(onDone = ::back, onBack = ::back)
            "changelog" -> ChangelogScreen(onBack = ::back)

            "developer" -> DeveloperHomeScreen(
                onOpenGeneral = { navigate("dev_general") },
                onDisable = { navigate("about"); devOptions = false },
            )
            "dev_general" -> DevGeneralScreen(onBack = ::back)

            else -> HomeScreen(
                tick,
                onOpen = { svc ->
                    val opened = PluginManager.openPlugin(ctx, PluginManager.descriptorFor(svc), "main")
                    if (!opened) Toast.makeText(ctx, "Couldn't open ${svc.title} plugin", Toast.LENGTH_SHORT).show()
                },
                onOpenGeneral = { navigate("set_general") },
                onOpenSearch = { navigate("search") },
            )
        }
    }

    val hazeState = remember { HazeState() }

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
}

private fun backReveal(moveProgress: Float, gesture: Float) = 0.25f * gesture + (1f - 0.25f * gesture) * moveProgress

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
            translationX = w * (1f - moveProgress)
        } else {
            translationX = -w * 0.333f * moveProgress
            alpha = (1f - moveProgress * 3f).coerceIn(0f, 1f)
        }
        MoveKind.Back -> {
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
                    translationX = w * moveProgress
                }
            } else {
                val reveal = backReveal(moveProgress, g)
                if (g > 0f) {
                    val underScale = 0.96f + 0.04f * reveal
                    scaleX = underScale
                    scaleY = underScale
                } else {
                    translationX = -w * 0.333f * (1f - moveProgress)
                }
            }
        }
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

    val connected = peers.values.filter { it.active && status.via(it.id) != SyncEngine.Via.Offline }.sortedBy { it.name.lowercase() }
    val dotColor = when {
        secret == null -> c.textSecondary
        connected.isNotEmpty() -> c.success
        else -> c.warning
    }

    OneUiScreen(
        title = "General",
        navigationIcon = UiR.drawable.ic_back,
        onNavigate = onBack,
        subtitle = { LinkSubtitle(rememberLinkStatus()) },
    ) {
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

        sectionHeader("Pairing")
        item(key = "pairing") {
            val s = secret
            if (s != null) PairedGroup(s, onUnpair = { savePairing(null) })
            else UnpairedGroup(onPair = ::savePairing)
        }
        if (secret != null) {
            footnote(
                "To add a device, enter this code on it. Every device with the code connects to all the others.",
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
                    leading = { Icon(painterResource(UiR.drawable.ic_lock), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                    onClick = {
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
                            Icon(painterResource(UiR.drawable.ic_chevron), null, tint = c.textSecondary, modifier = Modifier.size(20.dp))
                        },
                    )
                }
            }
        }
        footnote(
            "Its preview is hidden in recent apps while locked.",
            key = "security-footer",
        )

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
                            leading = { Icon(painterResource(UiR.drawable.ic_wifi), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
                            onClick = onOpenNetworks,
                            trailing = {
                                Icon(painterResource(UiR.drawable.ic_chevron), null, tint = c.textSecondary, modifier = Modifier.size(20.dp))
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
                "on your trusted Wi-Fi networks and switches on anywhere else. Everything stays encrypted with your " +
                "pairing code: Firebase only passes along ciphertext and deletes each packet within 30 seconds.",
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
                        summary = "A deliberately high estimate counting only Firebase relay traffic. " +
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
                "Estimated on the free Firebase plan. If a limit is reached, internet sync pauses until next month.",
                key = "quota-footer",
            )
        }
    }
}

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
        navigationIcon = UiR.drawable.ic_back,
        onNavigate = onBack,
        subtitle = {
            Text("Wi-Fi where your devices sync directly", style = MaterialTheme.typography.bodyMedium, color = c.textSecondary)
        },
    ) {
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
                "Android only reveals the Wi-Fi's name with location access. Better Ecosystem Services only reads " +
                    "the network name and never uses GPS or your location.",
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
                        else -> "Not trusted · traffic can use internet sync"
                    },
                    leading = { Icon(painterResource(UiR.drawable.ic_wifi), null, tint = c.primary, modifier = Modifier.size(24.dp)) },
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
            "Trust the networks where your devices can reach each other, like your home Wi-Fi. Names must match exactly.",
            key = "trusted-footer",
        )
    }
}

private data class LocationAccess(val fine: Boolean, val background: Boolean, val locationOn: Boolean) {
    enum class Step(val title: String, val summary: String) {
        Location("Allow location access", "Needed to read the name of your Wi-Fi"),
        Background("Allow location all the time", "So the Wi-Fi is recognised while the app is closed"),
        TurnOn("Turn on location", "Android hides the Wi-Fi's name while location is off");

        fun fix(ctx: Context, request: (Array<String>) -> Unit) = when (this) {
            Location -> request(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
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
    val current = remember { GitHubUpdater.currentCoreVersionName(ctx) }
    OneUiScreen(
        title = "Changelog",
        navigationIcon = UiR.drawable.ic_back,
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
                                        .clip(CircleShape)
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

// ------------------------------------------------------------------ developer options (Core)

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
        navigationIcon = UiR.drawable.ic_back,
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
            "Only screen sharing uses Wi-Fi Direct, while it runs.",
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
            "Unlocking lifts the automatic 7.5 GB limit only for the signed-in Google account.",
            key = "dev-footer",
        )
    }
}

// ------------------------------------------------------------------ devices screen

@Composable
private fun DevicesScreen(onBack: () -> Unit, onOpenPairing: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    val status by SyncEngine.status.collectAsState()
    val peers by SyncEngine.peers.collectAsState()
    val paired = status.paired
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
            Text(deviceSummary(peer, status), style = MaterialTheme.typography.bodyMedium, color = c.text)
            Spacer(Modifier.height(8.dp))
            Text(
                "Forgetting removes this device from the list and notifies installed plugins. It comes back if it " +
                    "connects again with your pairing code.",
                style = MaterialTheme.typography.bodyMedium,
                color = c.textSecondary,
            )
        }
    }

    OneUiScreen(
        title = "Devices",
        navigationIcon = UiR.drawable.ic_back,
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
                        Icon(
                            painterResource(if (tablet) UiR.drawable.ic_tablet else UiR.drawable.ic_phone),
                            null,
                            tint = c.primary,
                            modifier = Modifier.size(28.dp),
                        )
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
            "Every device with your pairing code shows up here. Turn one off to pause syncing with it.",
            key = "devices-footer",
        )
    }
}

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

// ------------------------------------------------------------------ pairing & helpers

@Composable
private fun PairedGroup(secret: String, onUnpair: () -> Unit) {
    val ctx = LocalContext.current
    val c = OneUi.colors
    var copied by remember { mutableStateOf(false) }
    var revealed by remember { mutableStateOf(false) }
    var confirmUnpair by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(2000); copied = false } }
    LaunchedEffect(revealed) { if (revealed) { delay(30_000); revealed = false } }
    LaunchedEffect(confirmUnpair) { if (confirmUnpair) { delay(4000); confirmUnpair = false } }

    OneUiGroup {
        OneUiRow(
            title = "Pairing code",
            summary = if (revealed) Crypto.format(secret) else maskCode(Crypto.format(secret)),
            summaryColor = c.primary,
            summaryStyle = MaterialTheme.typography.bodyLarge.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
            ),
            trailing = {
                OneUiIconButton(
                    icon = if (revealed) UiR.drawable.ic_eye_off else UiR.drawable.ic_eye,
                    contentDescription = if (revealed) "Hide code" else "Show code",
                    tint = c.primary,
                    onClick = { revealed = !revealed },
                )
                OneUiIconButton(
                    icon = if (copied) UiR.drawable.ic_check else UiR.drawable.ic_copy,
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
                style = MaterialTheme.typography.bodyMedium,
                color = c.textSecondary,
            )
            OneUiButton("Generate code", onClick = { onPair(Crypto.generateSecret()) }, modifier = Modifier.fillMaxWidth())
        }
        GroupDivider()
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Enter or create a code", style = MaterialTheme.typography.bodyLarge, color = c.text)
            Text(
                "Type the code from another device, or make up your own. Suggest fills a strong random one.",
                style = MaterialTheme.typography.bodyMedium,
                color = c.textSecondary,
            )
            OneUiTextField(
                value = input,
                onValueChange = { input = it },
                placeholder = "Enter pairing code",
                textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Characters,
                    autoCorrectEnabled = false,
                    keyboardType = if (showInput) KeyboardType.Ascii else KeyboardType.Password,
                ),
                visualTransformation = if (showInput) VisualTransformation.None else PasswordVisualTransformation('*'),
                trailing = {
                    OneUiIconButton(
                        icon = if (showInput) UiR.drawable.ic_eye_off else UiR.drawable.ic_eye,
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
                    "This code is short and easy to guess. Use at least ${Crypto.SAFE_LEN} characters, or tap Suggest.",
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

private val LockDelays = listOf(0, 1, 30)

private fun lockDelayLabel(min: Int): String = when (min) {
    0 -> "Immediately when closed"
    1 -> "1 minute after closing"
    else -> "$min minutes after closing"
}

@Composable
private fun LockDelayDialog(selected: Int, onPick: (Int) -> Unit, onDismiss: () -> Unit) {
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

private fun maskCode(formatted: String): String = formatted.map { if (it == '-') it else '*' }.joinToString("")

private fun connectionSummary(peer: PeerInfo, status: SyncEngine.Status): String {
    val link = status.links[peer.id]
    return when (status.via(peer.id)) {
        SyncEngine.Via.Lan -> "Same Wi-Fi · ${link?.host?.hostAddress}" + if (link?.direct != null) " · Wi-Fi Direct too" else ""
        SyncEngine.Via.Direct -> "Wi-Fi Direct · ${link?.direct?.hostAddress}"
        SyncEngine.Via.Internet -> "Via internet · last contact ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(link!!.cloudSeen))}"
        SyncEngine.Via.Offline -> "Not connected"
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
    return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}

private fun copyToClipboard(ctx: Context, text: String) {
    val clip = ClipData.newPlainText("Pairing code", text).apply {
        description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    }
    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}

private fun pasteFromClipboard(ctx: Context): String? =
    ctx.getSystemService(ClipboardManager::class.java).primaryClip
        ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()
