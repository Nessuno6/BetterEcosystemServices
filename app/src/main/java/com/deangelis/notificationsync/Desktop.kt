package com.deangelis.notificationsync

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.format.DateFormat
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Date

/**
 * The second screen's desktop UI: a taskbar along the bottom of the [CastServer] desktop display,
 * with every app, the open windows and a clock. One UI shows apps there in windows but draws no
 * title bars and no launcher outside DeX, so the taskbar is how windows are opened, brought to the
 * front, snapped, maximized, sent back to the phone and closed. It's an overlay window this app
 * puts on that display, so it's part of the picture wherever the desktop is shown.
 *
 * On a large enough display One UI starts Samsung DeX's own desktop there instead (its taskbar,
 * title bars and launcher); then this taskbar hides and DeX does the job.
 */
object Desktop {
    private const val TAG = "Desktop"
    private const val BAR_HEIGHT_DP = 56

    data class Win(val task: Int, val root: Int, val pkg: String, val l: Int, val t: Int, val r: Int, val b: Int, val visible: Boolean)

    private data class App(val pkg: String, val label: String)

    /** The desktop's windows, top (focused) first. */
    private val _windows = MutableStateFlow<List<Win>>(emptyList())
    val windows: StateFlow<List<Win>> = _windows

    private val drawerOpen = MutableStateFlow(false)
    /** The window whose menu is open (by task id). */
    private val menuFor = MutableStateFlow<Int?>(null)
    private val apps = MutableStateFlow<List<App>>(emptyList())

    /** Samsung DeX shows its own desktop on the display (on large enough screens): ours steps aside. */
    @Volatile private var systemDesktop = false

    private val main = Handler(Looper.getMainLooper())
    private var send: ((String) -> Unit)? = null
    private var view: ComposeView? = null
    private var wm: WindowManager? = null
    private var owner: OverlayOwner? = null
    /** Bounds a window had before it was maximized or snapped, to restore it. */
    private val restore = HashMap<Int, IntArray>()

    /** Puts the taskbar on [displayId]; [send] passes window actions to the helper. Off the main thread. */
    fun attach(ctx: Context, displayId: Int, send: (String) -> Unit) {
        val app = ctx.applicationContext
        this.send = send
        // An overlay on another display needs "display over other apps"; root or Shizuku can allow it.
        if (!Settings.canDrawOverlays(app)) Privileged.run(app, "appops set ${app.packageName} SYSTEM_ALERT_WINDOW allow")
        apps.value = launchable(app)
        main.post { show(app, displayId) }
    }

    fun detach() {
        send = null
        main.post {
            view?.let { v -> runCatching { wm?.removeViewImmediate(v) } }
            owner?.destroy()
            view = null; wm = null; owner = null
            _windows.value = emptyList()
            drawerOpen.value = false
            menuFor.value = null
            restore.clear()
            systemDesktop = false
        }
    }

    fun onWindows(json: String) {
        val a = runCatching { JSONArray(json) }.getOrNull() ?: return
        _windows.value = (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Win(o.getInt("task"), o.getInt("root"), o.getString("pkg"), o.getInt("l"), o.getInt("t"), o.getInt("r"), o.getInt("b"), o.optBoolean("visible", true))
        }
        val tasks = _windows.value.map { it.task }.toSet()
        restore.keys.retainAll(tasks)
        if (menuFor.value != null && menuFor.value !in tasks) menuFor.value = null
    }

    fun onSystemDesktop(present: Boolean) {
        systemDesktop = present
        main.post {
            drawerOpen.value = false
            menuFor.value = null
            view?.visibility = if (present) android.view.View.GONE else android.view.View.VISIBLE
        }
    }

    /** Home on the viewer: opens or closes the list of apps. */
    fun onHome() {
        menuFor.value = null
        drawerOpen.value = !drawerOpen.value
    }

    // ------------------------------------------------------------------ actions

    private fun action(op: String, build: JSONObject.() -> Unit = {}) {
        val s = send ?: return
        val body = JSONObject().put("op", op).apply(build).toString()
        Thread { s(body) }.start()
    }

