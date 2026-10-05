package com.deangelis.notificationsync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.IBinder
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.hardware.display.DisplayManager
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Runs one app on its own screen on another device. The heavy lifting is done by [CastServer],
 * launched as root through `app_process`: only a root (uid 0) process may create the window-manager
 * trusted display the app renders on. This service is the bridge — it starts that helper, relays its
 * encrypted H.264 video to the viewer over [ScreenStream], and passes the viewer's touches back to
 * the helper. Needs root.
 */
class AppCastService : Service() {
    companion object {
        private const val TAG = "AppCast"
        private const val CHANNEL = "app_cast"
        private const val NOTIFICATION_ID = 0x5c4ee5
        private const val CONNECT_TIMEOUT_MS = 30_000L

        private const val IN_TOUCH = 'T'.code.toByte()
        private const val IN_KEY = 'K'.code.toByte()
        private const val IN_QUIT = 'Q'.code.toByte()
        private const val IN_KEYFRAME = 'I'.code.toByte()
        private const val OUT_VIDEO = 'V'.code.toByte()
        private const val OUT_READY = 'R'.code.toByte()

        @Volatile private var running: AppCastService? = null

        /** The next app to cast once the current cast has finished cleaning up (switching apps). */
        @Volatile private var pending: AppCast.Session? = null

        /** Gives the old helper time to close its display and app before the next one starts. */
        private const val SWITCH_DELAY_MS = 1200L

        /** Casts [s]; if another app is already being cast, that one ends first and [s] follows. */
        fun start(ctx: Context, s: AppCast.Session) {
            val r = running
            if (r != null) {
                pending = s
                r.finish(tellPeer = true)
                return
            }
            startService(ctx, s)
        }

        private fun startService(ctx: Context, s: AppCast.Session) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, AppCastService::class.java)
                .putExtra("peer", s.peer).putExtra("name", s.peerName).putExtra("session", s.id)
                .putExtra("pkg", s.pkg).putExtra("label", s.appLabel))
        }

        fun stop(ctx: Context, tellPeer: Boolean = true) {
            running?.finish(tellPeer) ?: ctx.stopService(Intent(ctx, AppCastService::class.java))
        }
    }

    private lateinit var session: AppCast.Session
    private var localServer: LocalServerSocket? = null
    private var helper: Process? = null
    private var helperSocket: LocalSocket? = null
    private var helperOut: DataOutputStream? = null
    private var server: ServerSocket? = null
    @Volatile private var stream: ScreenStream? = null
    @Volatile private var finished = false

    private var width = 0
    private var height = 0
    @Volatile private var codecConfig: ByteArray? = null

    override fun onBind(intent: Intent?): IBinder? = null

    /** The start this cast belongs to, so finishing it can't stop a newer cast. */
    private var myStartId = 0

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) { stopSelf(startId); return START_NOT_STICKY }
        val next = AppCast.Session(
            intent.getStringExtra("session") ?: return stopNow(startId),
            intent.getStringExtra("peer") ?: return stopNow(startId),
            intent.getStringExtra("name") ?: "your device",
            intent.getStringExtra("pkg") ?: return stopNow(startId),
            intent.getStringExtra("label") ?: "App",
        )
        val current = running
        if (current != null) {
            // Another app is being cast: keep the foreground promise Android requires, then switch.
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            pending = next
            current.finish(tellPeer = true)
            return START_NOT_STICKY
        }
        session = next
        myStartId = startId
        // The same service object can be reused for the next cast: start from a clean slate.
        finished = false
        stream = null
        codecConfig = null
        helper = null
        helperSocket = null
        helperOut = null
        server = null
        localServer = null
        startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        running = this
        if (!SyncPrefs.useRoot(this)) {
            AppCast.failed(session, "needs root", tellPeer = true)
            return stopNow(startId)
        }
        Thread(::run, "cast-main").start()
        return START_NOT_STICKY
    }

    private fun stopNow(startId: Int): Int {
        running = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun pickSize(): Triple<Int, Int, Int> {
        val m = DisplayMetrics()
        getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(m)
        val short = min(m.widthPixels, m.heightPixels)
        val long = max(m.widthPixels, m.heightPixels)
        val target = when (SyncPrefs.mirrorQuality(this)) { 0 -> 720; 1 -> 1080; else -> short }
        val wq = min(short, target)
        fun even16(v: Int) = max(16, (v / 16) * 16)
        val w = even16(wq)
        val h = even16((wq * (long.toFloat() / short)).roundToInt())
        return Triple(w, h, m.densityDpi)
    }

    private fun run() {
        try {
            val (w, h, dpi) = pickSize()
            width = w; height = h
            val socketName = "nscast_" + UUID.randomUUID().toString().take(8)
            localServer = LocalServerSocket(socketName)

            val apk = applicationInfo.sourceDir
            val cmd = "CLASSPATH=$apk app_process / com.deangelis.notificationsync.CastServer $w $h $dpi ${session.pkg} $socketName"
            Log.i(TAG, "launching helper: $w x $h")
            val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(false).start()
            helper = p
            // Helper's stderr carries its log; drain it so it never blocks and surface failures.
            // Reading stops with an exception when the helper is shut down; that's expected, not a crash.
            Thread {
                runCatching { p.errorStream.bufferedReader().forEachLine { Log.i(TAG, "helper| $it") } }
            }.apply { isDaemon = true }.start()
            Thread {
                val code = runCatching { p.waitFor() }.getOrDefault(-1)
                // Only this cast's own helper dying unexpectedly ends it, never an old one being cleaned up.
                if (!finished && helper === p) {
                    Log.w(TAG, "helper exited ($code)")
                    AppCast.failed(session, "couldn't start the app", tellPeer = true)
                    finish(tellPeer = false)
                }
            }.apply { isDaemon = true }.start()

            // The helper connects back; wait briefly.
            val ls = localServer ?: return
            val hs = acceptWithTimeout(ls, 15_000) ?: throw IllegalStateException("helper didn't connect")
            helperSocket = hs
            val hin = DataInputStream(hs.inputStream)
            helperOut = DataOutputStream(hs.outputStream.buffered(64 * 1024))
            // First frame must be READY with the display id.
            val ready = readHelperFrame(hin) ?: throw IllegalStateException("no ready from helper")
            if (ready.first != OUT_READY) throw IllegalStateException("unexpected first frame")
            Log.i(TAG, "helper ready, display ${String(ready.second)}")

            listen()
            // Helper video → peer.
            while (!finished) {
                val f = readHelperFrame(hin) ?: break
                if (f.first == OUT_VIDEO) {
                    if (f.second.isNotEmpty() && f.second[0].toInt() and 1 != 0) codecConfig = f.second // SPS/PPS
                    stream?.let { s -> runCatching { s.write(ScreenStream.VIDEO, f.second) } }
                }
            }
        } catch (e: Exception) {
            if (!finished) { Log.e(TAG, "cast failed", e); AppCast.failed(session, e.message ?: "error", tellPeer = true) }
        }
        finish(tellPeer = false)
    }

    private fun acceptWithTimeout(ls: LocalServerSocket, ms: Long): LocalSocket? {
        var result: LocalSocket? = null
        val t = Thread { result = runCatching { ls.accept() }.getOrNull() }
        t.start(); t.join(ms)
        return result
    }

    /** One framed message from the helper: [int32 len][type][body]. */
    private fun readHelperFrame(input: DataInputStream): Pair<Byte, ByteArray>? = runCatching {
        val len = input.readInt()
        if (len <= 0 || len > 8 * 1024 * 1024) return null
        val type = input.readByte()
        val body = ByteArray(len - 1); input.readFully(body)
        type to body
    }.getOrNull()

    // ------------------------------------------------------------------ peer (viewer) side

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
            val body = JSONObject().put("w", width).put("h", height).put("audio", false).put("control", true)
                .toString().toByteArray()
            runCatching { s.write(ScreenStream.CONFIG, body) }
            // A viewer joining mid-stream needs the stream headers and a fresh key frame.
            codecConfig?.let { runCatching { s.write(ScreenStream.VIDEO, it) } }
            sendHelper(IN_KEYFRAME, ByteArray(0))
            readFromViewer(s)
        }, "cast-accept").start()
        AppCast.started(session, ss.localPort)
    }

    private fun readFromViewer(s: ScreenStream) {
        try {
            while (!finished) {
                val f = s.read()
                when (f.type) {
                    ScreenStream.TOUCH -> {
                        val b = ByteBuffer.wrap(f.body)
                        val action = b.get()
                        val x = (b.float.coerceIn(0f, 1f) * (width - 1)).roundToInt()
                        val y = (b.float.coerceIn(0f, 1f) * (height - 1)).roundToInt()
                        sendHelper(IN_TOUCH, ByteBuffer.allocate(9).put(action).putInt(x).putInt(y).array())
                    }
                    ScreenStream.KEY -> sendHelper(IN_KEY, byteArrayOf(f.body[0]))
                    ScreenStream.END -> break
                    ScreenStream.HELLO -> {
                        codecConfig?.let { runCatching { s.write(ScreenStream.VIDEO, it) } }
                        sendHelper(IN_KEYFRAME, ByteArray(0))
                    }
                }
            }
        } catch (e: Exception) {
            if (!finished) Log.w(TAG, "viewer connection lost", e)
        }
        finish(tellPeer = false)
    }

    private fun sendHelper(type: Byte, body: ByteArray) {
        val out = helperOut ?: return
        synchronized(out) {
            runCatching {
                out.writeInt(body.size + 1); out.writeByte(type.toInt()); out.write(body); out.flush()
            }
        }
    }

    // ------------------------------------------------------------------ teardown

    fun finish(tellPeer: Boolean) {
        synchronized(this) { if (finished) return; finished = true }
        Log.i(TAG, "cast ended")
        runCatching { sendHelper(IN_QUIT, ByteArray(0)) }
        stream?.let { s -> Thread { runCatching { s.write(ScreenStream.END, ByteArray(0)) }; s.close() }.start() }
        runCatching { server?.close() }
        runCatching { helperSocket?.close() }
        runCatching { localServer?.close() }
        // Give the helper a moment to clean up its display/app, then make sure it's gone.
        helper?.let { p -> Thread { Thread.sleep(800); p.destroy() }.apply { isDaemon = true }.start() }
        val next = pending
        pending = null
        AppCast.castingEnded(session, tellPeer, switching = next != null && next.peer == session.peer)
        running = null
        if (next == null) stopForeground(STOP_FOREGROUND_REMOVE)
        // By start id, so a cast that's already been started next isn't stopped with this one.
        stopSelf(myStartId)
        // Switching apps: start the next cast once the old helper has closed its display and app.
        if (next != null) {
            val ctx = applicationContext
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ startService(ctx, next) }, SWITCH_DELAY_MS)
        }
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
