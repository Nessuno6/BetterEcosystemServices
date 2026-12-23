package com.deangelis.bes.plugin.sharing

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.deangelis.bes.plugin.api.BesCoreClient
import com.deangelis.bes.plugin.api.PeerVia
import com.deangelis.bes.ui.R as UiR
import com.deangelis.notificationsync.ui.theme.DarkOneUi
import com.deangelis.notificationsync.ui.theme.OneUiGray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class CastViewerActivity : ScreenViewerActivity()

open class ScreenViewerActivity : ComponentActivity() {
    companion object {
        private const val TAG = "ScreenViewer"
        private const val DIRECT_WAIT_MS = 20_000L
        @Volatile private var currentMirror: ScreenViewerActivity? = null
        @Volatile private var currentCast: ScreenViewerActivity? = null

        fun intent(ctx: Context, s: ScreenMirror.Session, port: Int): Intent =
            intent(ctx, s.id, s.peer, s.peerName, port, cast = false, title = null)

        fun intent(ctx: Context, id: String, peer: String, peerName: String, port: Int, cast: Boolean, title: String?): Intent =
            Intent(ctx, if (cast) CastViewerActivity::class.java else ScreenViewerActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("peer", peer).putExtra("name", peerName).putExtra("session", id)
                .putExtra("port", port).putExtra("cast", cast).putExtra("title", title)

        fun open(ctx: Context, intent: Intent): Boolean {
            val windowed = SharingPrefs.viewerWindowed(ctx)
            if (Privileged.enabled(ctx)) {
                val command = amStart(ctx, intent, windowed)
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    Thread { if (!Privileged.run(ctx, command)) runCatching { ctx.startActivity(intent, launchOptions(ctx)) } }.start()
                    return true
                }
                if (Privileged.run(ctx, command)) return true
            }
            return runCatching { ctx.startActivity(intent, launchOptions(ctx)) }.isSuccess
        }

        fun launchOptions(ctx: Context): Bundle? {
            if (!SharingPrefs.viewerWindowed(ctx)) return null
            val m = ctx.resources.displayMetrics
            val w = (m.widthPixels * 0.55f).toInt()
            val h = (m.heightPixels * 0.75f).toInt()
            val left = (m.widthPixels - w) / 2
            val top = (m.heightPixels - h) / 2
            val o = ActivityOptions.makeBasic().setLaunchBounds(Rect(left, top, left + w, top + h))
            runCatching {
                ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.java).invoke(o, 5)
            }
            return o.toBundle()
        }

        private fun amStart(ctx: Context, i: Intent, windowed: Boolean): String {
            fun q(v: String) = "'" + v.replace("'", "'\\''") + "'"
            val b = StringBuilder("am start --user current -f 0x10000000 -n ${ctx.packageName}/${i.component!!.className}")
            if (windowed) b.append(" --windowingMode 5")
            for (k in listOf("peer", "name", "session", "title")) i.getStringExtra(k)?.let { b.append(" --es $k ${q(it)}") }
            b.append(" --ei port ${i.getIntExtra("port", 0)}")
            b.append(" --ez cast ${i.getBooleanExtra("cast", false)}")
            return b.toString()
        }

        private const val SWITCH_GRACE_MS = 4_000L
        private const val RESIZE_SETTLE_MS = 250L

        fun switchSession(peer: String, session: String, port: Int, title: String?): Boolean {
            val a = currentCast ?: return false
            if (a.peer != peer || a.closing) return false
            a.switchTo(session, port, title)
            return true
        }

