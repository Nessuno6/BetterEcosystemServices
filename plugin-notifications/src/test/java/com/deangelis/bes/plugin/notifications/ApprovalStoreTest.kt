package com.deangelis.bes.plugin.notifications

import com.deangelis.bes.plugin.api.PeerVia
import com.deangelis.bes.plugin.notifications.ApprovalStore.AnswerResult
import com.deangelis.bes.plugin.notifications.ApprovalStore.ApprovalDecision
import com.deangelis.bes.plugin.notifications.ApprovalStore.ApprovalStatus
import com.deangelis.bes.plugin.notifications.ApprovalStore.CreateResult
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApprovalStoreTest {

    @Test
    fun defaultExpiryIsThirtyMinutesAndRejectsLateAnswers() {
        var now = 1_700_000_000_000L
        val store = ApprovalStore(clock = { now })

        val created = store.createRequest("req-1", "Deploy", "Allow deploy to prod?")
        assertTrue(created is CreateResult.Created)
        val rec = (created as CreateResult.Created).record
        assertEquals(ApprovalStatus.Pending, rec.status)
        assertEquals(now + 30L * 60L * 1000L, rec.expiresAt)

        // Just before 30 minutes: still pending and eligible for offline catch-up delivery.
        now += 30L * 60L * 1000L - 1L
        assertEquals(ApprovalStatus.Pending, store.getStatus("req-1")?.status)
        assertEquals(listOf("req-1"), store.pendingRequestsForDelivery().map { it.id })

        // At 30 minutes: expired, excluded from delivery, and late answers are ignored.
        now += 1L
        assertEquals(ApprovalStatus.Expired, store.getStatus("req-1")?.status)
        assertTrue(store.pendingRequestsForDelivery().isEmpty())

        val lateLocal = store.answerLocal("req-1", ApprovalDecision.Approved, "tab-1", "Galaxy Tab")
        assertTrue(lateLocal is AnswerResult.Ignored)
        assertEquals("expired", (lateLocal as AnswerResult.Ignored).reason)
        assertEquals(ApprovalStatus.Expired, lateLocal.currentStatus)

        val lateRemote = store.answerRemote(
            id = "req-1",
            decision = ApprovalDecision.Approved,
            senderId = "phone-1",
            senderName = "Galaxy S25 Ultra",
            isDevicePaired = true,
            authenticatedVia = PeerVia.Lan,
            trustedPeerIds = setOf("phone-1"),
        )
        assertTrue(lateRemote is AnswerResult.Ignored)
        assertEquals("expired", (lateRemote as AnswerResult.Ignored).reason)
        assertEquals(ApprovalStatus.Expired, store.getStatus("req-1")?.status)
    }

    @Test
    fun firstAnswerWinsForAllCombinations() {
        var now = 10_000L
        val store = ApprovalStore(clock = { now })

        // Approve then Reject
        assertTrue(store.createRequest("r-ar", "T", "Body") is CreateResult.Created)
        val first = store.answerLocal("r-ar", ApprovalDecision.Approved, "tab-1", "Tab")
        assertTrue(first is AnswerResult.Accepted)
        val firstTime = (first as AnswerResult.Accepted).record.answeredAt
        now += 5_000L
        val second = store.answerRemote("r-ar", ApprovalDecision.Rejected, "phone-1", "Phone", true, PeerVia.Lan, setOf("phone-1"))
        assertTrue(second is AnswerResult.Ignored)
        assertEquals("already_resolved", (second as AnswerResult.Ignored).reason)
        assertEquals(ApprovalStatus.Approved, second.currentStatus)
        val finalAr = store.getStatus("r-ar")!!
        assertEquals(ApprovalStatus.Approved, finalAr.status)
        assertEquals(firstTime, finalAr.answeredAt)
        assertEquals("tab-1", finalAr.answeredByDeviceId)
        assertEquals("Tab", finalAr.answeredByDeviceName)

        // Reject then Approve (remote first, local second)
        assertTrue(store.createRequest("r-ra", "T", "Body") is CreateResult.Created)
        val remoteFirst = store.answerRemote("r-ra", ApprovalDecision.Rejected, "phone-1", "Phone", true, PeerVia.Internet, setOf("phone-1"))
        assertTrue(remoteFirst is AnswerResult.Accepted)
        val remoteFirstTime = (remoteFirst as AnswerResult.Accepted).record.answeredAt
        now += 5_000L
        val localSecond = store.answerLocal("r-ra", ApprovalDecision.Approved, "tab-1", "Tab")
        assertTrue(localSecond is AnswerResult.Ignored)
        assertEquals(ApprovalStatus.Rejected, (localSecond as AnswerResult.Ignored).currentStatus)
        val finalRa = store.getStatus("r-ra")!!
        assertEquals(ApprovalStatus.Rejected, finalRa.status)
        assertEquals(remoteFirstTime, finalRa.answeredAt)
        assertEquals("phone-1", finalRa.answeredByDeviceId)

        // Duplicate same answer preserves original metadata
        now += 5_000L
        val dup = store.answerRemote("r-ra", ApprovalDecision.Rejected, "phone-2", "Other", true, PeerVia.Direct, setOf("phone-1", "phone-2"))
        assertTrue(dup is AnswerResult.Ignored)
        val afterDup = store.getStatus("r-ra")!!
        assertEquals(remoteFirstTime, afterDup.answeredAt)
        assertEquals("phone-1", afterDup.answeredByDeviceId)
    }

    @Test
    fun singleUseIdsAndInputValidation() {
        var now = 50_000L
        val store = ApprovalStore(clock = { now })

        assertEquals("missing_id", (store.createRequest("  ", "T", "B") as CreateResult.Rejected).reason)
        assertEquals("missing_title", (store.createRequest("id-0", "", "B") as CreateResult.Rejected).reason)
        assertEquals("missing_text", (store.createRequest("id-0", "T", " ") as CreateResult.Rejected).reason)

        // Pending duplicate
        assertTrue(store.createRequest("id-1", "T", "B") is CreateResult.Created)
        assertEquals("duplicate_id", (store.createRequest("id-1", "T2", "B2") as CreateResult.Rejected).reason)

        // Approved duplicate
        assertTrue(store.answerLocal("id-1", ApprovalDecision.Approved, "tab", "Tab") is AnswerResult.Accepted)
        assertEquals("duplicate_id", (store.createRequest("id-1", "T3", "B3") as CreateResult.Rejected).reason)

        // Rejected duplicate
        assertTrue(store.createRequest("id-2", "T", "B") is CreateResult.Created)
        assertTrue(store.answerLocal("id-2", ApprovalDecision.Rejected, "tab", "Tab") is AnswerResult.Accepted)
        assertEquals("duplicate_id", (store.createRequest("id-2", "T", "B") as CreateResult.Rejected).reason)

        // Expired duplicate
        assertTrue(store.createRequest("id-3", "T", "B", ttlMs = 10_000L) is CreateResult.Created)
        now += 15_000L
        assertEquals(ApprovalStatus.Expired, store.getStatus("id-3")?.status)
        assertEquals("duplicate_id", (store.createRequest("id-3", "T", "B") as CreateResult.Rejected).reason)
    }

    @Test
    fun unknownIdsReturnNullOrIgnoredWithoutCreatingEntries() {
        val store = ApprovalStore(clock = { 1000L })

        assertNull(store.getStatus("does-not-exist"))

        val localRes = store.answerLocal("does-not-exist", ApprovalDecision.Approved, "tab", "Tab")
        assertTrue(localRes is AnswerResult.Ignored)
        assertEquals("unknown_id", (localRes as AnswerResult.Ignored).reason)
        assertEquals(ApprovalStatus.Unknown, localRes.currentStatus)

        val remoteRes = store.answerRemote(
            id = "does-not-exist",
            decision = ApprovalDecision.Approved,
            senderId = "phone-1",
            senderName = "Phone",
            isDevicePaired = true,
            authenticatedVia = PeerVia.Lan,
            trustedPeerIds = setOf("phone-1"),
        )
        assertTrue(remoteRes is AnswerResult.Ignored)
        assertEquals("unknown_id", (remoteRes as AnswerResult.Ignored).reason)
        assertEquals(ApprovalStatus.Unknown, remoteRes.currentStatus)

        assertNull(store.getStatus("does-not-exist"))
        assertTrue(store.pendingRequestsForDelivery().isEmpty())
    }

    @Test
    fun rejectsAnswersFromUnpairedUntrustedOrUnauthenticatedDevices() {
        var now = 100_000L
        val store = ApprovalStore(clock = { now })
        assertTrue(store.createRequest("sec-1", "Approve?", "Details") is CreateResult.Created)

        // Not paired
        val notPaired = store.answerRemote(
            id = "sec-1",
            decision = ApprovalDecision.Approved,
            senderId = "phone-1",
            senderName = "Phone",
            isDevicePaired = false,
            authenticatedVia = PeerVia.Lan,
            trustedPeerIds = setOf("phone-1"),
        )
        assertEquals("not_paired", (notPaired as AnswerResult.Ignored).reason)
        assertEquals(ApprovalStatus.Pending, store.getStatus("sec-1")?.status)

        // Sender not in trusted peers (e.g. forgotten or disabled peer)
        val untrusted = store.answerRemote(
            id = "sec-1",
            decision = ApprovalDecision.Approved,
            senderId = "rogue-peer",
            senderName = "Rogue",
            isDevicePaired = true,
            authenticatedVia = PeerVia.Lan,
            trustedPeerIds = setOf("phone-1"),
        )
        assertEquals("untrusted_peer", (untrusted as AnswerResult.Ignored).reason)
        assertEquals(ApprovalStatus.Pending, store.getStatus("sec-1")?.status)

        // Unauthenticated / offline transport
        val offline = store.answerRemote(
            id = "sec-1",
            decision = ApprovalDecision.Approved,
            senderId = "phone-1",
            senderName = "Phone",
            isDevicePaired = true,
            authenticatedVia = PeerVia.Offline,
            trustedPeerIds = setOf("phone-1"),
        )
        assertEquals("unauthenticated_transport", (offline as AnswerResult.Ignored).reason)
        assertEquals(ApprovalStatus.Pending, store.getStatus("sec-1")?.status)

        // Valid paired peer over each authenticated transport succeeds
        for ((idx, via) in listOf(PeerVia.Lan, PeerVia.Direct, PeerVia.Internet).withIndex()) {
            val id = "sec-ok-$idx"
            assertTrue(store.createRequest(id, "T", "B") is CreateResult.Created)
            now += 1_000L
            val ok = store.answerRemote(
                id = id,
                decision = ApprovalDecision.Approved,
                senderId = "phone-1",
                senderName = "Galaxy S25 Ultra",
                isDevicePaired = true,
                authenticatedVia = via,
                trustedPeerIds = setOf("phone-1"),
            )
            assertTrue("via=$via should be accepted", ok is AnswerResult.Accepted)
            val rec = (ok as AnswerResult.Accepted).record
            assertEquals(ApprovalStatus.Approved, rec.status)
            assertEquals("phone-1", rec.answeredByDeviceId)
            assertEquals("Galaxy S25 Ultra", rec.answeredByDeviceName)
            assertEquals(now, rec.answeredAt)
        }
    }

    @Test
    fun jsonPersistenceRoundTripPreservesStateAndExpiry() {
        var now = 1_000_000L
        val original = ApprovalStore(clock = { now })
        original.createRequest("p-1", "Keep", "Still pending", ttlMs = 60_000L)
        original.createRequest("p-2", "Done", "Approved one", ttlMs = 60_000L)
        original.answerRemote("p-2", ApprovalDecision.Approved, "phone-1", "S25 Ultra", true, PeerVia.Lan, setOf("phone-1"))
        original.createRequest("p-3", "WillExpire", "Short TTL", ttlMs = 10_000L)

        val serialized = JSONObject(original.toJson().toString())

        // Reload after 20s: p-3 expires, p-1 stays pending, p-2 stays approved with metadata.
        now += 20_000L
        val reloaded = ApprovalStore(clock = { now })
        reloaded.loadFromJson(serialized)

        assertEquals(ApprovalStatus.Pending, reloaded.getStatus("p-1")?.status)
        assertEquals(ApprovalStatus.Expired, reloaded.getStatus("p-3")?.status)

        val done = reloaded.getStatus("p-2")
        assertNotNull(done)
        assertEquals(ApprovalStatus.Approved, done!!.status)
        assertEquals("phone-1", done.answeredByDeviceId)
        assertEquals("S25 Ultra", done.answeredByDeviceName)

        // Single-use enforcement persists across reload.
        assertEquals("duplicate_id", (reloaded.createRequest("p-2", "Reuse", "Nope") as CreateResult.Rejected).reason)
        assertEquals("duplicate_id", (reloaded.createRequest("p-3", "Reuse", "Nope") as CreateResult.Rejected).reason)
    }

    @Test
    fun remoteStoreHandlesDedupOfflineQueueCancelAndExpiry() {
        var now = 500_000L
        val remote = RemoteApprovalStore(clock = { now })

        val req = RemoteApprovalStore.RemoteApprovalRequest(
            id = "rem-1",
            originPeerId = "tab-1",
            originPeerName = "Galaxy Tab S12 Ultra",
            title = "Approve?",
            text = "Run script",
            createdAt = now,
            expiresAt = now + 60_000L,
        )
        assertTrue(remote.recordIncoming(req))
        // Duplicate ignored
        assertFalse(remote.recordIncoming(req))

        // Already expired request ignored
        assertFalse(
            remote.recordIncoming(req.copy(id = "rem-old", expiresAt = now - 1L)),
        )

        // Answer queued for offline origin
        val ans = remote.recordLocalAnswer("rem-1", "tab-1", ApprovalDecision.Approved)
        assertNotNull(ans)
        assertTrue(remote.activeRequests().isEmpty())
        assertEquals(listOf("rem-1"), remote.pendingAnswersForPeer("tab-1").map { it.id })
        // Double answer ignored
        assertNull(remote.recordLocalAnswer("rem-1", "tab-1", ApprovalDecision.Rejected))

        // Persistence round-trip preserves pending answer
        val reloaded = RemoteApprovalStore(clock = { now })
        reloaded.loadFromJson(JSONObject(remote.toJson().toString()))
        assertEquals(listOf("rem-1"), reloaded.pendingAnswersForPeer("tab-1").map { it.id })
        // Re-delivery after answer is deduplicated
        assertFalse(reloaded.recordIncoming(req))

        // Cancel removes queued answer
        reloaded.markCancelled("rem-1")
        assertTrue(reloaded.pendingAnswersForPeer("tab-1").isEmpty())

        // removeForPeer clears requests and answers for removed peer
        val req2 = req.copy(id = "rem-2", expiresAt = now + 60_000L)
        assertTrue(reloaded.recordIncoming(req2))
        assertEquals(listOf("rem-2"), reloaded.removeForPeer("tab-1"))
        assertTrue(reloaded.activeRequests().isEmpty())

        // Expiry prunes pending answers
        val req3 = req.copy(id = "rem-3", expiresAt = now + 10_000L)
        assertTrue(reloaded.recordIncoming(req3))
        assertNotNull(reloaded.recordLocalAnswer("rem-3", "tab-1", ApprovalDecision.Rejected))
        now += 15_000L
        assertTrue(reloaded.pendingAnswersForPeer("tab-1").isEmpty())
    }
}
