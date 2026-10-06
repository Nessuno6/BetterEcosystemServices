package com.deangelis.notificationsync

import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.Executors
import kotlin.math.ceil

/**
 * A live HLS stream of the second screen, for a Chromecast: it can only play video it fetches over
 * HTTP itself. The H.264 the helper already encodes is cut into one-second MPEG-TS segments (a key
 * frame starts each one) and served from this device on the local network, under a random path so
 * only whoever was given the address can watch. Nothing is re-encoded.
 */
class HlsServer : VideoSink {
    companion object {
        private const val TAG = "Hls"
        /** A new segment starts at the first key frame after this long. */
        private const val SEGMENT_US = 1_000_000L
        /** Segments the playlist lists; the player starts a few from the end. */
        private const val PLAYLIST_SIZE = 5
        private const val KEEP = 10
    }

    private class Segment(val seq: Int, val data: ByteArray, val seconds: Double)

    private val token = ByteArray(12).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private val server = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(0)) }
    private val pool = Executors.newCachedThreadPool()
    @Volatile private var closed = false

    private val segments = ArrayDeque<Segment>()
    private var nextSeq = 0
    private var current: ByteArrayOutputStream? = null
    private var currentStartUs = 0L
    private var baseUs = -1L
    private var headers: ByteArray? = null
    private val ts = TsMuxer()

    val port get() = server.localPort

    /** The playlist's address as seen from [local], this device's address on the receiver's network. */
    fun url(local: InetAddress) = "http://${local.hostAddress}:$port/$token/live.m3u8"

    init {
        Thread({
            while (!closed) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                pool.execute { serve(s) }
            }
        }, "hls-accept").start()
    }

    // ------------------------------------------------------------------ segmenting

    override fun config(w: Int, h: Int) {
        // New picture size: the old headers don't apply; the next key frame brings new ones.
        synchronized(this) { headers = null }
    }

    override fun video(flags: Int, body: ByteArray) {
        val config = flags and 1 != 0
        val key = flags and 2 != 0
        val pts = java.nio.ByteBuffer.wrap(body, 1, 8).long
        val data = body.copyOfRange(9, body.size)
        synchronized(this) {
            if (config) { headers = data; return }
            if (current == null && !key) return
            if (baseUs < 0) baseUs = pts
            if (key && current != null && pts - currentStartUs >= SEGMENT_US) finishSegment(pts)
            val out = current ?: ByteArrayOutputStream(512 * 1024).also {
                current = it
                currentStartUs = pts
                ts.writeTables(it)
            }
            // Each frame starts with an access unit delimiter; a key frame carries the stream headers.
            val au = ByteArrayOutputStream(data.size + 64)
            au.write(byteArrayOf(0, 0, 0, 1, 9, 0xF0.toByte()))
            if (key && !hasSps(data)) headers?.let { au.write(it) }
            au.write(data)
            ts.writeVideo(out, au.toByteArray(), (pts - baseUs) * 9 / 100 + 90_000, key)
        }
    }

    private fun finishSegment(nextStartUs: Long) {
        val out = current ?: return
        segments.addLast(Segment(nextSeq++, out.toByteArray(), (nextStartUs - currentStartUs) / 1e6))
        while (segments.size > KEEP) segments.removeFirst()
        current = null
    }

    /** Whether Annex B [data] already has a sequence parameter set (NAL type 7). */
    private fun hasSps(data: ByteArray): Boolean {
        var i = 0
        while (i + 4 < data.size && i < 256) {
            if (data[i] == 0.toByte() && data[i + 1] == 0.toByte() && data[i + 2] == 1.toByte() && (data[i + 3].toInt() and 0x1F) == 7) return true
            i++
        }
        return false
    }

    private fun playlist(): String = synchronized(this) {
        val list = segments.toList().takeLast(PLAYLIST_SIZE)
        val target = ceil(list.maxOfOrNull { it.seconds } ?: 1.0).toInt().coerceAtLeast(1)
        buildString {
            append("#EXTM3U\n#EXT-X-VERSION:3\n")
            append("#EXT-X-TARGETDURATION:$target\n")
            append("#EXT-X-MEDIA-SEQUENCE:${list.firstOrNull()?.seq ?: 0}\n")
            for (s in list) append("#EXTINF:%.3f,\ns%d.ts\n".format(java.util.Locale.ROOT, s.seconds, s.seq))
        }
    }

    /** Segments listed so far, so the receiver isn't told to play before there's anything to play. */
    fun ready(): Boolean = synchronized(this) { segments.size >= 2 }

    // ------------------------------------------------------------------ HTTP

    private fun serve(s: Socket) = runCatching {
        s.use { sock ->
            sock.soTimeout = 10_000
            val input = sock.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val request = input.readLine() ?: return@use
            while (true) { val line = input.readLine() ?: break; if (line.isEmpty()) break }
            val parts = request.split(' ')
            val method = parts.getOrNull(0) ?: ""
            val path = parts.getOrNull(1)?.substringBefore('?') ?: ""
            val out = sock.getOutputStream()
            val prefix = "/$token/"
            if (!path.startsWith(prefix)) return@use respond(out, 404, "text/plain", "not found".toByteArray(), method)
            val name = path.removePrefix(prefix)
            when {
                name == "live.m3u8" -> respond(out, 200, "application/vnd.apple.mpegurl", playlist().toByteArray(), method)
                name.startsWith("s") && name.endsWith(".ts") -> {
                    val seq = name.removePrefix("s").removeSuffix(".ts").toIntOrNull()
                    val seg = synchronized(this) { segments.firstOrNull { it.seq == seq } }
                    if (seg == null) respond(out, 404, "text/plain", "gone".toByteArray(), method)
                    else respond(out, 200, "video/mp2t", seg.data, method)
                }
                else -> respond(out, 404, "text/plain", "not found".toByteArray(), method)
            }
        }
    }.onFailure { if (!closed) Log.d(TAG, "request: $it") }

    private fun respond(out: OutputStream, code: Int, type: String, body: ByteArray, method: String) {
        val status = if (code == 200) "OK" else "Not Found"
        val head = "HTTP/1.1 $code $status\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n" +
            // The Chromecast's player fetches with XHR from its own origin.
            "Access-Control-Allow-Origin: *\r\nAccess-Control-Allow-Headers: *\r\n" +
            "Cache-Control: no-cache\r\nConnection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.ISO_8859_1))
        if (method != "HEAD" && method != "OPTIONS") out.write(body)
        out.flush()
    }

    override fun close() {
        closed = true
        runCatching { server.close() }
        pool.shutdownNow()
    }
}