        fun finishSession(session: String) {
            for (a in listOfNotNull(currentMirror, currentCast)) {
                if (a.sessionId == session) a.runOnUiThread { a.ended("${a.peerName} stopped") }
            }
        }
    }

    private class Config(val w: Int, val h: Int, val control: Boolean, val resizable: Boolean)

    private lateinit var sessionId: String
    private lateinit var peer: String
    private lateinit var peerName: String
    private var cast = false
    private var title: String? = null
    private var port = 0
    private val config = mutableStateOf<Config?>(null)
    @Volatile private var streamConfig: Config? = null
    private val status = mutableStateOf("Connecting…")

    @Volatile private var stream: ScreenStream? = null
    @Volatile private var closing = false
    private val out = Executors.newSingleThreadExecutor()

    private val decoderLock = Any()
    private var decoder: MediaCodec? = null
    @Volatile private var surface: android.view.Surface? = null
    private var audioTrack: AudioTrack? = null
    private val audioQueue = LinkedBlockingQueue<ByteArray>()
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ScreenMirror.cancelNotices(this)
        sessionId = intent.getStringExtra("session") ?: return finish()
        peer = intent.getStringExtra("peer") ?: return finish()
        peerName = intent.getStringExtra("name") ?: "your device"
        cast = intent.getBooleanExtra("cast", false)
        title = intent.getStringExtra("title")
        port = intent.getIntExtra("port", 0)
        if (cast) currentCast = this else currentMirror = this
        if (cast) AppCast.cancelOffer(this)
        if (cast) AppCast.viewerOpened(this, AppCast.Session(sessionId, peer, peerName, "", title ?: ""))
        else ScreenMirror.viewerOpened(this, ScreenMirror.Session(sessionId, peer, peerName))
        setTitle(if (cast) title ?: "App casting" else "$peerName's screen")
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        wifiLock = Privileged.lowLatencyLock(this)
        Privileged.holdLowLatencyWifi(this)
        setContent { Viewer() }
        Thread(::connect, "viewer-net").start()
        Thread(::render, "viewer-render").start()
        Thread(::playAudio, "viewer-audio").start()
    }

    override fun onDestroy() {
        if (currentCast === this) currentCast = null
        if (currentMirror === this) currentMirror = null
        runCatching { wifiLock?.release() }
        Privileged.releaseLowLatencyWifi(this)
        close(tellPeer = true)
        super.onDestroy()
    }

    @Composable
    private fun Viewer() {
        val cfg by config
        if (cast) {
            Column(Modifier.fillMaxSize().background(Color.Black)) {
                Box(
                    Modifier.weight(1f).fillMaxWidth().onSizeChanged { areaChanged(it.width, it.height) },
                    contentAlignment = Alignment.Center,
                ) { Picture(cfg) }
                Controls(cfg, Modifier.align(Alignment.CenterHorizontally).navigationBarsPadding().padding(vertical = 8.dp))
            }
        } else {
            Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                Picture(cfg)
                Controls(cfg, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 12.dp))
            }
        }
    }

    @Composable
    private fun Picture(c: Config?) {
        if (c == null) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = OneUiGray.G01)
                Spacer(Modifier.height(16.dp))
                Text(status.value, color = OneUiGray.G01, style = MaterialTheme.typography.bodyLarge)
            }
        }
        Box(
            Modifier
                .then(if (c != null) Modifier.aspectRatio(c.w.toFloat() / c.h) else Modifier.size(1.dp))
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val e = awaitPointerEvent()
                            val p = e.changes.firstOrNull() ?: continue
                            val x = p.position.x / size.width
                            val y = p.position.y / size.height
                            val action = when {
                                p.pressed && !p.previousPressed -> ScreenStream.TOUCH_DOWN
                                !p.pressed && p.previousPressed -> ScreenStream.TOUCH_UP
                                p.pressed -> ScreenStream.TOUCH_MOVE
                                else -> null
                            }
                            if (action != null) sendTouch(action, x, y)
                            p.consume()
                        }
                    }
                },
        ) {
            AndroidView(
                factory = { ctx ->
                    SurfaceView(ctx).apply { holder.addCallback(surfaceCallback) }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }

    @Composable
    private fun Controls(c: Config?, modifier: Modifier) {
        Row(
            modifier
                .clip(CircleShape)
                .background(DarkOneUi.glass)
                .border(1.dp, DarkOneUi.glassRim, CircleShape)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (c?.control == true) {
                ControlButton(UiR.drawable.ic_recents, "Recent apps") { sendKey(ScreenStream.KEY_RECENTS) }
                ControlButton(UiR.drawable.ic_home, "Home") { sendKey(ScreenStream.KEY_HOME) }
                ControlButton(UiR.drawable.ic_back, "Back") { sendKey(ScreenStream.KEY_BACK) }
                Box(Modifier.size(width = 1.dp, height = 24.dp).background(Color(0x55FFFFFF)))
                if (!cast) {
                    ControlButton(UiR.drawable.ic_bell, "Notifications") { sendKey(ScreenStream.KEY_NOTIFICATIONS) }
                    ControlButton(UiR.drawable.ic_quick_settings, "Quick settings") { sendKey(ScreenStream.KEY_QUICK_SETTINGS) }
                    Box(Modifier.size(width = 1.dp, height = 24.dp).background(Color(0x55FFFFFF)))
                }
            }
            ControlButton(UiR.drawable.ic_close, if (cast) "Stop casting" else "Stop mirroring") { finish() }
        }
    }

    @Composable
    private fun ControlButton(icon: Int, label: String, onClick: () -> Unit) {
        Box(
            Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(icon), label, tint = Color.White, modifier = Modifier.size(22.dp))
        }
    }

    private fun sendTouch(action: Byte, x: Float, y: Float) {
        if (config.value?.control != true) return
        val s = stream ?: return
        out.execute { runCatching { s.writeTouch(action, x.coerceIn(0f, 1f), y.coerceIn(0f, 1f)) } }
    }

    private fun sendKey(k: Byte) {
        val s = stream ?: return
        out.execute { runCatching { s.write(ScreenStream.KEY, byteArrayOf(k)) } }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val s = stream
        val physical = event.device?.let { !it.isVirtual && it.supportsSource(InputDevice.SOURCE_KEYBOARD) } == true
        if (!cast || s == null || config.value?.control != true || !physical || event.isSystem && event.keyCode != KeyEvent.KEYCODE_BACK) {
            return super.dispatchKeyEvent(event)
        }
        if (event.action != KeyEvent.ACTION_DOWN && event.action != KeyEvent.ACTION_UP) return true
        val body = ByteBuffer.allocate(9).put(event.action.toByte()).putInt(event.keyCode).putInt(event.metaState).array()
        out.execute { runCatching { s.write(ScreenStream.KEYCODE, body) } }
        return true
    }

    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var areaW = 0
    @Volatile private var areaH = 0
    @Volatile private var sentSize = 0L

    private val sendSize = Runnable { sendResize(force = false) }

    private fun areaChanged(w: Int, h: Int) {
        if (w == areaW && h == areaH) return
        areaW = w; areaH = h
        ui.removeCallbacks(sendSize)
        ui.postDelayed(sendSize, RESIZE_SETTLE_MS)
    }

    private fun sendResize(force: Boolean) {
        val s = stream ?: return
        if (!cast || config.value?.resizable != true || areaW <= 0 || areaH <= 0) return
        val key = (areaW.toLong() shl 32) or areaH.toLong()
        if (!force && key == sentSize) return
        sentSize = key
        val body = ByteBuffer.allocate(12).putInt(areaW).putInt(areaH).putInt(resources.displayMetrics.densityDpi).array()
        out.execute { runCatching { s.write(ScreenStream.RESIZE, body) } }
    }

    private val surfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(h: SurfaceHolder) {
            surface = h.surface
            streamConfig?.let { startDecoder(it) }
        }
        override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, hgt: Int) {}
        override fun surfaceDestroyed(h: SurfaceHolder) {
            surface = null
            stopDecoder()
        }
    }

    private fun startDecoder(c: Config) {
        val sfc = surface ?: return
        synchronized(decoderLock) {
            stopDecoderLocked()
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, c.w, c.h).apply {
                setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                setInteger(MediaFormat.KEY_PRIORITY, 0)
            }
            decoder = runCatching {
                MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
                    configure(format, sfc, null, 0)
                    start()
                }
            }.onFailure { Log.e(TAG, "decoder", it) }.getOrNull()
            needKeyFrame = true
        }
        lastHeaders?.let { feed(it) }
        askKeyFrame(force = true)
    }

    private fun stopDecoder() = synchronized(decoderLock) { stopDecoderLocked() }

    private fun stopDecoderLocked() {
        decoder?.let { runCatching { it.stop() }; runCatching { it.release() } }
        decoder = null
    }

    @Volatile private var lastHeaders: ByteArray? = null
    @Volatile private var needKeyFrame = true
    @Volatile private var askedKeyFrameAt = 0L

    private fun askKeyFrame(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - askedKeyFrameAt < 300) return
        askedKeyFrameAt = now
        val s = stream ?: return
        out.execute { runCatching { s.write(ScreenStream.HELLO, JSONObject().put("session", sessionId).toString().toByteArray()) } }
    }

    private fun feed(body: ByteArray) {
        val b = ByteBuffer.wrap(body)
        val flags = b.get().toInt()
        val pts = b.getLong()
        val headers = flags and 1 != 0
        val key = flags and 2 != 0
        if (headers) lastHeaders = body
        synchronized(decoderLock) {
            val d = decoder ?: return
            if (!headers) {
                if (needKeyFrame && !key) return
                if (key) needKeyFrame = false
            }
            val index = runCatching { d.dequeueInputBuffer(if (flags != 0) 100_000 else 20_000) }.getOrDefault(-1)
            if (index < 0) {
                if (!headers) { needKeyFrame = true; askKeyFrame(force = false) }
                return
            }
            val buf = d.getInputBuffer(index) ?: return
            buf.clear()
            buf.put(body, 9, body.size - 9)
            val codecFlags = if (headers) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0
            runCatching { d.queueInputBuffer(index, 0, body.size - 9, pts, codecFlags) }
        }
    }

    private fun render() {
        val info = MediaCodec.BufferInfo()
        while (!closing) {
            val d = synchronized(decoderLock) { decoder }
            if (d == null) { Thread.sleep(20); continue }
            val index = runCatching { d.dequeueOutputBuffer(info, 20_000) }.getOrDefault(-1)
            if (index >= 0) runCatching { d.releaseOutputBuffer(index, true) }
        }
    }

    private fun playAudio() {
        while (!closing) {
            val pcm = audioQueue.poll(200, TimeUnit.MILLISECONDS) ?: continue
            while (audioQueue.size > 6) audioQueue.poll()
            val t = audioTrack ?: AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_UNKNOWN).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(48_000).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setBufferSizeInBytes(AudioTrack.getMinBufferSize(48_000, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT) * 2)
                .build().also { audioTrack = it; it.play() }
            t.write(pcm, 0, pcm.size)
        }
        audioTrack?.let { runCatching { it.stop() }; it.release() }
    }

    @Volatile private var generation = 0

    private fun switchTo(newSession: String, newPort: Int, newTitle: String?) = runOnUiThread {
        if (closing) return@runOnUiThread
        val gen = ++generation
        stream?.close()
        stream = null
        stopDecoder()
        lastHeaders = null
        sessionId = newSession
        port = newPort
        title = newTitle
        setTitle(newTitle ?: "App casting")
        config.value = null
        streamConfig = null
        status.value = "Opening ${newTitle ?: "the app"}…"
        AppCast.viewerOpened(this, AppCast.Session(sessionId, peer, peerName, "", title ?: ""))
        Thread({ connect(gen) }, "viewer-net").start()
    }

    private fun connect() = connect(generation)

    private fun connect(gen: Int) {
        fun end(message: String) = runOnUiThread { if (gen == generation) ended(message) }
        val crypto = BesCoreClient.cryptoOrNull(this) ?: return end("Not paired")
        val coreState = BesCoreClient.state.value
        val peerObj = coreState.peers[peer]
        val isPc = peerObj?.pc == true
        fun hasDirect() = BesCoreClient.state.value.peers[peer]?.hasDirect == true
        fun canDirect() = BesCoreClient.state.value.wifiDirectCanLink
        if (!isPc && !hasDirect() && canDirect()) {
            runOnUiThread { status.value = "Linking with $peerName over Wi-Fi Direct…" }
            val until = System.currentTimeMillis() + DIRECT_WAIT_MS
            while (!hasDirect() && canDirect() && System.currentTimeMillis() < until) {
                if (closing || gen != generation) return
                Thread.sleep(250)
            }
            if (!hasDirect()) Log.w(TAG, "no Wi-Fi Direct link with $peerName, streaming over Wi-Fi")
        }
        val addresses = BesCoreClient.peerAddresses(this, peer)
        if (addresses.isEmpty()) return end("$peerName isn't on the same Wi-Fi or connected over Wi-Fi Direct")
        var socket: Socket? = null
        for (a in addresses) {
            val target = InetSocketAddress(a, port)
            socket = runCatching { Socket().apply { connect(target, 5000) } }
                .onFailure { Log.w(TAG, "connect to $a failed", it) }.getOrNull()
            if (socket != null) break
        }
        if (socket == null) return end("Couldn't connect to $peerName")
        if (gen != generation) { socket.close(); return }
        StreamOutbox.tune(socket)
        val s = ScreenStream(socket, crypto)
        stream = s
        sentSize = 0L
        try {
            s.write(ScreenStream.HELLO, JSONObject().put("session", sessionId).toString().toByteArray())
            runOnUiThread { status.value = "Waiting for $peerName…" }
            while (!closing && gen == generation) {
                val f = s.read()
                when (f.type) {
                    ScreenStream.CONFIG -> {
                        val j = JSONObject(String(f.body))
                        val c = Config(j.getInt("w"), j.getInt("h"), j.optBoolean("control"), j.optBoolean("resizable"))
                        val old = streamConfig
                        streamConfig = c
                        if (old != null && (old.w != c.w || old.h != c.h)) lastHeaders = null
                        runOnUiThread {
                            config.value = c
                            if (old == null) sendResize(force = true)
                        }
                        startDecoder(c)
                    }
                    ScreenStream.VIDEO -> feed(f.body)
                    ScreenStream.AUDIO -> audioQueue.offer(f.body)
                    ScreenStream.END -> break
                }
            }
        } catch (e: Exception) {
            if (!closing && gen == generation) Log.w(TAG, "connection lost", e)
        }
        if (closing || gen != generation) return
        if (cast) {
            window.decorView.postDelayed({ if (gen == generation) ended("$peerName stopped") }, SWITCH_GRACE_MS)
        } else {
            end("$peerName stopped")
        }
    }

    private fun ended(message: String) {
        if (closing) return
        Log.w(TAG, "closing: $message")
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        if (config.value == null) { if (cast) AppCast.viewerFailed(message) else ScreenMirror.viewerFailed(message) }
        finish()
    }

    private fun close(tellPeer: Boolean) {
        if (closing) return
        closing = true
        ui.removeCallbacksAndMessages(null)
        val s = stream
        out.execute {
            if (tellPeer) runCatching { s?.write(ScreenStream.END, ByteArray(0)) }
            s?.close()
        }
        out.shutdown()
        stopDecoder()
        if (cast) AppCast.stopViewing(this, AppCast.Session(sessionId, peer, peerName, "", title ?: ""))
        else ScreenMirror.stopViewing(this, ScreenMirror.Session(sessionId, peer, peerName))
    }
}
