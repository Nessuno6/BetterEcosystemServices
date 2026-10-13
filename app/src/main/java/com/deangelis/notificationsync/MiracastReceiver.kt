package com.deangelis.notificationsync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.IBinder
import android.util.Log
import android.view.Surface
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Second screen, the receiving side: this device becomes a wireless display (Miracast) that a
 * Windows PC (Win+K, or Settings → Display → Connect to a wireless display), an Android phone or
 * anything else with Miracast can show its screen on, extended or duplicated, the way a Galaxy
 * tablet's Second Screen does, without Samsung's. Needs root or Shizuku: only system apps may
 * announce a wireless display ([WfdSinkTool]).
 *
 * How a session goes: the source finds this device over Wi-Fi Direct and connects; this device then
 * opens the source's RTSP control connection (port 7236) and answers the Wi-Fi Display handshake
 * ([RtspSink]); the source streams MPEG-TS over RTP/UDP ([TsDemuxer]): H.264 video and AAC audio,
 * decoded here and shown full screen ([ReceiverActivity]).
 */
object MiracastReceiver {
    sealed class State {
        data object Off : State()
        data object Starting : State()
        /** Discoverable, waiting for a source to connect. */
        data class Waiting(val name: String) : State()
        data class Connecting(val source: String) : State()
        data class Showing(val source: String, val width: Int, val height: Int) : State()
    }

    internal val _state = MutableStateFlow<State>(State.Off)
    val state: StateFlow<State> = _state

    internal val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    /**
     * The receiver only accepts connections while the Second screen page is open: it starts when the
     * page shows and stops when it goes, except that a session already under way carries on (its
     * picture covers the page) and the receiver stops when that ends.
     */
    @Volatile var pageVisible = false
        private set

    fun pageShown(ctx: Context) {
        pageVisible = true
        if (_state.value is State.Off && Privileged.enabled(ctx)) start(ctx)
    }

    fun pageHidden(ctx: Context) {
        pageVisible = false
        val s = _state.value
        if (s !is State.Showing && s !is State.Connecting) stop(ctx)
    }

    fun start(ctx: Context) {
        _error.value = null
        ContextCompat.startForegroundService(ctx, Intent(ctx, ReceiverService::class.java))
    }

    fun stop(ctx: Context) {
        ReceiverService.running?.finish() ?: ctx.stopService(Intent(ctx, ReceiverService::class.java))
    }

    /** Ends the current session (the PC stops projecting) but stays discoverable. */
    fun disconnect() = ReceiverService.running?.endSession("Disconnected")

    // The picture goes to whichever surface the full-screen viewer has.
    @Volatile internal var surface: Surface? = null
    internal fun surfaceReady(s: Surface?) {
        surface = s
        ReceiverService.running?.surfaceChanged()
    }
}

/** Runs the Miracast receiver while it's on: the privileged Wi-Fi Direct helper and each session. */
class ReceiverService : Service() {
    companion object {
        private const val TAG = "MiracastRx"
        private const val CHANNEL = "miracast_receiver"
        private const val NOTIFICATION_ID = 0x5c4ee8
        @Volatile var running: ReceiverService? = null
    }

    private var helper: Process? = null
    private var helperIn: OutputStream? = null
    @Volatile private var finished = false
    @Volatile private var session: RtspSink? = null
    private var name = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, notification("Starting…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (running != null) return START_NOT_STICKY
        running = this
        finished = false
        MiracastReceiver._state.value = MiracastReceiver.State.Starting
        Thread(::run, "miracast-rx").start()
        return START_NOT_STICKY
    }

    private fun fail(message: String) {
        Log.w(TAG, message)
        MiracastReceiver._error.value = message
        finish()
    }

    private fun run() {
        if (!Privileged.enabled(this)) return fail("Needs root or Shizuku")
        // A device is in one Wi-Fi Direct group at a time: our own links between devices step aside,
        // on the other devices too (a phone hosting one couldn't start DeX here without asking).
        WifiDirect.lend(true)
        holdPeers(true)
        name = SyncPrefs.deviceName(this)
        val cmd = "CLASSPATH=${applicationInfo.sourceDir} app_process / com.deangelis.notificationsync.WfdSinkTool '${name.replace("'", "")}'"
        val p = Privileged.process(this, cmd) ?: return fail("Needs root or Shizuku")
        helper = p
        helperIn = p.outputStream
        Thread { runCatching { p.errorStream.bufferedReader().forEachLine { Log.i(TAG, "helper| $it") } } }.apply { isDaemon = true }.start()
        try {
            p.inputStream.bufferedReader().forEachLine { line ->
                val j = runCatching { JSONObject(line) }.getOrNull() ?: return@forEachLine
                onHelperEvent(j)
            }
        } catch (_: Exception) {
        }
        if (!finished) fail("The receiver stopped")
    }

