package com.deangelis.notificationsync

import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Looper
import android.view.Surface
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer

/**
 * The privileged half of app casting, run as root through `app_process` (see [AppCastService]).
 * Because it runs as uid 0 — not inside the app sandbox — it can create a window-manager **trusted**
 * virtual display, which a normal app can't, launch the chosen app onto it, encode it, and inject
 * the viewer's touches there. It talks to the app over a local socket; the app relays the encrypted
 * video to the other device and sends back input.
 *
 * Args: <width> <height> <dpi> <package> <socketName>.
 * Wire (both directions, length-prefixed with a 1-byte type):
 *   out (here → app): V = [flags:1][pts:8][h264],  R = ready [displayId text]
 *   in  (app → here): T = touch [action:1][x:4][y:4] (display px),  K = key [code:1],  Q = quit
 */
object CastServer {
    private const val TYPE_VIDEO = 'V'.code.toByte()
    private const val TYPE_READY = 'R'.code.toByte()
    private const val TYPE_TOUCH = 'T'.code.toByte()
    private const val TYPE_KEY = 'K'.code.toByte()
    private const val TYPE_QUIT = 'Q'.code.toByte()
    private const val TYPE_KEYFRAME = 'I'.code.toByte()

    // DisplayManager flags, including hidden ones, for an independent, controllable new display.
    private const val FLAG_PUBLIC = 1 shl 0
    private const val FLAG_OWN_CONTENT_ONLY = 1 shl 3
    private const val FLAG_TRUSTED = 1 shl 10
    private const val FLAG_OWN_DISPLAY_GROUP = 1 shl 11
    private const val FLAG_ALWAYS_UNLOCKED = 1 shl 12
    private const val FLAG_OWN_FOCUS = 1 shl 14

    @Volatile private var running = true
    @Volatile private var encoder: MediaCodec? = null
    private var displayId = -1
    private var pkg = ""

