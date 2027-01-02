package com.deangelis.bes.plugin.notifications

import android.content.Context
import com.deangelis.bes.plugin.api.BesCoreClient
import com.deangelis.bes.plugin.api.PeerVia
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Coordinates all notification sync, routing, peer app lists, outbox flushing, and debug sharing
 * inside the standalone Notification sync plugin.
 */
object NotifHub {
    private val io = Executors.newCachedThreadPool()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val peerLock = Any()

    private val _sharedWith = MutableStateFlow<Set<String>>(emptySet())
    val sharedWith: StateFlow<Set<String>> = _sharedWith

    private val _pendingShareRequests = MutableStateFlow<Map<String, String>>(emptyMap())
    val pendingShareRequests: StateFlow<Map<String, String>> = _pendingShareRequests

    private val _peerApps = MutableStateFlow<Map<String, NotifPrefs.PeerApps>>(emptyMap())
    val peerApps: StateFlow<Map<String, NotifPrefs.PeerApps>> = _peerApps

    private val _localAllowedVersion = MutableStateFlow(0)
    val localAllowedVersion: StateFlow<Int> = _localAllowedVersion

    @Volatile private var initialized = false

    fun init(ctx: Context) {
        val app = ctx.applicationContext
        NotifPrefs.migrateIfNeeded(app)
        if (!initialized) {
            synchronized(this) {
                if (!initialized) {
                    _sharedWith.value = NotifPrefs.sharedWith(app)
                    _peerApps.value = NotifPrefs.peerApps(app)
                    History.load(app)
                    ApprovalManager.init(app)
                    initialized = true
                }
            }
        }
        refreshSharingNotice(app)
    }

    private fun updatePeerApps(ctx: Context, id: String, f: (NotifPrefs.PeerApps) -> NotifPrefs.PeerApps) {
        val app = ctx.applicationContext
        synchronized(peerLock) {
            val current = _peerApps.value
            val before = current[id] ?: NotifPrefs.PeerApps()
            val after = f(before)
            if (after == before && id in current) return
            val map = current + (id to after)
            _peerApps.value = map
            NotifPrefs.setPeerApps(app, map)
        }
    }

    private fun setShared(ctx: Context, id: String, on: Boolean) {
        val app = ctx.applicationContext
        NotifPrefs.setSharedWith(app, id, on)
        _sharedWith.value = NotifPrefs.sharedWith(app)
    }

    fun sharingNames(ctx: Context): List<String> {
        val peers = BesCoreClient.state.value.peers
        return NotifPrefs.sharedWith(ctx).mapNotNull { peers[it]?.name ?: Sharing.active.value[it] }
    }

    private fun refreshSharingNotice(ctx: Context) = SharingNotice.refreshActive(ctx, sharingNames(ctx))

    fun requestShare(ctx: Context, id: String) {
        val name = BesCoreClient.state.value.peers[id]?.name ?: "Device"
        Sharing.markRequested(id, name)
        BesCoreClient.sendTo(ctx, id, JSONObject().put("t", "shareReq"))
    }

    fun cancelShare(ctx: Context, id: String) {
        Sharing.markStopped(id)
        BesCoreClient.sendTo(ctx, id, JSONObject().put("t", "shareCancel"))
    }

    fun grantShare(ctx: Context, id: String) {
        val app = ctx.applicationContext
        setShared(app, id, true)
        _pendingShareRequests.update { it - id }
        SharingNotice.cancelRequest(app)
        refreshSharingNotice(app)
        BesCoreClient.sendTo(app, id, JSONObject().put("t", "shareGrant"))
    }

    fun denyShare(ctx: Context, id: String) {
        val app = ctx.applicationContext
        _pendingShareRequests.update { it - id }
        SharingNotice.cancelRequest(app)
        BesCoreClient.sendTo(app, id, JSONObject().put("t", "shareDeny"))
    }

    fun stopSharing(ctx: Context, id: String) {
        val app = ctx.applicationContext
        setShared(app, id, false)
        refreshSharingNotice(app)
        BesCoreClient.sendTo(app, id, JSONObject().put("t", "shareStop"))
    }

    fun stopAllSharing(ctx: Context) {
        val app = ctx.applicationContext
        NotifPrefs.sharedWith(app).forEach { stopSharing(app, it) }
    }

    fun shareNotification(ctx: Context, payload: JSONObject) {
        val targets = NotifPrefs.sharedWith(ctx)
        if (targets.isEmpty()) return
        payload.put("t", "shared")
        targets.forEach { BesCoreClient.sendTo(ctx, it, JSONObject(payload.toString())) }
    }

    // --------------------------------------------------------- routing & sending

    fun routeFor(ctx: Context, pkg: String): Set<String>? =
        if (pkg in NotifPrefs.allowed(ctx)) NotifPrefs.targetsFor(ctx, pkg)
        else BesCoreClient.state.value.peers.values.filter { it.pc }.map { it.id }.toSet()

    fun pcsFor(ctx: Context, pkg: String): Set<String> {
        val route = routeFor(ctx, pkg)
        return BesCoreClient.state.value.peers.values
            .filter { it.pc && it.active && (route == null || it.id in route) }
            .map { it.id }
            .toSet()
    }