    private fun onHelperEvent(j: JSONObject) {
        when (j.optString("event")) {
            "ready" -> waiting()
            "error" -> Log.w(TAG, "helper: ${j.optString("message")}")
            "connected" -> {
                // Our own link between your devices isn't a Miracast source.
                if (j.optString("network").startsWith("DIRECT-NS-")) return
                if (session != null) return
                val source = when {
                    !j.optBoolean("groupOwner") -> j.optString("ownerAddress")
                    else -> j.optJSONArray("clientIps")?.optString(0)
                }
                if (!source.isNullOrEmpty()) return startSession(source)
                // We host the group (a phone usually joins): find which address it was given.
                findSource(j.optString("ownerAddress"))
            }
            "disconnected" -> session?.let { endSession("The source disconnected") }
        }
    }

    private fun holdPeers(on: Boolean) {
        for (p in SyncEngine.peers.value.values.filter { it.active }) {
            SyncEngine.sendTo(p.id, JSONObject().put("t", "p2pHold").put("on", on))
        }
    }

    @Volatile private var searching = false

    /**
     * We host the group, so the source got an address from us that the neighbour table may not list
     * yet. A tiny UDP packet to every address on the group's network makes the kernel look each one
     * up; the helper then sees the source in the table and reports it. (Probing the source's control
     * port instead would look to it like a display that connected and left.)
     */
    private fun findSource(ownAddress: String) {
        if (searching || session != null || ownAddress.isEmpty()) return
        searching = true
        Thread({
            try {
                val prefix = ownAddress.substringBeforeLast('.') + "."
                DatagramSocket().use { sock ->
                    repeat(3) {
                        if (session != null || finished) return@Thread
                        for (i in 2..254) {
                            val ip = "$prefix$i"
                            if (ip != ownAddress) runCatching { sock.send(DatagramPacket(ByteArray(1), 1, InetAddress.getByName(ip), 9)) }
                        }
                        Thread.sleep(2000)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "looking for the source", e)
            } finally {
                searching = false
            }
        }, "miracast-find").start()
    }

    private fun waiting() {
        if (finished) return
        MiracastReceiver._state.value = MiracastReceiver.State.Waiting(name)
        updateNotification("Ready: on your PC press Win+K and choose $name")
    }

    private fun startSession(sourceIp: String) {
        Log.i(TAG, "source at $sourceIp")
        MiracastReceiver._state.value = MiracastReceiver.State.Connecting(sourceIp)
        updateNotification("Connecting…")
        val s = RtspSink(InetAddress.getByName(sourceIp), name, ReceiverConfig.mode(this), SyncPrefs.receiverScale(this), object : RtspSink.Listener {
            override fun playing(source: String, width: Int, height: Int) {
                MiracastReceiver._state.value = MiracastReceiver.State.Showing(source, width, height)
                updateNotification("Showing $source")
                openViewer()
            }
            override fun ended(why: String) { if (session != null) endSession(why) }
        })
        session = s
        Thread({ s.run() }, "miracast-rtsp").start()
    }

    fun endSession(why: String) {
        val s = session ?: return
        session = null
        Log.i(TAG, "session ended: $why")
        s.close()
        ReceiverActivity.closeAll()
        // Nobody's on the Second screen page any more: stop accepting connections.
        if (!finished && !MiracastReceiver.pageVisible) return finish()
        if (!finished) {
            waiting()
            // Stay discoverable for the next time.
            runCatching { helperIn?.write("listen\n".toByteArray()); helperIn?.flush() }
        }
    }

    fun surfaceChanged() = session?.surfaceChanged()

    fun touch(type: Int, points: List<Triple<Int, Float, Float>>) = session?.touch(type, points)

    private fun openViewer() {
        // Always full screen (windowing mode 1), even where pop-up windows are the default.
        val cmd = "am start --user current --windowingMode 1 -n $packageName/${ReceiverActivity::class.java.name}"
        Thread {
            if (!Privileged.run(this, cmd)) {
                runCatching { startActivity(Intent(this, ReceiverActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
        }.start()
    }

    fun finish() {
        synchronized(this) { if (finished) return; finished = true }
        session?.let { session = null; it.close() }
        ReceiverActivity.closeAll()
        runCatching { helperIn?.write("quit\n".toByteArray()); helperIn?.flush(); helperIn?.close() }
        helper?.let { p -> Thread { runCatching { Thread.sleep(1000) }; p.destroy() }.apply { isDaemon = true }.start() }
        WifiDirect.lend(false)
        holdPeers(false)
        MiracastReceiver._state.value = MiracastReceiver.State.Off
        running = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        finish()
        super.onDestroy()
    }

    private fun updateNotification(text: String) =
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text))

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Second screen", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while this device can be used as a wireless display"
            })
        }
        val stop = PendingIntent.getBroadcast(this, 0, Intent(this, StopReceiverReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_second_screen)
            .setContentTitle("Second screen")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Turn off", stop).build())
            .build()
    }
}

