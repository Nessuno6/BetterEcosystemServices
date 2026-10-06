package com.deangelis.notificationsync

import android.content.ContextWrapper
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.lang.reflect.Method
import java.nio.ByteBuffer

/**
 * The privileged half of app casting, run through `app_process` as root or as the ADB shell (via
 * Shizuku) — see [AppCastService]. Outside the app sandbox it can create a window-manager **trusted**
 * virtual display, which a normal app can't, launch the chosen app onto it, encode it, and inject
 * the viewer's touches and keys there. It talks to the app over its stdin/stdout; the app relays the
 * encrypted video to the other device and sends back input.
 *
 * Args: <width> <height> <dpi> <package | "@desktop"> <socketName | "-" for stdin/stdout>.
 * "@desktop" makes a second screen: a whole desktop with the system's decorations (wallpaper, keyboard)
 * where any app opens in its own window, instead of one app.
 * Wire (both directions, length-prefixed with a 1-byte type):
 *   out (here → app): V = [flags:1][pts:8][h264],  R = ready [displayId text],  Z = new size [w:4][h:4],
 *                     W = the desktop's windows [JSON array],  H = Home was pressed on the desktop,
 *                     D = the system's own desktop (Samsung DeX) is on the display [1] or not [0]
 *   in  (app → here): T = touch [action:1][x:4][y:4] (display px),  K = nav key [code:1],
 *                     C = key event [action:1][keyCode:4][meta:4],  S = resize [w:4][h:4][dpi:4],
 *                     A = desktop window action [JSON],  I = key frame please,  Q = quit
 */
object CastServer {
    private const val TYPE_VIDEO = 'V'.code.toByte()
    private const val TYPE_READY = 'R'.code.toByte()
    private const val TYPE_SIZE = 'Z'.code.toByte()
    private const val TYPE_TOUCH = 'T'.code.toByte()
    private const val TYPE_KEY = 'K'.code.toByte()
    private const val TYPE_KEYCODE = 'C'.code.toByte()
    private const val TYPE_RESIZE = 'S'.code.toByte()
    private const val TYPE_QUIT = 'Q'.code.toByte()
    private const val TYPE_KEYFRAME = 'I'.code.toByte()
    private const val TYPE_WINDOWS = 'W'.code.toByte()
    private const val TYPE_HOME = 'H'.code.toByte()
    private const val TYPE_SYSTEM_DESKTOP = 'D'.code.toByte()
    private const val TYPE_ACTION = 'A'.code.toByte()

    // DisplayManager flags, including hidden ones, for an independent, controllable new display.
    private const val FLAG_PUBLIC = 1 shl 0
    private const val FLAG_TRUSTED = 1 shl 10
    private const val FLAG_ALWAYS_UNLOCKED = 1 shl 12
    private const val FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS = 1 shl 9

    /** WindowManager.DISPLAY_IME_POLICY_LOCAL: the keyboard shows on the display itself. */
    private const val IME_POLICY_LOCAL = 0

    /** Package argument for a second screen: a whole desktop instead of one app. */
    const val DESKTOP = "@desktop"

    @Volatile private var running = true
    /** The encoder currently feeding the display; replaced when the viewer's window changes size. */
    @Volatile private var encoder: MediaCodec? = null
    private var encoderSurface: Surface? = null
    private lateinit var display: VirtualDisplay
    private lateinit var out: DataOutputStream
    private var displayId = -1
    private var pkg = ""
    private var width = 0
    private var height = 0
    private var dpi = 0
    private val desktop get() = pkg == DESKTOP

