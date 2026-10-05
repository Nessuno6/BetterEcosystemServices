package com.deangelis.notificationsync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.app.ActivityOptions
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.Surface
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Runs one app on its own virtual display and streams just that display to another device, so the
 * app is used over there while the rest of this device stays free. Needs root: it launches the app
 * onto the new display and injects the viewer's touches into it, both as root. Video travels over
 * the same encrypted [ScreenStream] as screen mirroring.
 */
class AppCastService : Service() {
    companion object {
        private const val TAG = "AppCast"
        private const val CHANNEL = "app_cast"
        private const val NOTIFICATION_ID = 0x5c4ee5
        private const val CONNECT_TIMEOUT_MS = 30_000L
        private const val MAX_QUEUED_FRAMES = 12

        @Volatile private var running: AppCastService? = null

        fun start(ctx: Context, s: AppCast.Session, resultCode: Int, data: Intent) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, AppCastService::class.java)
                .putExtra("peer", s.peer).putExtra("name", s.peerName).putExtra("session", s.id)
                .putExtra("pkg", s.pkg).putExtra("label", s.appLabel)
                .putExtra("code", resultCode).putExtra("data", data))
        }

        fun stop(ctx: Context, tellPeer: Boolean = true) {
            running?.finish(tellPeer) ?: ctx.stopService(Intent(ctx, AppCastService::class.java))
        }
    }

    private lateinit var session: AppCast.Session
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var displayId = -1
    private var encoder: MediaCodec? = null
    private var server: ServerSocket? = null
    @Volatile private var stream: ScreenStream? = null
    @Volatile private var finished = false
    private var shell: Root.Shell? = null

    private val codecThread = HandlerThread("cast-codec").apply { start() }
    private val codecHandler = Handler(codecThread.looper)
    private val outbox = LinkedBlockingQueue<Pair<Byte, ByteArray>>()

    private var width = 0
    private var height = 0
    @Volatile private var codecConfig: ByteArray? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || running != null) { stopSelf(startId); return START_NOT_STICKY }
        session = AppCast.Session(
            intent.getStringExtra("session") ?: return stopNow(startId),
            intent.getStringExtra("peer") ?: return stopNow(startId),
            intent.getStringExtra("name") ?: "your device",
            intent.getStringExtra("pkg") ?: return stopNow(startId),
            intent.getStringExtra("label") ?: "App",
        )
        startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        running = this
        if (!SyncPrefs.useRoot(this)) {
            AppCast.failed(session, "needs root", tellPeer = true)
            return stopNow(startId)
        }
        val data = intent.getParcelableExtra("data", Intent::class.java) ?: return stopNow(startId)
        val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(intent.getIntExtra("code", 0), data)
            ?: return stopNow(startId)
        projection = p
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() = finish(tellPeer = true)
        }, codecHandler)
        shell = Root.Shell()
        try {
            startDisplay(p)
            listen()
        } catch (e: Exception) {
            Log.e(TAG, "couldn't start cast", e)
            AppCast.failed(session, e.message ?: "error", tellPeer = true)
            finish(tellPeer = false)
        }
        return START_NOT_STICKY
    }

    private fun stopNow(startId: Int): Int {
        running = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
        return START_NOT_STICKY
    }

    // ------------------------------------------------------------------ display + app

    /** A portrait display a bit smaller than this screen, scaled to the chosen quality for encoding. */
    @Suppress("DEPRECATION")
    private fun pickSize(): Triple<Int, Int, Int> {
        val m = DisplayMetrics()
        getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(m)
        val short = min(m.widthPixels, m.heightPixels)
        val long = max(m.widthPixels, m.heightPixels)
        // A phone-shaped display, so a tablet casts an app at a sensible portrait size.
        val w = min(short, 1080)
        val h = (w * (long.toFloat() / short)).roundToInt()
        return Triple(w, h, m.densityDpi)
    }

    private fun encodedSize(w: Int, h: Int): Pair<Int, Int> {
        val shortSide = when (SyncPrefs.mirrorQuality(this)) { 0 -> 720; 1 -> 1080; else -> min(w, h) }
        val scale = min(1f, shortSide.toFloat() / min(w, h))
        fun even16(v: Float) = max(16, (v / 16).toInt() * 16)
        return even16(w * scale) to even16(h * scale)
    }

    private fun startDisplay(p: MediaProjection) {
        val (dw, dh, dpi) = pickSize()
        val (ew, eh) = encodedSize(dw, dh)
        val surface = newEncoder(ew, eh)
        // From the projection, so it's trusted: the cast app actually renders and takes focus. Blank
        // (no auto-mirror) and public so the app's windows show, kept off this device's real screen.
        val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
        val vd = p.createVirtualDisplay("App cast", dw, dh, dpi, flags, surface, null, codecHandler)
            ?: throw IllegalStateException("couldn't create a display")
        display = vd
        displayId = vd.display.displayId
        Log.i(TAG, "cast display #$displayId ${dw}x$dh, encoding ${ew}x$eh")
        launchApp()
    }

    /**
     * Launches the app onto the cast display. We own the display, so we launch it ourselves with
     * [ActivityOptions.setLaunchDisplayId]; root grants us the extra privilege to put another app's
     * activity on a specific display from the background.
     */
    private fun launchApp() {
        val launch = packageManager.getLaunchIntentForPackage(session.pkg)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        }
        if (launch == null) {
            AppCast.failed(session, "app can't be opened", tellPeer = true)
            finish(tellPeer = false)
            return
        }
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
        runCatching { startActivity(launch, options.toBundle()) }.onFailure {
            val component = launch.component?.flattenToShortString() ?: session.pkg
            shell?.exec("am start --display $displayId -n $component")
        }
        // Android only lets a system-level owner host another app on a captured display; confirm the
        // app actually landed, and tell the user plainly instead of streaming a blank display.
        codecHandler.postDelayed({
            if (!finished && !appIsOnDisplay()) {
                AppCast.failed(session, "this device can't run an app on a separate display", tellPeer = true)
                finish(tellPeer = false)
            }
        }, 3500)
    }

    /** True if the cast app has a task on our display (checked via root). */
    private fun appIsOnDisplay(): Boolean = runCatching {
        val out = java.io.ByteArrayOutputStream()
        val p = ProcessBuilder("su", "-c", "dumpsys window displays").redirectErrorStream(true).start()
        p.inputStream.copyTo(out); p.waitFor()
        val text = out.toString()
        val start = text.indexOf("mDisplayId=$displayId")
        if (start < 0) return false
        val end = text.indexOf("mDisplayId=", start + 10).let { if (it < 0) text.length else it }
        text.substring(start, end).contains(session.pkg)
    }.getOrDefault(false)

    private fun newEncoder(w: Int, h: Int): Surface {
        val bitrate = (w.toLong() * h * 6).coerceIn(3_000_000L, 20_000_000L).toInt()
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, 60)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            setInteger(MediaFormat.KEY_LATENCY, 1)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec.setCallback(object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(c: MediaCodec, index: Int) {}
            override fun onOutputBufferAvailable(c: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                val buf = runCatching { c.getOutputBuffer(index) }.getOrNull()
                if (buf != null && info.size > 0) {
                    buf.position(info.offset).limit(info.offset + info.size)
                    val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                    val bytes = ByteArray(info.size).also { buf.get(it) }
                    if (config) codecConfig = bytes
                    queueVideo((if (config) 1 else 0) or (if (key) 2 else 0), info.presentationTimeUs, bytes)
                }
                runCatching { c.releaseOutputBuffer(index, false) }
            }
            override fun onError(c: MediaCodec, e: MediaCodec.CodecException) {
                Log.e(TAG, "encoder error", e); finish(tellPeer = true)
            }
            override fun onOutputFormatChanged(c: MediaCodec, format: MediaFormat) {}
        }, codecHandler)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = codec.createInputSurface()
        codec.start()
        encoder = codec
        width = w; height = h
        return surface
    }

    private fun requestKeyFrame() =
        runCatching { encoder?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }

    private fun queueVideo(flags: Int, ptsUs: Long, data: ByteArray) {
        if (stream == null) return
        if (flags == 0 && outbox.size > MAX_QUEUED_FRAMES) return
        val body = ByteBuffer.allocate(9 + data.size).put(flags.toByte()).putLong(ptsUs).put(data).array()
        outbox.offer(ScreenStream.VIDEO to body)
    }

    // ------------------------------------------------------------------ connection

    private fun listen() {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(0))
        server = ss
        ss.soTimeout = CONNECT_TIMEOUT_MS.toInt()
        Thread({
            val socket = try { ss.accept() } catch (e: Exception) { finish(tellPeer = true); return@Thread }
            val crypto = SyncEngine.cryptoOrNull() ?: return@Thread finish(tellPeer = false)
            socket.tcpNoDelay = true
            val s = ScreenStream(socket, crypto)
            try {
                socket.soTimeout = 10_000
                val hello = s.read()
                if (hello.type != ScreenStream.HELLO || JSONObject(String(hello.body)).optString("session") != session.id) {
                    throw IllegalStateException("not our viewer")
                }
                socket.soTimeout = 0
            } catch (e: Exception) {
                Log.w(TAG, "bad viewer", e); s.close(); finish(tellPeer = true); return@Thread
            }
            runCatching { ss.close() }
            stream = s
            Log.i(TAG, "viewer connected from ${socket.inetAddress}")
            sendConfig()
            codecConfig?.let { outbox.offer(ScreenStream.VIDEO to ByteBuffer.allocate(9 + it.size).put(1).putLong(0).put(it).array()) }
            requestKeyFrame()
            Thread({ writeLoop(s) }, "cast-writer").start()
            readLoop(s)
        }, "cast-accept").start()
        AppCast.started(session, ss.localPort)
    }

    private fun sendConfig() {
        val s = stream ?: return
        s.let {
            val body = JSONObject().put("w", width).put("h", height).put("audio", false).put("control", true)
                .toString().toByteArray()
            outbox.offer(ScreenStream.CONFIG to body)
        }
    }

    private fun writeLoop(s: ScreenStream) {
        try {
            while (!finished) {
                val (type, body) = outbox.poll(500, TimeUnit.MILLISECONDS) ?: continue
                s.write(type, body)
            }
        } catch (e: Exception) {
            if (!finished) Log.w(TAG, "viewer gone", e)
            finish(tellPeer = true)
        }
    }

    private fun readLoop(s: ScreenStream) {
        try {
            while (!finished) {
                val f = s.read()
                when (f.type) {
                    ScreenStream.TOUCH -> {
                        val b = ByteBuffer.wrap(f.body)
                        touch(b.get(), b.getFloat(), b.getFloat())
                    }
                    ScreenStream.KEY -> key(f.body[0])
                    ScreenStream.END -> break
                    ScreenStream.HELLO -> {
                        codecConfig?.let { outbox.offer(ScreenStream.VIDEO to ByteBuffer.allocate(9 + it.size).put(1).putLong(0).put(it).array()) }
                        requestKeyFrame()
                    }
                }
            }
        } catch (e: Exception) {
            if (!finished) Log.w(TAG, "viewer connection lost", e)
        }
        finish(tellPeer = false)
    }

    // ------------------------------------------------------------------ control (root, per display)

    private var downX = 0
    private var downY = 0
    private var downAt = 0L

    private fun touch(action: Byte, nx: Float, ny: Float) {
        val x = (nx.coerceIn(0f, 1f) * (width - 1)).roundToInt()
        val y = (ny.coerceIn(0f, 1f) * (height - 1)).roundToInt()
        val sh = shell ?: return
        when (action) {
            ScreenStream.TOUCH_DOWN -> { downX = x; downY = y; downAt = System.currentTimeMillis() }
            ScreenStream.TOUCH_UP -> {
                val ms = (System.currentTimeMillis() - downAt).coerceIn(50, 3000)
                val moved = max(kotlin.math.abs(x - downX), kotlin.math.abs(y - downY)) > 24
                sh.exec(if (moved || ms > 400) "input -d $displayId swipe $downX $downY $x $y $ms" else "input -d $displayId tap $x $y")
            }
        }
    }

    private fun key(k: Byte) {
        val sh = shell ?: return
        when (k) {
            // Back and Recents act on the cast display; Home there would pull the app away, so Home
            // just goes back to the app's launch (brings it forward on its display).
            ScreenStream.KEY_BACK -> sh.exec("input -d $displayId keyevent KEYCODE_BACK")
            ScreenStream.KEY_HOME -> launchApp()
            ScreenStream.KEY_RECENTS -> sh.exec("input -d $displayId keyevent KEYCODE_APP_SWITCH")
        }
    }

    // ------------------------------------------------------------------ teardown

    fun finish(tellPeer: Boolean) {
        synchronized(this) { if (finished) return; finished = true }
        Log.i(TAG, "cast ended")
        // Close the app's tasks on the cast display, then drop the display.
        shell?.let { sh ->
            if (displayId >= 0) runCatching { Root.run("am stack list 2>/dev/null | grep displayId=$displayId") }
            runCatching { sh.exec("am force-stop ${session.pkg}") }
        }
        stream?.let { s -> Thread { runCatching { s.write(ScreenStream.END, ByteArray(0)) }; s.close() }.start() }
        runCatching { server?.close() }
        codecHandler.post {
            runCatching { display?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { projection?.stop() }
            shell?.close()
            codecThread.quitSafely()
        }
        AppCast.castingEnded(session, tellPeer)
        running = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (::session.isInitialized) finish(tellPeer = true)
        super.onDestroy()
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "App casting", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while one of this device's apps is running on another device"
            })
        }
        val stop = PendingIntent.getBroadcast(this, 0, Intent(this, StopAppCastReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_app_casting)
            .setContentTitle("Casting ${session.appLabel}")
            .setContentText("Running on ${session.peerName}")
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }
}

/** The Stop button on the "Casting…" notification. */
class StopAppCastReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) = AppCastService.stop(c)
}