/** The "Turn off" button on the receiver's notification. */
class StopReceiverReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) = MiracastReceiver.stop(c)
}

// ====================================================================== RTSP (Wi-Fi Display)

/**
 * The sink's side of the Wi-Fi Display control protocol (RTSP on the source's port 7236): the
 * source asks what this display supports (M3), says what it'll send (M4), triggers SETUP (M5); this
 * side then sets up (M6) and plays (M7) and the stream flows over RTP until either side tears down.
 */
class RtspSink(
    private val source: InetAddress,
    private val name: String,
    private val mode: ReceiverConfig.Mode,
    private val scale: Int,
    private val listener: Listener,
) {
    interface Listener {
        fun playing(source: String, width: Int, height: Int)
        fun ended(why: String)
    }

    private companion object {
        const val TAG = "MiracastRtsp"
        const val CONTROL_PORT = 7236
        const val RTP_PORT = 19000
        const val AUDIO_CODECS = "AAC 00000001 00, LPCM 00000002 00"
        /** Touches here go back to the source (UIBC), so the PC can be used from this screen. */
        const val UIBC = "input_category_list=GENERIC, HIDC;generic_cap_list=Mouse, SingleTouch, MultiTouch;hidc_cap_list=MultiTouch/USB;port=none"

        val CEA = listOf(640 to 480, 720 to 480, 720 to 480, 720 to 576, 720 to 576, 1280 to 720, 1280 to 720, 1920 to 1080,
            1920 to 1080, 1920 to 1080, 1280 to 720, 1280 to 720, 1920 to 1080, 1920 to 1080, 1920 to 1080, 1280 to 720, 1920 to 1080)
        val VESA = listOf(800 to 600, 800 to 600, 1024 to 768, 1024 to 768, 1152 to 864, 1152 to 864, 1280 to 768, 1280 to 768,
            1280 to 800, 1280 to 800, 1360 to 768, 1360 to 768, 1366 to 768, 1366 to 768, 1280 to 1024, 1280 to 1024,
            1400 to 1050, 1400 to 1050, 1440 to 900, 1440 to 900, 1600 to 900, 1600 to 900, 1600 to 1200, 1600 to 1200,
            1680 to 1024, 1680 to 1024, 1680 to 1050, 1680 to 1050, 1920 to 1200, 1920 to 1200,
            2560 to 1440, 2560 to 1440, 2560 to 1600, 2560 to 1600)
        val HH = listOf(800 to 480, 854 to 480, 864 to 480, 640 to 360, 960 to 540, 848 to 480)
    }

    private lateinit var socket: Socket
    private lateinit var input: InputStream
    private lateinit var output: OutputStream
    @Volatile private var closed = false
    private var cseq = 1
    /** What our own requests were, by CSeq, to know which response is which. */
    private val pending = HashMap<Int, String>()
    private var presentationUrl: String? = null
    private var sessionId: String? = null
    private var width = mode.width
    private var height = mode.height
    private var audio = "AAC"
    /** The source is Windows (it asks about microsoft_* parameters). */
    private var windows = false
    private var sourceName = "your PC"

    private var rtp: DatagramSocket? = null
    private var demuxer: TsDemuxer? = null
    private var video: VideoDecoder? = null
    private var audioOut: AudioDecoder? = null

    fun run() {
        try {
            rtp = DatagramSocket(null).apply { reuseAddress = true; receiveBufferSize = 4 shl 20; bind(InetSocketAddress(RTP_PORT)) }
            // The source opens its control port once Wi-Fi Direct is up; give it a moment.
            val until = System.currentTimeMillis() + 15_000
            var s: Socket? = null
            while (s == null && !closed && System.currentTimeMillis() < until) {
                s = runCatching { Socket().apply { connect(InetSocketAddress(source, CONTROL_PORT), 2000) } }.getOrNull()
                if (s == null) Thread.sleep(500)
            }
            socket = s ?: throw IllegalStateException("couldn't reach the source")
            socket.tcpNoDelay = true
            input = BufferedInputStream(socket.getInputStream())
            output = socket.getOutputStream()
            Log.i(TAG, "control connection to $source")
            while (!closed) {
                val m = readMessage() ?: break
                if (m.startLine.startsWith("RTSP/")) onResponse(m) else onRequest(m)
            }
        } catch (e: Exception) {
            if (!closed) Log.w(TAG, "session", e)
        }
        if (!closed) listener.ended("The connection ended")
    }

    private class Message(val startLine: String, val headers: Map<String, String>, val body: String) {
        val cseq get() = headers["cseq"]?.trim()?.toIntOrNull() ?: 0
    }

    private fun readLine(): String? {
        val b = ByteArrayOutputStream()
        while (true) {
            val c = input.read()
            if (c < 0) return if (b.size() == 0) null else b.toString(Charsets.UTF_8.name())
            if (c == '\n'.code) return b.toString(Charsets.UTF_8.name()).trimEnd('\r')
            b.write(c)
        }
    }

    private fun readMessage(): Message? {
        var start: String
        do { start = readLine() ?: return null } while (start.isBlank())
        val headers = HashMap<String, String>()
        while (true) {
            val l = readLine() ?: return null
            if (l.isEmpty()) break
            val i = l.indexOf(':')
            if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
        }
        val len = headers["content-length"]?.toIntOrNull() ?: 0
        val body = ByteArray(len)
        var read = 0
        while (read < len) { val n = input.read(body, read, len - read); if (n < 0) break; read += n }
        val m = Message(start, headers, String(body))
        Log.d(TAG, "<- $start ${if (len > 0) "\n" + m.body.trim() else ""}")
        return m
    }

    private fun send(text: String) {
        Log.d(TAG, "-> ${text.substringBefore("\r\n")}")
        synchronized(output) { output.write(text.toByteArray()); output.flush() }
    }

    private fun reply(m: Message, extraHeaders: String = "", body: String = "") {
        val b = StringBuilder("RTSP/1.0 200 OK\r\nCSeq: ${m.cseq}\r\n").append(extraHeaders)
        if (body.isNotEmpty()) b.append("Content-Type: text/parameters\r\nContent-Length: ${body.toByteArray().size}\r\n")
        b.append("\r\n").append(body)
        send(b.toString())
    }

    private fun request(method: String, url: String, headers: String = "", body: String = "") {
        val n = cseq++
        pending[n] = method
        val b = StringBuilder("$method $url RTSP/1.0\r\nCSeq: $n\r\n").append(headers)
        if (body.isNotEmpty()) b.append("Content-Type: text/parameters\r\nContent-Length: ${body.toByteArray().size}\r\n")
        b.append("\r\n").append(body)
        send(b.toString())
    }

    private fun onRequest(m: Message) {
        val method = m.startLine.substringBefore(' ')
        when (method) {
            "OPTIONS" -> {
                reply(m, "Public: org.wfa.wfd1.0, GET_PARAMETER, SET_PARAMETER\r\n")
                request("OPTIONS", "*", "Require: org.wfa.wfd1.0\r\n")
            }
            "GET_PARAMETER" -> {
                val asked = m.body.lines().map { it.trim() }.filter { it.isNotEmpty() }
                if (asked.isEmpty()) return reply(m) // keep-alive
                // Windows asks about its own extensions.
                if (asked.any { it.startsWith("microsoft_") }) windows = true
                reply(m, body = asked.joinToString("") { "$it: ${valueOf(it)}\r\n" })
            }
            "SET_PARAMETER" -> {
                val params = m.body.lines().mapNotNull { l ->
                    val i = l.indexOf(':'); if (i > 0) l.substring(0, i).trim() to l.substring(i + 1).trim() else null
                }.toMap()
                reply(m)
                // R2 sources answer in wfd2_video_formats (needed above 1920×1200); its table columns line up with R1's.
                (params["wfd2_video_formats"] ?: params["wfd_video_formats"])?.let(::chooseVideo)
                params["wfd_audio_codecs"]?.let { audio = it.substringBefore(' ').trim() }
                params["wfd_presentation_URL"]?.let { presentationUrl = it.substringBefore(' ').trim() }
                params["intel_friendly_name"]?.let { sourceName = it }
                params["wfd_uibc_capability"]?.let { c -> Regex("""port=(\d+)""").find(c)?.let { uibcPort = it.groupValues[1].toInt() } }
                params["wfd_uibc_setting"]?.let { uibcEnabled = it.trim().startsWith("enable"); if (uibcEnabled && playing) connectUibc() }
                when (params["wfd_trigger_method"]?.trim()) {
                    "SETUP" -> setup()
                    "PLAY" -> sessionId?.let { request("PLAY", url(), "Session: $it\r\n") }
                    "PAUSE" -> sessionId?.let { request("PAUSE", url(), "Session: $it\r\n") }
                    "TEARDOWN" -> {
                        sessionId?.let { request("TEARDOWN", url(), "Session: $it\r\n") }
                        closed = true
                        listener.ended("$sourceName stopped projecting")
                    }
                }
            }
            else -> send("RTSP/1.0 501 Not Implemented\r\nCSeq: ${m.cseq}\r\n\r\n")
        }
    }

    private fun url() = presentationUrl ?: "rtsp://${source.hostAddress}/wfd1.0/streamid=0"

    private fun setup() {
        request("SETUP", url(), "Transport: RTP/AVP/UDP;unicast;client_port=$RTP_PORT\r\n")
    }

    private fun onResponse(m: Message) {
        val ok = m.startLine.contains(" 200")
        when (pending.remove(m.cseq)) {
            "SETUP" -> {
                if (!ok) { listener.ended("The source refused to set up"); closed = true; return }
                sessionId = m.headers["session"]?.substringBefore(';')?.trim()
                startStream()
                request("PLAY", url(), "Session: $sessionId\r\n")
            }
            "PLAY" -> if (ok) {
                playing = true
                listener.playing(sourceName, width, height)
                if (uibcEnabled) connectUibc()
            }
        }
    }

    /** This display's answer to each parameter the source asks about. */
    private fun valueOf(param: String): String = when (param) {
        "wfd_video_formats" -> ReceiverConfig.videoFormats(mode, windows)
        "wfd2_video_formats" -> ReceiverConfig.video2Formats(mode)
        "wfd_audio_codecs" -> AUDIO_CODECS
        "wfd_client_rtp_ports" -> "RTP/AVP/UDP;unicast $RTP_PORT 0 mode=play"
        "wfd_content_protection" -> "none"
        "wfd_display_edid" -> ReceiverConfig.edid(mode, scale)
        "wfd_coupled_sink" -> "none"
        "wfd_uibc_capability" -> UIBC
        "wfd_standby_resume_capability" -> "none"
        "wfd_3d_video_formats" -> "none"
        "wfd_connector_type" -> "07"
        "wfd_idr_request_capability" -> "1"
        // Samsung DeX asks a display these before starting a desktop on it ("yes" is what it checks for).
        "wfd_sec_dex_support", "wfd_sec_dex_mouse_support" -> "yes"
        "wfd_sec_tv_ble_mac" -> ""
        "intel_friendly_name" -> name
        "intel_sink_manufacturer_name" -> "Better Ecosystem Services"
        "intel_sink_model_name" -> android.os.Build.MODEL
        "intel_sink_version" -> BuildConfigVersion.name
        "intel_sink_device_URL" -> "none"
        else -> "none"
    }

    /** The source's chosen format: one bit set in one of the CEA / VESA / HH tables. */
    private fun chooseVideo(v: String) {
        val f = v.split(' ').filter { it.isNotEmpty() }
        if (f.size < 7) return
        fun pick(hex: String, table: List<Pair<Int, Int>>): Pair<Int, Int>? {
            val bits = hex.toLongOrNull(16) ?: return null
            if (bits == 0L) return null
            val i = java.lang.Long.numberOfTrailingZeros(bits)
            return table.getOrNull(i)
        }
        val size = pick(f[4], CEA) ?: pick(f[5], VESA) ?: pick(f[6], HH) ?: return
        width = size.first; height = size.second
        Log.i(TAG, "source sends ${width}x$height")
    }

    // ------------------------------------------------------------------ input back to the source (UIBC)

    @Volatile private var playing = false
    @Volatile private var uibcPort = 0
    @Volatile private var uibcEnabled = false
    @Volatile private var uibc: Socket? = null

    private fun connectUibc() {
        if (uibc != null || uibcPort == 0 || closed) return
        Thread({
            uibc = runCatching { Socket().apply { connect(InetSocketAddress(source, uibcPort), 3000); tcpNoDelay = true } }
                .onFailure { Log.w(TAG, "UIBC connect", it) }.getOrNull()
            if (uibc != null) Log.i(TAG, "input channel open on port $uibcPort")
        }, "miracast-uibc").start()
    }

    /**
     * A touch on the picture, sent as a UIBC generic input event: [type] 0 = down, 1 = up, 2 = move,
     * [points] (pointer id, x, y) with x and y from 0 to 1 across the picture.
     */
    fun touch(type: Int, points: List<Triple<Int, Float, Float>>) {
        val s = uibc ?: return
        if (!uibcEnabled || points.isEmpty()) return
        val describe = ByteArrayOutputStream()
        describe.write(points.size)
        for ((id, x, y) in points) {
            val px = (x.coerceIn(0f, 1f) * (width - 1)).toInt()
            val py = (y.coerceIn(0f, 1f) * (height - 1)).toInt()
            describe.write(id and 0xFF); describe.write(px shr 8); describe.write(px); describe.write(py shr 8); describe.write(py)
        }
        val d = describe.toByteArray()
        val total = 4 + 3 + d.size
        val packet = ByteArrayOutputStream(total)
        // Header: version 0, no timestamp, input category 0 (generic), then the whole packet's length.
        packet.write(0); packet.write(0); packet.write(total shr 8); packet.write(total)
        packet.write(type); packet.write(d.size shr 8); packet.write(d.size); packet.write(d)
        runCatching { synchronized(s) { s.getOutputStream().write(packet.toByteArray()); s.getOutputStream().flush() } }
            .onFailure { uibc = null }
    }

    // ------------------------------------------------------------------ stream

    private fun startStream() {
        val v = VideoDecoder(width, height) { requestIdr() }
        val a = AudioDecoder(lpcm = audio.startsWith("LPCM"))
        video = v; audioOut = a
        val d = TsDemuxer(v::onAccessUnit, a::onPes)
        demuxer = d
        v.surfaceChanged()
        val sock = rtp ?: return
        Thread({
            val buf = ByteArray(65536)
            val packet = DatagramPacket(buf, buf.size)
            var lastSeq = -1
            while (!closed) {
                try { sock.receive(packet) } catch (e: Exception) { break }
                val len = packet.length
                if (len < 12 || (buf[0].toInt() and 0xC0) != 0x80) continue
                val seq = ((buf[2].toInt() and 0xFF) shl 8) or (buf[3].toInt() and 0xFF)
                // A lost packet breaks the picture until the next key frame: ask for one now.
                if (lastSeq >= 0 && seq != ((lastSeq + 1) and 0xFFFF)) v.lost()
                lastSeq = seq
                val cc = buf[0].toInt() and 0x0F
                var off = 12 + cc * 4
                if (buf[0].toInt() and 0x10 != 0 && len >= off + 4) {
                    off += 4 + (((buf[off + 2].toInt() and 0xFF) shl 8) or (buf[off + 3].toInt() and 0xFF)) * 4
                }
                var p = off
                while (p + 188 <= len) { d.packet(buf, p); p += 188 }
            }
        }, "miracast-rtp").start()
    }

    private var lastIdr = 0L

    private fun requestIdr() {
        val now = System.currentTimeMillis()
        if (now - lastIdr < 500 || sessionId == null || closed) return
        lastIdr = now
        Thread { runCatching { request("SET_PARAMETER", url(), "Session: $sessionId\r\n", "wfd_idr_request\r\n") } }.start()
    }

    fun surfaceChanged() = video?.surfaceChanged()

    fun close() {
        if (closed && demuxer == null && rtp == null) return
        val wasOpen = !closed
        closed = true
        if (wasOpen) runCatching { sessionId?.let { request("TEARDOWN", url(), "Session: $it\r\n") } }
        runCatching { rtp?.close() }
        rtp = null
        runCatching { uibc?.close() }
        uibc = null
        demuxer = null
        video?.close(); audioOut?.close()
        runCatching { socket.close() }
    }
}

