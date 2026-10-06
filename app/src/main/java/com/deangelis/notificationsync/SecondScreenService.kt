package com.deangelis.notificationsync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.Display
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/**
 * Runs a second screen shown on a Miracast receiver or a Chromecast (see [SecondScreen]). The
 * desktop itself is a [CastServer] display like app casting's; its video goes to each [VideoSink]:
 * the Miracast display ([SecondScreenOutputActivity]), the Chromecast's stream ([HlsServer]), and
 * the remote on this device while it's open ([SecondScreenRemoteActivity]).
 */
class SecondScreenService : Service() {
    companion object {
        private const val TAG = "SecondScreen"
        private const val CHANNEL = "second_screen"
        private const val NOTIFICATION_ID = 0x5c4ee7
        /** A key frame every second: Chromecast's stream is cut into one-second pieces at key frames. */
        private const val HLS_KEY_FRAME_MS = 1000L

        @Volatile private var running: SecondScreenService? = null
        @Volatile private var next: SecondScreen.Output? = null

        private val _size = MutableStateFlow(0 to 0)
        /** The desktop's size in pixels, for the remote's preview. */
        val size: StateFlow<Pair<Int, Int>> = _size

        fun start(ctx: Context, output: SecondScreen.Output) {
            next = output
            val r = running
            if (r != null) { r.finish(); return } // the next one starts once this has closed
            ContextCompat.startForegroundService(ctx, Intent(ctx, SecondScreenService::class.java))
        }

        fun stop(ctx: Context) {
            next = null
            running?.finish()
        }

        fun addSink(sink: VideoSink) = running?.add(sink) ?: sink.close()
        fun removeSink(sink: VideoSink) { running?.remove(sink); sink.close() }

        /** A touch from the remote, [x] and [y] from 0 to 1 across the desktop. */
        fun touch(action: Byte, x: Float, y: Float) = running?.touch(action, x, y)

        /** Back (0), Home (1, the apps list) or Recents (2, next window) from the remote. */
        fun key(k: Byte) = running?.helper?.send(CastHelper.IN_KEY, byteArrayOf(k))

        fun keyFrame() = running?.helper?.send(CastHelper.IN_KEYFRAME)
    }

    private lateinit var output: SecondScreen.Output
    @Volatile private var helper: CastHelper? = null
    @Volatile private var finished = false
    private val sinks = mutableListOf<VideoSink>()
    @Volatile private var codecConfig: ByteArray? = null
    @Volatile private var width = 0
    @Volatile private var height = 0

    private var miracastDisplay: Int = -1
    private var hls: HlsServer? = null
    private var cast: Chromecast.Session? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android requires the foreground promise to be kept on every start, even one that bails out.
        val o = next
        if (o == null || running != null) {
            startForeground(NOTIFICATION_ID, notification("Second screen"), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            if (running == null) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
            return START_NOT_STICKY
        }
        next = null
        output = o
        finished = false
        running = this
        startForeground(NOTIFICATION_ID, notification("Connecting to ${o.name}…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        Thread(::run, "second-screen").start()
        return START_NOT_STICKY
    }

    private fun status(text: String, connected: Boolean = false) {
        if (finished) return
        SecondScreen.localChanged(SecondScreen.Local(output, connected, text))
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text))
    }

    private fun fail(message: String) {
        if (finished) return
        Log.w(TAG, message)
        SecondScreen.failed(message)
        finish(failed = true)
    }

