package com.deangelis.notificationsync

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Bundle
import android.util.Log
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Shows another device's screen, live, with its sound; touches here and the Back / Home / Recents
 * buttons are sent back to control it. Closing this ends the session on both devices.
 */
class ScreenViewerActivity : ComponentActivity() {
    companion object {
        private const val TAG = "ScreenViewer"
        @Volatile private var current: ScreenViewerActivity? = null

        /** Viewer for a screen-mirroring session. */
        fun intent(ctx: Context, s: ScreenMirror.Session, port: Int): Intent =
            intent(ctx, s.id, s.peer, s.peerName, port, cast = false, title = null)

        /** Viewer for either a mirroring session or a cast app ([cast] = true, [title] = the app's name). */
        fun intent(ctx: Context, id: String, peer: String, peerName: String, port: Int, cast: Boolean, title: String?): Intent =
            Intent(ctx, ScreenViewerActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("peer", peer).putExtra("name", peerName).putExtra("session", id)
                .putExtra("port", port).putExtra("cast", cast).putExtra("title", title)

        /** How long a cast viewer waits for the next app after its stream ends (switching apps). */
        private const val SWITCH_GRACE_MS = 4_000L

        /**
         * [peer] switched its cast to another app: if a cast viewer for it is open, it reconnects to
         * the new session in place. Returns false when there's no such viewer.
         */
        fun switchSession(peer: String, session: String, port: Int, title: String?): Boolean {
            val a = current ?: return false
            if (!a.cast || a.peer != peer || a.closing) return false
            a.switchTo(session, port, title)
            return true
        }

        /** The source ended [session]: close the viewer if it's showing it. */
        fun finishSession(session: String) {
            val a = current ?: return
            if (a.sessionId == session) a.runOnUiThread { a.ended("${a.peerName} stopped") }
        }
    }

    private class Config(val w: Int, val h: Int, val control: Boolean)

    private lateinit var sessionId: String
    private lateinit var peer: String
    private lateinit var peerName: String
    private var cast = false
    private var title: String? = null
    private var port = 0
    private val config = mutableStateOf<Config?>(null)
    private val status = mutableStateOf("Connecting…")

    @Volatile private var stream: ScreenStream? = null
    @Volatile private var closing = false
    private val out = Executors.newSingleThreadExecutor()

    private val decoderLock = Any()
    private var decoder: MediaCodec? = null
    @Volatile private var surface: android.view.Surface? = null
    private var audioTrack: AudioTrack? = null
    private val audioQueue = LinkedBlockingQueue<ByteArray>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ScreenMirror.cancelNotices(this)
        sessionId = intent.getStringExtra("session") ?: return finish()
        peer = intent.getStringExtra("peer") ?: return finish()
        peerName = intent.getStringExtra("name") ?: "your device"
        cast = intent.getBooleanExtra("cast", false)
        title = intent.getStringExtra("title")
        port = intent.getIntExtra("port", 0)
        current = this
        if (cast) AppCast.cancelOffer(this)
        if (cast) AppCast.viewerOpened(AppCast.Session(sessionId, peer, peerName, "", title ?: ""))
        else ScreenMirror.viewerOpened(ScreenMirror.Session(sessionId, peer, peerName))
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        setContent { Viewer() }
        Thread(::connect, "viewer-net").start()
        Thread(::render, "viewer-render").start()
        Thread(::playAudio, "viewer-audio").start()
    }

    override fun onDestroy() {
        if (current === this) current = null
        close(tellPeer = true)
        super.onDestroy()
    }

    // ------------------------------------------------------------------ UI

