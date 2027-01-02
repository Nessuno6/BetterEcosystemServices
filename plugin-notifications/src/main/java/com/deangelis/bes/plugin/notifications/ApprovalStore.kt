package com.deangelis.bes.plugin.notifications

import com.deangelis.bes.plugin.api.PeerVia
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure JVM-testable state machine for origin-side approval requests.
 * Enforces single-use IDs, expiry (default 30 minutes), first-answer-wins,
 * fail-closed semantics, and paired-peer verification for remote answers.
 */
class ApprovalStore(private val clock: () -> Long = { System.currentTimeMillis() }) {

    enum class ApprovalStatus(val wire: String) {
        Pending("pending"),
        Approved("approved"),
        Rejected("rejected"),
        Expired("expired"),
        Unknown("unknown");

        companion object {
            fun fromWire(value: String?): ApprovalStatus =
                entries.firstOrNull { it.wire == value } ?: Unknown
        }
    }

    enum class ApprovalDecision(val wire: String) {
        Approved("approved"),
        Rejected("rejected");

        fun toStatus(): ApprovalStatus = when (this) {
            Approved -> ApprovalStatus.Approved
            Rejected -> ApprovalStatus.Rejected
        }

        companion object {
            fun fromWire(value: String?): ApprovalDecision? = when (value?.lowercase()) {
                "approved" -> Approved
                "rejected" -> Rejected
                else -> null
            }
        }
    }

    data class ApprovalRecord(
        val id: String,
        val title: String,
        val text: String,
        val createdAt: Long,
        val expiresAt: Long,
        val status: ApprovalStatus,
        val answeredAt: Long? = null,
        val answeredByDeviceId: String? = null,
        val answeredByDeviceName: String? = null,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("id", id)
            .put("title", title)
            .put("text", text)
            .put("createdAt", createdAt)
            .put("expiresAt", expiresAt)
            .put("status", status.wire)
            .put("answeredAt", answeredAt ?: JSONObject.NULL)
            .put("answeredByDeviceId", answeredByDeviceId ?: JSONObject.NULL)
            .put("answeredByDeviceName", answeredByDeviceName ?: JSONObject.NULL)

        companion object {
            fun fromJson(o: JSONObject): ApprovalRecord? {
                val id = o.optString("id").takeIf { it.isNotBlank() } ?: return null
                val status = ApprovalStatus.fromWire(o.optString("status"))
                if (status == ApprovalStatus.Unknown) return null
                return ApprovalRecord(
                    id = id,
                    title = o.optString("title"),
                    text = o.optString("text"),
                    createdAt = o.optLong("createdAt"),
                    expiresAt = o.optLong("expiresAt"),
                    status = status,
                    answeredAt = if (o.isNull("answeredAt")) null else o.optLong("answeredAt"),
                    answeredByDeviceId = o.optString("answeredByDeviceId").takeIf { !o.isNull("answeredByDeviceId") && it.isNotBlank() },
                    answeredByDeviceName = o.optString("answeredByDeviceName").takeIf { !o.isNull("answeredByDeviceName") && it.isNotBlank() },
                )
            }
        }
    }

    sealed class CreateResult {
        data class Created(val record: ApprovalRecord) : CreateResult()
        data class Rejected(val reason: String) : CreateResult()
    }

    sealed class AnswerResult {
        data class Accepted(val record: ApprovalRecord) : AnswerResult()
        data class Ignored(val reason: String, val currentStatus: ApprovalStatus) : AnswerResult()
    }

    private val records = LinkedHashMap<String, ApprovalRecord>()

    @Synchronized
    fun createRequest(
        id: String,
        title: String,
        text: String,
        ttlMs: Long = DEFAULT_TTL_MS,
    ): CreateResult {
        val cleanId = id.trim()
        val cleanTitle = title.trim()
        val cleanText = text.trim()
        if (cleanId.isEmpty()) return CreateResult.Rejected("missing_id")
        if (cleanTitle.isEmpty()) return CreateResult.Rejected("missing_title")
        if (cleanText.isEmpty()) return CreateResult.Rejected("missing_text")
        if (records.containsKey(cleanId)) return CreateResult.Rejected("duplicate_id")

        val now = clock()
        val effectiveTtl = ttlMs.coerceIn(MIN_TTL_MS, MAX_TTL_MS)
        val record = ApprovalRecord(
            id = cleanId,
            title = cleanTitle,
            text = cleanText,
            createdAt = now,
            expiresAt = now + effectiveTtl,
            status = ApprovalStatus.Pending,
        )
        records[cleanId] = record
        pruneIfNeeded(now)
        return CreateResult.Created(record)
    }