/** The app's version, for what the receiver tells the source about itself. */
private object BuildConfigVersion {
    val name: String get() = runCatching {
        val c = ReceiverService.running ?: return "1.0"
        c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: "1.0"
    }.getOrDefault("1.0")
}

// ====================================================================== MPEG-TS

/**
 * Splits the source's MPEG transport stream into video access units (H.264, Annex B) and audio
 * PES payloads, using the program tables to find which stream is which.
 */
class TsDemuxer(private val onVideo: (ByteArray, Long) -> Unit, private val onAudio: (ByteArray, Int) -> Unit) {
    private var pmtPid = -1
    private var videoPid = -1
    private var audioPid = -1
    private var audioType = 0
    private val buffers = HashMap<Int, ByteArrayOutputStream>()

    fun packet(b: ByteArray, o: Int) {
        if (b[o] != 0x47.toByte()) return
        val start = b[o + 1].toInt() and 0x40 != 0
        val pid = ((b[o + 1].toInt() and 0x1F) shl 8) or (b[o + 2].toInt() and 0xFF)
        val afc = (b[o + 3].toInt() shr 4) and 3
        var p = o + 4
        if (afc == 2 || afc == 0) return
        if (afc == 3) p += 1 + (b[p].toInt() and 0xFF)
        if (p >= o + 188) return
        val end = o + 188
        when (pid) {
            0 -> if (start) parsePat(b, p + 1 + (b[p].toInt() and 0xFF), end)
            pmtPid -> if (start) parsePmt(b, p + 1 + (b[p].toInt() and 0xFF), end)
            videoPid, audioPid -> {
                if (start) flush(pid)
                val buf = buffers.getOrPut(pid) { ByteArrayOutputStream(256 * 1024) }
                if (start || buf.size() > 0) buf.write(b, p, end - p)
            }
        }
    }

