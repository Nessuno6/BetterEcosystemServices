package com.deangelis.notificationsync

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Job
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
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import com.deangelis.notificationsync.PeerInfo.Companion.strings

/**
 * Finds the other devices of the group (every device paired with the same code) on the local
 * network via mDNS (NsdManager) and exchanges encrypted JSON messages with them over short-lived
 * TCP connections, or through the internet relay ([CloudSync]) when they're elsewhere.
 *
 * Wire format: [int32 length][12-byte nonce + AES-GCM ciphertext of a UTF-8 JSON object].
 */
object SyncEngine {
    private const val TAG = "SyncEngine"
    private const val SERVICE_TYPE = "_notifsync._tcp"
    private const val MAX_FRAME = 2 * 1024 * 1024
    private const val MAX_CLOCK_SKEW_MS = 10 * 60 * 1000L

    /** Heard from through the relay this recently = connected via internet. */
    private const val ONLINE_WINDOW_MS = 10 * 60 * 1000L

    /** How long mDNS keeps actively scanning before it stops to save battery (it resumes on triggers). */
    private const val DISCOVERY_WINDOW_MS = 120_000L

    /** Messages every device gets, even one sync is turned off with: they carry names and on/off state. */
    private val CONTROL = setOf("hello", "apps", "direct")

    /** Fixed port the Wi-Fi Direct host listens on, so joining devices can say hello without mDNS. */
    private const val DIRECT_PORT = 47291

    /** Wait this long after a trigger before checking Wi-Fi Direct again, so repeated triggers merge into one. */
    private const val DIRECT_CHECK_DELAY_MS = 8_000L

    /** During mirroring or casting, how long to keep retrying a device that stopped answering on Wi-Fi before trying Wi-Fi Direct. */
    private const val LAN_DROP_DIRECT_DELAY_MS = 20_000L

    /** How long a link the user asked for (to start mirroring or casting with a device) is kept up waiting for the session. */
    private const val DIRECT_ASKED_HOLD_MS = 2 * 60_000L

    /** A request to link over Wi-Fi Direct older than this (it waited in a queue) is ignored. */
    private const val DIRECT_ASK_FRESH_MS = 30_000L

    /**
     * How we last reached another device. [host] is set while it's on this network, [direct] while
     * it's linked over Wi-Fi Direct; with both, either one can take over if the other fails.
     */
    data class Link(
        val host: InetAddress? = null,
        val port: Int = 0,
        val lanSeen: Long = 0,
        val cloudSeen: Long = 0,
        val direct: InetAddress? = null,
        val directPort: Int = 0,
    ) {
        /** Reachable without the internet relay. */
        val local get() = host != null || direct != null
    }

    enum class Via { Lan, Direct, Internet, Offline }

    data class Status(
        val running: Boolean = false,
        val paired: Boolean = false,
        val port: Int = 0,
        /** Device id -> how to reach it. */
        val links: Map<String, Link> = emptyMap(),
        val lastEvent: String? = null,
        val lastError: String? = null,
        /** Every connection cut from the quick panel tile ([setPaused]). */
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

    /** Every other device we know of, by id. */
    private val _peers = MutableStateFlow<Map<String, PeerInfo>>(emptyMap())
    val peers: StateFlow<Map<String, PeerInfo>> = _peers

    /** Bumped when a peer changes our whitelist, so open screens re-read it. */
    private val _localAllowedVersion = MutableStateFlow(0)
    val localAllowedVersion: StateFlow<Int> = _localAllowedVersion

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
    /** mDNS service name -> last resolved address, so re-announcements don't trigger new hellos. */
    private val lanAddresses = mutableMapOf<String, Pair<InetAddress, Int>>()
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val seenMessageIds = object : LinkedHashMap<String, Unit>(256, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?) = size > 500
    }

    private val myId get() = SyncPrefs.deviceId(app)

    /** The pairing key, for connections of their own (screen mirroring); null when not paired. */
    fun cryptoOrNull(): Crypto? = crypto

    /** Addresses [id] can be reached at without the internet: Wi-Fi Direct first, then the same Wi-Fi. */
    fun localAddresses(id: String): List<InetAddress> =
        // Wi-Fi Direct first: when it's up it's a single hop between the devices, without the router.
        _status.value.links[id]?.let { listOfNotNull(it.direct, it.host) } ?: emptyList()
    /** Linked with [id] over Wi-Fi Direct right now. */
    fun hasDirect(id: String) = _status.value.links[id]?.direct != null
    private val myServiceName get() = "ns-${crypto!!.groupId}-${myId.take(8)}"

