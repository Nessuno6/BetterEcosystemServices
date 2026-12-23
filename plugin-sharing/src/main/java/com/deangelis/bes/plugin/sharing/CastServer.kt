package com.deangelis.bes.plugin.sharing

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

    private const val FLAG_PUBLIC = 1 shl 0
    private const val FLAG_TRUSTED = 1 shl 10
    private const val FLAG_ALWAYS_UNLOCKED = 1 shl 12
    private const val IME_POLICY_LOCAL = 0

    @Volatile private var running = true
    @Volatile private var encoder: MediaCodec? = null
    private var encoderSurface: Surface? = null
    private lateinit var display: VirtualDisplay
    private lateinit var out: DataOutputStream
    private var displayId = -1
    private var pkg = ""
    private var width = 0
    private var height = 0
    private var dpi = 0

    @JvmStatic
    fun main(args: Array<String>) {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper()
        val w = args[0].toInt(); val h = args[1].toInt(); val d = args[2].toInt()
        pkg = args[3]; val socketName = args[4]
        log("starting ${w}x$h dpi=$d pkg=$pkg uid=${android.os.Process.myUid()}")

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
        runCatching { setImePolicy(displayId, IME_POLICY_LOCAL) }.onFailure { log("IME policy: $it") }
        send(TYPE_READY, displayId.toString().toByteArray())

        launchApp(displayId)
        startPump(codec)

        try {
            while (running) {
                val len = input.readInt()
                if (len <= 0 || len > 64) { skip(input, len); continue }
                val type = input.readByte()
                val body = ByteArray(len - 1); input.readFully(body)
                when (type) {
                    TYPE_TOUCH -> onTouch(body)
                    TYPE_KEY -> onKey(body)
                    TYPE_KEYCODE -> onKeyCode(body)
                    TYPE_RESIZE -> onResize(body)
                    TYPE_KEYFRAME -> requestKeyFrame()
                    TYPE_QUIT -> break
                }
            }
        } catch (_: Exception) {
        } finally {
            running = false
            encoder?.let { runCatching { it.stop() }; runCatching { it.release() } }
            runCatching { display.release() }
            runCatching { exec("am force-stop $pkg") }
            runCatching { socket?.close() }
            runCatching { out.close() }
            log("stopped")
        }
    }

    private fun configureEncoder(codec: MediaCodec, w: Int, h: Int): Surface {
        val bitrate = (w.toLong() * h * 4).coerceIn(3_000_000L, 12_000_000L).toInt()
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, 60)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            setInteger(MediaFormat.KEY_LATENCY, 1)
            setInteger(MediaFormat.KEY_PREPEND_HEADER_TO_SYNC_FRAMES, 1)
        }
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = codec.createInputSurface()
        codec.start()
        return surface
    }

    private class FakeContext : ContextWrapper(null) {
        override fun getPackageName() = "com.android.shell"
        override fun getOpPackageName() = "com.android.shell"
    }

    private fun createTrustedDisplay(w: Int, h: Int, dpi: Int, surface: Surface): VirtualDisplay {
        val flags = FLAG_PUBLIC or FLAG_TRUSTED or FLAG_ALWAYS_UNLOCKED
        val builderClass = Class.forName("android.hardware.display.VirtualDisplayConfig\$Builder")
        val builder = builderClass
            .getConstructor(String::class.java, Int::class.java, Int::class.java, Int::class.java)
            .newInstance("Better Ecosystem Services cast", w, h, dpi)
        builderClass.getMethod("setFlags", Int::class.java).invoke(builder, flags)
        builderClass.getMethod("setSurface", Surface::class.java).invoke(builder, surface)
        val config = builderClass.getMethod("build").invoke(builder)

        val dmgClass = Class.forName("android.hardware.display.DisplayManagerGlobal")
        val dmg = dmgClass.getMethod("getInstance").invoke(null)
        val method = dmgClass.methods.first { it.name == "createVirtualDisplay" && it.parameterTypes.size == 5 }
        return method.invoke(dmg, FakeContext(), null, config, null, null) as VirtualDisplay
    }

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
        val component = exec("cmd package resolve-activity --brief -c android.intent.category.LAUNCHER $pkg")
            .lineSequence().lastOrNull { it.contains('/') }?.trim()
        val target = component ?: pkg
        log("launch $target on #$displayId")
        exec("am start --display $displayId -n $target")
    }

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
        synchronized(out) {
            encoder = codec; encoderSurface = surface
            width = w; height = h; dpi = d
            runCatching { writeFrame(TYPE_SIZE, ByteBuffer.allocate(8).putInt(w).putInt(h).array()) }
        }
        startPump(codec)
        old?.let { runCatching { it.stop() }; runCatching { it.release() } }
        oldSurface?.release()
    }

    private fun startPump(codec: MediaCodec) =
        Thread { pump(codec) }.apply { isDaemon = true; name = "cast-pump" }.start()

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

    private fun inject(e: InputEvent): Boolean {
        val (im, m) = injector ?: return false
        return runCatching {
            setDisplayId?.invoke(e, displayId)
            m.invoke(im, e, 0) as Boolean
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
        if (!ok && motion == MotionEvent.ACTION_UP) {
            val ms = (now - downAt).coerceIn(50, 3000)
            val moved = maxOf(Math.abs(x - downX), Math.abs(y - downY)) > 24
            exec(if (moved || ms > 400) "input -d $displayId swipe $downX $downY $x $y $ms" else "input -d $displayId tap $x $y")
        }
    }

    private fun onKey(body: ByteArray) {
        if (body[0].toInt() == 1) return launchApp(displayId)
        val code = if (body[0].toInt() == 2) KeyEvent.KEYCODE_APP_SWITCH else KeyEvent.KEYCODE_BACK
        if (!pressKey(code, 0)) exec("input -d $displayId keyevent $code")
    }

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

    private fun exec(cmd: String): String {
        val p = Runtime.getRuntime().exec(arrayOf("sh", "-c", cmd))
        val text = p.inputStream.bufferedReader().readText()
        p.waitFor()
        return text
    }

    private fun skip(input: DataInputStream, len: Int) { if (len in 1..4096) input.readFully(ByteArray(len)) }
    private fun log(m: String) = System.err.println("CastServer: $m")
}
