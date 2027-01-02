package com.deangelis.bes.plugin.notifications

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.util.AtomicFile
import android.util.Log
import com.deangelis.bes.plugin.api.BesCoreClient
import com.deangelis.bes.plugin.api.BesPluginContract
import com.deangelis.bes.plugin.api.PeerVia
import com.deangelis.bes.plugin.api.RemotePeer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

/**
 * Coordinates approval request lifecycle across local persistence, notifications, expiry alarms,
 * encrypted Core transport, offline reconnect delivery, and peer trust verification.
 */
object ApprovalManager {
    private const val TAG = "ApprovalManager"
    private const val ORIGIN_FILE = "approval_requests.json"
    private const val REMOTE_FILE = "approval_remote.json"

    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val originStore = ApprovalStore()
    private val remoteStore = RemoteApprovalStore()
    @Volatile private var loaded = false

    private data class PairingContext(
        val isPaired: Boolean,
        val trustedPeerIds: Set<String>,
        val localDeviceId: String,
        val localDeviceName: String,
    )

    private fun originFile(ctx: Context) = AtomicFile(File(ctx.applicationContext.filesDir, ORIGIN_FILE))
    private fun remoteFile(ctx: Context) = AtomicFile(File(ctx.applicationContext.filesDir, REMOTE_FILE))

    private fun ensureLoadedLocked(app: Context) {
        if (loaded) return
        runCatching {
            val f = originFile(app)
            if (f.baseFile.exists()) {
                originStore.loadFromJson(JSONObject(String(f.readFully())))
            }
        }.onFailure { Log.w(TAG, "load origin approvals failed: ${it.message}") }
        runCatching {
            val f = remoteFile(app)
            if (f.baseFile.exists()) {
                remoteStore.loadFromJson(JSONObject(String(f.readFully())))
            }
        }.onFailure { Log.w(TAG, "load remote approvals failed: ${it.message}") }
        loaded = true
    }

    private fun saveOriginLocked(app: Context) {
        writeAtomic(originFile(app), originStore.toJson().toString())
    }

    private fun saveRemoteLocked(app: Context) {
        writeAtomic(remoteFile(app), remoteStore.toJson().toString())
    }

    private fun writeAtomic(file: AtomicFile, text: String) {
        val out = runCatching { file.startWrite() }.getOrElse {
            Log.w(TAG, "startWrite failed: ${it.message}")
            return
        }
        try {
            out.write(text.toByteArray(Charsets.UTF_8))
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            Log.w(TAG, "writeAtomic failed: ${e.message}")
        }
    }

    private suspend fun resolvePairingContext(app: Context): PairingContext {
        val current = BesCoreClient.state.value
        val bridge = BesCoreClient.bridgeOrNull(app)
            ?: if (!current.connectedToCore) {
                BesCoreClient.awaitBridge(app, BesPluginContract.Plugin.Notifications.id, timeoutMs = 3_000L)
            } else {
                null
            }
        if (bridge != null) {
            val paired = runCatching { bridge.isPaired }.getOrDefault(false)
            val peers = runCatching { RemotePeer.listFromJson(bridge.peersJson) }.getOrDefault(emptyMap())
            val trusted = if (paired) peers.values.filter { it.active }.map { it.id }.toSet() else emptySet()
            val devId = runCatching { bridge.deviceId }.getOrDefault("").ifBlank { "local" }
            val devName = runCatching { bridge.deviceName }.getOrDefault("").ifBlank { Build.MODEL }
            return PairingContext(paired, trusted, devId, devName)
        }
        val state = BesCoreClient.state.value
        val trusted = if (state.paired) state.peers.values.filter { it.active }.map { it.id }.toSet() else emptySet()
        return PairingContext(state.paired, trusted, "local", Build.MODEL)
    }

    private fun requestPayload(rec: ApprovalStore.ApprovalRecord): JSONObject =
        JSONObject()
            .put("t", "approvalReq")
            .put("reqId", rec.id)
            .put("title", rec.title)
            .put("text", rec.text)
            .put("createdAt", rec.createdAt)
            .put("expiresAt", rec.expiresAt)

