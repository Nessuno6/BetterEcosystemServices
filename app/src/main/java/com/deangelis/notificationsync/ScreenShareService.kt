package com.deangelis.notificationsync

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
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
 * Captures this screen (and its sound) for a mirroring session and streams it to the viewer:
 * the screen goes through a virtual display into the hardware H.264 encoder, the sound through
 * Android's playback capture as raw PCM. Touches and Back/Home/Recents coming back are replayed
 * through [RemoteControlService], or a root shell when root is on.
 *
 * Runs as a media-projection foreground service, so Android shows that the screen is being shared.
 */
class ScreenShareService : Service() {
    companion object {
        private const val TAG = "ScreenShare"
        private const val CHANNEL = "screen_share"
        private const val NOTIFICATION_ID = 0x5c4ee0

        /** No viewer connected by then: give up. */
        private const val CONNECT_TIMEOUT_MS = 30_000L

        /** Frames waiting to be sent beyond which non-key frames are dropped, so lag doesn't build up. */
        private const val MAX_QUEUED_FRAMES = 12

        private const val SAMPLE_RATE = 48_000

        @Volatile private var running: ScreenShareService? = null

        fun start(ctx: Context, s: ScreenMirror.Session, resultCode: Int, data: Intent) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, ScreenShareService::class.java)
                .putExtra("peer", s.peer).putExtra("name", s.peerName).putExtra("session", s.id)
                .putExtra("code", resultCode).putExtra("data", data))
        }

        fun stop(ctx: Context, tellPeer: Boolean = true) {
            running?.finish(tellPeer) ?: ctx.stopService(Intent(ctx, ScreenShareService::class.java))
        }
    }

    private lateinit var session: ScreenMirror.Session
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var encoder: MediaCodec? = null
    private var audio: AudioRecord? = null
    private var server: ServerSocket? = null
    @Volatile private var stream: ScreenStream? = null
    @Volatile private var finished = false
    private var rootShell: Root.Shell? = null

    private val codecThread = HandlerThread("screen-codec").apply { start() }
    private val codecHandler = Handler(codecThread.looper)
    private val outbox = LinkedBlockingQueue<Pair<Byte, ByteArray>>()

    /** Encoded size and the screen size it was made from. */
    private var width = 0
    private var height = 0
    private var screenW = 0
    private var screenH = 0
    /** The H.264 stream headers (SPS/PPS), resent to every viewer before the first frame. */
    @Volatile private var codecConfig: ByteArray? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (running != null) {
            // Already sharing: keep the foreground promise Android requires and keep the current share.
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            return START_NOT_STICKY
        }
        session = ScreenMirror.Session(
            intent.getStringExtra("session") ?: return stopNow(startId),
            intent.getStringExtra("peer") ?: return stopNow(startId),
            intent.getStringExtra("name") ?: "your device",
        )
        // Must be in the foreground with the media projection type before taking the projection.
        startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        running = this
        val data = intent.getParcelableExtra("data", Intent::class.java) ?: return stopNow(startId)
        val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(intent.getIntExtra("code", 0), data)
            ?: return stopNow(startId)
        projection = p
        p.registerCallback(object : MediaProjection.Callback() {
            // Revoked: the user stopped it from the status bar, or the screen locked.
            override fun onStop() = finish(tellPeer = true)
        }, codecHandler)
        try {
            enableControlWithRoot()
            startVideo(p)
            startAudio(p)
            listen()
        } catch (e: Exception) {
            Log.e(TAG, "couldn't start", e)
            ScreenMirror.declined(session, asked = true)
            finish(tellPeer = false)
        }
        return START_NOT_STICKY
    }

    private fun stopNow(startId: Int): Int {
        running = null
        stopSelf(startId)
        return START_NOT_STICKY
    }

    // ------------------------------------------------------------------ video

    @Suppress("DEPRECATION") // getRealMetrics: the real size of the screen as rotated right now
    private fun screenSize(): Pair<Int, Int> {
        val m = DisplayMetrics()
        getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(m)
        return m.widthPixels to m.heightPixels
    }

    /** The encoded size: the screen scaled to the chosen quality, in steps of 16 for the encoder. */
    private fun encodedSize(sw: Int, sh: Int): Pair<Int, Int> {
        val shortSide = when (SyncPrefs.mirrorQuality(this)) {
            0 -> 720
            1 -> 1080
            else -> min(sw, sh)
        }
        val scale = min(1f, shortSide.toFloat() / min(sw, sh))
        fun even16(v: Float) = max(16, (v / 16).toInt() * 16)
        return even16(sw * scale) to even16(sh * scale)
    }

    private fun startVideo(p: MediaProjection) {
        val (sw, sh) = screenSize()
        screenW = sw; screenH = sh
        val (w, h) = encodedSize(sw, sh)
        val codec = newEncoder(w, h)
        display = p.createVirtualDisplay(
            "Screen mirroring", w, h, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, codec.second, null, codecHandler,
        )
        // Follow rotations: re-encode at the new size.
        getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, codecHandler)
    }

    /** Creates and starts an encoder for [w]×[h]; returns it with its input surface. */
    private fun newEncoder(w: Int, h: Int): Pair<MediaCodec, Surface> {
        // Capped at 12 Mbit/s: more saturates home Wi-Fi and stalls the devices' other traffic.
        val bitrate = (w.toLong() * h * 5).coerceIn(4_000_000L, 12_000_000L).toInt() // ~10 Mbit/s at 1080p
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, 60)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            // A still screen keeps sending frames, so the viewer never waits on a stale one.
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000)
            setInteger(MediaFormat.KEY_PRIORITY, 0) // real time
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            setInteger(MediaFormat.KEY_LATENCY, 1)
            // Stream headers on every key frame, so a viewer that joins late can always start.
            setInteger(MediaFormat.KEY_PREPEND_HEADER_TO_SYNC_FRAMES, 1)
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
                Log.e(TAG, "encoder error", e)
                finish(tellPeer = true)
            }
            override fun onOutputFormatChanged(c: MediaCodec, format: MediaFormat) {}
        }, codecHandler)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = codec.createInputSurface()
        codec.start()
        encoder = codec
        width = w; height = h
        return codec to surface
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) {
            if (id != Display.DEFAULT_DISPLAY || finished) return
            val (sw, sh) = screenSize()
            if (sw == screenW && sh == screenH) return
            screenW = sw; screenH = sh
            val (w, h) = encodedSize(sw, sh)
            Log.i(TAG, "screen now ${sw}x$sh, encoding ${w}x$h")
            val old = encoder
            codecConfig = null
            val (codec, surface) = newEncoder(w, h)
            display?.resize(w, h, resources.displayMetrics.densityDpi)
            display?.surface = surface
            runCatching { old?.stop(); old?.release() }
            sendConfig()
            requestKeyFrame(codec)
        }
    }

    private fun requestKeyFrame(codec: MediaCodec? = encoder) {
        runCatching { codec?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
    }

    private fun queueVideo(flags: Int, ptsUs: Long, data: ByteArray) {
        if (stream == null) return
        val key = flags != 0
        // Falling behind (slow link): drop in-between frames, never headers or key frames.
        if (!key && outbox.size > MAX_QUEUED_FRAMES) return
        val body = ByteBuffer.allocate(9 + data.size).put(flags.toByte()).putLong(ptsUs).put(data).array()
        outbox.offer(ScreenStream.VIDEO to body)
    }

    // ------------------------------------------------------------------ audio

    private fun startAudio(p: MediaProjection) {
        if (!SyncPrefs.mirrorAudio(this)) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        val config = AudioPlaybackCaptureConfiguration.Builder(p)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = runCatching {
            AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(max(minBuf, 3840 * 4))
                .setAudioPlaybackCaptureConfig(config)
                .build()
        }.onFailure { Log.w(TAG, "no audio capture", it) }.getOrNull() ?: return
        audio = rec
        rec.startRecording()
        Thread({
            val chunk = ByteArray(3840) // 20 ms of 48 kHz stereo 16-bit
            while (!finished) {
                val n = rec.read(chunk, 0, chunk.size)
                if (n <= 0) { if (finished) break else continue }
                // Audio is small; drop it only when far behind.
                if (stream != null && outbox.size < MAX_QUEUED_FRAMES * 4) outbox.offer(ScreenStream.AUDIO to chunk.copyOf(n))
            }
        }, "screen-audio").start()
    }

    // ------------------------------------------------------------------ connection

    private fun listen() {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(0))
        server = ss
        ss.soTimeout = CONNECT_TIMEOUT_MS.toInt()
        Thread({
            val socket = try { ss.accept() } catch (e: Exception) {
                Log.w(TAG, "no viewer connected", e)
                finish(tellPeer = true)
                return@Thread
            }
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
                Log.w(TAG, "bad viewer", e)
                s.close()
                finish(tellPeer = true)
                return@Thread
            }
            runCatching { ss.close() }
            stream = s
            Log.i(TAG, "viewer connected from ${socket.inetAddress}")
            sendConfig()
            codecConfig?.let { outbox.offer(ScreenStream.VIDEO to ByteBuffer.allocate(9 + it.size).put(1).putLong(0).put(it).array()) }
            requestKeyFrame()
            Thread({ writeLoop(s) }, "screen-writer").start()
            readLoop(s)
        }, "screen-accept").start()
        ScreenMirror.started(session, ss.localPort)
    }

    private fun sendConfig() {
        val s = stream ?: return
        val control = SyncPrefs.useRoot(this) || RemoteControlService.instance != null
        val body = JSONObject().put("w", width).put("h", height)
            .put("audio", audio != null).put("control", control)
            .toString().toByteArray()
        outbox.offer(ScreenStream.CONFIG to body)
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
                    ScreenStream.HELLO -> { // the viewer restarted its decoder: headers and a key frame again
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

    // ------------------------------------------------------------------ control

    private fun root(): Root.Shell? {
        if (!SyncPrefs.useRoot(this)) return null
        val sh = rootShell
        if (sh != null && sh.alive) return sh
        return Root.Shell().also { rootShell = it }
    }

    /** Where and when the current touch went down, for the root fallback (tap or swipe at the end). */
    private var downX = 0
    private var downY = 0
    private var downAt = 0L

    /**
     * Replays a touch. The accessibility service streams it live; without it, root replays the
     * whole touch once the finger lifts (each `input` command takes a moment to start).
     */
    private fun touch(action: Byte, nx: Float, ny: Float) {
        val x = (nx.coerceIn(0f, 1f) * (screenW - 1)).roundToInt()
        val y = (ny.coerceIn(0f, 1f) * (screenH - 1)).roundToInt()
        RemoteControlService.instance?.let { return it.touch(action, x.toFloat(), y.toFloat()) }
        val shell = root() ?: return
        when (action) {
            ScreenStream.TOUCH_DOWN -> { downX = x; downY = y; downAt = System.currentTimeMillis() }
            ScreenStream.TOUCH_UP -> {
                val ms = (System.currentTimeMillis() - downAt).coerceIn(50, 3000)
                val moved = max(kotlin.math.abs(x - downX), kotlin.math.abs(y - downY)) > 24
                shell.exec(if (moved || ms > 400) "input swipe $downX $downY $x $y $ms" else "input tap $x $y")
            }
        }
    }

    private fun key(k: Byte) {
        RemoteControlService.instance?.let { return it.key(k) }
        root()?.exec(when (k) {
            ScreenStream.KEY_HOME -> "input keyevent KEYCODE_HOME"
            ScreenStream.KEY_RECENTS -> "input keyevent KEYCODE_APP_SWITCH"
            ScreenStream.KEY_NOTIFICATIONS -> "cmd statusbar expand-notifications"
            ScreenStream.KEY_QUICK_SETTINGS -> "cmd statusbar expand-settings"
            else -> "input keyevent KEYCODE_BACK"
        })
    }

    /** With root, switch on the remote-control accessibility service, so touches are replayed live. */
    private fun enableControlWithRoot() {
        if (!SyncPrefs.useRoot(this) || RemoteControlService.enabled(this)) return
        val me = android.content.ComponentName(this, RemoteControlService::class.java).flattenToString()
        Thread {
            Root.run(
                "s=\$(settings get secure enabled_accessibility_services); " +
                    "case \"\$s\" in *$me*) ;; null|'') settings put secure enabled_accessibility_services $me ;; " +
                    "*) settings put secure enabled_accessibility_services \"\$s:$me\" ;; esac; " +
                    "settings put secure accessibility_enabled 1"
            )
        }.start()
    }

    // ------------------------------------------------------------------ teardown

    /** Stops everything; [tellPeer] sends screenEnd to the viewer. Safe to call more than once. */
    fun finish(tellPeer: Boolean) {
        synchronized(this) {
            if (finished) return
            finished = true
        }
        Log.i(TAG, "sharing ended")
        stream?.let { s -> Thread { runCatching { s.write(ScreenStream.END, ByteArray(0)) }; s.close() }.start() }
        runCatching { server?.close() }
        runCatching { getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener) }
        codecHandler.post {
            runCatching { display?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { audio?.stop() }
            runCatching { audio?.release() }
            runCatching { projection?.stop() }
            rootShell?.close()
            codecThread.quitSafely()
        }
        ScreenMirror.sharingEnded(session, tellPeer)
        running = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (::session.isInitialized) finish(tellPeer = true)
        super.onDestroy()
    }

    // ------------------------------------------------------------------ notification

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Sharing your screen", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while this screen is mirrored on another device"
            })
        }
        val stop = PendingIntent.getBroadcast(
            this, 0, Intent(this, StopScreenShareReceiver::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_screen_mirroring)
            .setContentTitle("Sharing your screen with ${session.peerName}")
            .setContentText("Everything on this screen is visible there")
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }
}

/** The Stop button on the "Sharing your screen" notification. */
class StopScreenShareReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) = ScreenShareService.stop(c)
}
