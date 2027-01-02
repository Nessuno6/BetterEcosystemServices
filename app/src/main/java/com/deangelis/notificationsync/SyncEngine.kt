package com.deangelis.notificationsync

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.util.Log
import com.deangelis.bes.plugin.api.BesPluginContract
import com.deangelis.bes.plugin.api.Crypto
import com.deangelis.bes.plugin.api.PeerVia
import com.deangelis.notificationsync.PeerInfo.Companion.strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Pure connection & transport engine for Better Ecosystem Services Core.
 * Handles mDNS LAN discovery, Wi-Fi Direct group management (on behalf of plugins),
 * Firebase Realtime Database internet relay ([CloudSync]), AES-256-GCM framing,
 * peer lifecycle, and Binder dispatch to installed standalone plugins via [PluginBus].
 *
 * Wire format: [int32 length][12-byte nonce + AES-GCM ciphertext of a UTF-8 JSON object].
 */
object SyncEngine {
    private const val TAG = "SyncEngine"
    private const val SERVICE_TYPE = "_notifsync._tcp"
    private const val MAX_FRAME = 2 * 1024 * 1024
    private const val MAX_CLOCK_SKEW_MS = 10 * 60 * 1000L
    private const val ONLINE_WINDOW_MS = 10 * 60 * 1000L
    private const val DISCOVERY_WINDOW_MS = 120_000L
    private val CONTROL = setOf("hello", "apps", "direct", "p2pHold")

    private const val DIRECT_PORT = 47291
    private const val DIRECT_CHECK_DELAY_MS = 8_000L
    private const val LAN_DROP_DIRECT_DELAY_MS = 20_000L
    private const val DIRECT_ASKED_HOLD_MS = 2 * 60_000L
    private const val DIRECT_ASK_FRESH_MS = 30_000L
    private const val LAN_PROBE_MS = 2 * 60_000L
    private const val FALLBACK_ON_MS = 20_000L
    private const val FALLBACK_OFF_MS = 30_000L

    data class Link(
        val host: InetAddress? = null,
        val port: Int = 0,
        val lanSeen: Long = 0,
        val cloudSeen: Long = 0,
        val direct: InetAddress? = null,
        val directPort: Int = 0,
    ) {
        val local get() = host != null || direct != null
    }

    enum class Via { Lan, Direct, Internet, Offline }

    data class Status(
        val running: Boolean = false,
        val paired: Boolean = false,
        val port: Int = 0,
        val links: Map<String, Link> = emptyMap(),
        val lastEvent: String? = null,
        val lastError: String? = null,
        val paused: Boolean = false,
    ) {
        fun via(id: String): Via {
            val l = links[id] ?: return Via.Offline
            return when {
                l.host != null -> Via.Lan
                l.direct != null -> Via.Direct
                System.currentTimeMillis() - l.cloudSeen < ONLINE_WINDOW_MS -> Via.Internet
                else -> Via.Offline
            }
        }
    }

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status

    private val _peers = MutableStateFlow<Map<String, PeerInfo>>(emptyMap())
    val peers: StateFlow<Map<String, PeerInfo>> = _peers

    private lateinit var app: Context
    private val io = Executors.newCachedThreadPool()
    private val sender = Executors.newSingleThreadExecutor()
    private val timeouts = Executors.newSingleThreadScheduledExecutor()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val peersLock = Any()