    private fun run() {
        try {
            if (!Privileged.enabled(this)) return fail("Second screen needs root or Shizuku")
            val o = output
            var dpiScale = 1f
            when (o) {
                is SecondScreen.Output.Miracast -> {
                    status("Connecting to ${o.name}… Accept on the display if it asks.")
                    val d = Miracast.connect(this, o.address) ?: return fail("Couldn't connect to ${o.name}")
                    if (finished) { Thread { Miracast.disconnect(this) }.start(); return }
                    miracastDisplay = d.displayId
                    watchDisplay(d.displayId)
                    val mode = d.mode
                    pickSize(maxOf(mode.physicalWidth, mode.physicalHeight), minOf(mode.physicalWidth, mode.physicalHeight))
                }
                is SecondScreen.Output.Chromecast -> {
                    pickSize(1920, 1080)
                    // Watched from across the room: a little larger than a desktop monitor.
                    dpiScale = 1.15f
                }
                is SecondScreen.Output.Device -> return fail("not a local output")
            }
            val dpi = (width / 8f * dpiScale).roundToInt()
            val h = CastHelper.start(this, width, height, dpi, CastServer.DESKTOP, TAG) {
                if (!finished) fail("The second screen stopped")
            }
            helper = h
            if (finished) return h.quit()
            _size.value = width to height
            Desktop.attach(this, h.displayId) { h.send(CastHelper.IN_ACTION, it.toByteArray()) }

            when (o) {
                is SecondScreen.Output.Miracast -> showOnMiracast()
                is SecondScreen.Output.Chromecast -> startChromecast(o.device)
                else -> {}
            }

            while (!finished) {
                val f = h.read() ?: break
                when (f.first) {
                    CastHelper.OUT_VIDEO -> {
                        val flags = if (f.second.isNotEmpty()) f.second[0].toInt() else 0
                        if (flags and 1 != 0) codecConfig = f.second
                        val list = synchronized(sinks) { sinks.toList() }
                        for (s in list) runCatching { s.video(flags, f.second) }
                    }
                    CastHelper.OUT_SIZE -> {
                        val b = ByteBuffer.wrap(f.second)
                        width = b.int; height = b.int
                        codecConfig = null
                        _size.value = width to height
                        val list = synchronized(sinks) { sinks.toList() }
                        for (s in list) runCatching { s.config(width, height) }
                    }
                    CastHelper.OUT_WINDOWS -> Desktop.onWindows(String(f.second))
                    CastHelper.OUT_HOME -> Desktop.onHome()
                    CastHelper.OUT_SYSTEM_DESKTOP -> Desktop.onSystemDesktop(f.second.firstOrNull() == 1.toByte())
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "second screen failed", e)
            fail(e.message ?: "Second screen stopped")
            return
        }
        finish()
    }

    /** The desktop's size: the receiver's shape, at most 1080p (720p at the lowest picture quality). */
    private fun pickSize(longSide: Int, shortSide: Int) {
        val cap = if (SyncPrefs.mirrorQuality(this) == 0) 720 else 1080
        val short = minOf(shortSide, cap)
        val long = (short * (longSide.toFloat() / shortSide)).roundToInt()
        fun even16(v: Int) = maxOf(16, (v / 16) * 16)
        width = even16(long)
        height = even16(short)
    }

    // ------------------------------------------------------------------ outputs

    private fun showOnMiracast() {
        status("Second screen on ${output.name}", connected = true)
        // Our own window on the receiver's display, full screen, showing the desktop.
        val cmd = "am start --user current --display $miracastDisplay -n $packageName/${SecondScreenOutputActivity::class.java.name}"
        if (!Privileged.run(this, cmd)) {
            runCatching {
                val o = android.app.ActivityOptions.makeBasic().setLaunchDisplayId(miracastDisplay)
                startActivity(Intent(this, SecondScreenOutputActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), o.toBundle())
            }.onFailure { fail("Couldn't show the second screen on ${output.name}") }
        }
    }

    private fun startChromecast(device: Chromecast.Device) {
        status("Starting ${device.name}…")
        val server = HlsServer()
        hls = server
        add(server)
        Thread({
            // Chromecast's stream is cut at key frames: ask for one every second.
            while (!finished) {
                helper?.send(CastHelper.IN_KEYFRAME)
                runCatching { Thread.sleep(HLS_KEY_FRAME_MS) }
            }
        }, "hls-keyframes").apply { isDaemon = true }.start()
        Thread({
            val until = System.currentTimeMillis() + 10_000
            while (!server.ready() && !finished && System.currentTimeMillis() < until) Thread.sleep(100)
            if (finished) return@Thread
            val local = Chromecast.localAddressFor(device.host) ?: return@Thread fail("${device.name} isn't on this network")
            val session = Chromecast.Session(device) { why -> if (!finished) fail(why) }
            cast = session
            if (session.play(server.url(local), "${SyncPrefs.deviceName(this)} · Second screen")) {
                status("Second screen on ${device.name}", connected = true)
            } else if (!finished) {
                fail("${device.name} didn't start the second screen")
            }
        }, "chromecast").start()
    }

    /** The Miracast receiver disconnecting (switched off, out of range) ends the second screen. */
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {
            if (displayId == miracastDisplay && !finished) fail("${output.name} disconnected")
        }
    }

    private fun watchDisplay(id: Int) = main.post {
        getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, main)
        if (getSystemService(DisplayManager::class.java).getDisplay(id) == null) fail("${output.name} disconnected")
    }

    // ------------------------------------------------------------------ sinks and input

    private fun add(sink: VideoSink) {
        synchronized(sinks) { sinks += sink }
        if (width > 0) {
            sink.config(width, height)
            codecConfig?.let { runCatching { sink.video(1, it) } }
        }
        helper?.send(CastHelper.IN_KEYFRAME)
    }

    private fun remove(sink: VideoSink) = synchronized(sinks) { sinks -= sink }

    private fun touch(action: Byte, x: Float, y: Float) {
        val px = (x.coerceIn(0f, 1f) * (width - 1)).roundToInt()
        val py = (y.coerceIn(0f, 1f) * (height - 1)).roundToInt()
        helper?.send(CastHelper.IN_TOUCH, ByteBuffer.allocate(9).put(action).putInt(px).putInt(py).array())
    }

    // ------------------------------------------------------------------ teardown

    fun finish(failed: Boolean = false) {
        synchronized(this) { if (finished) return; finished = true }
        Log.i(TAG, "second screen ended")
        Desktop.detach()
        helper?.quit()
        cast?.let { c -> Thread { c.stop() }.start() }
        val list = synchronized(sinks) { sinks.toList().also { sinks.clear() } }
        list.forEach { runCatching { it.close() } }
        SecondScreenOutputActivity.closeAll()
        SecondScreenRemoteActivity.closeAll()
        main.post { runCatching { getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener) } }
        if (miracastDisplay >= 0) { val app = applicationContext; Thread { Miracast.disconnect(app) }.start() }
        _size.value = 0 to 0
        if (!failed) SecondScreen.localChanged(null)
        running = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        // Switching outputs: start the next one once this one has let go of the display.
        if (next != null) {
            val app = applicationContext
            main.postDelayed({ if (next != null) ContextCompat.startForegroundService(app, Intent(app, SecondScreenService::class.java)) }, 1200)
        }
    }

    override fun onDestroy() {
        if (::output.isInitialized) finish()
        super.onDestroy()
    }

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Second screen", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while this device's second screen is on a TV or display"
            })
        }
        val stop = PendingIntent.getBroadcast(this, 0, Intent(this, StopSecondScreenReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)
        val remote = PendingIntent.getActivity(this, 1, Intent(this, SecondScreenRemoteActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_second_screen)
            .setContentTitle("Second screen")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(remote)
            .addAction(Notification.Action.Builder(null, "Control", remote).build())
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }
}

/** The Stop button on the "Second screen" notification. */
class StopSecondScreenReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) = SecondScreen.stop(c)
}