    @Synchronized
    fun getStatus(id: String): ApprovalRecord? {
        val existing = records[id.trim()] ?: return null
        val updated = refreshExpiry(existing, clock())
        if (updated !== existing) {
            records[updated.id] = updated
        }
        return updated
    }

    @Synchronized
    fun answerLocal(
        id: String,
        decision: ApprovalDecision,
        localDeviceId: String,
        localDeviceName: String,
    ): AnswerResult {
        val cleanId = id.trim()
        val existing = records[cleanId] ?: return AnswerResult.Ignored("unknown_id", ApprovalStatus.Unknown)
        val now = clock()
        val current = refreshExpiry(existing, now)
        if (current !== existing) {
            records[cleanId] = current
        }
        if (current.status == ApprovalStatus.Expired) {
            return AnswerResult.Ignored("expired", ApprovalStatus.Expired)
        }
        if (current.status != ApprovalStatus.Pending) {
            return AnswerResult.Ignored("already_resolved", current.status)
        }
        val accepted = current.copy(
            status = decision.toStatus(),
            answeredAt = now,
            answeredByDeviceId = localDeviceId.ifBlank { "local" },
            answeredByDeviceName = localDeviceName.ifBlank { "This device" },
        )
        records[cleanId] = accepted
        return AnswerResult.Accepted(accepted)
    }

    @Synchronized
    fun answerRemote(
        id: String,
        decision: ApprovalDecision,
        senderId: String,
        senderName: String,
        isDevicePaired: Boolean,
        authenticatedVia: PeerVia,
        trustedPeerIds: Set<String>,
    ): AnswerResult {
        val cleanId = id.trim()
        val existing = records[cleanId]
        val statusHint = existing?.let {
            val refreshed = refreshExpiry(it, clock())
            if (refreshed !== it) records[cleanId] = refreshed
            refreshed.status
        } ?: ApprovalStatus.Unknown

        if (!isDevicePaired) {
            return AnswerResult.Ignored("not_paired", statusHint)
        }
        if (authenticatedVia == PeerVia.Offline) {
            return AnswerResult.Ignored("unauthenticated_transport", statusHint)
        }
        if (senderId.isBlank() || senderId !in trustedPeerIds) {
            return AnswerResult.Ignored("untrusted_peer", statusHint)
        }

        val current = records[cleanId] ?: return AnswerResult.Ignored("unknown_id", ApprovalStatus.Unknown)
        val now = clock()
        val refreshed = refreshExpiry(current, now)
        if (refreshed !== current) {
            records[cleanId] = refreshed
        }
        if (refreshed.status == ApprovalStatus.Expired) {
            return AnswerResult.Ignored("expired", ApprovalStatus.Expired)
        }
        if (refreshed.status != ApprovalStatus.Pending) {
            return AnswerResult.Ignored("already_resolved", refreshed.status)
        }
        val accepted = refreshed.copy(
            status = decision.toStatus(),
            answeredAt = now,
            answeredByDeviceId = senderId,
            answeredByDeviceName = senderName.ifBlank { "Paired device" },
        )
        records[cleanId] = accepted
        return AnswerResult.Accepted(accepted)
    }

    @Synchronized
    fun pendingRequestsForDelivery(): List<ApprovalRecord> {
        expireOverdueLocked(clock())
        return records.values.filter { it.status == ApprovalStatus.Pending }
    }

    @Synchronized
    fun expireOverdue(): List<ApprovalRecord> = expireOverdueLocked(clock())

    private fun expireOverdueLocked(now: Long): List<ApprovalRecord> {
        val expired = mutableListOf<ApprovalRecord>()
        for (key in records.keys.toList()) {
            val existing = records[key] ?: continue
            val refreshed = refreshExpiry(existing, now)
            if (refreshed !== existing) {
                records[key] = refreshed
                expired += refreshed
            }
        }
        return expired
    }

    private fun refreshExpiry(record: ApprovalRecord, now: Long): ApprovalRecord =
        if (record.status == ApprovalStatus.Pending && now >= record.expiresAt) {
            record.copy(status = ApprovalStatus.Expired)
        } else {
            record
        }