    @JvmStatic
    fun main(args: Array<String>) {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper()
        val w = args[0].toInt(); val h = args[1].toInt(); val dpi = args[2].toInt()
        pkg = args[3]; val socketName = args[4]
        log("starting ${w}x$h dpi=$dpi pkg=$pkg")

        val socket = LocalSocket()
        socket.connect(LocalSocketAddress(socketName, LocalSocketAddress.Namespace.ABSTRACT))
        val out = DataOutputStream(socket.outputStream.buffered(64 * 1024))
        val input = DataInputStream(socket.inputStream)

        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        encoder = codec
        val surface = configureEncoder(codec, w, h)
        val display = createTrustedDisplay(w, h, dpi, surface)
        displayId = display.display.displayId
        log("trusted display #$displayId")
        send(out, TYPE_READY, displayId.toString().toByteArray())

        launchApp(displayId)

        // Encoder output → socket.
        val outThread = Thread { pump(codec, out) }
        outThread.isDaemon = true
        outThread.start()

        // Socket input → root input injection, until the app quits or disconnects.
        try {
            while (running) {
                val len = input.readInt()
                if (len <= 0 || len > 64) { skip(input, len); continue }
                val type = input.readByte()
                val body = ByteArray(len - 1); input.readFully(body)
                when (type) {
                    TYPE_TOUCH -> onTouch(body)
                    TYPE_KEY -> onKey(body)
                    TYPE_KEYFRAME -> requestKeyFrame()
                    TYPE_QUIT -> break
                }
            }
        } catch (_: Exception) {
        } finally {
            running = false
            runCatching { codec.stop() }
            runCatching { codec.release() }
            runCatching { display.release() }
            runCatching { exec("am force-stop $pkg") }
            runCatching { socket.close() }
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
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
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
     * VirtualDisplayConfig). Only a privileged uid may set the TRUSTED flag, which is why this runs
     * as root. All reflection, since these classes aren't in the SDK.
     */
    private fun createTrustedDisplay(w: Int, h: Int, dpi: Int, surface: Surface): VirtualDisplay {
        val flags = FLAG_PUBLIC or FLAG_TRUSTED or FLAG_ALWAYS_UNLOCKED

        val builderClass = Class.forName("android.hardware.display.VirtualDisplayConfig\$Builder")
        val builder = builderClass
            .getConstructor(String::class.java, Int::class.java, Int::class.java, Int::class.java)
            .newInstance("Better Ecosystem Services cast", w, h, dpi)
        builderClass.getMethod("setFlags", Int::class.java).invoke(builder, flags)
        builderClass.getMethod("setSurface", Surface::class.java).invoke(builder, surface)
        val config = builderClass.getMethod("build").invoke(builder)
        val configClass = Class.forName("android.hardware.display.VirtualDisplayConfig")

        val dmgClass = Class.forName("android.hardware.display.DisplayManagerGlobal")
        val dmg = dmgClass.getMethod("getInstance").invoke(null)
        val mpClass = Class.forName("android.media.projection.MediaProjection")
        val callbackClass = Class.forName("android.hardware.display.VirtualDisplay\$Callback")
        // createVirtualDisplay(Context, MediaProjection, VirtualDisplayConfig, Callback, Handler|Executor)
        val method = dmgClass.methods.first { it.name == "createVirtualDisplay" && it.parameterTypes.size == 5 }
        val lastParam = method.parameterTypes[4]
        return method.invoke(dmg, FakeContext(), null, config, null, if (lastParam == android.os.Handler::class.java) null else null) as VirtualDisplay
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

    // ------------------------------------------------------------------ streaming

    private fun pump(codec: MediaCodec, out: DataOutputStream) {
        val info = MediaCodec.BufferInfo()
        while (running) {
            val index = try { codec.dequeueOutputBuffer(info, 100_000) } catch (_: Exception) { break }
            if (index < 0) continue
            val buf = codec.getOutputBuffer(index)
            if (buf != null && info.size > 0) {
                buf.position(info.offset); buf.limit(info.offset + info.size)
                val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                val data = ByteArray(info.size); buf.get(data)
                val frame = ByteBuffer.allocate(9 + data.size)
                    .put(((if (config) 1 else 0) or (if (key) 2 else 0)).toByte())
                    .putLong(info.presentationTimeUs).put(data).array()
                synchronized(out) { runCatching { writeFrame(out, TYPE_VIDEO, frame) } }
            }
            runCatching { codec.releaseOutputBuffer(index, false) }
        }
    }

    private fun send(out: DataOutputStream, type: Byte, body: ByteArray) =
        synchronized(out) { writeFrame(out, type, body) }

    private fun writeFrame(out: DataOutputStream, type: Byte, body: ByteArray) {
        out.writeInt(body.size + 1); out.writeByte(type.toInt()); out.write(body); out.flush()
    }

    // ------------------------------------------------------------------ input

    private var downX = 0; private var downY = 0; private var downAt = 0L

    private fun onTouch(body: ByteArray) {
        val b = ByteBuffer.wrap(body)
        val action = b.get(); val x = b.int; val y = b.int
        when (action.toInt()) {
            0 -> { downX = x; downY = y; downAt = System.currentTimeMillis() } // down
            2 -> { // up: a tap or a swipe
                val ms = (System.currentTimeMillis() - downAt).coerceIn(50, 3000)
                val moved = maxOf(Math.abs(x - downX), Math.abs(y - downY)) > 24
                exec(if (moved || ms > 400) "input -d $displayId swipe $downX $downY $x $y $ms" else "input -d $displayId tap $x $y")
            }
        }
    }

    private fun onKey(body: ByteArray) {
        val key = when (body[0].toInt()) { 1 -> "KEYCODE_HOME"; 2 -> "KEYCODE_APP_SWITCH"; else -> "KEYCODE_BACK" }
        // Home on the cast display would hide the app; bring it back instead.
        if (body[0].toInt() == 1) launchApp(displayId) else exec("input -d $displayId keyevent $key")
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