    private fun routeIncludes(ctx: Context, pkg: String, peerId: String): Boolean =
        routeFor(ctx, pkg)?.contains(peerId) ?: true

    fun recipientSummary(restrictTo: Set<String>? = null): String? {
        val reachable = BesCoreClient.state.value.peers.values.filter {
            it.active && (restrictTo == null || it.id in restrictTo) && it.online
        }
        return reachable.joinToString(", ") { it.name }.ifEmpty { null }
    }

    fun sendForAppTracked(ctx: Context, pkg: String, payload: JSONObject, onDelivered: (Set<String>) -> Unit) {
        io.execute {
            val route = routeFor(ctx, pkg)
            val activePeers = BesCoreClient.state.value.peers.values.filter { it.active }
            val targets = if (route == null) activePeers else activePeers.filter { it.id in route }
            val reached = mutableSetOf<String>()
            targets.forEach { peer ->
                if (peer.online && BesCoreClient.sendTo(ctx, peer.id, JSONObject(payload.toString()))) {
                    reached += peer.id
                }
            }
            // If we have no known peers yet (fresh link), fall back to broadcast send.
            if (activePeers.isEmpty() && route == null) {
                BesCoreClient.send(ctx, payload)
            }
            onDelivered(reached)
        }
    }

    fun sendBack(ctx: Context, localKey: String, payload: JSONObject, onResult: ((Boolean) -> Unit)? = null) {
        val (origin, key) = Mirror.splitKey(localKey) ?: run { onResult?.invoke(false); return }
        io.execute {
            val ok = BesCoreClient.sendTo(ctx, origin, payload.put("key", key))
            onResult?.invoke(ok)
        }
    }

    fun sendBackWhenConnected(
        ctx: Context,
        localKey: String,
        payload: JSONObject,
        timeoutMs: Long = 15_000,
        onResult: (Boolean) -> Unit,
    ) {
        val origin = Mirror.splitKey(localKey)?.first ?: return onResult(false)
        val app = ctx.applicationContext
        BesCoreClient.wakeAndStart(app)
        scope.launch {
            val found = withTimeoutOrNull(timeoutMs) {
                while (BesCoreClient.state.value.peers[origin]?.online != true && !BesCoreClient.state.value.cloudActive) {
                    delay(250)
                }
            } != null
            if (found) sendBack(app, localKey, payload, onResult) else onResult(false)
        }
    }

    fun sendTest(ctx: Context) = io.execute { BesCoreClient.send(ctx, JSONObject().put("t", "test")) }

    fun resync(ctx: Context) = io.execute {
        val app = ctx.applicationContext
        sendSnapshot(app, to = null)
        sendApps(app, to = null)
    }

    fun sendApps(ctx: Context, to: String?) {
        val app = ctx.applicationContext
        val payload = JSONObject().put("t", "apps")
            .put("installed", JSONArray(NotifPrefs.launcherPackages(app).toList()))
            .put("allowed", JSONArray(NotifPrefs.allowed(app).toList()))
        if (to == null) BesCoreClient.send(app, payload) else BesCoreClient.sendTo(app, to, payload)
    }

    fun sendSnapshot(ctx: Context, to: String?) {
        val app = ctx.applicationContext
        val items = MirrorListenerService.instance?.snapshot() ?: return
        fun snapshotFor(id: String) = JSONArray(items.filter { routeIncludes(app, it.optString("pkg"), id) })
        if (to != null) {
            BesCoreClient.sendTo(app, to, JSONObject().put("t", "sync").put("items", snapshotFor(to)))
        } else {
            BesCoreClient.state.value.peers.values.filter { it.active }.forEach { p ->
                BesCoreClient.sendTo(app, p.id, JSONObject().put("t", "sync").put("items", snapshotFor(p.id)))
            }
        }
    }

    fun requestRemoteAllow(ctx: Context, peerId: String, pkg: String, on: Boolean) {
        updatePeerApps(ctx, peerId) { it.copy(pending = it.pending + (pkg to on)) }
        io.execute {
            BesCoreClient.sendTo(ctx, peerId, JSONObject().put("t", "allow").put("pkg", pkg).put("on", on))
        }
    }

    private fun flushPending(ctx: Context, peerId: String) {
        _peerApps.value[peerId]?.pending?.forEach { (pkg, on) ->
            BesCoreClient.sendTo(ctx, peerId, JSONObject().put("t", "allow").put("pkg", pkg).put("on", on))
        }
    }

    // --------------------------------------------------------- lifecycle & incoming

    fun onPeerHello(ctx: Context, peerId: String) {
        val app = ctx.applicationContext
        init(app)
        io.execute {
            sendSnapshot(app, to = peerId)
            sendApps(app, to = peerId)
            flushPending(app, peerId)
            if (BesCoreClient.state.value.peers[peerId]?.pc == true) {
                PcOutbox.flush(app, peerId)
            }
            ApprovalManager.onPeerHello(app, peerId)
        }
    }