/** Packs H.264 into an MPEG transport stream: one program, one video stream, as HLS expects. */
private class TsMuxer {
    companion object {
        private const val PMT_PID = 0x1000
        private const val VIDEO_PID = 0x100
    }

    private val counters = HashMap<Int, Int>()

    private fun nextCounter(pid: Int): Int {
        val c = counters[pid] ?: 0
        counters[pid] = (c + 1) and 0x0F
        return c
    }

    /** PAT and PMT, at the start of every segment so each can be played on its own. */
    fun writeTables(out: OutputStream) {
        val pat = byteArrayOf(0x00, 0xB0.toByte(), 0x0D, 0x00, 0x01, 0xC1.toByte(), 0x00, 0x00,
            0x00, 0x01, (0xE0 or (PMT_PID shr 8)).toByte(), (PMT_PID and 0xFF).toByte())
        writeSection(out, 0, pat)
        val pmt = byteArrayOf(0x02, 0xB0.toByte(), 0x12, 0x00, 0x01, 0xC1.toByte(), 0x00, 0x00,
            (0xE0 or (VIDEO_PID shr 8)).toByte(), (VIDEO_PID and 0xFF).toByte(), 0xF0.toByte(), 0x00,
            0x1B, (0xE0 or (VIDEO_PID shr 8)).toByte(), (VIDEO_PID and 0xFF).toByte(), 0xF0.toByte(), 0x00)
        writeSection(out, PMT_PID, pmt)
    }

