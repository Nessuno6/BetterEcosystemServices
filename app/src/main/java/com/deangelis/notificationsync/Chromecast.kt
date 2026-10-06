package com.deangelis.notificationsync

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.cert.X509Certificate
import java.util.concurrent.Executors
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Chromecasts (and TVs with Google Cast built in) on the network, as a second screen's output.
 * Found over mDNS; [Session] talks the Cast protocol to one and has Google's Default Media Receiver
 * play the second screen's live stream ([HlsServer]). No Google Cast SDK or app registration needed.
 */
object Chromecast {
    private const val TAG = "Chromecast"
    private const val SERVICE = "_googlecast._tcp"

    data class Device(val id: String, val name: String, val host: InetAddress, val port: Int, val model: String)

    private val _devices = MutableStateFlow<List<Device>>(emptyList())
    val devices: StateFlow<List<Device>> = _devices

    private val io = Executors.newSingleThreadExecutor()
    private var nsd: NsdManager? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private val resolving = HashMap<String, NsdManager.ServiceInfoCallback>()

    /** Looks for Chromecasts while a screen that lists them is open. */
    @Synchronized
    fun startDiscovery(ctx: Context) {
        if (discovery != null) return
        val m = ctx.applicationContext.getSystemService(NsdManager::class.java)
        nsd = m
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, code: Int) { Log.w(TAG, "discovery failed ($code)") }
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
            override fun onServiceFound(info: NsdServiceInfo) = resolve(info)
            override fun onServiceLost(info: NsdServiceInfo) {
                synchronized(this@Chromecast) {
                    resolving.remove(info.serviceName)?.let { runCatching { nsd?.unregisterServiceInfoCallback(it) } }
                }
                _devices.value = _devices.value.filterNot { it.id == info.serviceName }
            }
        }
        discovery = listener
        runCatching { m.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, listener) }.onFailure { Log.w(TAG, "discover", it) }
    }

    @Synchronized
    fun stopDiscovery() {
        discovery?.let { runCatching { nsd?.stopServiceDiscovery(it) } }
        discovery = null
        resolving.values.forEach { runCatching { nsd?.unregisterServiceInfoCallback(it) } }
        resolving.clear()
    }

    @Synchronized
    private fun resolve(info: NsdServiceInfo) {
        if (info.serviceName in resolving) return
        val cb = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(code: Int) {
                synchronized(this@Chromecast) { resolving.remove(info.serviceName) }
            }
            override fun onServiceUpdated(si: NsdServiceInfo) {
                val host = si.hostAddresses.firstOrNull { it is Inet4Address } ?: si.hostAddresses.firstOrNull() ?: return
                fun txt(k: String) = si.attributes[k]?.let { String(it) }
                val d = Device(si.serviceName, txt("fn") ?: si.serviceName.substringBeforeLast('-'), host, si.port, txt("md") ?: "Chromecast")
                _devices.value = (_devices.value.filterNot { it.id == d.id } + d).sortedBy { it.name.lowercase() }
            }
            override fun onServiceLost() {}
            override fun onServiceInfoCallbackUnregistered() {}
        }
        resolving[info.serviceName] = cb
        runCatching { nsd?.registerServiceInfoCallback(info, io, cb) }
    }

    /**
     * This device's address on the network [remote] is on, the one the Chromecast should fetch the
     * stream from (a UDP "connection" sends nothing, it only picks the route).
     */
    fun localAddressFor(remote: InetAddress): InetAddress? = runCatching {
        java.net.DatagramSocket().use { it.connect(remote, 9); it.localAddress }
    }.getOrNull()

    /**
     * One Cast connection: launches the Default Media Receiver on [device] and plays a live stream.
     * [onEnded] runs if the Chromecast stops it (someone else casts, or it's stopped from the TV).
     */
    class Session(private val device: Device, private val onEnded: (String) -> Unit) {
        private companion object {
            const val DEFAULT_RECEIVER = "CC1AD845"
            const val NS_CONNECTION = "urn:x-cast:com.google.cast.tp.connection"
            const val NS_HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
            const val NS_RECEIVER = "urn:x-cast:com.google.cast.receiver"
            const val NS_MEDIA = "urn:x-cast:com.google.cast.media"
            const val SENDER = "sender-bes"
            const val RECEIVER = "receiver-0"
        }

        private lateinit var socket: SSLSocket
        private lateinit var out: DataOutputStream
        @Volatile private var closed = false
        @Volatile private var transportId: String? = null
        @Volatile private var sessionId: String? = null
        private var requestId = 1
        private val launched = Object()

        /** Connects, launches the receiver and plays [url]. Blocks; false if it couldn't. */
        fun play(url: String, title: String): Boolean = runCatching {
            // A Chromecast's certificate is its own, signed by Google for its senders' checks; the
            // stream it fetches is sealed by the random address, not by this connection.
            val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            })
            val tls = SSLContext.getInstance("TLS").apply { init(null, trustAll, null) }
            socket = (tls.socketFactory.createSocket() as SSLSocket).apply {
                connect(InetSocketAddress(device.host, device.port), 5000)
                soTimeout = 0
                startHandshake()
            }
            out = DataOutputStream(socket.outputStream)
            Thread(::readLoop, "cast-read").apply { isDaemon = true }.start()
            Thread(::heartbeat, "cast-heartbeat").apply { isDaemon = true }.start()

            send(RECEIVER, NS_CONNECTION, JSONObject().put("type", "CONNECT"))
            send(RECEIVER, NS_RECEIVER, JSONObject().put("type", "LAUNCH").put("appId", DEFAULT_RECEIVER).put("requestId", requestId++))
            synchronized(launched) { if (transportId == null) launched.wait(15_000) }
            val transport = transportId ?: throw IllegalStateException("receiver didn't start")
            send(transport, NS_CONNECTION, JSONObject().put("type", "CONNECT"))
            val media = JSONObject()
                .put("contentId", url).put("contentUrl", url)
                .put("streamType", "LIVE")
                .put("contentType", "application/x-mpegurl")
                .put("hlsSegmentFormat", "ts")
                .put("hlsVideoSegmentFormat", "mpeg2_ts")
                .put("metadata", JSONObject().put("metadataType", 0).put("title", title))
            send(transport, NS_MEDIA, JSONObject().put("type", "LOAD").put("requestId", requestId++)
                .put("sessionId", sessionId).put("media", media).put("autoplay", true))
            Log.i(TAG, "playing on ${device.name}")
            true
        }.onFailure { Log.w(TAG, "couldn't cast to ${device.name}", it); close() }.getOrDefault(false)

        /** Stops the receiver on the Chromecast and disconnects. */
        fun stop() {
            if (closed) return
            runCatching {
                sessionId?.let { send(RECEIVER, NS_RECEIVER, JSONObject().put("type", "STOP").put("sessionId", it).put("requestId", requestId++)) }
            }
            close()
        }

        private fun close() {
            closed = true
            synchronized(launched) { launched.notifyAll() }
            runCatching { socket.close() }
        }

        private fun heartbeat() {
            while (!closed) {
                runCatching { Thread.sleep(5000) }
                if (!closed) runCatching { send(RECEIVER, NS_HEARTBEAT, JSONObject().put("type", "PING")) }
            }
        }

        private fun readLoop() {
            val input = DataInputStream(socket.inputStream)
            try {
                while (!closed) {
                    val len = input.readInt()
                    if (len <= 0 || len > 1 shl 20) break
                    val bytes = ByteArray(len); input.readFully(bytes)
                    val (ns, payload) = decode(bytes) ?: continue
                    val j = runCatching { JSONObject(payload) }.getOrNull() ?: continue
                    when (j.optString("type")) {
                        "PING" -> send(RECEIVER, NS_HEARTBEAT, JSONObject().put("type", "PONG"))
                        "RECEIVER_STATUS" -> onReceiverStatus(j)
                        "LOAD_FAILED", "LOAD_CANCELLED", "INVALID_REQUEST" -> {
                            Log.w(TAG, "$ns: $payload")
                            ended("${device.name} couldn't play the second screen")
                        }
                        "CLOSE" -> ended("${device.name} stopped")
                    }
                }
            } catch (e: Exception) {
                if (!closed) Log.w(TAG, "connection lost", e)
            }
            ended("Lost the connection to ${device.name}")
        }

        private fun onReceiverStatus(j: JSONObject) {
            val apps = j.optJSONObject("status")?.optJSONArray("applications")
            val ours = apps?.let { a -> (0 until a.length()).map { a.getJSONObject(it) }.firstOrNull { it.optString("appId") == DEFAULT_RECEIVER } }
            if (ours != null) {
                synchronized(launched) {
                    transportId = ours.optString("transportId")
                    sessionId = ours.optString("sessionId")
                    launched.notifyAll()
                }
            } else if (transportId != null) {
                // Our receiver is gone: something else was cast, or it was stopped on the TV.
                ended("${device.name} is showing something else")
            }
        }

        private fun ended(why: String) {
            if (closed) return
            close()
            onEnded(why)
        }

        private fun send(destination: String, namespace: String, payload: JSONObject) {
            val msg = encode(SENDER, destination, namespace, payload.toString())
            synchronized(out) { out.writeInt(msg.size); out.write(msg); out.flush() }
        }

        // CastMessage protobuf, by hand: 1 protocol_version, 2 source_id, 3 destination_id,
        // 4 namespace, 5 payload_type (0 = string), 6 payload_utf8.
        private fun encode(source: String, destination: String, namespace: String, payload: String): ByteArray {
            val b = ByteArrayOutputStream()
            fun varint(v: Int) { var x = v; while (x and 0x7F.inv() != 0) { b.write((x and 0x7F) or 0x80); x = x ushr 7 }; b.write(x) }
            fun field(tag: Int, s: String) { val bytes = s.toByteArray(); b.write(tag); varint(bytes.size); b.write(bytes) }
            b.write(0x08); b.write(0)
            field(0x12, source); field(0x1A, destination); field(0x22, namespace)
            b.write(0x28); b.write(0)
            field(0x32, payload)
            return b.toByteArray()
        }

        /** Namespace and string payload of a CastMessage; null for binary ones. */
        private fun decode(bytes: ByteArray): Pair<String, String>? {
            var i = 0
            var ns = ""
            var payload: String? = null
            fun varint(): Long { var r = 0L; var shift = 0; while (true) { val x = bytes[i++].toInt() and 0xFF; r = r or ((x and 0x7F).toLong() shl shift); if (x < 0x80) return r; shift += 7 } }
            while (i < bytes.size) {
                val key = varint().toInt()
                when (key and 7) {
                    0 -> varint()
                    2 -> {
                        val len = varint().toInt()
                        val s = String(bytes, i, len)
                        i += len
                        when (key ushr 3) { 4 -> ns = s; 6 -> payload = s }
                    }
                    else -> return null
                }
            }
            return payload?.let { ns to it }
        }
    }
}