    private fun answerPayload(ans: RemoteApprovalStore.PendingRemoteAnswer): JSONObject =
        JSONObject()
            .put("t", "approvalAns")
            .put("reqId", ans.id)
            .put("decision", ans.decision.wire)

    private fun cancelPayload(id: String): JSONObject =
        JSONObject()
            .put("t", "approvalCancel")
            .put("reqId", id)

    fun init(ctx: Context) {
        val app = ctx.applicationContext
        val expiredOrigin: List<ApprovalStore.ApprovalRecord>
        val expiredRemote: List<String>
        val activeOrigin: List<ApprovalStore.ApprovalRecord>
        val activeRemote: List<RemoteApprovalStore.RemoteApprovalRequest>
        synchronized(lock) {
            ensureLoadedLocked(app)
            expiredOrigin = originStore.expireOverdue()
            expiredRemote = remoteStore.expireOverdue()
            if (expiredOrigin.isNotEmpty()) saveOriginLocked(app)
            if (expiredRemote.isNotEmpty()) saveRemoteLocked(app)
            activeOrigin = originStore.pendingRequestsForDelivery()
            activeRemote = remoteStore.activeRequests()
        }
        expiredOrigin.forEach {
            ApprovalNotification.cancel(app, it.id)
            ApprovalNotification.cancelExpiryAlarm(app, it.id)
        }
        expiredRemote.forEach {
            ApprovalNotification.cancel(app, it)
            ApprovalNotification.cancelExpiryAlarm(app, it)
        }
        activeOrigin.forEach { ApprovalNotification.scheduleExpiryAlarm(app, it.id, it.expiresAt) }
        activeRemote.forEach { ApprovalNotification.scheduleExpiryAlarm(app, it.id, it.expiresAt) }
    }

    suspend fun createRequest(
        ctx: Context,
        id: String,
        title: String,
        text: String,
        ttlMs: Long = ApprovalStore.DEFAULT_TTL_MS,
    ): ApprovalStore.CreateResult {
        val app = ctx.applicationContext
        val result: ApprovalStore.CreateResult
        synchronized(lock) {
            ensureLoadedLocked(app)
            result = originStore.createRequest(id, title, text, ttlMs)
            if (result is ApprovalStore.CreateResult.Created) {
                saveOriginLocked(app)
            }
        }
        if (result is ApprovalStore.CreateResult.Created) {
            val rec = result.record
            ApprovalNotification.show(
                ctx = app,
                id = rec.id,
                title = rec.title,
                text = rec.text,
                originPeerId = null,
                originPeerName = null,
                expiresAt = rec.expiresAt,
            )
            ApprovalNotification.scheduleExpiryAlarm(app, rec.id, rec.expiresAt)
            val bridge = BesCoreClient.awaitBridge(app, BesPluginContract.Plugin.Notifications.id, timeoutMs = 2_000L)
            if (bridge != null) {
                runCatching { bridge.wakeAndStart() }
                runCatching { bridge.sendMessage(requestPayload(rec).toString()) }
            } else {
                BesCoreClient.wakeAndStart(app)
                BesCoreClient.send(app, requestPayload(rec))
            }
        }
        return result
    }

    fun queryStatus(ctx: Context, id: String): ApprovalStore.ApprovalRecord? {
        val app = ctx.applicationContext
        val before: ApprovalStore.ApprovalStatus?
        val after: ApprovalStore.ApprovalRecord?
        synchronized(lock) {
            ensureLoadedLocked(app)
            before = originStore.getStatus(id)?.status
            after = originStore.getStatus(id)
            if (after != null && before == ApprovalStore.ApprovalStatus.Pending && after.status == ApprovalStore.ApprovalStatus.Expired) {
                saveOriginLocked(app)
            }
        }
        if (after != null && after.status == ApprovalStore.ApprovalStatus.Expired) {
            ApprovalNotification.cancel(app, after.id)
            ApprovalNotification.cancelExpiryAlarm(app, after.id)
        }
        return after
    }