    @JvmStatic
    fun main(args: Array<String>) {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper()
        val w = args[0].toInt(); val h = args[1].toInt(); val d = args[2].toInt()
        pkg = args[3]; val socketName = args[4]
        log("starting ${w}x$h dpi=$d pkg=$pkg uid=${android.os.Process.myUid()}")

        // "-": the app talks to us over stdin/stdout (the only way under Shizuku, see AppCastService).
        // Nothing else may write to stdout, so System.out goes to the log (stderr) from here on.
        val socket = if (socketName == "-") null else LocalSocket().apply {
            connect(LocalSocketAddress(socketName, LocalSocketAddress.Namespace.ABSTRACT))
        }
        val rawOut = socket?.outputStream ?: FileOutputStream(FileDescriptor.out)
        val rawIn = socket?.inputStream ?: FileInputStream(FileDescriptor.`in`)
        System.setOut(System.err)
        out = DataOutputStream(rawOut.buffered(64 * 1024))
        val input = DataInputStream(rawIn.buffered(16 * 1024))

        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val surface = configureEncoder(codec, w, h)
        encoder = codec; encoderSurface = surface
        width = w; height = h; dpi = d
        display = createTrustedDisplay(w, h, d, surface)
        displayId = display.display.displayId
        log("trusted display #$displayId")
        // The keyboard for apps on this display opens on it (so it's streamed with the app), not on
        // this device's own screen, which is Android's default for virtual displays.
        runCatching { setImePolicy(displayId, IME_POLICY_LOCAL) }.onFailure { log("IME policy: $it") }
        send(TYPE_READY, displayId.toString().toByteArray())

        launchApp(displayId)
        startPump(codec)
        if (desktop) Thread(::watchWindows, "cast-windows").apply { isDaemon = true }.start()
        if (desktop) Thread(::watchSystemDesktop, "cast-dex").apply { isDaemon = true }.start()

        // Socket input → input injection, until the app quits or disconnects.
        try {
            while (running) {
                val len = input.readInt()
                if (len <= 0 || len > 4096) { skip(input, len); continue }
                val type = input.readByte()
                val body = ByteArray(len - 1); input.readFully(body)
                when (type) {
                    TYPE_TOUCH -> onTouch(body)
                    TYPE_KEY -> onKey(body)
                    TYPE_KEYCODE -> onKeyCode(body)
                    TYPE_RESIZE -> onResize(body)
                    TYPE_KEYFRAME -> requestKeyFrame()
                    // Off this thread: window actions run commands, and touches mustn't wait for them.
                    TYPE_ACTION -> Thread { runCatching { onAction(String(body)) }.onFailure { log("action: $it") } }.start()
                    TYPE_QUIT -> break
                }
            }
        } catch (_: Exception) {
        } finally {
            running = false
            encoder?.let { runCatching { it.stop() }; runCatching { it.release() } }
            runCatching { display.release() }
            if (!desktop) runCatching { exec("am force-stop $pkg") }
            runCatching { socket?.close() }
            runCatching { out.close() }
            log("stopped")
        }
    }

