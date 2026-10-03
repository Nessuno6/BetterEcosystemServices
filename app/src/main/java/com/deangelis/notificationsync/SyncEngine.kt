package com.deangelis.notificationsync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Finds the paired device on the local network via mDNS (NsdManager) and exchanges
 * encrypted JSON messages with it over short-lived TCP connections.
 *
 * Wire format: [int32 length][12-byte nonce + AES-GCM ciphertext of a UTF-8 JSON object].
 */
object SyncEngine {
    private const val TAG = "SyncEngine"
    private const val SERVICE_TYPE = "_notifsync._tcp"
    private const val MAX_FRAME = 2 * 1024 * 1024
    private const val MAX_CLOCK_SKEW_MS = 10 * 60 * 1000L

    data class Peer(
        val id: String,
        val name: String,
        val host: InetAddress,
        val port: Int,
        val lastSeen: Long,
    )

    data class Status(
        val running: Boolean = false,
        val paired: Boolean = false,
        val port: Int = 0,
        val peer: Peer? = null,
        val lastEvent: String? = null,
        val lastError: String? = null,
    )

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status

    /** Which apps the paired device has installed / is sending. */
    data class PeerApps(
        val name: String? = null,
        val installed: Set<String> = emptySet(),
        val allowed: Set<String> = emptySet(),
        val pending: Map<String, Boolean> = emptyMap(),
    )

    private val _peerApps = MutableStateFlow(PeerApps())
    val peerApps: StateFlow<PeerApps> = _peerApps

    /** Bumped when the peer changes our whitelist, so open screens re-read it. */
    private val _localAllowedVersion = MutableStateFlow(0)
    val localAllowedVersion: StateFlow<Int> = _localAllowedVersion