    fun open(pkg: String) {
        drawerOpen.value = false
        action("open") { put("pkg", pkg) }
    }

    private fun focus(w: Win) = action("focus") { put("task", w.task) }

    private fun close(w: Win) { menuFor.value = null; action("close") { put("root", w.root) } }

    private fun toPhone(w: Win) { menuFor.value = null; action("phone") { put("root", w.root) } }

    /** Moves [w] to [l], [t], [r], [b], remembering where it was so it can go back. */
    private fun place(w: Win, l: Int, t: Int, r: Int, b: Int) {
        menuFor.value = null
        restore.getOrPut(w.task) { intArrayOf(w.l, w.t, w.r, w.b) }
        action("bounds") { put("task", w.task).put("l", l).put("t", t).put("r", r).put("b", b) }
        focus(w)
    }

    private fun unplace(w: Win) {
        menuFor.value = null
        val b = restore.remove(w.task) ?: return
        action("bounds") { put("task", w.task).put("l", b[0]).put("t", b[1]).put("r", b[2]).put("b", b[3]) }
    }

    /** The area windows may use: the whole display above the taskbar. */
    private fun workArea(): Pair<Int, Int> {
        val m = wm?.currentWindowMetrics?.bounds ?: return 0 to 0
        val bar = (BAR_HEIGHT_DP * (view?.resources?.displayMetrics?.density ?: 1f)).toInt()
        return m.width() to (m.height() - bar)
    }

    // ------------------------------------------------------------------ overlay

    private fun launchable(ctx: Context): List<App> {
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return ctx.packageManager.queryIntentActivities(main, 0)
            .mapNotNull { it.activityInfo?.packageName }
            .filter { it != ctx.packageName }
            .distinct()
            .map { App(it, Mirror.appLabel(ctx, it)) }
            .sortedBy { it.label.lowercase() }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun show(app: Context, displayId: Int) {
        if (send == null || view != null) return
        val display = app.getSystemService(DisplayManager::class.java).getDisplay(displayId)
            ?: run { Log.w(TAG, "display $displayId is gone"); return }
        val ctx = runCatching {
            app.createDisplayContext(display).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        }.getOrElse { Log.w(TAG, "no overlay context", it); return }
        val manager = ctx.getSystemService(WindowManager::class.java)
        val o = OverlayOwner()
        val v = ComposeView(ctx).apply {
            setViewTreeLifecycleOwner(o)
            setViewTreeSavedStateRegistryOwner(o)
            setContent { Taskbar() }
            // A touch anywhere else on the desktop closes the apps list and window menu.
            setOnTouchListener { _, e ->
                if (e.action == MotionEvent.ACTION_OUTSIDE) { drawerOpen.value = false; menuFor.value = null }
                false
            }
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM
            title = "Second screen taskbar"
        }
        o.start()
        runCatching { manager.addView(v, lp) }.onFailure {
            Log.w(TAG, "couldn't show the taskbar", it)
            o.destroy()
            return
        }
        view = v; wm = manager; owner = o
        if (systemDesktop) v.visibility = android.view.View.GONE
        Log.i(TAG, "taskbar on display $displayId")
    }

    private val barColor = Color(0xF01C1C1E)
    private val panelColor = Color(0xF22A2A2C)
    private val accent = Color(0xFF3E91FF)

    @Composable
    private fun Taskbar() {
        val drawer by drawerOpen.collectAsState()
        val menu by menuFor.collectAsState()
        val wins by windows.collectAsState()
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            if (drawer) AppsPanel()
            wins.firstOrNull { it.task == menu }?.let { WindowMenu(it) }
            Bar(wins)
        }
    }