    suspend fun onActionClicked(
        ctx: Context,
        id: String,
        decision: ApprovalStore.ApprovalDecision,
        originPeerId: String?,
    ) {
        val app = ctx.applicationContext
        if (decision == ApprovalStore.ApprovalDecision.Approved) {
            val km = app.getSystemService(KeyguardManager::class.java)
            if (km?.isDeviceLocked == true) {
                Log.w(TAG, "Ignoring Approve for $id because device is locked")
                return
            }
        }

        if (originPeerId.isNullOrBlank()) {
            val pairing = resolvePairingContext(app)
            val result: ApprovalStore.AnswerResult
            synchronized(lock) {
                ensureLoadedLocked(app)
                result = originStore.answerLocal(id, decision, pairing.localDeviceId, pairing.localDeviceName)
                if (result is ApprovalStore.AnswerResult.Accepted ||
                    (result is ApprovalStore.AnswerResult.Ignored && result.reason == "expired")
                ) {
                    saveOriginLocked(app)
                }
            }
            ApprovalNotification.cancel(app, id)
            ApprovalNotification.cancelExpiryAlarm(app, id)
            if (result is ApprovalStore.AnswerResult.Accepted) {
                val bridge = BesCoreClient.awaitBridge(app, BesPluginContract.Plugin.Notifications.id, timeoutMs = 2_000L)
                if (bridge != null) {
                    runCatching { bridge.sendMessage(cancelPayload(id).toString()) }
                } else {
                    BesCoreClient.send(app, cancelPayload(id))
                }
            }
        } else {
            // Remote device (e.g. phone) answering a request originated on the tablet.
            ApprovalNotification.cancel(app, id)
            ApprovalNotification.cancelExpiryAlarm(app, id)
            val answer: RemoteApprovalStore.PendingRemoteAnswer?
            synchronized(lock) {
                ensureLoadedLocked(app)
                answer = remoteStore.recordLocalAnswer(id, originPeerId, decision)
                if (answer != null) saveRemoteLocked(app)
            }
            if (answer != null) {
                val bridge = BesCoreClient.awaitBridge(app, BesPluginContract.Plugin.Notifications.id, timeoutMs = 3_000L)
                if (bridge != null) {
                    runCatching { bridge.wakeAndStart() }
                    runCatching { bridge.sendMessageToPeer(answer.originPeerId, answerPayload(answer).toString()) }
                } else {
                    BesCoreClient.wakeAndStart(app)
                    BesCoreClient.sendTo(app, answer.originPeerId, answerPayload(answer))
                }
            }
        }
    }

    fun onIncomingRequest(ctx: Context, senderId: String, senderName: String, via: PeerVia, msg: JSONObject) {
        val app = ctx.applicationContext
        scope.launch {
            val pairing = resolvePairingContext(app)
            if (!pairing.isPaired || via == PeerVia.Offline || senderId !in pairing.trustedPeerIds) {
                Log.w(TAG, "Dropped approvalReq from untrusted/unpaired sender $senderId (via=$via, paired=${pairing.isPaired})")
                return@launch
            }
            val reqId = msg.optString("reqId").trim()
            val title = msg.optString("title").trim()
            val text = msg.optString("text").trim()
            val createdAt = msg.optLong("createdAt", System.currentTimeMillis())
            val expiresAt = msg.optLong("expiresAt", 0L)
            if (reqId.isEmpty() || title.isEmpty() || text.isEmpty() || expiresAt <= 0L) return@launch

            val req = RemoteApprovalStore.RemoteApprovalRequest(
                id = reqId,
                originPeerId = senderId,
                originPeerName = senderName.ifBlank { "Paired device" },
                title = title,
                text = text,
                createdAt = createdAt,
                expiresAt = expiresAt,
            )
            val shouldShow: Boolean
            synchronized(lock) {
                ensureLoadedLocked(app)
                shouldShow = remoteStore.recordIncoming(req)
                if (shouldShow) saveRemoteLocked(app)
            }
            if (shouldShow) {
                ApprovalNotification.show(
                    ctx = app,
                    id = req.id,
                    title = req.title,
                    text = req.text,
                    originPeerId = req.originPeerId,
                    originPeerName = req.originPeerName,
                    expiresAt = req.expiresAt,
                )
                ApprovalNotification.scheduleExpiryAlarm(app, req.id, req.expiresAt)
            }
        }
    }