    private fun parsePat(b: ByteArray, p: Int, end: Int) {
        val len = ((b[p + 1].toInt() and 0x0F) shl 8) or (b[p + 2].toInt() and 0xFF)
        var i = p + 8
        val last = minOf(end, p + 3 + len - 4)
        while (i + 4 <= last) {
            val program = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
            val pid = ((b[i + 2].toInt() and 0x1F) shl 8) or (b[i + 3].toInt() and 0xFF)
            if (program != 0) { pmtPid = pid; return }
            i += 4
        }
    }

    private fun parsePmt(b: ByteArray, p: Int, end: Int) {
        val len = ((b[p + 1].toInt() and 0x0F) shl 8) or (b[p + 2].toInt() and 0xFF)
        val infoLen = ((b[p + 10].toInt() and 0x0F) shl 8) or (b[p + 11].toInt() and 0xFF)
        var i = p + 12 + infoLen
        val last = minOf(end, p + 3 + len - 4)
        while (i + 5 <= last) {
            val type = b[i].toInt() and 0xFF
            val pid = ((b[i + 1].toInt() and 0x1F) shl 8) or (b[i + 2].toInt() and 0xFF)
            val esLen = ((b[i + 3].toInt() and 0x0F) shl 8) or (b[i + 4].toInt() and 0xFF)
            when (type) {
                0x1B -> videoPid = pid
                0x0F, 0x11, 0x83, 0x80 -> { audioPid = pid; audioType = type }
            }
            i += 5 + esLen
        }
    }