    @Composable
    private fun Viewer() {
        val cfg by config
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            if (cfg == null) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = Color.White)
                    Spacer(Modifier.height(16.dp))
                    Text(status.value, color = Color.White, style = MaterialTheme.typography.bodyLarge)
                }
            }
            val c = cfg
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
            // Controls: the other device's Back / Home / Recents, and close.
            Row(
                Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 12.dp)
                    .clip(CircleShape)
                    .background(Color(0xCC1C1C1E))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (c?.control == true) {
                    // The navigation buttons in One UI's order, then the notification panel and quick settings.
                    ControlButton(R.drawable.ic_recents, "Recent apps") { sendKey(ScreenStream.KEY_RECENTS) }
                    ControlButton(R.drawable.ic_home, "Home") { sendKey(ScreenStream.KEY_HOME) }
                    ControlButton(R.drawable.ic_back, "Back") { sendKey(ScreenStream.KEY_BACK) }
                    Box(Modifier.size(width = 1.dp, height = 24.dp).background(Color(0x55FFFFFF)))
                    ControlButton(R.drawable.ic_bell, "Notifications") { sendKey(ScreenStream.KEY_NOTIFICATIONS) }
                    ControlButton(R.drawable.ic_quick_settings, "Quick settings") { sendKey(ScreenStream.KEY_QUICK_SETTINGS) }
                    Box(Modifier.size(width = 1.dp, height = 24.dp).background(Color(0x55FFFFFF)))
                }
                ControlButton(R.drawable.ic_close, "Stop mirroring") { finish() }
            }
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

    // ------------------------------------------------------------------ surface + decoder

    private val surfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(h: SurfaceHolder) {
            surface = h.surface
            config.value?.let { startDecoder(it) }
        }
        override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, hgt: Int) {}
        override fun surfaceDestroyed(h: SurfaceHolder) {
            surface = null
            stopDecoder()
        }
    }

    /** (Re)starts the decoder for [c] and asks the sharer for fresh headers and a key frame. */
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
            // Nothing decodes until a key frame: skip the in-between frames until one arrives.
            needKeyFrame = true
        }
        // The stream headers may have arrived before this decoder existed: give them to it first.
        lastHeaders?.let { feed(it) }
        val s = stream ?: return
        out.execute { runCatching { s.write(ScreenStream.HELLO, JSONObject().put("session", sessionId).toString().toByteArray()) } }
    }

    private fun stopDecoder() = synchronized(decoderLock) { stopDecoderLocked() }

    private fun stopDecoderLocked() {
        decoder?.let { runCatching { it.stop() }; runCatching { it.release() } }
        decoder = null
    }

    /** The latest stream headers (SPS/PPS), kept for a decoder that starts after they were sent. */
    @Volatile private var lastHeaders: ByteArray? = null

    /** A (re)started decoder can only begin at a key frame. */
    @Volatile private var needKeyFrame = true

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
            if (index < 0) return // behind: skip this frame
            val buf = d.getInputBuffer(index) ?: return
            buf.clear()
            buf.put(body, 9, body.size - 9)
            val codecFlags = if (flags and 1 != 0) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0
            runCatching { d.queueInputBuffer(index, 0, body.size - 9, pts, codecFlags) }
        }
    }

    /** Shows decoded frames as soon as they're out. */
    private fun render() {
        val info = MediaCodec.BufferInfo()
        while (!closing) {
            val d = synchronized(decoderLock) { decoder }
            if (d == null) { Thread.sleep(20); continue }
            val index = runCatching { d.dequeueOutputBuffer(info, 20_000) }.getOrDefault(-1)
            if (index >= 0) runCatching { d.releaseOutputBuffer(index, true) }
        }
    }

    // ------------------------------------------------------------------ audio

    private fun playAudio() {
        while (!closing) {
            val pcm = audioQueue.poll(200, TimeUnit.MILLISECONDS) ?: continue
            // Keep latency low: if sound piled up, skip ahead.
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

    // ------------------------------------------------------------------ network

    /** Bumped when a cast switches to another app, so the old connection's ending doesn't close the viewer. */
    @Volatile private var generation = 0

    /** The other device switched apps: drop the old connection and connect to the new cast, staying open. */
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
        config.value = null
        status.value = "Opening ${newTitle ?: "the app"}…"
        AppCast.viewerOpened(AppCast.Session(sessionId, peer, peerName, "", title ?: ""))
        Thread({ connect(gen) }, "viewer-net").start()
    }

    private fun connect() = connect(generation)

    private fun connect(gen: Int) {
        // Ends the viewer only if this is still the current connection (not one replaced by a switch).
        fun end(message: String) = runOnUiThread { if (gen == generation) ended(message) }
        val crypto = SyncEngine.cryptoOrNull() ?: return end("Not paired")
        val addresses = SyncEngine.localAddresses(peer)
        if (addresses.isEmpty()) return end("$peerName isn't on the same Wi-Fi or connected over Wi-Fi Direct")
        var socket: Socket? = null
        for (a in addresses) {
            val target = InetSocketAddress(a, port) // outside apply: inside it, "port" is the socket's own
            socket = runCatching { Socket().apply { connect(target, 5000) } }
                .onFailure { Log.w(TAG, "connect to $a failed", it) }.getOrNull()
            if (socket != null) break
        }
        if (socket == null) return end("Couldn't connect to $peerName")
        if (gen != generation) { socket.close(); return }
        socket.tcpNoDelay = true
        val s = ScreenStream(socket, crypto)
        stream = s
        try {
            s.write(ScreenStream.HELLO, JSONObject().put("session", sessionId).toString().toByteArray())
            runOnUiThread { status.value = "Waiting for $peerName…" }
            while (!closing && gen == generation) {
                val f = s.read()
                when (f.type) {
                    ScreenStream.CONFIG -> {
                        val j = JSONObject(String(f.body))
                        val c = Config(j.getInt("w"), j.getInt("h"), j.optBoolean("control"))
                        runOnUiThread { config.value = c }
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
            // A cast stream also ends when the other device switches apps; the new cast arrives
            // within moments, so give it a chance before closing.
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
        val s = stream
        out.execute {
            if (tellPeer) runCatching { s?.write(ScreenStream.END, ByteArray(0)) }
            s?.close()
        }
        out.shutdown()
        stopDecoder()
        if (cast) AppCast.stopViewing(AppCast.Session(sessionId, peer, peerName, "", title ?: ""))
        else ScreenMirror.stopViewing(ScreenMirror.Session(sessionId, peer, peerName))
    }
}