    fun onIncomingAnswer(ctx: Context, senderId: String, senderName: String, via: PeerVia, msg: JSONObject) {
        val app = ctx.applicationContext
        scope.launch {
            val pairing = resolvePairingContext(app)
            val reqId = msg.optString("reqId").trim()
            val decision = ApprovalStore.ApprovalDecision.fromWire(msg.optString("decision")) ?: return@launch
            if (reqId.isEmpty()) return@launch

            val result: ApprovalStore.AnswerResult
            synchronized(lock) {
                ensureLoadedLocked(app)
                result = originStore.answerRemote(
                    id = reqId,
                    decision = decision,
                    senderId = senderId,
                    senderName = senderName,
                    isDevicePaired = pairing.isPaired,
                    authenticatedVia = via,
                    trustedPeerIds = pairing.trustedPeerIds,
                )
                if (result is ApprovalStore.AnswerResult.Accepted ||
                    (result is ApprovalStore.AnswerResult.Ignored && result.reason == "expired")
                ) {
                    saveOriginLocked(app)
                }
            }

            when (result) {
                is ApprovalStore.AnswerResult.Accepted -> {
                    ApprovalNotification.cancel(app, reqId)
                    ApprovalNotification.cancelExpiryAlarm(app, reqId)
                    BesCoreClient.send(app, cancelPayload(reqId))
                }
                is ApprovalStore.AnswerResult.Ignored -> {
                    Log.i(TAG, "Ignored approvalAns for $reqId from $senderId: ${result.reason} (${result.currentStatus})")
                    val trusted = pairing.isPaired && via != PeerVia.Offline && senderId in pairing.trustedPeerIds
                    if (trusted && (result.reason == "already_resolved" || result.reason == "expired")) {
                        ApprovalNotification.cancel(app, reqId)
                        ApprovalNotification.cancelExpiryAlarm(app, reqId)
                        BesCoreClient.sendTo(app, senderId, cancelPayload(reqId))
                    }
                }
            }
        }
    }

    fun onIncomingCancel(ctx: Context, senderId: String, via: PeerVia, msg: JSONObject) {
        val app = ctx.applicationContext
        scope.launch {
            val pairing = resolvePairingContext(app)
            if (!pairing.isPaired || via == PeerVia.Offline || senderId !in pairing.trustedPeerIds) {
                return@launch
            }
            val reqId = msg.optString("reqId").trim()
            if (reqId.isEmpty()) return@launch
            synchronized(lock) {
                ensureLoadedLocked(app)
                remoteStore.markCancelled(reqId)
                saveRemoteLocked(app)
            }
            ApprovalNotification.cancel(app, reqId)
            ApprovalNotification.cancelExpiryAlarm(app, reqId)
        }
    }

    fun onPeerHello(ctx: Context, peerId: String) {
        val app = ctx.applicationContext
        val pendingRequests: List<ApprovalStore.ApprovalRecord>
        val pendingAnswers: List<RemoteApprovalStore.PendingRemoteAnswer>
        val expiredOrigin: List<ApprovalStore.ApprovalRecord>
        val expiredRemote: List<String>
        synchronized(lock) {
            ensureLoadedLocked(app)
            expiredOrigin = originStore.expireOverdue()
            expiredRemote = remoteStore.expireOverdue()
            if (expiredOrigin.isNotEmpty()) saveOriginLocked(app)
            if (expiredRemote.isNotEmpty()) saveRemoteLocked(app)
            pendingRequests = originStore.pendingRequestsForDelivery()
            pendingAnswers = remoteStore.pendingAnswersForPeer(peerId)
        }
        expiredOrigin.forEach {
            ApprovalNotification.cancel(app, it.id)
            ApprovalNotification.cancelExpiryAlarm(app, it.id)
        }
        expiredRemote.forEach {
            ApprovalNotification.cancel(app, it)
            ApprovalNotification.cancelExpiryAlarm(app, it)
        }
        pendingRequests.forEach { rec ->
            BesCoreClient.sendTo(app, peerId, requestPayload(rec))
        }
        pendingAnswers.forEach { ans ->
            BesCoreClient.sendTo(app, peerId, answerPayload(ans))
        }
    }