    /** A complete PES packet for [pid]: strip its header and hand on the payload. */
    private fun flush(pid: Int) {
        val buf = buffers[pid] ?: return
        val pes = buf.toByteArray()
        buf.reset()
        if (pes.size < 9 || pes[0] != 0.toByte() || pes[1] != 0.toByte() || pes[2] != 1.toByte()) return
        val headerLen = pes[8].toInt() and 0xFF
        val flags = pes[7].toInt() and 0xFF
        var pts = 0L
        if (flags and 0x80 != 0 && pes.size >= 14) {
            pts = ((pes[9].toLong() and 0x0E) shl 29) or ((pes[10].toLong() and 0xFF) shl 22) or
                ((pes[11].toLong() and 0xFE) shl 14) or ((pes[12].toLong() and 0xFF) shl 7) or ((pes[13].toLong() and 0xFE) shr 1)
        }
        val start = 9 + headerLen
        if (start >= pes.size) return
        val payload = pes.copyOfRange(start, pes.size)
        if (pid == videoPid) onVideo(payload, pts * 100 / 9) else onAudio(payload, audioType)
    }
}

// ====================================================================== decoders

/** H.264 onto the viewer's surface, as soon as each frame arrives. */
class VideoDecoder(private val width: Int, private val height: Int, private val askKeyFrame: () -> Unit) {
    private val lock = Object()
    private var codec: MediaCodec? = null
    private var headers: ByteArray? = null
    @Volatile private var needKey = true
    @Volatile private var closed = false