    private fun pruneIfNeeded(now: Long) {
        if (records.size <= MAX_RECORDS) return
        expireOverdueLocked(now)
        val iterator = records.entries.iterator()
        while (records.size > MAX_RECORDS && iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value.status != ApprovalStatus.Pending) {
                iterator.remove()
            }
        }
    }

    @Synchronized
    fun toJson(): JSONObject {
        val arr = JSONArray()
        records.values.forEach { arr.put(it.toJson()) }
        return JSONObject().put("records", arr)
    }

    @Synchronized
    fun loadFromJson(root: JSONObject) {
        records.clear()
        val arr = root.optJSONArray("records") ?: return
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val rec = ApprovalRecord.fromJson(obj) ?: continue
            records[rec.id] = rec
        }
        expireOverdueLocked(clock())
    }

    companion object {
        const val DEFAULT_TTL_MS = 30L * 60L * 1000L
        const val MIN_TTL_MS = 5_000L
        const val MAX_TTL_MS = 24L * 60L * 60L * 1000L
        const val MAX_RECORDS = 500
    }
}

/**
 * Pure JVM-testable state store for the receiving side (e.g. phone) of approval requests.
 * Tracks displayed requests, already-handled/cancelled IDs (dedup), and offline pending answers.
 */
class RemoteApprovalStore(private val clock: () -> Long = { System.currentTimeMillis() }) {

    data class RemoteApprovalRequest(
        val id: String,
        val originPeerId: String,
        val originPeerName: String,
        val title: String,
        val text: String,
        val createdAt: Long,
        val expiresAt: Long,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("id", id)
            .put("originPeerId", originPeerId)
            .put("originPeerName", originPeerName)
            .put("title", title)
            .put("text", text)
            .put("createdAt", createdAt)
            .put("expiresAt", expiresAt)

        companion object {
            fun fromJson(o: JSONObject): RemoteApprovalRequest? {
                val id = o.optString("id").takeIf { it.isNotBlank() } ?: return null
                val origin = o.optString("originPeerId").takeIf { it.isNotBlank() } ?: return null
                return RemoteApprovalRequest(
                    id = id,
                    originPeerId = origin,
                    originPeerName = o.optString("originPeerName", "Device"),
                    title = o.optString("title"),
                    text = o.optString("text"),
                    createdAt = o.optLong("createdAt"),
                    expiresAt = o.optLong("expiresAt"),
                )
            }
        }
    }

    data class PendingRemoteAnswer(
        val id: String,
        val originPeerId: String,
        val decision: ApprovalStore.ApprovalDecision,
        val answeredAt: Long,
        val expiresAt: Long,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("id", id)
            .put("originPeerId", originPeerId)
            .put("decision", decision.wire)
            .put("answeredAt", answeredAt)
            .put("expiresAt", expiresAt)

        companion object {
            fun fromJson(o: JSONObject): PendingRemoteAnswer? {
                val id = o.optString("id").takeIf { it.isNotBlank() } ?: return null
                val origin = o.optString("originPeerId").takeIf { it.isNotBlank() } ?: return null
                val decision = ApprovalStore.ApprovalDecision.fromWire(o.optString("decision")) ?: return null
                return PendingRemoteAnswer(
                    id = id,
                    originPeerId = origin,
                    decision = decision,
                    answeredAt = o.optLong("answeredAt"),
                    expiresAt = o.optLong("expiresAt"),
                )
            }
        }
    }

    private val requests = LinkedHashMap<String, RemoteApprovalRequest>()
    private val pendingAnswers = LinkedHashMap<String, PendingRemoteAnswer>()
    private val handledIds = LinkedHashMap<String, Long>() // id -> expiresAt (or handledAt)

    /** Returns true if this request is new, non-expired, and should be shown to the user. */
    @Synchronized
    fun recordIncoming(req: RemoteApprovalRequest): Boolean {
        val now = clock()
        pruneExpiredLocked(now)
        if (req.id.isBlank() || req.originPeerId.isBlank()) return false
        if (now >= req.expiresAt) return false
        if (req.id in handledIds || req.id in pendingAnswers) return false
        if (req.id in requests) return false
        requests[req.id] = req
        return true
    }