    @Composable
    private fun Bar(wins: List<Win>) {
        Row(
            Modifier.fillMaxWidth().height(BAR_HEIGHT_DP.dp).background(barColor).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(44.dp).clip(CircleShape).clickable { menuFor.value = null; drawerOpen.value = !drawerOpen.value },
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(R.drawable.ic_apps), "Apps", tint = Color.White, modifier = Modifier.size(22.dp))
            }
            Box(Modifier.padding(horizontal = 10.dp).size(width = 1.dp, height = 28.dp).background(Color(0x40FFFFFF)))
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Same order every time, so icons don't jump around as focus changes.
                wins.sortedBy { it.task }.forEach { w -> WindowIcon(w, focused = w == wins.first()) }
            }
            Clock()
        }
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    private fun WindowIcon(w: Win, focused: Boolean) {
        Column(
            Modifier.clip(RoundedCornerShape(12.dp))
                .combinedClickable(
                    onClick = { drawerOpen.value = false; menuFor.value = null; focus(w) },
                    onLongClick = { drawerOpen.value = false; menuFor.value = w.task },
                )
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AppIcon(w.pkg, 34)
            Spacer(Modifier.height(3.dp))
            Box(Modifier.size(width = if (focused) 16.dp else 5.dp, height = 3.dp).clip(CircleShape)
                .background(if (focused) accent else Color(0x99FFFFFF)))
        }
    }

    @Composable
    private fun Clock() {
        val ctx = androidx.compose.ui.platform.LocalContext.current
        val time by produceState("") {
            while (true) {
                value = DateFormat.getTimeFormat(ctx).format(Date())
                delay(10_000)
            }
        }
        Text(time, color = Color.White, fontSize = 15.sp, modifier = Modifier.padding(horizontal = 8.dp))
    }

    @Composable
    private fun AppsPanel() {
        val list by apps.collectAsState()
        Box(
            Modifier.padding(bottom = 8.dp).widthIn(max = 760.dp).fillMaxWidth(0.9f).heightIn(max = 460.dp)
                .clip(RoundedCornerShape(26.dp)).background(panelColor),
        ) {
            LazyVerticalGrid(GridCells.Adaptive(92.dp), Modifier.padding(12.dp)) {
                items(list, key = { it.pkg }) { a ->
                    Column(
                        Modifier.clip(RoundedCornerShape(16.dp)).clickable { open(a.pkg) }.padding(vertical = 10.dp, horizontal = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        AppIcon(a.pkg, 48)
                        Spacer(Modifier.height(6.dp))
                        Text(a.label, color = Color.White, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }

    @Composable
    private fun WindowMenu(w: Win) {
        Row(
            Modifier.padding(bottom = 8.dp).clip(RoundedCornerShape(26.dp)).background(panelColor).padding(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val (width, height) = workArea()
            val placed = restore.containsKey(w.task)
            MenuItem("Maximize") { place(w, 0, 0, width, height) }
            MenuItem("Left half") { place(w, 0, 0, width / 2, height) }
            MenuItem("Right half") { place(w, width / 2, 0, width, height) }
            if (placed) MenuItem("Restore") { unplace(w) }
            MenuItem("Move to phone") { toPhone(w) }
            MenuItem("Close", Color(0xFFFF6B6B)) { close(w) }
        }
    }

    @Composable
    private fun MenuItem(label: String, color: Color = Color.White, onClick: () -> Unit) {
        Text(
            label, color = color, fontSize = 14.sp,
            modifier = Modifier.clip(RoundedCornerShape(20.dp)).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        )
    }

    @Composable
    private fun AppIcon(pkg: String, size: Int) {
        val ctx = androidx.compose.ui.platform.LocalContext.current
        val icon by produceState<ImageBitmap?>(null, pkg) {
            value = withContext(Dispatchers.IO) { Mirror.appIcon(ctx, pkg)?.toBitmap(144, 144)?.asImageBitmap() }
        }
        val bmp = icon
        if (bmp != null) Image(bmp, null, Modifier.size(size.dp))
        else Box(Modifier.size(size.dp).clip(CircleShape).background(Color(0x33FFFFFF)))
    }

    /** What Compose needs from a window that isn't an activity's. */
    private class OverlayOwner : SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry get() = saved.savedStateRegistry

        fun start() {
            saved.performRestore(null)
            registry.currentState = Lifecycle.State.RESUMED
        }

        fun destroy() {
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }
}