    init { Thread(::render, "miracast-video").apply { isDaemon = true }.start() }

    fun surfaceChanged() = synchronized(lock) {
        codec?.let { runCatching { it.stop() }; runCatching { it.release() } }
        codec = null
        val s = MiracastReceiver.surface ?: return
        codec = runCatching {
            MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
                configure(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                    setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                    setInteger(MediaFormat.KEY_PRIORITY, 0)
                }, s, null, 0)
                start()
            }
        }.onFailure { Log.e("MiracastRx", "video decoder", it) }.getOrNull()
        needKey = true
        askKeyFrame()
    }

    fun lost() { needKey = true; askKeyFrame() }

    private fun nalTypes(au: ByteArray): Set<Int> {
        val types = HashSet<Int>()
        var i = 0
        while (i + 3 < au.size) {
            if (au[i] == 0.toByte() && au[i + 1] == 0.toByte() && au[i + 2] == 1.toByte()) { types += au[i + 3].toInt() and 0x1F; i += 3 } else i++
        }
        return types
    }

    fun onAccessUnit(au: ByteArray, ptsUs: Long) {
        val types = nalTypes(au)
        val key = 5 in types
        if (7 in types) headers = au
        synchronized(lock) {
            val d = codec ?: return
            if (needKey && !key) { askKeyFrame(); return }
            val data = if (key && 7 !in types) (headers ?: byteArrayOf()) + au else au
            val index = runCatching { d.dequeueInputBuffer(20_000) }.getOrDefault(-1)
            if (index < 0) { needKey = true; askKeyFrame(); return }
            needKey = false
            val buf = d.getInputBuffer(index) ?: return
            buf.clear()
            if (data.size > buf.capacity()) { needKey = true; return }
            buf.put(data)
            runCatching { d.queueInputBuffer(index, 0, data.size, ptsUs, 0) }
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

    fun close() {
        closed = true
        synchronized(lock) { codec?.let { runCatching { it.stop() }; runCatching { it.release() } }; codec = null }
    }
}

/** The source's sound: AAC (ADTS) decoded, or LPCM played as is, at 48 kHz stereo. */
class AudioDecoder(private val lpcm: Boolean) {
    private val track: AudioTrack = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
        .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(48_000).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
        .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        .setBufferSizeInBytes(AudioTrack.getMinBufferSize(48_000, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT) * 3)
        .build().also { it.play() }
    private var aac: MediaCodec? = null
    @Volatile private var closed = false

    fun onPes(payload: ByteArray, type: Int) {
        if (closed) return
        if (type == 0x83 || type == 0x80 || lpcm) return playLpcm(payload)
        var i = 0
        while (i + 7 <= payload.size) {
            if (payload[i] != 0xFF.toByte() || (payload[i + 1].toInt() and 0xF0) != 0xF0) { i++; continue }
            val len = ((payload[i + 3].toInt() and 0x03) shl 11) or ((payload[i + 4].toInt() and 0xFF) shl 3) or ((payload[i + 5].toInt() and 0xE0) shr 5)
            if (len < 7 || i + len > payload.size) break
            decodeAac(payload, i, len)
            i += len
        }
    }

    private fun playLpcm(payload: ByteArray) {
        // Wi-Fi Display's LPCM: a 4-byte audio header, then big-endian 16-bit samples.
        val start = if (payload.isNotEmpty() && payload[0] == 0xA0.toByte()) 4 else 0
        val n = (payload.size - start) and 1.inv()
        if (n <= 0) return
        val pcm = ByteArray(n)
        var i = 0
        while (i < n) { pcm[i] = payload[start + i + 1]; pcm[i + 1] = payload[start + i]; i += 2 }
        track.write(pcm, 0, n, AudioTrack.WRITE_NON_BLOCKING)
    }

    private fun decodeAac(b: ByteArray, off: Int, len: Int) {
        val d = aac ?: runCatching {
            MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 48_000, 2).apply {
                    setInteger(MediaFormat.KEY_IS_ADTS, 1)
                }, null, null, 0)
                start()
            }
        }.getOrNull()?.also { aac = it } ?: return
        val index = runCatching { d.dequeueInputBuffer(10_000) }.getOrDefault(-1)
        if (index >= 0) {
            val buf = d.getInputBuffer(index) ?: return
            buf.clear(); buf.put(b, off, len)
            runCatching { d.queueInputBuffer(index, 0, len, 0, 0) }
        }
        val info = MediaCodec.BufferInfo()
        while (true) {
            val out = runCatching { d.dequeueOutputBuffer(info, 0) }.getOrDefault(-1)
            if (out < 0) break
            val ob = d.getOutputBuffer(out)
            if (ob != null && info.size > 0) {
                val pcm = ByteArray(info.size)
                ob.position(info.offset); ob.get(pcm)
                track.write(pcm, 0, pcm.size, AudioTrack.WRITE_NON_BLOCKING)
            }
            d.releaseOutputBuffer(out, false)
        }
    }

    fun close() {
        closed = true
        aac?.let { runCatching { it.stop() }; runCatching { it.release() } }
        runCatching { track.stop() }; track.release()
    }
}