    @Synchronized
    fun start(context: Context) {
        app = context.applicationContext
        if (_status.value.running) return
        _peers.value = SyncPrefs.peers(app)
        _sharedWith.value = SyncPrefs.sharedWith(app)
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
        // Internet relay: used for devices that aren't reachable here. On (re)connect, say hello
        // through it to swap fresh state with the ones we don't see on this network.
        CloudSync.start(app, c, ::onCloudFrame) { helloViaRelay() }
        try {
            val ss = ServerSocket(0)
            server = ss
            _status.value = Status(running = true, paired = true, port = ss.localPort, lastEvent = "Searching for your devices…")
            io.execute { acceptLoop(ss) }
            nsd = app.getSystemService(NsdManager::class.java)
            register(ss.localPort)
            ensureDiscovery()
            // Reports the network (and whether it's trusted) right away, then on every change.
            watchNetwork()
            // If we were sharing when the process stopped, show the ongoing notice again.
            refreshSharingNotice()
            openFixedPort()
            WifiDirect.start(app, c, ::onDirectLinked)
            scheduleDirectCheck()
            watchStreams()
            watchLocalReach()
            startLanProbe()
            ConnectedDevices.start(app)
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
        streamsJob?.cancel()
        streamsJob = null
        directLinkJob?.cancel()
        directLinkJob = null
        WifiDirect.stop()
        runCatching { directServer?.close() }
        directServer = null
        CloudSync.stop()
        ConnectedDevices.stop()
        crypto = null
        _status.value = Status(paired = SyncPrefs.secret(app) != null, paused = SyncPrefs.paused(app))
    }

    /**
     * Cuts every connection (or brings them back): ends any casting or mirroring, closes the Wi-Fi
     * Direct group, the sockets, mDNS and the internet relay, so nothing of ours holds the Wi-Fi radio
     * while Samsung's own features (Auto Hotspot, phone as a toolbar…) need it. Survives restarts.
     */
    fun setPaused(context: Context, paused: Boolean) {
        app = context.applicationContext
        SyncPrefs.setPaused(app, paused)
        if (paused) {
            ScreenMirror.viewing.value?.let(ScreenMirror::stopViewing)
            AppCast.viewing.value?.let(AppCast::stopViewing)
            ScreenShareService.stop(app)
            AppCastService.stop(app)
            // After the messages above (same single thread), so they still reach the other devices.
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
            SyncPrefs.sharedWith(app).toList().forEach { setShared(it, false) }
            SharingNotice.refreshActive(app, emptyList())
            SharingNotice.cancelRequest(app)
            Sharing.reset()
            _pendingShareRequests.value = emptyMap()
            SyncPrefs.clearPeers(app)
            _peers.value = emptyMap()
            ConnectedDevices.clearRemote()
        }
        stop()
        start(context)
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

    /**
     * The Devices switch. Off: nothing more goes to [id], its mirrors are cleared here, and it's
     * told so it stops sending to us. On: both sides swap a fresh snapshot.
     */
    fun setPeerEnabled(id: String, on: Boolean) {
        updatePeer(id) { it.copy(enabled = on) }
        if (!on) Mirror.removeFrom(app, id)
        sendApps(to = id)
        if (on) sendHello(reply = false, to = id)
    }

    /** Removes [id] from the list. It comes back if it still has the pairing code and talks to us again. */
    fun forgetPeer(id: String) {
        PcOutbox.forget(app, id)
        synchronized(peersLock) {
            val map = _peers.value - id
            _peers.value = map
            SyncPrefs.setPeers(app, map)
        }
        _status.update { it.copy(links = it.links - id) }
        Mirror.removeFrom(app, id)
        CloudSync.forget(id)
        // Drop any sharing in either direction with it.
        if (id in SyncPrefs.sharedWith(app)) stopSharing(id)
        if (id in Sharing.active.value || id in Sharing.pending.value) cancelShare(id)
        _pendingShareRequests.update { it - id }
        ConnectedDevices.forgetPeer(id)
    }

    private fun isTablet() = app.resources.configuration.smallestScreenWidthDp >= 600

    // ------------------------------------------------- notification sharing (debug)

    /** Devices this one is currently sharing all its notifications with. Observed by the Settings toggle. */
    private val _sharedWith = MutableStateFlow<Set<String>>(emptySet())
    val sharedWith: StateFlow<Set<String>> = _sharedWith

    /** Single place that changes the shared-with set, so the pref and the observable stay in step. */
    private fun setShared(id: String, on: Boolean) {
        SyncPrefs.setSharedWith(app, id, on)
        _sharedWith.value = SyncPrefs.sharedWith(app)
    }

    /** Names of the devices this one is currently sharing all notifications with. */
    fun sharingNames(): List<String> =
        SyncPrefs.sharedWith(app).mapNotNull { _peers.value[it]?.name ?: Sharing.active.value[it] }

    private fun refreshSharingNotice() = SharingNotice.refreshActive(app, sharingNames())

    /** This device asks [id] to share all its notifications with us. */
    fun requestShare(id: String) {
        Sharing.markRequested(id, _peers.value[id]?.name ?: "Device")
        sendTo(id, JSONObject().put("t", "shareReq"))
    }

    /** Cancel a request, or stop viewing a device that's sharing with us. */
    fun cancelShare(id: String) {
        Sharing.markStopped(id)
        sendTo(id, JSONObject().put("t", "shareCancel"))
    }

    /** We grant [id]'s request (only called after biometric auth here): start sharing everything with it. */
    fun grantShare(id: String) {
        setShared(id, true)
        _pendingShareRequests.update { it - id }
        SharingNotice.cancelRequest(app)
        refreshSharingNotice()
        sendTo(id, JSONObject().put("t", "shareGrant"))
    }

    fun denyShare(id: String) {
        _pendingShareRequests.update { it - id }
        SharingNotice.cancelRequest(app)
        sendTo(id, JSONObject().put("t", "shareDeny"))
    }

    /** Stop sharing with [id] (the Settings toggle). */
    fun stopSharing(id: String) {
        setShared(id, false)
        refreshSharingNotice()
        sendTo(id, JSONObject().put("t", "shareStop"))
    }

    fun stopAllSharing(context: Context) {
        app = context.applicationContext
        SyncPrefs.sharedWith(app).forEach { stopSharing(it) }
    }

    /** Requests from other devices awaiting our decision: id -> name. */
    private val _pendingShareRequests = MutableStateFlow<Map<String, String>>(emptyMap())
    val pendingShareRequests: StateFlow<Map<String, String>> = _pendingShareRequests

    /** Send one notification to the devices we share everything with (any app, bypassing the sync list). */
    fun shareNotification(payload: JSONObject) {
        val targets = SyncPrefs.sharedWith(app)
        if (targets.isEmpty()) return
        payload.put("t", "shared")
        targets.forEach { sendTo(it, JSONObject(payload.toString())) }
    }

    // ---------------------------------------------------------------- sending

    /**
     * Queues [payload] (which must contain "t") for every device we sync with. [onResult] (on a
     * background thread) says whether it was handed over to at least one.
     */
    fun send(payload: JSONObject, onResult: ((Boolean) -> Unit)? = null) =
        sender.execute { deliver(payload, only = null, restrictTo = null, onResult) }

    /** Like [send], for one device only. */
    fun sendTo(id: String, payload: JSONObject, onResult: ((Boolean) -> Unit)? = null) =
        sender.execute { deliver(payload, only = id, restrictTo = null, onResult) }

    /** Like [send], but only to the devices [pkg] is routed to (all of them when it has no restriction). */
    fun sendForApp(pkg: String, payload: JSONObject, onResult: ((Boolean) -> Unit)? = null) =
        sender.execute { deliver(payload, only = null, restrictTo = routeFor(pkg), onResult) }

    /** Like [send], to the PCs (the Windows app) only; [onResult] false when none was reachable. */
    fun sendToPcs(payload: JSONObject, onResult: ((Boolean) -> Unit)? = null) =
        sender.execute {
            val pcs = _peers.value.values.filter { it.pc }.map { it.id }.toSet()
            if (pcs.isEmpty()) onResult?.invoke(false) else deliver(payload, only = null, restrictTo = pcs, onResult)
        }

    /**
     * The devices [pkg]'s notifications go to (null = all): its own routing when it's chosen to sync,
     * otherwise only the PCs (it leaves this device just because every app goes to the PCs).
     */
    fun routeFor(pkg: String): Set<String>? =
        if (pkg in SyncPrefs.allowed(app)) SyncPrefs.targetsFor(app, pkg)
        else _peers.value.values.filter { it.pc }.map { it.id }.toSet()

    /** Sends a command about mirror [localKey] (dismiss, reply, media…) back to the device that posted the original. */
    fun sendBack(localKey: String, payload: JSONObject, onResult: ((Boolean) -> Unit)? = null) {
        val (origin, key) = Mirror.splitKey(localKey) ?: run { onResult?.invoke(false); return }
        sendTo(origin, payload.put("key", key), onResult)
    }

    /** Like [sendBack], but if the origin isn't reachable yet (e.g. we were just started) waits up to [timeoutMs] for it. */
    fun sendBackWhenConnected(localKey: String, payload: JSONObject, timeoutMs: Long = 15_000, onResult: (Boolean) -> Unit) {
        val origin = Mirror.splitKey(localKey)?.first ?: return onResult(false)
        scope.launch {
            val found = withTimeoutOrNull(timeoutMs) {
                while (_status.value.links[origin]?.local != true && !CloudSync.state.value.connected) delay(250)
            } != null
            if (found) sendBack(localKey, payload, onResult) else onResult(false)
        }
    }

    private fun stamp(payload: JSONObject, to: String?): JSONObject {
        payload.put("from", myId)
            .put("name", SyncPrefs.deviceName(app))
            .put("port", _status.value.port)
            .put("ts", System.currentTimeMillis())
            .put("id", UUID.randomUUID().toString())
        if (to != null) payload.put("to", to)
        return payload
    }

    /**
     * Like [sendForApp]; [onDelivered] (on the sender thread) gets the devices it reached, so the
     * PCs it didn't can keep it for later ([PcOutbox]).
     */
    fun sendForAppTracked(pkg: String, payload: JSONObject, onDelivered: (Set<String>) -> Unit) =
        sender.execute { deliver(payload, only = null, restrictTo = routeFor(pkg), onResult = null, onDelivered = onDelivered) }

    /** The PCs [pkg]'s notifications go to (turned-off ones excepted). */
    fun pcsFor(pkg: String): Set<String> {
        val route = routeFor(pkg)
        return _peers.value.values.filter { it.pc && it.active && (route == null || it.id in route) }.map { it.id }.toSet()
    }

    private fun deliver(
        payload: JSONObject, only: String?, restrictTo: Set<String>?, onResult: ((Boolean) -> Unit)?,
        onDelivered: ((Set<String>) -> Unit)? = null,
    ) {
        val reached = mutableSetOf<String>()
        try {
            deliverTo(payload, only, restrictTo, reached)
        } finally {
            onResult?.invoke(reached.isNotEmpty())
            onDelivered?.invoke(reached)
        }
    }

    /** Sends [payload] and fills [reached] with the devices it got to. */
    private fun deliverTo(payload: JSONObject, only: String?, restrictTo: Set<String>?, reached: MutableSet<String>) {
        val c = crypto ?: return
        stamp(payload, only)
        val control = payload.optString("t") in CONTROL
        val peers = _peers.value
        val links = _status.value.links
        val members = CloudSync.state.value.members.keys
        // Known devices, plus relay members we haven't heard from yet (they'll introduce themselves).
        var candidates = (only?.let { setOf(it) } ?: (peers.keys + links.keys + members)) - myId
        // Per-app routing: only the devices this app is sent to.
        if (restrictTo != null) candidates = candidates.intersect(restrictTo)
        val targets = candidates.filter { control || peers[it]?.active != false }
        if (targets.isEmpty()) return
        val frame = c.seal(payload.toString().toByteArray())
        val viaRelay = mutableListOf<String>()
        val type = payload.optString("t")
        targets.forEach { id ->
            val link = links[id]
            // Wi-Fi first, then Wi-Fi Direct.
            val sent = link != null && (sendLan(id, link, frame, type) || sendDirect(id, link, frame, type))
            if (sent) reached += id else viaRelay += id
        }
        // Only devices that joined the relay room can get it there.
        val relayTargets = viaRelay.filter { it in members }
        if (relayTargets.isNotEmpty() && CloudSync.send(c.seal(forCloud(payload).toString().toByteArray()), relayTargets)) {
            reached += relayTargets
        }
    }

    private fun write(host: InetAddress, port: Int, frame: ByteArray) {
        val s = Socket()
        // Writes have no timeout of their own: if the device vanishes mid-transfer (Wi-Fi dropped),
        // close the socket so this single sender thread doesn't hang for minutes.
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
        Log.w(TAG, "send $type to $id failed", e)
        lanLost(id, link.host, link.port, e.message)
        false
    }

    /**
     * [id] stopped answering at [host]. Forget the stale address so the next messages go straight to
     * the relay (and, on a trusted Wi-Fi, so it counts as missing and internet sync comes on); mDNS
     * discovery sets it again as soon as the device shows up on this network.
     */
    private fun lanLost(id: String, host: InetAddress, port: Int, why: String?) {
        val name = _peers.value[id]?.name ?: "your device"
        var lost = false
        _status.update {
            val l = it.links[id]
            lost = l != null && l.host == host
            if (!lost) it
            else it.copy(
                links = it.links + (id to l!!.copy(host = null)),
                lastError = if (CloudSync.state.value.connected) null else "Can't reach $name: $why",
            )
        }
        // Already at another address (it came back meanwhile): nothing was lost.
        if (!lost) return
        // Lost the LAN route. The device usually comes back at the same address (a brief Wi-Fi stall),
        // which mDNS won't report again, so keep knocking there; also rescan in case it moved, and
        // fall back to Wi-Fi Direct if it's really gone and we're mirroring or casting with it.
        scheduleReconnect(id, host, port)
        rediscoverSoon()
        // Most drops are a few seconds' Wi-Fi stall that the retries above ride out; only then try
        // Wi-Fi Direct, which splits the radio between two channels while it's up.
        scheduleDirectCheck(LAN_DROP_DIRECT_DELAY_MS)
    }

    /** A device on this network that's been quiet this long gets a knock at its address, to see it's still there. */
    private const val LAN_PROBE_MS = 2 * 60_000L

    /** Device id -> when it last took a message from us on this network or answered a knock. */
    private val lanReached = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private var lanProbe: java.util.concurrent.ScheduledFuture<*>? = null

    /**
     * A device that leaves this network (a phone gone out on mobile data) doesn't say so, and its
     * address would stay until a send to it failed. Until then it counts as reachable here, so on a
     * trusted Wi-Fi internet sync stays off and what it sends us through the relay never arrives.
     * Every [LAN_PROBE_MS], knock at the address of each device that's been quiet that long (a bare
     * connect, nothing sent): no answer means it left. The timer only runs while the device is awake,
     * so it never wakes it up.
     */
    private fun startLanProbe() {
        lanProbe?.cancel(false)
        lanProbe = timeouts.scheduleWithFixedDelay({ io.execute { probeLan() } }, LAN_PROBE_MS, LAN_PROBE_MS, TimeUnit.MILLISECONDS)
    }

    /** Knocks at the devices quiet for [LAN_PROBE_MS], or at every one with [all]. */
    private fun probeLan(all: Boolean = false) {
        if (!_status.value.running) return
        val now = System.currentTimeMillis()
        for ((id, link) in _status.value.links) {
            val host = link.host ?: continue
            if (_peers.value[id]?.active == false) continue
            if (!all && now - maxOf(link.lanSeen, lanReached[id] ?: 0L) < LAN_PROBE_MS) continue
            try {
                Socket().use { it.connect(InetSocketAddress(host, link.port), 3000) }
                lanReached[id] = System.currentTimeMillis()
            } catch (e: Exception) {
                Log.i(TAG, "$id no longer answers at ${host.hostAddress}: ${e.message}")
                lanLost(id, host, link.port, e.message)
            }
        }
    }

    /** Devices that dropped off this network, being retried at their last address. */
    private val reconnects = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.ScheduledFuture<*>>()

    /**
     * Says hello to [id] at its last address with backoff (3 s, 6 s, 12 s… then every minute, for
     * about a quarter of an hour) until it answers; its reply restores the link.
     */
    private fun scheduleReconnect(id: String, host: InetAddress, port: Int, attempt: Int = 0) {
        if (!_status.value.running || attempt > 20) { reconnects.remove(id); return }
        if (attempt == 0) reconnects.remove(id)?.cancel(false)
        val delay = (3_000L shl attempt.coerceAtMost(4)).coerceAtMost(60_000L)
        reconnects[id] = timeouts.schedule({
            if (_status.value.links[id]?.host != null) {
                reconnects.remove(id)
            } else {
                helloAt(host, port)
                scheduleReconnect(id, host, port, attempt + 1)
            }
        }, delay, TimeUnit.MILLISECONDS)
    }

    @Volatile private var lastRediscover = 0L

    /** A fresh mDNS scan (forgetting what it already reported), at most every 30 s. */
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

    /** The relay counts against the Firebase quota: leave out big player artwork (the thumbnail stays). */
    private fun forCloud(payload: JSONObject): JSONObject {
        val copy = JSONObject(payload.toString())
        fun strip(m: JSONObject?) { m?.optJSONObject("media")?.remove("art") }
        strip(copy)
        copy.optJSONArray("items")?.let { items -> for (i in 0 until items.length()) strip(items.optJSONObject(i)) }
        return copy
    }

    /**
     * Names of the devices a send reaches right now, for the Sent history ("Tab S11, A17").
     * [restrictTo] limits it to an app's routed devices (null = all).
     */
    fun recipientSummary(restrictTo: Set<String>? = null): String? {
        val links = _status.value.links
        val reachable = _peers.value.values.filter {
            it.active && (restrictTo == null || it.id in restrictTo) &&
                (links[it.id]?.local == true || System.currentTimeMillis() - (links[it.id]?.cloudSeen ?: 0) < ONLINE_WINDOW_MS)
        }
        return reachable.joinToString(", ") { it.name }.ifEmpty { null }
    }

    /** True if [pkg] is routed to device [id] (apps with no restriction go everywhere). */
    private fun routeIncludes(pkg: String, id: String): Boolean =
        routeFor(pkg)?.contains(id) ?: true

    /** Every device we currently sync with, by id. */
    private fun syncTargets(): Set<String> =
        (_peers.value.values.filter { it.active }.map { it.id } + _status.value.links.keys + CloudSync.state.value.members.keys).toSet() - myId

    fun sendTest() = send(JSONObject().put("t", "test"))

    /** Re-send the full set after settings change so the others add/remove mirrors to match. */
    fun resync() = io.execute {
        sendSnapshot(to = null)
        sendApps(to = null)
    }

    /**
     * Ask device [id] to turn syncing of [pkg] on/off over there. Kept in a persistent queue
     * until it confirms (via its next "apps" message), so it survives the device being offline.
     */
    fun requestRemoteAllow(id: String, pkg: String, on: Boolean) {
        updatePeer(id) { it.copy(pending = it.pending + (pkg to on)) }
        sendTo(id, JSONObject().put("t", "allow").put("pkg", pkg).put("on", on))
    }

    private fun flushPending(id: String) {
        _peers.value[id]?.pending?.forEach { (pkg, on) ->
            sendTo(id, JSONObject().put("t", "allow").put("pkg", pkg).put("on", on))
        }
    }

    private fun sendApps(to: String?) {
        val payload = JSONObject().put("t", "apps")
            .put("installed", JSONArray(SyncPrefs.launcherPackages(app).toList()))
            .put("allowed", JSONArray(SyncPrefs.allowed(app).toList()))
            // Devices the user turned off here, so they stop sending to us.
            .put("off", JSONArray(_peers.value.values.filterNot { it.enabled }.map { it.id }))
            .put("tablet", isTablet())
            .put("account", CloudSync.state.value.email ?: JSONObject.NULL)
        if (to == null) send(payload) else sendTo(to, payload)
    }

    private fun onPeerApps(id: String, msg: JSONObject) {
        val installed = msg.optJSONArray("installed").strings()
        val allowed = msg.optJSONArray("allowed").strings()
        val blocksUs = myId in msg.optJSONArray("off").strings()
        val wasBlocking = _peers.value[id]?.blocksUs == true
        updatePeer(id) { p ->
            p.copy(
                installed = installed,
                allowed = allowed,
                blocksUs = blocksUs,
                tablet = msg.optBoolean("tablet"),
                pc = msg.optBoolean("pc"),
                account = msg.optString("account").takeIf { !msg.isNull("account") && it.isNotEmpty() },
                // Drop queued requests it has now applied.
                pending = p.pending.filterNot { (pkg, on) -> (pkg in allowed) == on || pkg !in installed },
            )
        }
        when {
            blocksUs && !wasBlocking -> Mirror.removeFrom(app, id)
            // Turned back on over there: swap fresh state.
            !blocksUs && wasBlocking -> sendHello(reply = false, to = id)
        }
    }

    private fun onRemoteAllow(msg: JSONObject) {
        val pkg = msg.optString("pkg").ifEmpty { return }
        SyncPrefs.setAllowed(app, pkg, msg.optBoolean("on"))
        _localAllowedVersion.update { it + 1 }
        resync() // pushes current notifications for that app + confirms via "apps"
    }

    private fun sendHello(reply: Boolean, to: String? = null) {
        val payload = JSONObject().put("t", "hello").put("reply", reply)
        if (to == null) send(payload) else sendTo(to, payload)
    }

    /** First contact with a device found on this network: we don't know its id yet, only its address. */
    private fun helloAt(host: InetAddress, port: Int, reply: Boolean = false, on: java.util.concurrent.Executor = sender) = on.execute {
        val c = crypto ?: return@execute
        val frame = c.seal(stamp(JSONObject().put("t", "hello").put("reply", reply), to = null).toString().toByteArray())
        runCatching { write(host, port, frame) }.onFailure { Log.w(TAG, "hello to $host failed", it) }
    }

    private fun sendSnapshot(to: String?) {
        val items = MirrorListenerService.instance?.snapshot() ?: return
        // Each device gets only the apps routed to it.
        fun snapshotFor(id: String) = JSONArray(items.filter { routeIncludes(it.optString("pkg"), id) })
        if (to != null) sendTo(to, JSONObject().put("t", "sync").put("items", snapshotFor(to)))
        else syncTargets().forEach { id -> sendTo(id, JSONObject().put("t", "sync").put("items", snapshotFor(id))) }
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

    /**
     * The relay (re)connected: swap fresh state with the devices that aren't on this network. They
     * connect at about the same time, so wait a moment and skip it if one already said hello (each
     * hello costs a full snapshot of quota).
     */
    private fun helloViaRelay() {
        scope.launch {
            delay((500L..2500L).random())
            val links = _status.value.links
            val elsewhere = CloudSync.state.value.members.keys.any { it != myId && links[it]?.local != true }
            if (elsewhere && System.currentTimeMillis() - lastHelloAt > 10_000) sendHello(reply = false)
        }
    }

    /** A sealed frame that came through the internet relay. */
    private fun onCloudFrame(frame: ByteArray) = io.execute {
        val plain = crypto?.open(frame) ?: run {
            Log.w(TAG, "Dropped relayed frame: bad key")
            return@execute
        }
        val msg = runCatching { JSONObject(String(plain)) }.getOrNull() ?: return@execute
        onMessage(msg, from = null)
    }

    /** [from] is the sender's LAN address, or null when it came through the internet relay. */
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

        val now = System.currentTimeMillis()
        val name = msg.optString("name", "Device")
        val direct = WifiDirect.isDirectAddress(from)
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
        // Persisting on every message would be wasteful: only when the name changes or a minute passed.
        val known = _peers.value[senderId]
        if (known == null || known.name != name || now - known.lastSeen > 60_000) {
            updatePeer(senderId) { it.copy(name = name, lastSeen = now) }
        }
        // Reached a device on the LAN: once they're all reachable, stop scanning.
        if (from != null && !direct) {
            stopDiscoveryIfSettled()
        }

        val t = msg.optString("t")
        // Turned off here: only its name, on/off state, and the separately-consented sharing get through.
        if (t !in CONTROL && !t.startsWith("share") && t != "shared" && _peers.value[senderId]?.enabled == false) return

        when (t) {
            "shareReq" -> {
                _pendingShareRequests.update { it + (senderId to name) }
                SharingNotice.postRequest(app, name)
            }
            "shareGrant" -> Sharing.markGranted(senderId, name)
            "shareDeny" -> Sharing.markDenied(senderId)
            // The device stopped sharing with us, or we asked it to stop sending.
            "shareStop" -> Sharing.markStopped(senderId)
            // The viewer cancelled: stop sharing with it.
            "shareCancel" -> {
                setShared(senderId, false)
                refreshSharingNotice()
            }
            "shared" -> Sharing.add(senderId, name, msg)
            "hello" -> {
                lastHelloAt = now
                // A hello over Wi-Fi Direct is answered over it too (not the Wi-Fi, which sending
                // prefers): that's how the device that joined learns the link works.
                if (!msg.optBoolean("reply")) {
                    if (direct && from != null) helloAt(from, msg.optInt("port"), reply = true)
                    else sendHello(reply = true, to = senderId)
                }
                sendSnapshot(to = senderId)
                sendApps(to = senderId)
                flushPending(senderId)
                ConnectedDevices.onPeerHello(senderId)
                IntelligenceSync.onPeerHello(app, senderId)
                // A PC back after being off: what it missed meanwhile.
                if (_peers.value[senderId]?.pc == true) PcOutbox.flush(app, senderId)
            }
            "apps" -> {
                onPeerApps(senderId, msg)
                // Its "apps" is how we learn it's a PC (a first hello can come before it).
                if (msg.optBoolean("pc")) PcOutbox.flush(app, senderId)
            }
            "allow" -> onRemoteAllow(msg)
            "screenReq", "screenOffer" -> ScreenMirror.onMessage(app, senderId, name, msg)
            "screenDeny", "screenEnd" -> {
                ScreenMirror.onMessage(app, senderId, name, msg)
                endDirectHold(senderId)
            }
            "castReq", "castOffer" -> AppCast.onMessage(app, senderId, name, msg)
            "castDeny", "castEnd" -> {
                AppCast.onMessage(app, senderId, name, msg)
                endDirectHold(senderId)
            }
            // Another device is being a Miracast display: a phone's own Wi-Fi Direct group would make
            // Samsung DeX and Smart View ask to turn Wi-Fi Direct off before they can reach it.
            "p2pHold" -> WifiDirect.hold(msg.optBoolean("on"))
            // Another device is linking over Wi-Fi Direct for mirroring or casting with us: link too.
            // (Older versions also asked for it to sync notifications: those asks carry no host and are ignored.)
            "direct" -> msg.optString("host").ifEmpty { null }?.let {
                // One that waited in a queue while the devices couldn't reach each other is stale.
                if (now - msg.optLong("ts") > DIRECT_ASK_FRESH_MS) return@let
                // Keep the link up for it while its session starts here, if it hasn't yet.
                if (senderId !in sessionPeers()) directHeld = holdDirect(senderId)
                checkDirect(streamHost = it)
            }
            "post" -> {
                localize(msg, senderId)
                History.record(app, History.Direction.Received, senderId, name, msg)
                Mirror.post(app, msg, silent = false)
            }
            "remove" -> Mirror.cancel(app, Mirror.localKey(senderId, msg.optString("key")))
            "detach" -> Mirror.detach(app, Mirror.localKey(senderId, msg.optString("key")))
            "sync" -> {
                val items = msg.optJSONArray("items") ?: JSONArray()
                for (i in 0 until items.length()) items.optJSONObject(i)?.let { item ->
                    // Items inside a snapshot don't carry the sender's name like single posts do.
                    localize(item, senderId).put("name", name)
                    History.record(app, History.Direction.Received, senderId, name, item)
                }
                Mirror.replaceAll(app, senderId, items)
            }
            "fileReq", "fileOffer", "fileDeny", "fileEnd" -> FileShare.onMessage(app, senderId, name, msg)
            "devices", "devicesReq" -> ConnectedDevices.onMessage(senderId, name, msg)
            "intelligence", "intelligenceReq",
            "intelCap", "intelCapReq",
            "intelIndexSync", "intelIndexReq",
            "intelOffloadBatch", "intelOffloadResult", "intelOffloadBusy",
            "intelLlmReq", "intelLlmRes" ->
                IntelligenceSync.onMessage(app, senderId, name, msg)
            // Smart Calendar Sync on a PC: its calendars here, an event to add, change or remove.
            "calList", "calPut", "calDel", "calCheck", "calEvents" -> PhoneCalendar.onMessage(app, senderId, name, msg)
            // Smart Calendar Sync on a PC: the daily summary, or how a calendar update asked from here went.
            "calDigest", "calRunDone", "calReview" -> PhoneCalendar.onPcMessage(app, name, msg)
            "calAnswer" -> PcAssistant.onAnswer(name, msg)
            "dismiss" -> MirrorListenerService.instance?.dismissOriginal(msg.optString("key"))
            "test" -> Mirror.postTest(app, name)
            "reply" -> onReply(senderId, msg)
            "media" -> MirrorListenerService.instance?.mediaCommand(msg.optString("key"), msg.optString("cmd"), msg.optLong("pos"))
            "act" -> MirrorListenerService.instance?.pressAction(msg.optString("key"), msg.optInt("i", -1))
            "replied" -> if (!msg.optBoolean("ok")) {
                Mirror.showReply(app, Mirror.localKey(senderId, msg.optString("key")), msg.optString("text"), failed = true)
            }
        }
    }

    /** Mirrors are keyed by origin device too: two devices can post notifications with the same key. */
    private fun localize(m: JSONObject, origin: String): JSONObject =
        m.put("key", Mirror.localKey(origin, m.optString("key"))).put("origin", origin)

    /** Another device's user replied to one of our chats from their mirror: send it through the real app here. */
    private fun onReply(senderId: String, msg: JSONObject) {
        val key = msg.optString("key")
        val text = msg.optString("text")
        val ok = key.isNotEmpty() && text.isNotBlank() &&
            MirrorListenerService.instance?.reply(key, text) == true
        sendTo(senderId, JSONObject().put("t", "replied").put("key", key).put("text", text).put("ok", ok))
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

    /**
     * Starts mDNS scanning if it isn't already, and (re)arms the window after which it stops to save
     * battery. Continuous scanning keeps the Wi-Fi radio busy, so once every device is reachable we
     * stop (see [stopDiscoveryIfSettled]); we resume on the triggers that might bring a new one in.
     */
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
                    // Forget it so that a re-announcement (e.g. after the device restarts) gets resolved again.
                    synchronized(this@SyncEngine) {
                        resolving.remove(info.serviceName)?.let { runCatching { nsd?.unregisterServiceInfoCallback(it) } }
                        lanAddresses.remove(info.serviceName)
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

    /** Stop scanning once every device we sync with is reachable on this network — nothing left to find. */
    @Synchronized
    private fun stopDiscoveryIfSettled() {
        val enabled = _peers.value.values.filter { it.active }
        if (enabled.isNotEmpty() && enabled.all { _status.value.links[it.id]?.host != null }) stopDiscovery()
    }

    /** Fresh scan (new window): the network changed or the app came to the foreground. */
    @Synchronized
    private fun rediscover() {
        if (!_status.value.running) return
        stopDiscovery()
        ensureDiscovery()
    }

    /** The app is on screen: make sure we're looking for devices again (cheap if already scanning). */
    fun wake() = io.execute {
        synchronized(this@SyncEngine) { if (_status.value.running && discovery == null) ensureDiscovery() }
        refreshNetwork() // location access may have been granted in system settings meanwhile
        scheduleDirectCheck()
        probeLan() // the ones that went quiet while this device slept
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

    /** A device of our group showed up on this network. Its reply to our hello tells us who it is. */
    private fun onDeviceAddress(serviceName: String, host: InetAddress, port: Int) {
        synchronized(this) {
            if (lanAddresses[serviceName] == host to port) return
            lanAddresses[serviceName] = host to port
        }
        _status.update { it.copy(lastEvent = "Found a device at ${host.hostAddress}") }
        helloAt(host, port)
    }

    // ------------------------------------------------------------ internet fallback

    /** A device unreachable locally this long turns internet sync on, even on a trusted Wi-Fi. */
    private const val FALLBACK_ON_MS = 20_000L

    /** Everyone reachable locally again this long turns that fallback back off (no flapping). */
    private const val FALLBACK_OFF_MS = 30_000L

    private var reachJob: Job? = null
    private var reachRecheck: java.util.concurrent.ScheduledFuture<*>? = null
    /** Since when some device has had no local link (0 = none missing). */
    @Volatile private var gapSince = 0L
    /** Since when every device has been reachable locally again (0 = not all reachable). */
    @Volatile private var closedSince = 0L

    /**
     * Follows whether every device we sync with is reachable on this network or over Wi-Fi Direct,
     * and asks [CloudSync] for the internet relay when one hasn't been for a while.
     */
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

    /** The device the user just asked to mirror or cast with, while it isn't reachable otherwise, and until when. */
    @Volatile private var directAsked: Pair<String, Long>? = null

    /**
     * The device that asked us to link for a session that hasn't started here yet, and until when.
     * Unlike [directAsked], it only keeps the link up: asking back would make the two devices keep
     * asking each other.
     */
    @Volatile private var directHeld: Pair<String, Long>? = null

    /** The user wants to mirror or cast with [peer], which isn't on this Wi-Fi: link over Wi-Fi Direct now. */
    fun linkForStreaming(peer: String) {
        // The Windows app has no Wi-Fi Direct: its screen sharing always goes over the Wi-Fi.
        if (isPc(peer)) return
        directAsked = holdDirect(peer)
        scheduleDirectCheck(0)
    }

    /** A hold on a Wi-Fi Direct link with [peer] for a session about to start; checks again when it runs out. */
    private fun holdDirect(peer: String): Pair<String, Long> {
        timeouts.schedule({ scheduleDirectCheck(0) }, DIRECT_ASKED_HOLD_MS + 1_000, TimeUnit.MILLISECONDS)
        return peer to System.currentTimeMillis() + DIRECT_ASKED_HOLD_MS
    }

    /** [peer] ended or turned down the session we kept a link up for before it started here: let the link go. */
    private fun endDirectHold(peer: String) {
        if (directHeld?.first != peer) return
        directHeld = null
        scheduleDirectCheck()
    }

    private fun Pair<String, Long>?.activePeer() = this?.takeIf { it.second > System.currentTimeMillis() }?.first

    /** Check soon whether Wi-Fi Direct is needed; repeated triggers merge into one check. */
    @Synchronized
    fun scheduleDirectCheck(delayMs: Long = DIRECT_CHECK_DELAY_MS) {
        if (!_status.value.running) return
        directCheck?.cancel(false)
        directCheck = timeouts.schedule({ checkDirect() }, delayMs, TimeUnit.MILLISECONDS)
    }

    /**
     * Wi-Fi Direct is only for screen mirroring and app casting: while a session runs, link with the
     * device on the other end, whatever the network (the user started it); otherwise close our group.
     * Notifications never use it. The device with the lowest id hosts; the other joins. [streamHost]
     * is the host the other device picked when it asked us to link.
     */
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

    /** Devices this one is mirroring or casting with (or about to): each gets a Wi-Fi Direct link meanwhile. */
    private fun streamPeers(): Set<String> = (sessionPeers() + listOfNotNull(directAsked.activePeer())).filterNot(::isPc).toSet()

    /** The Windows app, which streams over the Wi-Fi only. */
    fun isPc(id: String) = _peers.value[id]?.pc == true

    /** Devices with a mirroring or casting session actually running (or waiting to) with this one. */
    private fun sessionPeers(): Set<String> = listOfNotNull(
        ScreenMirror.sharing.value?.peer, ScreenMirror.viewing.value?.peer, ScreenMirror.waiting.value?.peer,
        AppCast.casting.value?.peer, AppCast.viewing.value?.peer, AppCast.waiting.value?.peer,
    ).filter { it != myId }.toSet()

    private var streamsJob: Job? = null
    private var directLinkJob: Job? = null

    /** A mirroring or casting session started or ended: link over Wi-Fi Direct for it, or let the link go. */
    private fun watchStreams() {
        streamsJob?.cancel()
        streamsJob = scope.launch {
            combine(
                ScreenMirror.sharing, ScreenMirror.viewing, ScreenMirror.waiting,
                AppCast.casting, AppCast.viewing, AppCast.waiting,
            ) { sessionPeers() }
                .distinctUntilChanged()
                .drop(1)
                // Ended: wait a moment before letting the link go, since a session passes through
                // "nothing" between waiting and viewing (or when a cast switches apps).
                .collect {
                    // The session the link was asked for has started: from now on it's what keeps the link.
                    if (it.isNotEmpty()) { directAsked = null; directHeld = null }
                    scheduleDirectCheck(if (it.isNotEmpty()) 0 else DIRECT_CHECK_DELAY_MS)
                }
        }
        // Our group closed: the devices' Wi-Fi Direct addresses are gone with it, so stop using them
        // (and let the next session link again instead of thinking it's still linked).
        scope.launch {
            WifiDirect.state.map { it.linked }.distinctUntilChanged().filter { !it }.collect {
                _status.update { s -> s.copy(links = s.links.mapValues { it.value.copy(direct = null) }) }
            }
        }.also { directLinkJob = it }
    }

    /** Our Wi-Fi Direct group is up: listen on its fixed port and, unless we host it, say hello to the host. */
    private fun onDirectLinked(hostAddress: InetAddress?) = io.execute {
        openFixedPort()
        if (hostAddress != null) helloAt(hostAddress, DIRECT_PORT)
    }

    /**
     * Listen on [DIRECT_PORT] as well as the random port mDNS announces. It's how a device reaches
     * another one without mDNS: the Wi-Fi Direct host, or the phone whose hotspot it's on.
     */
    @Synchronized
    private fun openFixedPort() {
        if (directServer != null || !_status.value.running) return
        directServer = runCatching { ServerSocket(DIRECT_PORT) }
            .onFailure { Log.w(TAG, "fixed port busy", it) }
            .getOrNull()
            ?.also { ss -> io.execute { acceptLoop(ss) } }
    }

    @Volatile private var lastGatewayHello: InetAddress? = null

    /**
     * On a hotspot (a metered Wi-Fi), the device sharing it is the gateway, and Android doesn't
     * announce our service on a hotspot, so mDNS never finds it there. Say hello to the gateway on
     * the fixed port once: if it's one of our devices, it answers and the two link over the hotspot.
     * The hello is sealed with the pairing key, so anything else (a router) learns nothing from it.
     */
    private fun helloGatewayIfHotspot(caps: NetworkCapabilities?, lp: LinkProperties?) {
        val onHotspot = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        val gateway = lp?.routes?.firstOrNull { it.isDefaultRoute && it.gateway is java.net.Inet4Address }?.gateway
        if (!onHotspot || gateway == null) { if (!onHotspot) lastGatewayHello = null; return }
        if (gateway == lastGatewayHello) return
        lastGatewayHello = gateway
        Log.i(TAG, "on a hotspot, saying hello to the gateway")
        // Off the sender thread: a router that drops the connection would hold it for seconds.
        helloAt(gateway, DIRECT_PORT, on = io)
    }

    /** The Nearby devices permission changed. */
    fun directSettingsChanged() {
        WifiDirect.refresh()
        scheduleDirectCheck(500)
    }

    /** Capabilities of the current default network, as last reported by [watchNetwork]'s callback. */
    @Volatile private var networkCaps: NetworkCapabilities? = null

    /** Tells [CloudSync] whether we're on Wi-Fi, which one, and whether it's trusted, for automatic internet sync. */
    private fun reportNetwork(caps: NetworkCapabilities?) {
        val wifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val ssid = if (wifi) ssidOf(caps) else null
        CloudSync.setNetwork(wifi, ssid, trusted = ssid != null && ssid in SyncPrefs.trustedNetworks(app))
    }

    /** The Wi-Fi's name; null when Android hides it (no location access, or location turned off). */
    private fun ssidOf(caps: NetworkCapabilities): String? {
        val raw = (caps.transportInfo as? WifiInfo)?.ssid ?: return null
        if (raw == WifiManager.UNKNOWN_SSID) return null
        return raw.removeSurrounding("\"").takeIf { it.isNotBlank() }
    }

    /** The trusted networks list changed: re-check the current one. */
    fun trustedNetworksChanged() = reportNetwork(networkCaps)

    /**
     * Location access was just granted (or might have been, in system settings): Android only adds
     * the Wi-Fi's name to callbacks registered after that, so register again if it's still hidden.
     */
    @Synchronized
    fun refreshNetwork() {
        val s = CloudSync.state.value
        if (!_status.value.running || networkCallback == null || !s.onWifi || s.network != null) return
        runCatching { app.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback!!) }
        watchNetwork()
    }

    /** Re-run discovery whenever the device joins a (new) network, and track Wi-Fi for auto internet sync. */
    private fun watchNetwork() {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        // With location access, this flag makes Android include the Wi-Fi's name (for trusted networks).
        val cb = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
            private var first = true
            override fun onAvailable(network: Network) {
                if (first) { first = false; return }
                io.execute { rediscover() }
                // Another default network: when Wi-Fi went and mobile data took over, Android may report
                // only this, not onLost, so the addresses we had on the Wi-Fi would stay. Knock at all
                // of them now; the ones still answering (a device on our hotspot) stay.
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
                // Wi-Fi Direct links don't go through this network, so they stay.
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