    @Volatile private var crypto: Crypto? = null
    private var server: ServerSocket? = null
    private var directServer: ServerSocket? = null
    private var directCheck: java.util.concurrent.ScheduledFuture<*>? = null
    private var nsd: NsdManager? = null
    private var registration: NsdManager.RegistrationListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private var discoveryStop: java.util.concurrent.ScheduledFuture<*>? = null
    private val resolving = mutableMapOf<String, NsdManager.ServiceInfoCallback>()
    private val lanAddresses = mutableMapOf<String, Pair<InetAddress, Int>>()
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val seenMessageIds = object : LinkedHashMap<String, Unit>(256, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?) = size > 500
    }

    /** Active plugin Wi-Fi Direct streaming leases: leaseId -> peerId. */
    private val directStreamLeases = ConcurrentHashMap<String, String>()

    /** Plugins currently borrowing the Wi-Fi Direct radio (e.g. Miracast receiver). */
    private val wifiDirectLenders = ConcurrentHashMap.newKeySet<String>()

    private val myId get() = SyncPrefs.deviceId(app)
    private val myServiceName get() = "ns-${crypto!!.groupId}-${myId.take(8)}"

    fun cryptoOrNull(): Crypto? = crypto

    fun localAddresses(id: String): List<InetAddress> =
        _status.value.links[id]?.let { listOfNotNull(it.direct, it.host) } ?: emptyList()

    fun isPc(id: String) = _peers.value[id]?.pc == true

    // ------------------------------------------------------------- lifecycle

    @Synchronized
    fun start(context: Context) {
        app = context.applicationContext
        PluginBus.init(app)
        BesCoreBridgeService.ensureObserver(app)
        if (_status.value.running) return
        _peers.value = SyncPrefs.peers(app)
        val secret = SyncPrefs.secret(app)
        if (secret == null) {
            _status.value = Status(paired = false, paused = SyncPrefs.paused(app))
            return
        }
        if (SyncPrefs.paused(app)) {
            _status.value = Status(paired = true, paused = true)
            return
        }
        val c = Crypto(secret)
        crypto = c
        CloudSync.start(app, c, ::onCloudFrame) { helloViaRelay() }
        try {
            val ss = ServerSocket(0)
            server = ss
            _status.value = Status(running = true, paired = true, port = ss.localPort, lastEvent = "Searching for your devices…")
            io.execute { acceptLoop(ss) }
            nsd = app.getSystemService(NsdManager::class.java)
            register(ss.localPort)
            ensureDiscovery()
            watchNetwork()
            openFixedPort()
            WifiDirect.start(app, c, ::onDirectLinked)
            scheduleDirectCheck()
            watchDirectDrop()
            watchLocalReach()
            startLanProbe()
            PluginBus.onCoreStarted(app)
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
        reconnects.values.forEach { it.cancel(false) }
        reconnects.clear()
        lanProbe?.cancel(false)
        lanProbe = null
        lanReached.clear()
        stopWatchingLocalReach()
        stopDiscovery()
        registration?.let { runCatching { nsd?.unregisterService(it) } }
        registration = null
        runCatching { server?.close() }
        server = null
        directCheck?.cancel(false)
        directLinkJob?.cancel()
        directLinkJob = null
        directStreamLeases.clear()
        wifiDirectLenders.clear()
        WifiDirect.stop()
        runCatching { directServer?.close() }
        directServer = null
        CloudSync.stop()
        crypto = null
        if (::app.isInitialized) {
            PluginBus.onCoreStopped(app)
            _status.value = Status(paired = SyncPrefs.secret(app) != null, paused = SyncPrefs.paused(app))
        }
    }

    fun setPaused(context: Context, paused: Boolean) {
        app = context.applicationContext
        SyncPrefs.setPaused(app, paused)
        BesCoreBridgeService.notifyPausedChanged(paused)
        if (paused) {
            sender.execute { stop(); PauseTile.refresh(app) }
        } else {
            start(app)
            PauseTile.refresh(app)
        }
    }

    @Synchronized
    fun restart(context: Context) {
        app = context.applicationContext
        if (SyncPrefs.secret(app) == null) {
            SyncPrefs.clearPeers(app)
            _peers.value = emptyMap()
            BesCoreBridgeService.notifyUnpaired()
            PluginBus.onUnpaired(app)
        }
        stop()
        start(context)
    }

    // ------------------------------------------------------------- plugin Wi-Fi Direct leases

    fun setDirectStreamSession(leaseId: String, peerId: String, active: Boolean) {
        if (active && peerId.isNotBlank() && peerId != myId) {
            directStreamLeases[leaseId] = peerId
            directAsked = null
            directHeld = null
            scheduleDirectCheck(0)
        } else {
            directStreamLeases.remove(leaseId)
            scheduleDirectCheck(DIRECT_CHECK_DELAY_MS)
        }
    }

    fun setWifiDirectLend(pluginId: String, lent: Boolean) {
        val before = wifiDirectLenders.isNotEmpty()
        if (lent) wifiDirectLenders.add(pluginId) else wifiDirectLenders.remove(pluginId)
        val after = wifiDirectLenders.isNotEmpty()
        if (before != after) {
            WifiDirect.lend(after)
            if (_status.value.running) {
                send(JSONObject().put("t", "p2pHold").put("on", after))
            }
        }
    }

    // ---------------------------------------------------------------- devices

    private fun updatePeer(id: String, f: (PeerInfo) -> PeerInfo) {
        synchronized(peersLock) {
            val current = _peers.value
            val before = current[id] ?: PeerInfo(id, "Device")
            val after = f(before)
            if (after == before && id in current) return
            val map = current + (id to after)
            _peers.value = map
            SyncPrefs.setPeers(app, map)
        }
    }

    fun setPeerEnabled(id: String, on: Boolean) {
        updatePeer(id) { it.copy(enabled = on) }
        PluginBus.onPeerEnabledChanged(app, id, on)
        if (!PluginManager.isInstalled(BesPluginContract.Plugin.Notifications)) {
            sendMinimalApps(to = id)
        }
        if (on) sendHello(reply = false, to = id)
    }

    fun forgetPeer(id: String) {
        synchronized(peersLock) {
            val map = _peers.value - id
            _peers.value = map
            SyncPrefs.setPeers(app, map)
        }
        _status.update { it.copy(links = it.links - id) }
        CloudSync.forget(id)
        PluginBus.onPeerRemoved(app, id)
    }

    private fun isTablet() = app.resources.configuration.smallestScreenWidthDp >= 600

    // ---------------------------------------------------------------- sending

    fun send(payload: JSONObject, onResult: ((Boolean) -> Unit)? = null) =
        sender.execute { deliver(payload, only = null, restrictTo = null, onResult) }

    fun sendTo(id: String, payload: JSONObject, onResult: ((Boolean) -> Unit)? = null) =
        sender.execute { deliver(payload, only = id, restrictTo = null, onResult) }

    fun sendToPeers(ids: Set<String>, payload: JSONObject, onResult: ((Boolean) -> Unit)? = null) =
        sender.execute { deliver(payload, only = null, restrictTo = ids, onResult) }

    fun sendToPcs(payload: JSONObject, onResult: ((Boolean) -> Unit)? = null) =
        sender.execute {
            val pcs = _peers.value.values.filter { it.pc }.map { it.id }.toSet()
            if (pcs.isEmpty()) onResult?.invoke(false) else deliver(payload, only = null, restrictTo = pcs, onResult)
        }

    private fun stamp(payload: JSONObject, to: String?): JSONObject {
        payload.put("from", myId)
            .put("name", SyncPrefs.deviceName(app))
            .put("port", _status.value.port)
            .put("ts", System.currentTimeMillis())
            .put("id", UUID.randomUUID().toString())
        if (to != null) payload.put("to", to)
        // Enrich outgoing "apps" messages with Core device metadata for full wire compatibility.
        if (payload.optString("t") == "apps") {
            if (!payload.has("off")) {
                payload.put("off", JSONArray(_peers.value.values.filterNot { it.enabled }.map { it.id }))
            }
            if (!payload.has("tablet")) payload.put("tablet", isTablet())
            if (!payload.has("account")) payload.put("account", CloudSync.state.value.email ?: JSONObject.NULL)
        }
        return payload
    }

    private fun deliver(
        payload: JSONObject,
        only: String?,
        restrictTo: Set<String>?,
        onResult: ((Boolean) -> Unit)?,
    ) {
        val reached = mutableSetOf<String>()
        try {
            deliverTo(payload, only, restrictTo, reached)
        } finally {
            onResult?.invoke(reached.isNotEmpty())
        }
    }

    private fun deliverTo(payload: JSONObject, only: String?, restrictTo: Set<String>?, reached: MutableSet<String>) {
        val c = crypto ?: return
        stamp(payload, only)
        val type = payload.optString("t")
        val control = type in CONTROL
        val peers = _peers.value
        val links = _status.value.links
        val members = CloudSync.state.value.members.keys
        var candidates = (only?.let { setOf(it) } ?: (peers.keys + links.keys + members)) - myId
        if (restrictTo != null) candidates = candidates.intersect(restrictTo)
        val targets = candidates.filter { control || peers[it]?.active != false }
        if (targets.isEmpty()) return
        val frame = c.seal(payload.toString().toByteArray())
        val viaRelay = mutableListOf<String>()
        targets.forEach { id ->
            val link = links[id]
            val sent = link != null && (sendLan(id, link, frame, type) || sendDirect(id, link, frame, type))
            if (sent) reached += id else viaRelay += id
        }
        val relayTargets = viaRelay.filter { it in members }
        if (relayTargets.isNotEmpty() && CloudSync.send(c.seal(forCloud(payload).toString().toByteArray()), relayTargets)) {
            reached += relayTargets
        }
    }

    private fun write(host: InetAddress, port: Int, frame: ByteArray) {
        val s = Socket()
        val watchdog = timeouts.schedule({ runCatching { s.close() } }, 15, TimeUnit.SECONDS)
        try {
            s.use {
                s.connect(InetSocketAddress(host, port), 5000)
                s.soTimeout = 10000
                DataOutputStream(s.getOutputStream()).apply {
                    writeInt(frame.size)
                    write(frame)
                    flush()
                }
            }
        } finally {
            watchdog.cancel(false)
        }
    }

    private fun sendLan(id: String, link: Link, frame: ByteArray, type: String): Boolean = link.host != null && try {
        write(link.host, link.port, frame)
        lanReached[id] = System.currentTimeMillis()
        _status.update { it.copy(lastError = null) }
        true
    } catch (e: Exception) {
        if (link.port != DIRECT_PORT && tryWrite(link.host, DIRECT_PORT, frame)) {
            lanReached[id] = System.currentTimeMillis()
            _status.update { it.copy(lastError = null) }
            helloAt(link.host, DIRECT_PORT)
            true
        } else {
            Log.w(TAG, "send $type to $id failed", e)
            lanLost(id, link.host, link.port, e.message)
            false
        }
    }

    private fun tryWrite(host: InetAddress, port: Int, frame: ByteArray): Boolean = try {
        write(host, port, frame)
        true
    } catch (_: Exception) {
        false
    }

    private fun lanLost(id: String, host: InetAddress, port: Int, why: String?) {
        var lost = false
        _status.update {
            val l = it.links[id]
            lost = l != null && l.host == host
            if (!lost) it
            else it.copy(links = it.links + (id to l!!.copy(host = null)))
        }
        if (!lost) return
        Log.i(TAG, "LAN link lost for $id (${host.hostAddress}:$port): $why")
        scheduleReconnect(id, host, port)
        rediscoverSoon()
        scheduleDirectCheck(LAN_DROP_DIRECT_DELAY_MS)
    }

    private val lanReached = ConcurrentHashMap<String, Long>()
    private var lanProbe: java.util.concurrent.ScheduledFuture<*>? = null

    private fun startLanProbe() {
        lanProbe?.cancel(false)
        lanProbe = timeouts.scheduleWithFixedDelay({ io.execute { probeLan() } }, LAN_PROBE_MS, LAN_PROBE_MS, TimeUnit.MILLISECONDS)
    }

    private fun probeLan(all: Boolean = false) {
        if (!_status.value.running) return
        val now = System.currentTimeMillis()
        for ((id, link) in _status.value.links) {
            val host = link.host ?: continue
            if (_peers.value[id]?.active == false) continue
            if (!all && now - maxOf(link.lanSeen, lanReached[id] ?: 0L) < LAN_PROBE_MS) continue
            try {
                Socket().use { it.connect(InetSocketAddress(host, link.port), 5000) }
                lanReached[id] = System.currentTimeMillis()
            } catch (e: Exception) {
                if (link.port != DIRECT_PORT && runCatching { Socket().use { it.connect(InetSocketAddress(host, DIRECT_PORT), 5000) } }.isSuccess) {
                    lanReached[id] = System.currentTimeMillis()
                    helloAt(host, DIRECT_PORT)
                    continue
                }
                Log.i(TAG, "$id no longer answers at ${host.hostAddress}: ${e.message}")
                lanLost(id, host, link.port, e.message)
            }
        }
    }

    private val reconnects = ConcurrentHashMap<String, java.util.concurrent.ScheduledFuture<*>>()

    private fun scheduleReconnect(id: String, host: InetAddress, port: Int, attempt: Int = 0) {
        if (!_status.value.running || attempt > 20) { reconnects.remove(id); return }
        if (attempt == 0) reconnects.remove(id)?.cancel(false)
        val delay = (3_000L shl attempt.coerceAtMost(4)).coerceAtMost(60_000L)
        reconnects[id] = timeouts.schedule({
            if (_status.value.links[id]?.host != null) {
                reconnects.remove(id)
            } else {
                helloAt(host, port)
                if (port != DIRECT_PORT) helloAt(host, DIRECT_PORT)
                if (attempt == 5 || attempt == 10 || attempt == 15) rediscoverSoon()
                scheduleReconnect(id, host, port, attempt + 1)
            }
        }, delay, TimeUnit.MILLISECONDS)
    }

    @Volatile private var lastRediscover = 0L

    private fun rediscoverSoon() {
        val now = System.currentTimeMillis()
        if (now - lastRediscover < 30_000) return
        lastRediscover = now
        io.execute { rediscover() }
    }

    private fun sendDirect(id: String, link: Link, frame: ByteArray, type: String): Boolean = link.direct != null && try {
        write(link.direct, link.directPort, frame)
        true
    } catch (e: Exception) {
        Log.w(TAG, "send $type to $id over Wi-Fi Direct failed", e)
        _status.update {
            val l = it.links[id]
            if (l == null || l.direct != link.direct) it else it.copy(links = it.links + (id to l.copy(direct = null)))
        }
        scheduleDirectCheck()
        false
    }

    private fun forCloud(payload: JSONObject): JSONObject {
        val copy = JSONObject(payload.toString())
        fun strip(m: JSONObject?) { m?.optJSONObject("media")?.remove("art") }
        strip(copy)
        copy.optJSONArray("items")?.let { items -> for (i in 0 until items.length()) strip(items.optJSONObject(i)) }
        return copy
    }

    /** Sends a minimal device-metadata "apps" frame when the Notifications plugin isn't installed. */
    private fun sendMinimalApps(to: String?) {
        val payload = JSONObject().put("t", "apps")
            .put("installed", JSONArray())
            .put("allowed", JSONArray())
        if (to == null) send(payload) else sendTo(to, payload)
    }

    private fun onPeerAppsCore(id: String, msg: JSONObject) {
        val blocksUs = myId in msg.optJSONArray("off").strings()
        val wasBlocking = _peers.value[id]?.blocksUs == true
        updatePeer(id) { p ->
            p.copy(
                blocksUs = blocksUs,
                tablet = msg.optBoolean("tablet"),
                pc = msg.optBoolean("pc"),
                account = msg.optString("account").takeIf { !msg.isNull("account") && it.isNotEmpty() },
            )
        }
        if (blocksUs != wasBlocking) {
            PluginBus.onPeerEnabledChanged(app, id, !blocksUs)
            if (!blocksUs) sendHello(reply = false, to = id)
        }
    }

    private fun sendHello(reply: Boolean, to: String? = null) {
        val payload = JSONObject().put("t", "hello").put("reply", reply)
        if (to == null) send(payload) else sendTo(to, payload)
    }

    private fun helloAt(host: InetAddress, port: Int, reply: Boolean = false, on: java.util.concurrent.Executor = sender) = on.execute {
        val c = crypto ?: return@execute
        val frame = c.seal(stamp(JSONObject().put("t", "hello").put("reply", reply), to = null).toString().toByteArray())
        runCatching { write(host, port, frame) }.onFailure { Log.w(TAG, "hello to $host failed", it) }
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

    @Volatile private var lastHelloAt = 0L

    private fun helloViaRelay() {
        scope.launch {
            delay((500L..2500L).random())
            val links = _status.value.links
            val elsewhere = CloudSync.state.value.members.keys.any { it != myId && links[it]?.local != true }
            if (elsewhere && System.currentTimeMillis() - lastHelloAt > 10_000) sendHello(reply = false)
        }
    }

    private fun onCloudFrame(frame: ByteArray) = io.execute {
        val plain = crypto?.open(frame) ?: run {
            Log.w(TAG, "Dropped relayed frame: bad key")
            return@execute
        }
        val msg = runCatching { JSONObject(String(plain)) }.getOrNull() ?: return@execute
        onMessage(msg, from = null)
    }

    private fun onMessage(msg: JSONObject, from: InetAddress?) {
        val senderId = msg.optString("from")
        if (senderId.isEmpty() || senderId == myId) return
        msg.optString("to").let { if (it.isNotEmpty() && it != myId) return }
        if (abs(System.currentTimeMillis() - msg.optLong("ts")) > MAX_CLOCK_SKEW_MS) {
            Log.w(TAG, "Dropped stale/replayed message")
            return
        }
        synchronized(seenMessageIds) {
            val id = msg.optString("id")
            if (id in seenMessageIds) return
            seenMessageIds[id] = Unit
        }

        val t = msg.optString("t")
        val known = _peers.value[senderId]
        // Never auto-register an unknown/forgotten device from an approval answer.
        if (known == null && t == "approvalAns") {
            Log.w(TAG, "Dropped approvalAns from unknown/unpaired peer $senderId")
            return
        }
        val now = System.currentTimeMillis()
        val name = msg.optString("name", "Device")
        val direct = WifiDirect.isDirectAddress(from)
        val via = when {
            from == null -> PeerVia.Internet
            direct -> PeerVia.Direct
            else -> PeerVia.Lan
        }
        _status.update {
            val l = it.links[senderId] ?: Link()
            it.copy(
                links = it.links + (senderId to when {
                    from == null -> l.copy(cloudSeen = now)
                    direct -> l.copy(direct = from, directPort = msg.optInt("port"), lanSeen = now)
                    else -> l.copy(host = from, port = msg.optInt("port"), lanSeen = now)
                }),
                lastEvent = when {
                    from == null -> "Connected to $name via internet"
                    direct -> "Connected to $name over Wi-Fi Direct"
                    else -> "Connected to $name"
                },
                lastError = null,
            )
        }
        if (known == null || known.name != name || now - known.lastSeen > 60_000) {
            updatePeer(senderId) { it.copy(name = name, lastSeen = now) }
        }
        if (from != null && !direct) {
            stopDiscoveryIfSettled()
        }

        if (t !in CONTROL && !t.startsWith("share") && t != "shared" && _peers.value[senderId]?.enabled == false) return

        when (t) {
            "hello" -> {
                lastHelloAt = now
                if (!msg.optBoolean("reply")) {
                    if (direct && from != null) helloAt(from, msg.optInt("port"), reply = true)
                    else sendHello(reply = true, to = senderId)
                }
                if (!PluginManager.isInstalled(BesPluginContract.Plugin.Notifications)) {
                    sendMinimalApps(to = senderId)
                }
                PluginBus.onPeerHello(app, senderId, name, _peers.value[senderId]?.pc == true)
            }
            "apps" -> {
                onPeerAppsCore(senderId, msg)
                PluginBus.dispatchMessage(app, t, senderId, name, via, msg.toString())
            }
            "p2pHold" -> WifiDirect.hold(msg.optBoolean("on"))
            "direct" -> msg.optString("host").ifEmpty { null }?.let {
                if (now - msg.optLong("ts") > DIRECT_ASK_FRESH_MS) return@let
                if (senderId !in sessionPeers()) directHeld = holdDirect(senderId)
                checkDirect(streamHost = it)
            }
            else -> {
                if (t == "screenDeny" || t == "screenEnd" || t == "castDeny" || t == "castEnd") {
                    endDirectHold(senderId)
                }
                PluginBus.dispatchMessage(app, t, senderId, name, via, msg.toString())
            }
        }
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
    private fun ensureDiscovery() {
        if (discovery == null) {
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
                    synchronized(this@SyncEngine) {
                        resolving.remove(info.serviceName)?.let { runCatching { nsd?.unregisterServiceInfoCallback(it) } }
                        lanAddresses.remove(info.serviceName)
                    }
                }
                override fun onServiceFound(info: NsdServiceInfo) {
                    val name = info.serviceName
                    if (name.startsWith(group) && !name.startsWith(self)) resolve(info)
                }
            }
            discovery = listener
            nsd?.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }
        discoveryStop?.cancel(false)
        discoveryStop = timeouts.schedule({ synchronized(this@SyncEngine) { stopDiscovery() } }, DISCOVERY_WINDOW_MS, TimeUnit.MILLISECONDS)
    }

    @Synchronized
    private fun stopDiscovery() {
        discoveryStop?.cancel(false)
        discoveryStop = null
        discovery?.let { runCatching { nsd?.stopServiceDiscovery(it) } }
        discovery = null
        resolving.values.forEach { runCatching { nsd?.unregisterServiceInfoCallback(it) } }
        resolving.clear()
        lanAddresses.clear()
    }

    @Synchronized
    private fun stopDiscoveryIfSettled() {
        val enabled = _peers.value.values.filter { it.active }
        if (enabled.isNotEmpty() && enabled.all { _status.value.links[it.id]?.host != null }) stopDiscovery()
    }

    @Synchronized
    private fun rediscover() {
        if (!_status.value.running) return
        stopDiscovery()
        ensureDiscovery()
    }

    fun wake() = io.execute {
        synchronized(this@SyncEngine) { if (_status.value.running && discovery == null) ensureDiscovery() }
        refreshNetwork()
        scheduleDirectCheck()
        probeLan()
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
                onDeviceAddress(si.serviceName, host, si.port)
            }
            override fun onServiceLost() {}
            override fun onServiceInfoCallbackUnregistered() {}
        }
        resolving[info.serviceName] = cb
        nsd?.registerServiceInfoCallback(info, io, cb)
    }

    private fun onDeviceAddress(serviceName: String, host: InetAddress, port: Int) {
        synchronized(this) {
            if (lanAddresses[serviceName] == host to port) return
            lanAddresses[serviceName] = host to port
        }
        _status.update { it.copy(lastEvent = "Found a device at ${host.hostAddress}") }
        helloAt(host, port)
    }

    // ------------------------------------------------------------ internet fallback

    private var reachJob: Job? = null
    private var reachRecheck: java.util.concurrent.ScheduledFuture<*>? = null
    @Volatile private var gapSince = 0L
    @Volatile private var closedSince = 0L

    private fun watchLocalReach() {
        reachJob?.cancel()
        reachJob = scope.launch {
            combine(_status, _peers) { status, peers ->
                peers.values.any { it.active && status.links[it.id]?.local != true }
            }.distinctUntilChanged().collect { gap ->
                synchronized(this@SyncEngine) {
                    val now = System.currentTimeMillis()
                    if (gap) { if (gapSince == 0L) gapSince = now; closedSince = 0L }
                    else { if (closedSince == 0L) closedSince = now; gapSince = 0L }
                }
                evaluateFallback()
            }
        }
    }

    private fun stopWatchingLocalReach() {
        reachJob?.cancel()
        reachJob = null
        reachRecheck?.cancel(false)
        gapSince = 0L
        closedSince = 0L
        CloudSync.setLocalFallback(false)
    }

    @Synchronized
    private fun evaluateFallback() {
        reachRecheck?.cancel(false)
        val now = System.currentTimeMillis()
        val on = CloudSync.state.value.fallback
        var wait = 0L
        val want = when {
            gapSince != 0L -> {
                val left = FALLBACK_ON_MS - (now - gapSince)
                if (!on && left > 0) wait = left
                on || left <= 0
            }
            closedSince != 0L && on -> {
                val left = FALLBACK_OFF_MS - (now - closedSince)
                if (left > 0) wait = left
                left > 0
            }
            else -> false
        }
        CloudSync.setLocalFallback(want)
        if (wait > 0) reachRecheck = timeouts.schedule({ evaluateFallback() }, wait, TimeUnit.MILLISECONDS)
    }

    // ------------------------------------------------------------ Wi-Fi Direct

    @Volatile private var directAsked: Pair<String, Long>? = null
    @Volatile private var directHeld: Pair<String, Long>? = null
    private var directLinkJob: Job? = null

    private fun holdDirect(peer: String): Pair<String, Long> {
        timeouts.schedule({ scheduleDirectCheck(0) }, DIRECT_ASKED_HOLD_MS + 1_000, TimeUnit.MILLISECONDS)
        return peer to System.currentTimeMillis() + DIRECT_ASKED_HOLD_MS
    }

    private fun endDirectHold(peer: String) {
        if (directHeld?.first != peer) return
        directHeld = null
        scheduleDirectCheck()
    }

    private fun Pair<String, Long>?.activePeer() = this?.takeIf { it.second > System.currentTimeMillis() }?.first

    @Synchronized
    fun scheduleDirectCheck(delayMs: Long = DIRECT_CHECK_DELAY_MS) {
        if (!_status.value.running) return
        directCheck?.cancel(false)
        directCheck = timeouts.schedule({ checkDirect() }, delayMs, TimeUnit.MILLISECONDS)
    }

    private fun checkDirect(streamHost: String? = null) {
        if (!_status.value.running) return
        if (streamHost != null) {
            WifiDirect.want(host = streamHost == myId, force = true)
            return
        }
        val links = _status.value.links
        val streaming = streamPeers()
        if (streaming.isEmpty()) {
            if (directHeld.activePeer() == null) WifiDirect.release()
            return
        }
        val missing = streaming.filter { links[it]?.direct == null }
        if (missing.isEmpty()) return
        val host = minOf(missing.first(), myId)
        if (WifiDirect.want(host = host == myId, force = true)) {
            Log.i(TAG, "Wi-Fi Direct: linking for streaming (${if (host == myId) "hosting" else "joining"})")
            missing.forEach { sendTo(it, JSONObject().put("t", "direct").put("host", host)) }
        }
    }

    private fun streamPeers(): Set<String> = (sessionPeers() + listOfNotNull(directAsked.activePeer())).filterNot(::isPc).toSet()

    private fun sessionPeers(): Set<String> = directStreamLeases.values.filter { it != myId }.toSet()

    private fun watchDirectDrop() {
        directLinkJob?.cancel()
        directLinkJob = scope.launch {
            WifiDirect.state.map { it.linked }.distinctUntilChanged().filter { !it }.collect {
                _status.update { s -> s.copy(links = s.links.mapValues { it.value.copy(direct = null) }) }
            }
        }
    }

    private fun onDirectLinked(hostAddress: InetAddress?) = io.execute {
        openFixedPort()
        if (hostAddress != null) helloAt(hostAddress, DIRECT_PORT)
    }

    @Synchronized
    private fun openFixedPort() {
        if (directServer != null || !_status.value.running) return
        directServer = runCatching { ServerSocket(DIRECT_PORT) }
            .onFailure { Log.w(TAG, "fixed port busy", it) }
            .getOrNull()
            ?.also { ss -> io.execute { acceptLoop(ss) } }
    }

    @Volatile private var lastGatewayHello: InetAddress? = null

    private fun helloGatewayIfHotspot(caps: NetworkCapabilities?, lp: LinkProperties?) {
        val onHotspot = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        val gateway = lp?.routes?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway
        if (!onHotspot || gateway == null) { if (!onHotspot) lastGatewayHello = null; return }
        if (gateway == lastGatewayHello) return
        lastGatewayHello = gateway
        Log.i(TAG, "on a hotspot, saying hello to the gateway")
        helloAt(gateway, DIRECT_PORT, on = io)
    }

    @Volatile private var networkCaps: NetworkCapabilities? = null

    private fun reportNetwork(caps: NetworkCapabilities?) {
        val wifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val ssid = if (wifi) ssidOf(caps) else null
        CloudSync.setNetwork(wifi, ssid, trusted = ssid != null && ssid in SyncPrefs.trustedNetworks(app))
    }

    private fun ssidOf(caps: NetworkCapabilities): String? {
        val raw = (caps.transportInfo as? WifiInfo)?.ssid ?: return null
        if (raw == WifiManager.UNKNOWN_SSID) return null
        return raw.removeSurrounding("\"").takeIf { it.isNotBlank() }
    }

    fun trustedNetworksChanged() = reportNetwork(networkCaps)

    @Synchronized
    fun refreshNetwork() {
        val s = CloudSync.state.value
        if (!_status.value.running || networkCallback == null || !s.onWifi || s.network != null) return
        runCatching { app.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback!!) }
        watchNetwork()
    }

    private fun watchNetwork() {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val cb = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
            private var first = true
            override fun onAvailable(network: Network) {
                if (first) { first = false; return }
                io.execute { rediscover() }
                io.execute { probeLan(all = true) }
                scheduleDirectCheck()
            }
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                networkCaps = caps
                reportNetwork(caps)
                helloGatewayIfHotspot(caps, cm.getLinkProperties(network))
            }
            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
                helloGatewayIfHotspot(networkCaps, lp)
            }
            override fun onLost(network: Network) {
                networkCaps = null
                lastGatewayHello = null
                reportNetwork(null)
                _status.update { s ->
                    s.copy(links = s.links.mapValues { it.value.copy(host = null) }, lastEvent = "Network lost")
                }
                scheduleDirectCheck()
            }
        }
        networkCallback = cb
        cm.registerDefaultNetworkCallback(cb)
    }
}