    private lateinit var app: Context
    private val io = Executors.newCachedThreadPool()
    private val sender = Executors.newSingleThreadExecutor()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var crypto: Crypto? = null
    private var server: ServerSocket? = null
    private var nsd: NsdManager? = null
    private var registration: NsdManager.RegistrationListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private val resolving = mutableMapOf<String, NsdManager.ServiceInfoCallback>()
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val seenMessageIds = object : LinkedHashMap<String, Unit>(256, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?) = size > 500
    }

    private val myId get() = SyncPrefs.deviceId(app)
    private val myServiceName get() = "ns-${crypto!!.groupId}-${myId.take(8)}"

    @Synchronized
    fun start(context: Context) {
        app = context.applicationContext
        if (_status.value.running) return
        loadPeerApps()
        val secret = SyncPrefs.secret(app)
        if (secret == null) {
            _status.value = Status(paired = false)
            return
        }
        crypto = Crypto(secret)
        try {
            val ss = ServerSocket(0)
            server = ss
            _status.value = Status(running = true, paired = true, port = ss.localPort, lastEvent = "Searching for paired device…")
            io.execute { acceptLoop(ss) }
            nsd = app.getSystemService(NsdManager::class.java)
            register(ss.localPort)
            startDiscovery()
            watchNetwork()
        } catch (e: Exception) {
            Log.e(TAG, "start failed", e)
            _status.update { it.copy(lastError = "Could not start: ${e.message}") }
        }
    }

    @Synchronized
    fun stop() {
        networkCallback?.let {
            runCatching { app.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) }
        }
        networkCallback = null
        stopDiscovery()
        registration?.let { runCatching { nsd?.unregisterService(it) } }
        registration = null
        runCatching { server?.close() }
        server = null
        crypto = null
        _status.value = Status(paired = SyncPrefs.secret(app) != null)
    }

    @Synchronized
    fun restart(context: Context) {
        app = context.applicationContext
        if (SyncPrefs.secret(app) == null) SyncPrefs.clearPeer(app)
        stop()
        start(context)
    }

    // ---------------------------------------------------------------- sending

    /**
     * Queues [payload] (which must contain "t") for delivery to the peer, if one is known.
     * [onResult] (on a background thread) says whether it was handed over.
     */
    fun send(payload: JSONObject, onResult: ((Boolean) -> Unit)? = null) {
        sender.execute {
            val c = crypto
            val peer = _status.value.peer
            if (c == null || peer == null) {
                onResult?.invoke(false)
                return@execute
            }
            payload.put("from", myId)
                .put("name", SyncPrefs.deviceName(app))
                .put("port", _status.value.port)
                .put("ts", System.currentTimeMillis())
                .put("id", UUID.randomUUID().toString())
            val frame = c.seal(payload.toString().toByteArray())
            try {
                Socket().use { s ->
                    s.connect(InetSocketAddress(peer.host, peer.port), 5000)
                    s.soTimeout = 10000
                    DataOutputStream(s.getOutputStream()).apply {
                        writeInt(frame.size)
                        write(frame)
                        flush()
                    }
                }
                _status.update { it.copy(lastError = null) }
                onResult?.invoke(true)
            } catch (e: Exception) {
                Log.w(TAG, "send ${payload.optString("t")} failed", e)
                _status.update { it.copy(lastError = "Can't reach ${peer.name}: ${e.message}") }
                onResult?.invoke(false)
            }
        }
    }

    /** Like [send], but if the peer isn't known yet (e.g. we were just started) waits up to [timeoutMs] for it. */
    fun sendWhenConnected(payload: JSONObject, timeoutMs: Long = 15_000, onResult: (Boolean) -> Unit) {
        scope.launch {
            val found = withTimeoutOrNull(timeoutMs) { status.first { it.peer != null } } != null
            if (found) send(payload, onResult) else onResult(false)
        }
    }

    fun sendTest() = send(JSONObject().put("t", "test"))

    /** Re-send the full set after settings change so the peer adds/removes mirrors to match. */
    fun resync() = io.execute {
        sendSnapshot()
        sendApps()
    }

    /**
     * Ask the peer to turn syncing of [pkg] on/off over there. Kept in a persistent queue
     * until the peer confirms (via its next "apps" message), so it survives the peer being offline.
     */
    fun requestRemoteAllow(pkg: String, on: Boolean) {
        val pending = SyncPrefs.pendingRemote(app) + (pkg to on)
        SyncPrefs.setPendingRemote(app, pending)
        _peerApps.update { it.copy(pending = pending) }
        send(JSONObject().put("t", "allow").put("pkg", pkg).put("on", on))
    }

    private fun flushPending() {
        SyncPrefs.pendingRemote(app).forEach { (pkg, on) ->
            send(JSONObject().put("t", "allow").put("pkg", pkg).put("on", on))
        }
    }

    private fun sendApps() {
        send(
            JSONObject().put("t", "apps")
                .put("installed", JSONArray(SyncPrefs.launcherPackages(app).toList()))
                .put("allowed", JSONArray(SyncPrefs.allowed(app).toList()))
        )
    }

    private fun loadPeerApps() {
        _peerApps.value = PeerApps(
            name = SyncPrefs.peerName(app),
            installed = SyncPrefs.peerInstalled(app),
            allowed = SyncPrefs.peerAllowed(app),
            pending = SyncPrefs.pendingRemote(app),
        )
    }

    private fun onPeerApps(name: String, msg: JSONObject) {
        fun set(key: String) = msg.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: emptySet()
        val installed = set("installed")
        val allowed = set("allowed")
        SyncPrefs.setPeerName(app, name)
        SyncPrefs.setPeerApps(app, installed, allowed)
        // Drop queued requests the peer has now applied.
        val pending = SyncPrefs.pendingRemote(app).filterNot { (pkg, on) -> (pkg in allowed) == on || pkg !in installed }
        SyncPrefs.setPendingRemote(app, pending)
        _peerApps.value = PeerApps(name, installed, allowed, pending)
    }

    private fun onRemoteAllow(msg: JSONObject) {
        val pkg = msg.optString("pkg").ifEmpty { return }
        SyncPrefs.setAllowed(app, pkg, msg.optBoolean("on"))
        _localAllowedVersion.update { it + 1 }
        resync() // pushes current notifications for that app + confirms via "apps"
    }

    private fun sendHello(reply: Boolean) = send(JSONObject().put("t", "hello").put("reply", reply))

    private fun sendSnapshot() {
        val items = MirrorListenerService.instance?.snapshot() ?: return
        send(JSONObject().put("t", "sync").put("items", JSONArray(items)))
    }

    // -------------------------------------------------------------- receiving

    private fun acceptLoop(ss: ServerSocket) {
        while (!ss.isClosed) {
            val s = try { ss.accept() } catch (_: Exception) { break }
            io.execute { handleConnection(s) }
        }
    }

    private fun handleConnection(s: Socket) {
        s.use {
            s.soTimeout = 15000
            val input = DataInputStream(s.getInputStream())
            while (true) {
                val len = try { input.readInt() } catch (_: EOFException) { return } catch (_: Exception) { return }
                if (len <= 0 || len > MAX_FRAME) return
                val buf = ByteArray(len)
                try { input.readFully(buf) } catch (_: Exception) { return }
                val plain = crypto?.open(buf) ?: run {
                    Log.w(TAG, "Dropped frame from ${s.inetAddress}: bad key")
                    return
                }
                val msg = runCatching { JSONObject(String(plain)) }.getOrNull() ?: return
                onMessage(msg, s.inetAddress)
            }
        }
    }

    private fun onMessage(msg: JSONObject, from: InetAddress) {
        val senderId = msg.optString("from")
        if (senderId.isEmpty() || senderId == myId) return
        if (abs(System.currentTimeMillis() - msg.optLong("ts")) > MAX_CLOCK_SKEW_MS) {
            Log.w(TAG, "Dropped stale/replayed message")
            return
        }
        synchronized(seenMessageIds) {
            val id = msg.optString("id")
            if (id in seenMessageIds) return
            seenMessageIds[id] = Unit
        }

        val peerName = msg.optString("name", "Peer")
        _status.update {
            it.copy(
                peer = Peer(senderId, peerName, from, msg.optInt("port"), System.currentTimeMillis()),
                lastEvent = "Connected to $peerName",
                lastError = null,
            )
        }

        when (msg.optString("t")) {
            "hello" -> {
                if (!msg.optBoolean("reply")) sendHello(reply = true)
                sendSnapshot()
                sendApps()
                flushPending()
            }
            "apps" -> onPeerApps(peerName, msg)
            "allow" -> onRemoteAllow(msg)
            "post" -> Mirror.post(app, msg, silent = false)
            "remove" -> Mirror.cancel(app, msg.optString("key"))
            "detach" -> Mirror.detach(app, msg.optString("key"))
            "sync" -> Mirror.replaceAll(app, (msg.optJSONArray("items") ?: JSONArray()).also { items ->
                // Items inside a snapshot don't carry the sender's name like single posts do.
                for (i in 0 until items.length()) items.optJSONObject(i)?.put("name", peerName)
            })
            "dismiss" -> MirrorListenerService.instance?.dismissOriginal(msg.optString("key"))
            "test" -> Mirror.postTest(app, peerName)
            "reply" -> onReply(msg)
            "media" -> MirrorListenerService.instance?.mediaCommand(msg.optString("key"), msg.optString("cmd"), msg.optLong("pos"))
            "replied" -> if (!msg.optBoolean("ok")) {
                Mirror.showReply(app, msg.optString("key"), msg.optString("text"), failed = true)
            }
        }
    }

    /** The peer's user replied to one of our chats from their mirror: send it through the real app here. */
    private fun onReply(msg: JSONObject) {
        val key = msg.optString("key")
        val text = msg.optString("text")
        val ok = key.isNotEmpty() && text.isNotBlank() &&
            MirrorListenerService.instance?.reply(key, text) == true
        send(JSONObject().put("t", "replied").put("key", key).put("text", text).put("ok", ok))
    }

    // ------------------------------------------------------------- discovery

    private fun register(port: Int) {
        val info = NsdServiceInfo().apply {
            serviceName = myServiceName
            serviceType = SERVICE_TYPE
            setPort(port)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) {
                Log.i(TAG, "Advertising ${i.serviceName}")
            }
            override fun onRegistrationFailed(i: NsdServiceInfo, code: Int) {
                _status.update { it.copy(lastError = "mDNS registration failed ($code)") }
            }
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, code: Int) {}
        }
        registration = listener
        nsd!!.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    @Synchronized
    private fun startDiscovery() {
        val group = "ns-${crypto?.groupId ?: return}-"
        val self = myServiceName
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, code: Int) {
                _status.update { it.copy(lastError = "mDNS discovery failed ($code)") }
            }
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
            override fun onServiceLost(info: NsdServiceInfo) {
                // Forget it so that a re-announcement (e.g. after the peer restarts) gets resolved again.
                synchronized(this@SyncEngine) {
                    resolving.remove(info.serviceName)?.let { runCatching { nsd?.unregisterServiceInfoCallback(it) } }
                }
            }
            override fun onServiceFound(info: NsdServiceInfo) {
                // The system may append " (2)" etc. on name conflicts, so match on prefix.
                val name = info.serviceName
                if (name.startsWith(group) && !name.startsWith(self)) resolve(info)
            }
        }
        discovery = listener
        nsd?.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    @Synchronized
    private fun stopDiscovery() {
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
                synchronized(this@SyncEngine) { resolving.remove(info.serviceName) }
            }
            override fun onServiceUpdated(si: NsdServiceInfo) {
                val host = si.hostAddresses.firstOrNull { it is Inet4Address }
                    ?: si.hostAddresses.firstOrNull() ?: return
                onPeerAddress(si.serviceName, host, si.port)
            }
            override fun onServiceLost() {}
            override fun onServiceInfoCallbackUnregistered() {}
        }
        resolving[info.serviceName] = cb
        nsd?.registerServiceInfoCallback(info, io, cb)
    }

    private fun onPeerAddress(serviceName: String, host: InetAddress, port: Int) {
        val prev = _status.value.peer
        if (prev != null && prev.host == host && prev.port == port) return
        _status.update {
            it.copy(
                peer = Peer(prev?.id ?: "", prev?.name ?: serviceName, host, port, prev?.lastSeen ?: 0L),
                lastEvent = "Found paired device at ${host.hostAddress}",
            )
        }
        sendHello(reply = false)
    }

    /** Re-run discovery whenever the device joins a (new) network. */
    private fun watchNetwork() {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val cb = object : ConnectivityManager.NetworkCallback() {
            private var first = true
            override fun onAvailable(network: Network) {
                if (first) { first = false; return }
                io.execute {
                    synchronized(this@SyncEngine) {
                        if (!_status.value.running) return@execute
                        stopDiscovery()
                        startDiscovery()
                    }
                }
            }
            override fun onLost(network: Network) {
                _status.update { it.copy(peer = null, lastEvent = "Network lost") }
            }
        }
        networkCallback = cb
        cm.registerDefaultNetworkCallback(cb)
    }
}