    /** Queues a user answer for delivery to the origin peer; returns null if already handled/expired. */
    @Synchronized
    fun recordLocalAnswer(
        id: String,
        originPeerId: String,
        decision: ApprovalStore.ApprovalDecision,
    ): PendingRemoteAnswer? {
        val now = clock()
        pruneExpiredLocked(now)
        if (id in handledIds || id in pendingAnswers) return null
        val req = requests.remove(id)
        val expiresAt = req?.expiresAt ?: (now + ApprovalStore.DEFAULT_TTL_MS)
        if (now >= expiresAt) {
            markHandledLocked(id, now)
            return null
        }
        val answer = PendingRemoteAnswer(
            id = id,
            originPeerId = req?.originPeerId ?: originPeerId,
            decision = decision,
            answeredAt = now,
            expiresAt = expiresAt,
        )
        pendingAnswers[id] = answer
        markHandledLocked(id, expiresAt)
        return answer
    }

    /** Marks a request cancelled/resolved by the origin device and removes any queued answer. */
    @Synchronized
    fun markCancelled(id: String) {
        val now = clock()
        val req = requests.remove(id)
        val ans = pendingAnswers.remove(id)
        val keepUntil = maxOf(req?.expiresAt ?: 0L, ans?.expiresAt ?: 0L, now + ApprovalStore.DEFAULT_TTL_MS)
        markHandledLocked(id, keepUntil)
    }

    @Synchronized
    fun pendingAnswersForPeer(peerId: String): List<PendingRemoteAnswer> {
        pruneExpiredLocked(clock())
        return pendingAnswers.values.filter { it.originPeerId == peerId }
    }

    @Synchronized
    fun activeRequests(): List<RemoteApprovalRequest> {
        pruneExpiredLocked(clock())
        return requests.values.toList()
    }

    @Synchronized
    fun expireOverdue(): List<String> = pruneExpiredLocked(clock())

    @Synchronized
    fun removeForPeer(peerId: String): List<String> {
        val removed = mutableListOf<String>()
        requests.entries.removeAll { (id, req) ->
            if (req.originPeerId == peerId) {
                removed += id
                true
            } else {
                false
            }
        }
        pendingAnswers.entries.removeAll { it.value.originPeerId == peerId }
        return removed
    }

    @Synchronized
    fun clearAll(): List<String> {
        val ids = requests.keys.toList()
        requests.clear()
        pendingAnswers.clear()
        handledIds.clear()
        return ids
    }

    private fun pruneExpiredLocked(now: Long): List<String> {
        val expiredIds = mutableListOf<String>()
        requests.entries.removeAll { (id, req) ->
            if (now >= req.expiresAt) {
                expiredIds += id
                markHandledLocked(id, req.expiresAt)
                true
            } else {
                false
            }
        }
        pendingAnswers.entries.removeAll { now >= it.value.expiresAt }
        handledIds.entries.removeAll { now >= it.value + HANDLED_GRACE_MS }
        while (handledIds.size > ApprovalStore.MAX_RECORDS) {
            val first = handledIds.entries.iterator()
            if (first.hasNext()) {
                first.next()
                first.remove()
            } else {
                break
            }
        }
        return expiredIds
    }

    private fun markHandledLocked(id: String, until: Long) {
        handledIds[id] = until
    }

    @Synchronized
    fun toJson(): JSONObject = JSONObject()
        .put("requests", JSONArray(requests.values.map { it.toJson() }))
        .put("pendingAnswers", JSONArray(pendingAnswers.values.map { it.toJson() }))
        .put("handled", JSONObject().apply { handledIds.forEach { (k, v) -> put(k, v) } })

    @Synchronized
    fun loadFromJson(root: JSONObject) {
        requests.clear()
        pendingAnswers.clear()
        handledIds.clear()
        root.optJSONArray("requests")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let(RemoteApprovalRequest::fromJson)?.let { requests[it.id] = it }
            }
        }
        root.optJSONArray("pendingAnswers")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let(PendingRemoteAnswer::fromJson)?.let { pendingAnswers[it.id] = it }
            }
        }
        root.optJSONObject("handled")?.let { obj ->
            obj.keys().forEach { k -> handledIds[k] = obj.optLong(k) }
        }
        pruneExpiredLocked(clock())
    }

    companion object {
        private const val HANDLED_GRACE_MS = 60L * 60L * 1000L
    }
}
