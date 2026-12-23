package com.deangelis.bes.plugin.intelligence

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PairComputePlannerTest {

    private fun cap(
        id: String,
        name: String,
        charging: Boolean,
        batteryPct: Int = 80,
        siReady: Boolean = true,
        localLlmReady: Boolean = false,
        peerComputeEnabled: Boolean = true,
        updatedAtMs: Long = 10_000L,
    ) = PairComputePlanner.PeerCapability(
        peerId = id,
        peerName = name,
        charging = charging,
        batteryPct = batteryPct,
        isNightWindow = true,
        siReady = siReady,
        localLlmReady = localLlmReady,
        peerComputeEnabled = peerComputeEnabled,
        pendingWork = 5,
        updatedAtMs = updatedAtMs,
    )

    @Test
    fun unpluggedPhoneSelectsChargingTabletOnLocalWifi() {
        val tablet = cap(id = "tab1", name = "Galaxy Tab", charging = true, localLlmReady = true)
        val picked = PairComputePlanner.selectChargingWorkerPeer(
            localCharging = false,
            peers = listOf(tablet),
            isLocalLink = { it == "tab1" },
            nowMs = 20_000L,
        )
        assertEquals("tab1", picked?.peerId)
    }

    @Test
    fun unpluggedTabletSelectsChargingPhoneBidirectionally() {
        val phone = cap(id = "phone1", name = "Galaxy S25 Ultra", charging = true, batteryPct = 92)
        val picked = PairComputePlanner.selectChargingWorkerPeer(
            localCharging = false,
            peers = listOf(phone),
            isLocalLink = { it == "phone1" },
            nowMs = 20_000L,
        )
        assertEquals("phone1", picked?.peerId)
    }

    @Test
    fun rejectsChargingPeerIfNotOnLocalWifiOrDirect() {
        val remoteTablet = cap(id = "tab1", name = "Galaxy Tab", charging = true)
        val picked = PairComputePlanner.selectChargingWorkerPeer(
            localCharging = false,
            peers = listOf(remoteTablet),
            isLocalLink = { false },
            nowMs = 20_000L,
        )
        assertNull(picked)
    }

    @Test
    fun chargingDeviceDoesNotAutoOffloadUnlessForcedManually() {
        val peer = cap(id = "tab1", name = "Galaxy Tab", charging = true)
        assertNull(
            PairComputePlanner.selectChargingWorkerPeer(
                localCharging = true,
                peers = listOf(peer),
                isLocalLink = { true },
                forceEvenIfLocalCharging = false,
                nowMs = 20_000L,
            ),
        )
        assertEquals(
            "tab1",
            PairComputePlanner.selectChargingWorkerPeer(
                localCharging = true,
                peers = listOf(peer),
                isLocalLink = { true },
                forceEvenIfLocalCharging = true,
                nowMs = 20_000L,
            )?.peerId,
        )
    }

    @Test
    fun prefersPeerWithLocalLlmReadyAndIgnoresStaleOrDisabledPeers() {
        val stale = cap(id = "stale", name = "Old", charging = true, localLlmReady = true, updatedAtMs = 1L)
        val disabled = cap(id = "off", name = "Off", charging = true, localLlmReady = true, peerComputeEnabled = false, updatedAtMs = 2_000_000L)
        val basic = cap(id = "p1", name = "Phone", charging = true, batteryPct = 99, localLlmReady = false, updatedAtMs = 2_000_000L)
        val llmPeer = cap(id = "p2", name = "Tab Ultra", charging = true, batteryPct = 60, localLlmReady = true, updatedAtMs = 2_000_000L)

        val picked = PairComputePlanner.selectChargingWorkerPeer(
            localCharging = false,
            peers = listOf(stale, disabled, basic, llmPeer),
            isLocalLink = { true },
            nowMs = 2_005_000L,
        )
        assertEquals("p2", picked?.peerId)
    }

    @Test
    fun systemIntelligenceProviderContractMatchesIndexedFilesProvider() {
        assertEquals("com.nessuno6.systemintelligence.provider", IntelligenceSync.SI_PROVIDER_AUTHORITY)
        assertEquals("export_people_sync", IntelligenceSync.METHOD_EXPORT_PEOPLE)
        assertEquals("import_people_sync", IntelligenceSync.METHOD_IMPORT_PEOPLE)
        assertEquals("export_index_sync", IntelligenceSync.METHOD_EXPORT_INDEX)
        assertEquals("import_index_sync", IntelligenceSync.METHOD_IMPORT_INDEX)
        assertEquals("get_compute_status", IntelligenceSync.METHOD_GET_COMPUTE_STATUS)
        assertEquals("export_raw_for_offload", IntelligenceSync.METHOD_EXPORT_RAW_OFFLOAD)
        assertEquals("analyze_offload_batch", IntelligenceSync.METHOD_ANALYZE_OFFLOAD_BATCH)
        assertEquals("apply_offload_result", IntelligenceSync.METHOD_APPLY_OFFLOAD_RESULT)
        assertEquals("run_peer_llm_prompt", IntelligenceSync.METHOD_RUN_PEER_LLM_PROMPT)
    }
}