    private fun writeSection(out: OutputStream, pid: Int, section: ByteArray) {
        val crc = crc32(section)
        val p = ByteArray(188) { 0xFF.toByte() }
        p[0] = 0x47; p[1] = (0x40 or (pid shr 8)).toByte(); p[2] = (pid and 0xFF).toByte()
        p[3] = (0x10 or nextCounter(pid)).toByte()
        p[4] = 0 // pointer field
        System.arraycopy(section, 0, p, 5, section.size)
        val at = 5 + section.size
        p[at] = (crc ushr 24).toByte(); p[at + 1] = (crc ushr 16).toByte(); p[at + 2] = (crc ushr 8).toByte(); p[at + 3] = crc.toByte()
        out.write(p)
    }

    /** One access unit as a PES packet, split into transport packets; [pts] in 90 kHz units. */
    fun writeVideo(out: OutputStream, au: ByteArray, pts: Long, key: Boolean) {
        val pes = ByteArray(14 + au.size)
        pes[0] = 0; pes[1] = 0; pes[2] = 1; pes[3] = 0xE0.toByte()
        pes[4] = 0; pes[5] = 0 // unbounded length, allowed for video
        pes[6] = 0x80.toByte(); pes[7] = 0x80.toByte(); pes[8] = 5
        pes[9] = (0x21 or ((pts shr 29).toInt() and 0x0E)).toByte()
        pes[10] = (pts shr 22).toByte()
        pes[11] = (0x01 or ((pts shr 14).toInt() and 0xFE)).toByte()
        pes[12] = (pts shr 7).toByte()
        pes[13] = (0x01 or ((pts shl 1).toInt() and 0xFE)).toByte()
        System.arraycopy(au, 0, pes, 14, au.size)

        var pos = 0
        var first = true
        val pcr = pts - 9000 // the clock runs a little ahead of the frame it carries
        while (pos < pes.size) {
            val p = ByteArray(188)
            p[0] = 0x47
            p[1] = ((if (first) 0x40 else 0) or (VIDEO_PID shr 8)).toByte()
            p[2] = (VIDEO_PID and 0xFF).toByte()
            // Adaptation field: the clock (and "you can start here" on key frames) on the first packet.
            val af = ByteArrayOutputStream()
            if (first) {
                af.write(if (key) 0x50 else 0x10)
                af.write((pcr shr 25).toInt()); af.write((pcr shr 17).toInt()); af.write((pcr shr 9).toInt())
                af.write((pcr shr 1).toInt()); af.write((((pcr and 1).toInt()) shl 7) or 0x7E); af.write(0)
            }
            var afBytes = af.toByteArray()
            var afTotal = if (first) 1 + afBytes.size else 0
            val left = pes.size - pos
            if (left < 184 - afTotal) {
                // The last packet: pad it out with stuffing in the adaptation field.
                val need = 184 - afTotal - left
                if (afTotal == 0) {
                    afBytes = if (need == 1) ByteArray(0) else ByteArray(need - 1).also { it[0] = 0; it.fill(0xFF.toByte(), 1) }
                    afTotal = need
                } else {
                    afBytes += ByteArray(need) { 0xFF.toByte() }
                    afTotal += need
                }
            }
            val counter = nextCounter(VIDEO_PID)
            var at = 4
            if (afTotal > 0) {
                p[3] = (0x30 or counter).toByte()
                p[at++] = (afTotal - 1).toByte()
                System.arraycopy(afBytes, 0, p, at, afBytes.size); at += afBytes.size
            } else {
                p[3] = (0x10 or counter).toByte()
            }
            val n = 188 - at
            System.arraycopy(pes, pos, p, at, n)
            pos += n
            first = false
            out.write(p)
        }
    }

    private fun crc32(data: ByteArray): Int {
        var crc = -1
        for (b in data) {
            crc = crc xor ((b.toInt() and 0xFF) shl 24)
            repeat(8) { crc = if (crc and 0x80000000.toInt() != 0) (crc shl 1) xor 0x04C11DB7 else crc shl 1 }
        }
        return crc
    }
}