    fun onPeerRemoved(ctx: Context, peerId: String) {
        val app = ctx.applicationContext
        val removedRemoteIds: List<String>
        synchronized(lock) {
            ensureLoadedLocked(app)
            removedRemoteIds = remoteStore.removeForPeer(peerId)
            if (removedRemoteIds.isNotEmpty()) saveRemoteLocked(app)
        }
        removedRemoteIds.forEach {
            ApprovalNotification.cancel(app, it)
            ApprovalNotification.cancelExpiryAlarm(app, it)
        }
    }

    fun onUnpaired(ctx: Context) {
        val app = ctx.applicationContext
        val clearedRemoteIds: List<String>
        synchronized(lock) {
            ensureLoadedLocked(app)
            clearedRemoteIds = remoteStore.clearAll()
            saveRemoteLocked(app)
        }
        clearedRemoteIds.forEach {
            ApprovalNotification.cancel(app, it)
            ApprovalNotification.cancelExpiryAlarm(app, it)
        }
    }

    fun onExpiryAlarm(ctx: Context, id: String?) {
        val app = ctx.applicationContext
        val expiredOrigin: List<ApprovalStore.ApprovalRecord>
        val expiredRemote: List<String>
        synchronized(lock) {
            ensureLoadedLocked(app)
            expiredOrigin = originStore.expireOverdue()
            expiredRemote = remoteStore.expireOverdue()
            if (expiredOrigin.isNotEmpty()) saveOriginLocked(app)
            if (expiredRemote.isNotEmpty()) saveRemoteLocked(app)
        }
        expiredOrigin.forEach {
            ApprovalNotification.cancel(app, it.id)
            ApprovalNotification.cancelExpiryAlarm(app, it.id)
        }
        expiredRemote.forEach {
            ApprovalNotification.cancel(app, it)
            ApprovalNotification.cancelExpiryAlarm(app, it)
        }
        if (!id.isNullOrBlank()) {
            val status = queryStatus(app, id)
            if (status == null || status.status != ApprovalStore.ApprovalStatus.Pending) {
                val stillRemote = synchronized(lock) {
                    remoteStore.activeRequests().any { it.id == id }
                }
                if (!stillRemote) {
                    ApprovalNotification.cancel(app, id)
                }
            }
        }
    }

    fun onBootOrRestart(ctx: Context) {
        val app = ctx.applicationContext
        val expiredOrigin: List<ApprovalStore.ApprovalRecord>
        val expiredRemote: List<String>
        val activeOrigin: List<ApprovalStore.ApprovalRecord>
        val activeRemote: List<RemoteApprovalStore.RemoteApprovalRequest>
        synchronized(lock) {
            ensureLoadedLocked(app)
            expiredOrigin = originStore.expireOverdue()
            expiredRemote = remoteStore.expireOverdue()
            if (expiredOrigin.isNotEmpty()) saveOriginLocked(app)
            if (expiredRemote.isNotEmpty()) saveRemoteLocked(app)
            activeOrigin = originStore.pendingRequestsForDelivery()
            activeRemote = remoteStore.activeRequests()
        }
        expiredOrigin.forEach {
            ApprovalNotification.cancel(app, it.id)
            ApprovalNotification.cancelExpiryAlarm(app, it.id)
        }
        expiredRemote.forEach {
            ApprovalNotification.cancel(app, it)
            ApprovalNotification.cancelExpiryAlarm(app, it)
        }
        activeOrigin.forEach { rec ->
            ApprovalNotification.show(
                ctx = app,
                id = rec.id,
                title = rec.title,
                text = rec.text,
                originPeerId = null,
                originPeerName = null,
                expiresAt = rec.expiresAt,
            )
            ApprovalNotification.scheduleExpiryAlarm(app, rec.id, rec.expiresAt)
        }
        activeRemote.forEach { req ->
            ApprovalNotification.show(
                ctx = app,
                id = req.id,
                title = req.title,
                text = req.text,
                originPeerId = req.originPeerId,
                originPeerName = req.originPeerName,
                expiresAt = req.expiresAt,
            )
            ApprovalNotification.scheduleExpiryAlarm(app, req.id, req.expiresAt)
        }
        BesCoreClient.ensureBound(app, BesPluginContract.Plugin.Notifications.id)
        BesCoreClient.wakeAndStart(app)
    }
}