    fun onPeerRemoved(ctx: Context, peerId: String) {
        val app = ctx.applicationContext
        init(app)
        PcOutbox.forget(app, peerId)
        ApprovalManager.onPeerRemoved(app, peerId)
        Mirror.removeFrom(app, peerId)
        synchronized(peerLock) {
            val map = _peerApps.value - peerId
            _peerApps.value = map
            NotifPrefs.setPeerApps(app, map)
        }
        if (peerId in NotifPrefs.sharedWith(app)) stopSharing(app, peerId)
        if (peerId in Sharing.active.value || peerId in Sharing.pending.value) cancelShare(app, peerId)
        _pendingShareRequests.update { it - peerId }
    }

    fun onPeerEnabledChanged(ctx: Context, peerId: String, enabled: Boolean) {
        val app = ctx.applicationContext
        init(app)
        if (!enabled) Mirror.removeFrom(app, peerId)
        io.execute {
            sendApps(app, to = peerId)
            if (enabled) sendSnapshot(app, to = peerId)
        }
    }

    fun onUnpaired(ctx: Context) {
        val app = ctx.applicationContext
        NotifPrefs.sharedWith(app).toList().forEach { setShared(app, it, false) }
        SharingNotice.refreshActive(app, emptyList())
        SharingNotice.cancelRequest(app)
        Sharing.reset()
        _pendingShareRequests.value = emptyMap()
        synchronized(peerLock) {
            _peerApps.value = emptyMap()
            NotifPrefs.clearPeerApps(app)
        }
        PcOutbox.clearAll(app)
        ApprovalManager.onUnpaired(app)
        Mirror.removeAll(app)
    }

    fun onMessage(ctx: Context, senderId: String, name: String, via: PeerVia, msg: JSONObject) {
        val app = ctx.applicationContext
        init(app)
        when (msg.optString("t")) {
            "shareReq" -> {
                _pendingShareRequests.update { it + (senderId to name) }
                SharingNotice.postRequest(app, name)
            }
            "shareGrant" -> Sharing.markGranted(senderId, name)
            "shareDeny" -> Sharing.markDenied(senderId)
            "shareStop" -> Sharing.markStopped(senderId)
            "shareCancel" -> {
                setShared(app, senderId, false)
                refreshSharingNotice(app)
            }
            "shared" -> Sharing.add(senderId, name, msg)
            "apps" -> {
                val installed = msg.optJSONArray("installed").strings()
                val allowed = msg.optJSONArray("allowed").strings()
                val myId = BesCoreClient.deviceId(app)
                val blocksUs = myId.isNotEmpty() && myId in msg.optJSONArray("off").strings()
                updatePeerApps(app, senderId) { p ->
                    p.copy(
                        installed = installed,
                        allowed = allowed,
                        pending = p.pending.filterNot { (pkg, on) -> (pkg in allowed) == on || pkg !in installed },
                    )
                }
                if (blocksUs) Mirror.removeFrom(app, senderId)
                if (msg.optBoolean("pc")) PcOutbox.flush(app, senderId)
            }
            "allow" -> {
                val pkg = msg.optString("pkg").ifEmpty { return }
                NotifPrefs.setAllowed(app, pkg, msg.optBoolean("on"))
                _localAllowedVersion.update { it + 1 }
                resync(app)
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
                    localize(item, senderId).put("name", name)
                    History.record(app, History.Direction.Received, senderId, name, item)
                }
                Mirror.replaceAll(app, senderId, items)
            }
            "dismiss" -> MirrorListenerService.instance?.dismissOriginal(msg.optString("key"))
            "test" -> Mirror.postTest(app, name)
            "reply" -> {
                val key = msg.optString("key")
                val text = msg.optString("text")
                val ok = key.isNotEmpty() && text.isNotBlank() &&
                    MirrorListenerService.instance?.reply(key, text) == true
                BesCoreClient.sendTo(app, senderId, JSONObject().put("t", "replied").put("key", key).put("text", text).put("ok", ok))
            }
            "media" -> MirrorListenerService.instance?.mediaCommand(msg.optString("key"), msg.optString("cmd"), msg.optLong("pos"))
            "act" -> MirrorListenerService.instance?.pressAction(msg.optString("key"), msg.optInt("i", -1))
            "replied" -> if (!msg.optBoolean("ok")) {
                Mirror.showReply(app, Mirror.localKey(senderId, msg.optString("key")), msg.optString("text"), failed = true)
            }
            "approvalReq" -> ApprovalManager.onIncomingRequest(app, senderId, name, via, msg)
            "approvalAns" -> ApprovalManager.onIncomingAnswer(app, senderId, name, via, msg)
            "approvalCancel" -> ApprovalManager.onIncomingCancel(app, senderId, via, msg)
        }
    }

    private fun localize(m: JSONObject, origin: String): JSONObject =
        m.put("key", Mirror.localKey(origin, m.optString("key"))).put("origin", origin)

    private fun JSONArray?.strings(): Set<String> =
        if (this == null) emptySet() else (0 until length()).mapNotNull { optString(it).takeIf(String::isNotEmpty) }.toSet()
}