    private fun configureEncoder(codec: MediaCodec, w: Int, h: Int): Surface {
        // Capped at 12 Mbit/s: more saturates home Wi-Fi and stalls the devices' other traffic.
        val bitrate = (w.toLong() * h * 4).coerceIn(3_000_000L, 12_000_000L).toInt()
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, 60)
            // A desktop also streams to Chromecast, whose stream is cut into one-second pieces at key frames.
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, if (desktop) 1 else 2)
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            // Encode each frame as soon as it's drawn rather than batching for efficiency.
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            setInteger(MediaFormat.KEY_LATENCY, 1)
            // Stream headers on every key frame, so a viewer that joins late can always start.
            setInteger(MediaFormat.KEY_PREPEND_HEADER_TO_SYNC_FRAMES, 1)
        }
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = codec.createInputSurface()
        codec.start()
        return surface
    }

    /** Minimal context: createVirtualDisplay only needs the caller's package name. */
    private class FakeContext : ContextWrapper(null) {
        override fun getPackageName() = "com.android.shell"
        override fun getOpPackageName() = "com.android.shell"
    }

    /**
     * Creates a window-manager trusted virtual display via hidden APIs (DisplayManagerGlobal +
     * VirtualDisplayConfig). Only a privileged uid (root, or the shell's ADD_TRUSTED_DISPLAY) may set
     * the TRUSTED flag. All reflection, since these classes aren't in the SDK.
     */
    private fun createTrustedDisplay(w: Int, h: Int, dpi: Int, surface: Surface): VirtualDisplay {
        var flags = FLAG_PUBLIC or FLAG_TRUSTED or FLAG_ALWAYS_UNLOCKED
        // A desktop gets the system's decorations: its wallpaper, and the keyboard opens on it.
        if (desktop) flags = flags or FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS

        val builderClass = Class.forName("android.hardware.display.VirtualDisplayConfig\$Builder")
        val builder = builderClass
            .getConstructor(String::class.java, Int::class.java, Int::class.java, Int::class.java)
            .newInstance("Better Ecosystem Services cast", w, h, dpi)
        builderClass.getMethod("setFlags", Int::class.java).invoke(builder, flags)
        builderClass.getMethod("setSurface", Surface::class.java).invoke(builder, surface)
        val config = builderClass.getMethod("build").invoke(builder)

        val dmgClass = Class.forName("android.hardware.display.DisplayManagerGlobal")
        val dmg = dmgClass.getMethod("getInstance").invoke(null)
        // createVirtualDisplay(Context, MediaProjection, VirtualDisplayConfig, Callback, Handler|Executor)
        val method = dmgClass.methods.first { it.name == "createVirtualDisplay" && it.parameterTypes.size == 5 }
        return method.invoke(dmg, FakeContext(), null, config, null, null) as VirtualDisplay
    }

    /** IWindowManager.setDisplayImePolicy(displayId, policy), a hidden system call. */
    private fun setImePolicy(displayId: Int, policy: Int) {
        val binder = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java).invoke(null, "window") as IBinder
        val wm = Class.forName("android.view.IWindowManager\$Stub")
            .getMethod("asInterface", IBinder::class.java).invoke(null, binder)
        wm.javaClass.getMethod("setDisplayImePolicy", Int::class.java, Int::class.java).invoke(wm, displayId, policy)
        log("keyboard shows on #$displayId")
    }

    private fun requestKeyFrame() = runCatching {
        encoder?.setParameters(android.os.Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
    }

    private fun launchApp(displayId: Int) {
        // A desktop gets the launcher's secondary home (its wallpaper) from the system by itself.
        if (desktop) return
        val component = exec("cmd package resolve-activity --brief -c android.intent.category.LAUNCHER $pkg")
            .lineSequence().lastOrNull { it.contains('/') }?.trim()
        val target = component ?: pkg
        log("launch $target on #$displayId")
        exec("am start --display $displayId -n $target")
    }

    // ------------------------------------------------------------------ resizing

    private fun onResize(body: ByteArray) {
        val b = ByteBuffer.wrap(body)
        val w = b.int; val h = b.int; val d = b.int
        if (w < 64 || h < 64 || d < 60 || (w == width && h == height && d == dpi)) return
        log("resize to ${w}x$h dpi=$d")
        val codec = runCatching { MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC) }.getOrNull() ?: return
        val surface = runCatching { configureEncoder(codec, w, h) }
            .onFailure { log("encoder at ${w}x$h: $it"); codec.release() }.getOrNull() ?: return
        val old = encoder
        val oldSurface = encoderSurface
        display.resize(w, h, d)
        display.surface = surface
        // From here on only the new encoder's frames go out, after the new size.
        synchronized(out) {
            encoder = codec; encoderSurface = surface
            width = w; height = h; dpi = d
            runCatching { writeFrame(TYPE_SIZE, ByteBuffer.allocate(8).putInt(w).putInt(h).array()) }
        }
        startPump(codec)
        old?.let { runCatching { it.stop() }; runCatching { it.release() } }
        oldSurface?.release()
    }

    // ------------------------------------------------------------------ streaming

    private fun startPump(codec: MediaCodec) =
        Thread { pump(codec) }.apply { isDaemon = true; name = "cast-pump" }.start()

    /** Encoder output → socket, while [codec] is still the current encoder. */
    private fun pump(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (running && encoder === codec) {
            val index = try { codec.dequeueOutputBuffer(info, 100_000) } catch (_: Exception) { break }
            if (index < 0) continue
            val buf = runCatching { codec.getOutputBuffer(index) }.getOrNull()
            if (buf != null && info.size > 0) {
                buf.position(info.offset); buf.limit(info.offset + info.size)
                val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                val data = ByteArray(info.size); buf.get(data)
                val frame = ByteBuffer.allocate(9 + data.size)
                    .put(((if (config) 1 else 0) or (if (key) 2 else 0)).toByte())
                    .putLong(info.presentationTimeUs).put(data).array()
                synchronized(out) {
                    if (encoder === codec) runCatching { writeFrame(TYPE_VIDEO, frame) }
                }
            }
            runCatching { codec.releaseOutputBuffer(index, false) }
        }
    }

    private fun send(type: Byte, body: ByteArray) = synchronized(out) { writeFrame(type, body) }

    private fun writeFrame(type: Byte, body: ByteArray) {
        out.writeInt(body.size + 1); out.writeByte(type.toInt()); out.write(body); out.flush()
    }

    // ------------------------------------------------------------------ input

    /**
     * Input goes straight into the system's input queue for our display — the same path a real
     * touchscreen uses — so drags and scrolls follow the finger live. (`input tap`/`swipe` would start a
     * new process per gesture and only replay it once the finger lifts.)
     */
    private val injector: Pair<Any, Method>? by lazy {
        runCatching {
            val cls = Class.forName("android.hardware.input.InputManagerGlobal")
            val im = cls.getMethod("getInstance").invoke(null)!!
            im to cls.getMethod("injectInputEvent", InputEvent::class.java, Int::class.java)
        }.recoverCatching {
            val im = Class.forName("android.hardware.input.InputManager").getMethod("getInstance").invoke(null)!!
            im to im.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.java)
        }.onFailure { log("no input injection: $it") }.getOrNull()
    }

    private val setDisplayId: Method? by lazy {
        runCatching { InputEvent::class.java.getMethod("setDisplayId", Int::class.java) }.getOrNull()
    }

    /** Injects [e] on our display without waiting for it to be handled. */
    private fun inject(e: InputEvent): Boolean {
        val (im, m) = injector ?: return false
        return runCatching {
            setDisplayId?.invoke(e, displayId)
            m.invoke(im, e, 0) as Boolean // INJECT_INPUT_EVENT_MODE_ASYNC
        }.getOrDefault(false)
    }

    private var downAt = 0L
    private var downX = 0
    private var downY = 0
    private var pointerDown = false

    private val pointerProps = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
    private val pointerCoords = arrayOf(MotionEvent.PointerCoords().apply { pressure = 1f; size = 1f })

    private fun onTouch(body: ByteArray) {
        val b = ByteBuffer.wrap(body)
        val action = b.get().toInt(); val x = b.int; val y = b.int
        val now = SystemClock.uptimeMillis()
        val motion = when (action) {
            0 -> { downAt = now; downX = x; downY = y; pointerDown = true; MotionEvent.ACTION_DOWN }
            1 -> if (pointerDown) MotionEvent.ACTION_MOVE else return
            2 -> if (pointerDown) { pointerDown = false; MotionEvent.ACTION_UP } else return
            else -> return
        }
        pointerCoords[0].x = x.toFloat(); pointerCoords[0].y = y.toFloat()
        val e = MotionEvent.obtain(
            downAt, now, motion, 1, pointerProps, pointerCoords, 0, 0, 1f, 1f,
            0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
        )
        val ok = inject(e)
        e.recycle()
        // No injection available on this Android version: replay the gesture the slow way, at the end.
        if (!ok && motion == MotionEvent.ACTION_UP) {
            val ms = (now - downAt).coerceIn(50, 3000)
            val moved = maxOf(Math.abs(x - downX), Math.abs(y - downY)) > 24
            exec(if (moved || ms > 400) "input -d $displayId swipe $downX $downY $x $y $ms" else "input -d $displayId tap $x $y")
        }
    }

    private fun onKey(body: ByteArray) {
        // Home on the cast display would hide the app; bring it back instead. On a desktop it opens
        // the app's own launcher (the system's home there is just the wallpaper).
        // With DeX on the display, Home and Recents are its own.
        if (body[0].toInt() == 1 && !systemDesktop) return if (desktop) send(TYPE_HOME, ByteArray(0)) else launchApp(displayId)
        // A desktop's Recents goes to the next window; the system has no recents screen there.
        if (body[0].toInt() == 2 && desktop && !systemDesktop) return focusNext()
        if (body[0].toInt() == 1) { if (!pressKey(KeyEvent.KEYCODE_HOME, 0)) exec("input -d $displayId keyevent ${KeyEvent.KEYCODE_HOME}"); return }
        val code = if (body[0].toInt() == 2) KeyEvent.KEYCODE_APP_SWITCH else KeyEvent.KEYCODE_BACK
        if (!pressKey(code, 0)) exec("input -d $displayId keyevent $code")
    }

    /** A key typed on the viewer's hardware keyboard. */
    private fun onKeyCode(body: ByteArray) {
        val b = ByteBuffer.wrap(body)
        val action = b.get().toInt(); val code = b.int; val meta = b.int
        val now = SystemClock.uptimeMillis()
        inject(keyEvent(now, now, action, code, meta))
    }

    private fun pressKey(code: Int, meta: Int): Boolean {
        val now = SystemClock.uptimeMillis()
        return inject(keyEvent(now, now, KeyEvent.ACTION_DOWN, code, meta)) &&
            inject(keyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, meta))
    }

    private fun keyEvent(down: Long, at: Long, action: Int, code: Int, meta: Int) =
        KeyEvent(down, at, action, code, 0, meta, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)

    // ------------------------------------------------------------------ desktop windows

    private class Window(val root: Int, val task: Int, val pkg: String, val component: String, val bounds: IntArray, val visible: Boolean)

    /** Packages that own the system's home on secondary screens: their wallpaper task isn't a window. */
    private val homePackages: Set<String> by lazy {
        exec("cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.SECONDARY_HOME")
            .lineSequence().filter { it.contains('/') }.map { it.trim().substringBefore('/') }.toSet()
    }

    @Volatile private var windows: List<Window> = emptyList()

    private val rootLine = Regex("""^RootTask id=(\d+) .*displayId=(\d+)""")
    private val taskLine = Regex("""^\s+taskId=(\d+): ([^/\s]+)/(\S+) bounds=\[(-?\d+),(-?\d+)]\[(-?\d+),(-?\d+)].*visible=(true|false)""")

    /** Every task on every display, top first, keyed by display id. */
    private fun listTasks(): Map<Int, List<Window>> {
        val byDisplay = LinkedHashMap<Int, MutableList<Window>>()
        var root = -1
        var display = -1
        for (line in exec("am stack list").lineSequence()) {
            val r = rootLine.find(line)
            if (r != null) { root = r.groupValues[1].toInt(); display = r.groupValues[2].toInt(); continue }
            val g = taskLine.find(line)?.groupValues ?: continue
            val cls = if (g[3].startsWith(".")) g[2] + g[3] else g[3]
            byDisplay.getOrPut(display) { mutableListOf() } += Window(
                root, g[1].toInt(), g[2], "${g[2]}/$cls",
                intArrayOf(g[4].toInt(), g[5].toInt(), g[6].toInt(), g[7].toInt()), g[8] == "true",
            )
        }
        return byDisplay
    }

    /** Tells the app which windows are open on the desktop, top first, whenever that changes. */
    private fun watchWindows() {
        var last = ""
        while (running) {
            // DeX manages windows itself when it's on the display.
            if (systemDesktop) { Thread.sleep(700); continue }
            runCatching {
                windows = listTasks()[displayId].orEmpty().filter { it.pkg !in homePackages }
                val json = org.json.JSONArray()
                for (w in windows) {
                    json.put(org.json.JSONObject().put("task", w.task).put("root", w.root).put("pkg", w.pkg)
                        .put("l", w.bounds[0]).put("t", w.bounds[1]).put("r", w.bounds[2]).put("b", w.bounds[3])
                        .put("visible", w.visible))
                }
                val text = json.toString()
                if (text != last) { last = text; send(TYPE_WINDOWS, text.toByteArray()) }
            }.onFailure { log("windows: $it") }
            Thread.sleep(700)
        }
    }

    /**
     * A desktop action from the app's taskbar: {op: open|focus|close|phone|bounds, pkg, task, root, l, t, r, b}
     * ("phone" moves the window back to this device's own screen).
     * One UI draws no title bars on this display, so opening, sizing and closing windows goes through here.
     */
    private fun onAction(text: String) {
        val j = org.json.JSONObject(text)
        when (j.optString("op")) {
            "open" -> openOnDesktop(j.getString("pkg"))
            "focus" -> focusTask(j.getInt("task"), windows.firstOrNull { it.task == j.getInt("task") }?.component)
            "close" -> exec("am stack remove ${j.getInt("root")}")
            "phone" -> exec("am display move-stack ${j.getInt("root")} 0")
            "bounds" -> exec("am task resize ${j.getInt("task")} ${j.getInt("l")} ${j.getInt("t")} ${j.getInt("r")} ${j.getInt("b")}")
        }
    }

    /** Opens [app] in a window on the desktop; if it's open already, it comes to the front. */
    private fun openOnDesktop(app: String) {
        windows.firstOrNull { it.pkg == app }?.let { return focusTask(it.task, it.component) }
        // Open on this device's own screen: move it over rather than start a second copy.
        val elsewhere = listTasks().filterKeys { it != displayId }.values.flatten().firstOrNull { it.pkg == app }
        if (elsewhere != null) return moveHere(elsewhere)
        val component = exec("cmd package resolve-activity --brief -c android.intent.category.LAUNCHER $app")
            .lineSequence().lastOrNull { it.contains('/') }?.trim() ?: return
        exec("am start --display $displayId --windowingMode 5 -f 0x10000000 -n $component")
        // Some apps (many games) say they can't run on a second screen, and Android opens them on
        // this device's own screen instead. Try moving them over; if Android won't, they stay there.
        Thread.sleep(1500)
        val tasks = listTasks()
        if (tasks[displayId].orEmpty().none { it.pkg == app }) {
            tasks.filterKeys { it != displayId }.values.flatten().firstOrNull { it.pkg == app }?.let { moveHere(it) }
        }
    }

    /** Moves a task from another display onto the desktop, as a window. */
    private fun moveHere(w: Window) {
        exec("am display move-stack ${w.root} $displayId")
        makeWindow(w.task)
        focusTask(w.task, w.component)
    }

    /**
     * A task moved over from a phone screen arrives full screen: make it a window, centred, about
     * two thirds of the desktop. IActivityTaskManager.setTaskWindowingMode is hidden; resizing alone
     * also makes a window where the system allows it.
     */
    private fun makeWindow(task: Int) {
        runCatching {
            val binder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String::class.java).invoke(null, "activity_task") as IBinder
            val atm = Class.forName("android.app.IActivityTaskManager\$Stub")
                .getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            atm.javaClass.getMethod("setTaskWindowingMode", Int::class.java, Int::class.java, Boolean::class.java)
                .invoke(atm, task, 5, true)
        }.onFailure { log("window mode: $it") }
        val w = width * 2 / 3
        val h = height * 2 / 3
        val l = (width - w) / 2
        val t = (height - h) / 3
        exec("am task resize $task $l $t ${l + w} ${t + h}")
    }

    /** IActivityTaskManager.setFocusedTask; failing that, starting the app again brings it forward. */
    private fun focusTask(task: Int, component: String?) {
        val ok = runCatching {
            val binder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String::class.java).invoke(null, "activity_task") as IBinder
            val atm = Class.forName("android.app.IActivityTaskManager\$Stub")
                .getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            atm.javaClass.getMethod("setFocusedTask", Int::class.java).invoke(atm, task)
        }.onFailure { log("focus: $it") }.isSuccess
        if (!ok && component != null) exec("am start --display $displayId -f 0x10000000 -n $component")
    }

    /** Brings the bottom-most window to the front, so pressing it again cycles through them. */
    private fun focusNext() {
        if (windows.size < 2) return
        val w = windows.last()
        focusTask(w.task, w.component)
    }

    /** Samsung DeX runs its own desktop (taskbar, window title bars) on a large enough display. */
    @Volatile private var systemDesktop = false

    /** Watches for DeX's taskbar on the display and tells the app, which then hides its own. */
    private fun watchSystemDesktop() {
        var last: Boolean? = null
        while (running) {
            runCatching {
                val present = exec("dumpsys window windows").split("\n  Window #").any { w ->
                    w.contains("mDisplayId=$displayId ") && w.substringBefore('\n').contains("DexTaskbar")
                }
                systemDesktop = present
                if (present != last) {
                    last = present
                    log("system desktop ${if (present) "on" else "off"}")
                    send(TYPE_SYSTEM_DESKTOP, byteArrayOf(if (present) 1 else 0))
                }
            }
            Thread.sleep(3000)
        }
    }

    // ------------------------------------------------------------------ util

    private fun exec(cmd: String): String {
        val p = Runtime.getRuntime().exec(arrayOf("sh", "-c", cmd))
        val text = p.inputStream.bufferedReader().readText()
        p.waitFor()
        return text
    }

    private fun skip(input: DataInputStream, len: Int) { if (len in 1..4096) input.readFully(ByteArray(len)) }
    private fun log(m: String) = System.err.println("CastServer: $m")
}
