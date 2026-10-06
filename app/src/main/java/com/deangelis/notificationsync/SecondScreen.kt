package com.deangelis.notificationsync

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.util.Log
import android.view.Surface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer

/**
 * Second screen, part of App casting: like Samsung's Second Screen or DeX, this device gets a whole
 * second desktop ([Desktop]) where any of its apps opens in a window, shown on a bigger screen while
 * this device's own screen stays free. The bigger screen can be:
 * - one of your devices, through app casting's viewer ([AppCastService], touch works there);
 * - a Miracast receiver ([Miracast]) or a Chromecast ([Chromecast], a live video with a few
 *   seconds' delay), driven by [SecondScreenService]; this device is the remote
 *   ([SecondScreenRemoteActivity]).
 * Needs root or Shizuku, like app casting.
 */
object SecondScreen {
    sealed class Output(val name: String) {
        class Device(val id: String, name: String) : Output(name)
        class Miracast(val address: String, name: String) : Output(name)
        class Chromecast(val device: com.deangelis.notificationsync.Chromecast.Device) : Output(device.name)
    }

    /** A second screen shown here by [SecondScreenService]: on a Miracast receiver or a Chromecast. */
    data class Local(val output: Output, val connected: Boolean, val status: String)

    private val _local = MutableStateFlow<Local?>(null)
    val local: StateFlow<Local?> = _local

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    /** Shows a second screen on [output]. */
    fun start(ctx: Context, output: Output) {
        _error.value = null
        when (output) {
            is Output.Device -> AppCast.cast(ctx, output.id, output.name, CastServer.DESKTOP, "Second screen")
            else -> {
                _local.value = Local(output, connected = false, status = "Connecting to ${output.name}…")
                SecondScreenService.start(ctx, output)
            }
        }
    }

    fun stop(ctx: Context) {
        if (AppCast.casting.value?.pkg == CastServer.DESKTOP) AppCast.stopCasting(ctx)
        SecondScreenService.stop(ctx)
    }

    /** Whether a cast session is this device's second screen on another of your devices. */
    fun isDesktop(s: AppCast.Session?) = s?.pkg == CastServer.DESKTOP

    internal fun localChanged(l: Local?) { _local.value = l }

    internal fun failed(message: String) {
        _error.value = message
        _local.value = null
    }
}

/** Something the second screen's video goes to: a Miracast display, a Chromecast stream, the remote. */
interface VideoSink {
    /** The picture is now [w]×[h]; key frames with new headers follow. */
    fun config(w: Int, h: Int)
    /** [body] is [flags:1][pts µs:8][H.264], flags 1 = stream headers, 2 = key frame. */
    fun video(flags: Int, body: ByteArray)
    fun close()
}

/**
 * Decodes the second screen's video onto a [Surface] on this device: the Miracast display's
 * picture, and the remote's preview. [askKeyFrame] is called when a key frame is needed to go on.
 */
class SurfaceDecoder(private val surface: Surface, private val askKeyFrame: () -> Unit) : VideoSink {
    private val lock = Any()
    private var codec: MediaCodec? = null
    private var headers: ByteArray? = null
    @Volatile private var needKey = true
    @Volatile private var closed = false

    init {
        Thread(::render, "surface-decoder").apply { isDaemon = true }.start()
    }

    override fun config(w: Int, h: Int) = synchronized(lock) {
        stop()
        headers = null
        codec = runCatching {
            MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
                configure(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                    setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                    setInteger(MediaFormat.KEY_PRIORITY, 0)
                }, surface, null, 0)
                start()
            }
        }.onFailure { Log.e("SurfaceDecoder", "decoder", it) }.getOrNull()
        needKey = true
        askKeyFrame()
    }

    override fun video(flags: Int, body: ByteArray) {
        val config = flags and 1 != 0
        val key = flags and 2 != 0
        synchronized(lock) {
            val d = codec ?: return
            if (config) headers = body
            else {
                if (needKey && !key) return
                if (key) needKey = false
            }
            val index = runCatching { d.dequeueInputBuffer(20_000) }.getOrDefault(-1)
            if (index < 0) {
                if (!config) { needKey = true; askKeyFrame() }
                return
            }
            val buf = d.getInputBuffer(index) ?: return
            buf.clear()
            buf.put(body, 9, body.size - 9)
            val pts = ByteBuffer.wrap(body, 1, 8).long
            runCatching { d.queueInputBuffer(index, 0, body.size - 9, pts, if (config) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0) }
        }
    }

    private fun render() {
        val info = MediaCodec.BufferInfo()
        while (!closed) {
            val d = synchronized(lock) { codec }
            if (d == null) { Thread.sleep(20); continue }
            val index = runCatching { d.dequeueOutputBuffer(info, 20_000) }.getOrDefault(-1)
            if (index >= 0) runCatching { d.releaseOutputBuffer(index, true) }
        }
    }

    private fun stop() {
        codec?.let { runCatching { it.stop() }; runCatching { it.release() } }
        codec = null
    }

    override fun close() {
        closed = true
        synchronized(lock) { stop() }
    }
}
