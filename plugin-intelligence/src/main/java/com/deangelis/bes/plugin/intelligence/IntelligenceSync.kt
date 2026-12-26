package com.deangelis.bes.plugin.intelligence

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.util.Log
import androidx.core.content.ContextCompat
import com.deangelis.bes.plugin.api.BesCoreClient
import com.deangelis.bes.plugin.api.PeerVia
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

object PairComputePlanner {

    data class PeerCapability(
        val peerId: String,
        val peerName: String,
        val charging: Boolean,
        val batteryPct: Int,
        val isNightWindow: Boolean,
        val siReady: Boolean,
        val localLlmReady: Boolean,
        val peerComputeEnabled: Boolean,
        val pendingWork: Int,
        val updatedAtMs: Long,
    )

    fun selectChargingWorkerPeer(
        localCharging: Boolean,
        peers: Collection<PeerCapability>,
        isLocalLink: (peerId: String) -> Boolean,
        forceEvenIfLocalCharging: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        maxCapAgeMs: Long = 30 * 60_000L,
    ): PeerCapability? {
        if (localCharging && !forceEvenIfLocalCharging) return null
        return peers
            .filter { p ->
                p.charging &&
                    p.siReady &&
                    p.peerComputeEnabled &&
                    isLocalLink(p.peerId) &&
                    (nowMs - p.updatedAtMs) <= maxCapAgeMs
            }
            .sortedWith(
                compareByDescending<PeerCapability> { it.localLlmReady }
                    .thenByDescending { it.batteryPct },
            )
            .firstOrNull()
    }

    fun selectChargingLlmPeer(
        peers: Collection<PeerCapability>,
        linkVia: (peerId: String) -> PeerVia,
        allowInternet: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
        maxCapAgeMs: Long = 30 * 60_000L,
    ): PeerCapability? {
        return peers
            .filter { p ->
                val via = linkVia(p.peerId)
                val reachable = via == PeerVia.Lan ||
                    via == PeerVia.Direct ||
                    (allowInternet && via == PeerVia.Internet)
                p.charging &&
                    p.siReady &&
                    p.peerComputeEnabled &&
                    reachable &&
                    (nowMs - p.updatedAtMs) <= maxCapAgeMs
            }
            .sortedWith(
                compareByDescending<PeerCapability> {
                    val v = linkVia(it.peerId)
                    v == PeerVia.Lan || v == PeerVia.Direct
                }
                    .thenByDescending { it.localLlmReady }
                    .thenByDescending { it.batteryPct },
            )
            .firstOrNull()
    }
}

object IntelligenceSync {
    private const val TAG = "IntelligenceSync"
    const val SI_PACKAGE = "com.nessuno6.systemintelligence"
    const val SI_PERMISSION = "com.nessuno6.systemintelligence.permission.ACCESS_INDEXED_FILES"
    internal const val SI_PROVIDER_AUTHORITY = "com.nessuno6.systemintelligence.provider"
    private val SI_PROVIDER_URI: Uri = Uri.parse("content://$SI_PROVIDER_AUTHORITY")

    internal const val METHOD_EXPORT_PEOPLE = "export_people_sync"
    internal const val METHOD_IMPORT_PEOPLE = "import_people_sync"
    internal const val METHOD_EXPORT_PROPOSALS = "export_proposals_sync"
    internal const val METHOD_IMPORT_PROPOSALS = "import_proposals_sync"
    internal const val METHOD_EXPORT_INDEX = "export_index_sync"
    internal const val METHOD_IMPORT_INDEX = "import_index_sync"
    internal const val METHOD_GET_COMPUTE_STATUS = "get_compute_status"
    internal const val METHOD_EXPORT_RAW_OFFLOAD = "export_raw_for_offload"
    internal const val METHOD_ANALYZE_OFFLOAD_BATCH = "analyze_offload_batch"
    internal const val METHOD_APPLY_OFFLOAD_RESULT = "apply_offload_result"
    internal const val METHOD_RUN_PEER_LLM_PROMPT = "run_peer_llm_prompt"

    const val ACTION_SI_PEOPLE_CHANGED = "com.nessuno6.systemintelligence.ACTION_PEOPLE_CHANGED"
    const val ACTION_SI_PROPOSALS_CHANGED = "com.nessuno6.systemintelligence.ACTION_PROPOSALS_CHANGED"
    const val ACTION_SI_NIGHTTIME_SYNC_READY = "com.nessuno6.systemintelligence.ACTION_NIGHTTIME_SYNC_READY"
    const val ACTION_SI_REQUEST_PEER_OFFLOAD = "com.nessuno6.systemintelligence.ACTION_REQUEST_PEER_OFFLOAD"

    private const val AUTO_SYNC_COOLDOWN_MS = 15_000L
    private const val NIGHT_INDEX_SYNC_COOLDOWN_MS = 5 * 60_000L
    private const val OFFLOAD_COOLDOWN_MS = 2 * 60_000L
    private const val INDEX_SYNC_CHUNK_SIZE = 40
    private const val MAX_INDEX_SYNC_CHUNKS = 10
    private const val MAX_OFFLOAD_BATCHES_PER_SESSION = 6
    private const val OFFLOAD_JOB_TIMEOUT_MS = 90_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lastHelloSyncByPeer = ConcurrentHashMap<String, Long>()
    private val lastIndexSyncByPeer = ConcurrentHashMap<String, Long>()
    private val peerCaps = ConcurrentHashMap<String, PairComputePlanner.PeerCapability>()
    private val pendingJobs = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    private val offloadRunning = AtomicBoolean(false)
    private val workerBusy = AtomicBoolean(false)

    @Volatile private var localChangeJob: Job? = null
    @Volatile private var localProposalsChangeJob: Job? = null
    @Volatile private var lastAutoOffloadAtMs = 0L
    @Volatile private var powerReceiverRegistered = false

    data class SyncState(
        val isSyncing: Boolean = false,
        val isOffloading: Boolean = false,
        val isServingPeerCompute: Boolean = false,
        val lastSyncAtMs: Long = 0L,
        val lastPeerName: String = "",
        val localPeopleCount: Int = 0,
        val lastSummary: String = "",
        val lastOffloadSummary: String = "",
        val totalSyncedIndexItems: Int = 0,
        val totalOffloadedItems: Int = 0,
        val totalOnDemandOffloads: Int = 0,
        val totalAnalyzedForPeers: Int = 0,
        val peerCapabilities: Map<String, PairComputePlanner.PeerCapability> = emptyMap(),
        val lastError: String = "",
    )

    data class LocalComputeStatus(
        val charging: Boolean,
        val batteryPct: Int,
        val isNightWindow: Boolean,
        val siReady: Boolean,
        val localLlmReady: Boolean,
        val pendingWork: Int,
        val peerOffloadEnabled: Boolean,
        val nightSyncEnabled: Boolean,
    )

    data class PeerLlmStatus(
        val pluginInstalled: Boolean = true,
        val paired: Boolean = false,
        val hasChargingPeer: Boolean = false,
        val peerId: String = "",
        val peerName: String = "",
        val peerVia: String = "",
        val peerBattery: Int = 0,
        val peerLlmReady: Boolean = false,
        val localCharging: Boolean = false,
    )

    data class PeerLlmOutcome(
        val ok: Boolean,
        val reply: String = "",
        val modelName: String = "",
        val peerName: String = "",
        val via: String = "",
        val noPeer: Boolean = false,
        val error: String = "",
    )

    private val _state = MutableStateFlow(SyncState())
    val state: StateFlow<SyncState> = _state.asStateFlow()

    fun ensureStarted(ctx: Context) {
        val app = ctx.applicationContext
        IntelligencePrefs.migrateFromCoreIfNeeded(app)
        if (!powerReceiverRegistered) {
            synchronized(this) {
                if (!powerReceiverRegistered) {
                    val filter = IntentFilter().apply {
                        addAction(Intent.ACTION_POWER_CONNECTED)
                        addAction(Intent.ACTION_POWER_DISCONNECTED)
                    }
                    val recv = object : BroadcastReceiver() {
                        override fun onReceive(c: Context, intent: Intent) {
                            onLocalPowerChanged(app, intent.action == Intent.ACTION_POWER_CONNECTED)
                        }
                    }
                    runCatching {
                        ContextCompat.registerReceiver(app, recv, filter, ContextCompat.RECEIVER_EXPORTED)
                        powerReceiverRegistered = true
                    }
                }
            }
        }
    }

    fun isSystemIntelligenceInstalled(ctx: Context): Boolean = runCatching {
        ctx.packageManager.getPackageInfo(SI_PACKAGE, 0)
        true
    }.getOrDefault(false)

    fun hasSystemPermission(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, SI_PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun openSystemIntelligence(ctx: Context) {
        val intent = ctx.packageManager.getLaunchIntentForPackage(SI_PACKAGE) ?: return
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(intent) }
    }

    fun homeSubtitle(ctx: Context): String {
        val s = _state.value
        val core = BesCoreClient.state.value
        return when {
            !isSystemIntelligenceInstalled(ctx) -> "System Intelligence not installed"
            !hasSystemPermission(ctx) -> "Permission needed"
            s.isOffloading -> s.lastOffloadSummary.ifBlank { "Offloading analysis…" }
            s.isServingPeerCompute -> s.lastOffloadSummary.ifBlank { "Analyzing for paired device…" }
            s.lastError.isNotBlank() -> s.lastError
            else -> {
                val charging = s.peerCapabilities.values.firstOrNull {
                    it.charging && it.siReady && core.via(it.peerId) != PeerVia.Offline
                }
                if (charging != null) {
                    val via = when (core.via(charging.peerId)) {
                        PeerVia.Lan -> "Wi-Fi"
                        PeerVia.Direct -> "Wi-Fi Direct"
                        PeerVia.Internet -> "5G / Internet"
                        PeerVia.Offline -> "Offline"
                    }
                    "${charging.peerName} charging ($via) · Ready"
                } else if (s.lastSummary.isNotBlank()) {
                    s.lastSummary
                } else {
                    "Ready · Wi-Fi & 5G peer offload"
                }
            }
        }
    }

    fun onPeerHello(ctx: Context, peerId: String) {
        val appCtx = ctx.applicationContext
        ensureStarted(appCtx)
        if (!isSystemIntelligenceInstalled(appCtx)) return
        val core = BesCoreClient.state.value
        if (core.paused || !core.paired) return
        scope.launch {
            sendCapability(appCtx, toPeerId = peerId)
            BesCoreClient.sendTo(appCtx, peerId, JSONObject().put("t", "intelCapReq"))
        }
        if (!IntelligencePrefs.autoSync(appCtx)) return
        val now = System.currentTimeMillis()
        val last = lastHelloSyncByPeer[peerId] ?: 0L
        if (now - last < AUTO_SYNC_COOLDOWN_MS) return
        lastHelloSyncByPeer[peerId] = now
        scope.launch {
            pushPeopleToPeer(appCtx, peerId)
            BesCoreClient.sendTo(appCtx, peerId, JSONObject().put("t", "intelligenceReq"))
            pushProposalsToPeer(appCtx, peerId)
            BesCoreClient.sendTo(appCtx, peerId, JSONObject().put("t", "intelProposalsReq"))
            val local = queryLocalComputeStatus(appCtx)
            if (local.isNightWindow && IntelligencePrefs.nightIndexSync(appCtx) && local.nightSyncEnabled) {
                maybePushIndexToPeer(appCtx, peerId, force = false)
                BesCoreClient.sendTo(appCtx, peerId, JSONObject().put("t", "intelIndexReq"))
            }
        }
    }

    fun onLocalPowerChanged(ctx: Context, charging: Boolean) {
        val appCtx = ctx.applicationContext
        if (!isSystemIntelligenceInstalled(appCtx)) return
        val core = BesCoreClient.state.value
        if (core.paused || !core.paired) return
        scope.launch {
            sendCapability(appCtx, toPeerId = null)
            if (!charging) {
                maybeAutoStartOffload(appCtx)
            }
        }
    }

    fun onNighttimeSyncReady(ctx: Context) {
        val appCtx = ctx.applicationContext
        ensureStarted(appCtx)
        if (!isSystemIntelligenceInstalled(appCtx)) return
        BesCoreClient.wakeAndStart(appCtx)
        scope.launch {
            delay(1_500L)
            sendCapability(appCtx, toPeerId = null)
            if (IntelligencePrefs.autoSync(appCtx)) {
                broadcastPeopleSnapshot(appCtx, reason = "Nighttime sync")
            }
            if (IntelligencePrefs.nightIndexSync(appCtx)) {
                pushIndexToAllPeers(appCtx, force = true)
                BesCoreClient.send(appCtx, JSONObject().put("t", "intelIndexReq"))
            }
        }
    }

    fun onPeerOffloadRequested(ctx: Context, manual: Boolean = false) {
        val appCtx = ctx.applicationContext
        ensureStarted(appCtx)
        if (!isSystemIntelligenceInstalled(appCtx)) return
        if (!manual && !IntelligencePrefs.peerCompute(appCtx)) return
        BesCoreClient.wakeAndStart(appCtx)
        scope.launch {
            sendCapability(appCtx, toPeerId = null)
            BesCoreClient.send(appCtx, JSONObject().put("t", "intelCapReq"))
            delay(2_500L)
            startOffloadSession(appCtx, manual = manual)
        }
    }

    fun onLocalPeopleChanged(ctx: Context) {
        val appCtx = ctx.applicationContext
        ensureStarted(appCtx)
        if (!IntelligencePrefs.autoSync(appCtx)) return
        localChangeJob?.cancel()
        localChangeJob = scope.launch {
            delay(3_000L)
            broadcastPeopleSnapshot(appCtx, reason = "Auto-synced after local change")
        }
    }

    fun onLocalProposalsChanged(ctx: Context) {
        val appCtx = ctx.applicationContext
        ensureStarted(appCtx)
        if (!IntelligencePrefs.autoSync(appCtx)) return
        BesCoreClient.wakeAndStart(appCtx)
        localProposalsChangeJob?.cancel()
        localProposalsChangeJob = scope.launch {
            delay(1_200L)
            broadcastProposalsSnapshot(appCtx)
        }
    }

    fun syncNow(ctx: Context) {
        val appCtx = ctx.applicationContext
        ensureStarted(appCtx)
        if (!isSystemIntelligenceInstalled(appCtx)) {
            _state.update { it.copy(lastError = "System Intelligence is not installed on this device") }
            return
        }
        scope.launch {
            _state.update { it.copy(isSyncing = true, lastError = "") }
            sendCapability(appCtx, toPeerId = null)
            BesCoreClient.send(appCtx, JSONObject().put("t", "intelCapReq"))

            val peopleExported = exportPeopleSnapshot(appCtx)
            if (peopleExported != null) {
                val (json, count) = peopleExported
                BesCoreClient.send(
                    appCtx,
                    JSONObject().put("t", "intelligence").put("data", json).put("count", count),
                )
                BesCoreClient.send(appCtx, JSONObject().put("t", "intelligenceReq"))
                _state.update { it.copy(localPeopleCount = count) }
            }

            val proposalsExported = exportProposalsSnapshot(appCtx)
            if (proposalsExported != null) {
                val (json, count) = proposalsExported
                BesCoreClient.send(
                    appCtx,
                    JSONObject().put("t", "intelProposalsSync").put("data", json).put("count", count),
                )
                BesCoreClient.send(appCtx, JSONObject().put("t", "intelProposalsReq"))
            }

            val itemsSent = if (IntelligencePrefs.nightIndexSync(appCtx)) {
                val n = pushIndexToAllPeers(appCtx, force = true)
                BesCoreClient.send(appCtx, JSONObject().put("t", "intelIndexReq"))
                n
            } else {
                0
            }

            val succeeded = peopleExported != null || proposalsExported != null || itemsSent > 0
            _state.update {
                if (succeeded) {
                    it.copy(
                        isSyncing = false,
                        lastSyncAtMs = System.currentTimeMillis(),
                        lastSummary = buildString {
                            append("Synced ${it.localPeopleCount} people")
                            if (itemsSent > 0) append(" & $itemsSent scanned items")
                            append(" with paired devices")
                        },
                    )
                } else {
                    it.copy(isSyncing = false)
                }
            }
        }
    }

    fun offloadNow(ctx: Context) {
        onPeerOffloadRequested(ctx, manual = true)
    }

    fun onMessage(ctx: Context, senderId: String, senderName: String, msg: JSONObject) {
        val appCtx = ctx.applicationContext
        ensureStarted(appCtx)
        if (!isSystemIntelligenceInstalled(appCtx)) return
        when (msg.optString("t")) {
            "intelligenceReq" -> {
                if (!IntelligencePrefs.autoSync(appCtx)) return
                scope.launch { pushPeopleToPeer(appCtx, senderId) }
            }
            "intelligence" -> {
                val data = msg.optString("data")
                if (data.isBlank()) return
                scope.launch { importPeopleFromPeer(appCtx, senderName, data) }
            }
            "intelProposalsReq" -> {
                if (!IntelligencePrefs.autoSync(appCtx)) return
                scope.launch { pushProposalsToPeer(appCtx, senderId) }
            }
            "intelProposalsSync" -> {
                val data = msg.optString("data")
                if (data.isBlank()) return
                scope.launch { importProposalsFromPeer(appCtx, senderId, senderName, data) }
            }
            "intelCapReq" -> {
                scope.launch { sendCapability(appCtx, toPeerId = senderId) }
            }
            "intelCap" -> {
                val cap = PairComputePlanner.PeerCapability(
                    peerId = senderId,
                    peerName = senderName.ifBlank { "Paired device" },
                    charging = msg.optBoolean("charging", false),
                    batteryPct = msg.optInt("batteryPct", 0),
                    isNightWindow = msg.optBoolean("isNightWindow", false),
                    siReady = msg.optBoolean("siReady", false),
                    localLlmReady = msg.optBoolean("localLlmReady", false),
                    peerComputeEnabled = msg.optBoolean("peerComputeEnabled", true),
                    pendingWork = msg.optInt("pendingWork", 0),
                    updatedAtMs = System.currentTimeMillis(),
                )
                peerCaps[senderId] = cap
                _state.update { it.copy(peerCapabilities = peerCaps.toMap()) }
                if (cap.charging && cap.siReady && cap.peerComputeEnabled) {
                    scope.launch { maybeAutoStartOffload(appCtx) }
                }
            }
            "intelIndexReq" -> {
                if (!IntelligencePrefs.nightIndexSync(appCtx)) return
                scope.launch { maybePushIndexToPeer(appCtx, senderId, force = true) }
            }
            "intelIndexSync" -> {
                val data = msg.optString("data")
                if (data.isBlank()) return
                scope.launch { importIndexFromPeer(appCtx, senderId, senderName, data) }
            }
            "intelOffloadBatch" -> {
                val jobId = msg.optString("jobId")
                val batchJson = msg.optString("batch")
                val force = msg.optBoolean("force", false)
                if (jobId.isBlank() || batchJson.isBlank()) return
                scope.launch {
                    handleIncomingOffloadBatch(appCtx, senderId, senderName, jobId, batchJson, force)
                }
            }
            "intelOffloadResult", "intelOffloadBusy" -> {
                val jobId = msg.optString("jobId")
                if (jobId.isNotBlank()) pendingJobs.remove(jobId)?.complete(msg)
            }
            "intelLlmReq" -> {
                val jobId = msg.optString("jobId")
                val system = msg.optString("system")
                val prompt = msg.optString("prompt")
                val imageB64 = msg.optString("image_jpeg_b64").takeIf { it.isNotBlank() }
                val requireCharging = msg.optBoolean("require_charging", true)
                if (jobId.isBlank() || (prompt.isBlank() && imageB64 == null)) return
                scope.launch {
                    handleIncomingLlmRequest(
                        ctx = appCtx,
                        senderId = senderId,
                        senderName = senderName,
                        jobId = jobId,
                        system = system,
                        prompt = prompt,
                        imageJpegB64 = imageB64,
                        requireCharging = requireCharging,
                    )
                }
            }
            "intelLlmRes" -> {
                val jobId = msg.optString("jobId")
                if (jobId.isNotBlank()) pendingJobs.remove(jobId)?.complete(msg)
            }
        }
    }

    suspend fun probeChargingLlmPeer(
        ctx: Context,
        allowInternet: Boolean = true,
        waitForRefreshMs: Long = 0L,
    ): PeerLlmStatus {
        val appCtx = ctx.applicationContext
        ensureStarted(appCtx)
        BesCoreClient.awaitBridge(appCtx)
        val core = BesCoreClient.state.value
        val paired = core.paired && !core.paused
        val (localCharging, _) = readLocalBattery(appCtx)
        if (!paired) {
            return PeerLlmStatus(pluginInstalled = true, paired = false, localCharging = localCharging)
        }
        BesCoreClient.wakeAndStart(appCtx)
        var worker = findChargingLlmWorker(appCtx, allowInternet)
        if (worker == null && waitForRefreshMs > 0L) {
            BesCoreClient.send(appCtx, JSONObject().put("t", "intelCapReq"))
            val deadline = System.currentTimeMillis() + waitForRefreshMs
            while (worker == null && System.currentTimeMillis() < deadline) {
                delay(200L)
                worker = findChargingLlmWorker(appCtx, allowInternet)
            }
        }
        if (worker == null) {
            return PeerLlmStatus(
                pluginInstalled = true,
                paired = true,
                hasChargingPeer = false,
                localCharging = localCharging,
            )
        }
        val viaLabel = BesCoreClient.state.value.via(worker.peerId).wire
        return PeerLlmStatus(
            pluginInstalled = true,
            paired = true,
            hasChargingPeer = true,
            peerId = worker.peerId,
            peerName = worker.peerName,
            peerVia = viaLabel,
            peerBattery = worker.batteryPct,
            peerLlmReady = worker.localLlmReady,
            localCharging = localCharging,
        )
    }

    suspend fun runOnDemandPeerLlm(
        ctx: Context,
        system: String,
        prompt: String,
        imageJpegB64: String? = null,
        allowInternet: Boolean = true,
        timeoutMs: Long = 70_000L,
    ): PeerLlmOutcome {
        val appCtx = ctx.applicationContext
        val status = probeChargingLlmPeer(appCtx, allowInternet = allowInternet, waitForRefreshMs = 2_400L)
        if (!status.paired) {
            return PeerLlmOutcome(ok = false, noPeer = true, error = "Better Ecosystem Services is not paired or is paused")
        }
        if (!status.hasChargingPeer || status.peerId.isBlank()) {
            return PeerLlmOutcome(ok = false, noPeer = true, error = "No charging paired device connected")
        }

        val jobId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<JSONObject>()
        pendingJobs[jobId] = deferred

        _state.update {
            it.copy(
                isOffloading = true,
                lastOffloadSummary = "Offloading screenshot to ${status.peerName} (${status.peerVia})…",
                lastError = "",
            )
        }

        try {
            val req = JSONObject()
                .put("t", "intelLlmReq")
                .put("jobId", jobId)
                .put("system", system)
                .put("prompt", prompt)
                .put("require_charging", true)
            if (!imageJpegB64.isNullOrBlank()) req.put("image_jpeg_b64", imageJpegB64)

            if (!BesCoreClient.sendTo(appCtx, status.peerId, req)) {
                pendingJobs.remove(jobId)
                return PeerLlmOutcome(
                    ok = false,
                    noPeer = true,
                    peerName = status.peerName,
                    via = status.peerVia,
                    error = "Could not reach ${status.peerName}",
                )
            }

            val reply = withTimeoutOrNull(timeoutMs) { deferred.await() }
            pendingJobs.remove(jobId)
            if (reply == null) {
                return PeerLlmOutcome(
                    ok = false,
                    noPeer = true,
                    peerName = status.peerName,
                    via = status.peerVia,
                    error = "Timed out waiting for ${status.peerName}",
                )
            }

            val ok = reply.optBoolean("ok", false)
            val peerName = reply.optString("peer_name").ifBlank { status.peerName }
            val busyReason = reply.optString("busy_reason")
            if (!ok) {
                val noPeerReason = busyReason in setOf("unplugged", "disabled", "si_unavailable", "privacy_locked")
                val err = reply.optString("error").ifBlank {
                    when (busyReason) {
                        "unplugged" -> "$peerName is not charging"
                        "disabled" -> "Peer compute is disabled on $peerName"
                        "privacy_locked" -> "Approve BES · Intelligence sync in System Intelligence on $peerName"
                        else -> "Offload failed on $peerName"
                    }
                }
                return PeerLlmOutcome(ok = false, noPeer = noPeerReason, peerName = peerName, via = status.peerVia, error = err)
            }

            val replyText = reply.optString("reply")
            val modelName = reply.optString("model_name").ifBlank { "On-device AI" }
            _state.update {
                it.copy(
                    totalOffloadedItems = it.totalOffloadedItems + 1,
                    totalOnDemandOffloads = it.totalOnDemandOffloads + 1,
                    lastSyncAtMs = System.currentTimeMillis(),
                    lastPeerName = peerName,
                    lastOffloadSummary = "Analyzed on $peerName ($modelName · ${status.peerVia})",
                    lastError = "",
                )
            }
            return PeerLlmOutcome(ok = true, reply = replyText, modelName = modelName, peerName = peerName, via = status.peerVia)
        } finally {
            pendingJobs.remove(jobId)
            _state.update { it.copy(isOffloading = false) }
        }
    }

    private fun findChargingLlmWorker(ctx: Context, allowInternet: Boolean): PairComputePlanner.PeerCapability? {
        val effective = buildEffectivePeerCapabilities(ctx)
        val core = BesCoreClient.state.value
        return PairComputePlanner.selectChargingLlmPeer(
            peers = effective,
            linkVia = { id -> core.via(id) },
            allowInternet = allowInternet,
        )
    }

    private suspend fun handleIncomingLlmRequest(
        ctx: Context,
        senderId: String,
        senderName: String,
        jobId: String,
        system: String,
        prompt: String,
        imageJpegB64: String?,
        requireCharging: Boolean,
    ) {
        val myName = BesCoreClient.deviceName(ctx)
        fun sendFailure(reason: String, error: String) {
            BesCoreClient.sendTo(
                ctx,
                senderId,
                JSONObject()
                    .put("t", "intelLlmRes")
                    .put("jobId", jobId)
                    .put("ok", false)
                    .put("peer_name", myName)
                    .put("busy_reason", reason)
                    .put("error", error),
            )
        }

        if (!IntelligencePrefs.peerCompute(ctx)) {
            sendFailure("disabled", "Peer compute disabled on $myName")
            return
        }
        val (charging, _) = readLocalBattery(ctx)
        if (requireCharging && !charging) {
            sendFailure("unplugged", "$myName is not charging")
            return
        }
        if (!isSystemIntelligenceInstalled(ctx)) {
            sendFailure("si_unavailable", "System Intelligence is not installed on $myName")
            return
        }
        try {
            _state.update {
                it.copy(
                    isServingPeerCompute = true,
                    lastOffloadSummary = "Analyzing screenshot for $senderName…",
                )
            }
            val extras = Bundle().apply {
                putString("system", system)
                putString("prompt", prompt)
                putBoolean("require_charging", requireCharging)
                if (!imageJpegB64.isNullOrBlank()) putString("image_jpeg_b64", imageJpegB64)
            }
            val res = ctx.contentResolver.call(SI_PROVIDER_URI, METHOD_RUN_PEER_LLM_PROMPT, prompt, extras)
            val ok = res?.getBoolean("ok", false) == true
            val replyText = res?.getString("reply").orEmpty()
            val modelName = res?.getString("model_name").orEmpty()
            val err = res?.getString("error").orEmpty()
            if (!ok || replyText.isBlank()) {
                val busyReason = if (err.contains("charging", ignoreCase = true)) "unplugged" else "error"
                sendFailure(busyReason, err.ifBlank { "Local model unavailable on $myName" })
                return
            }
            BesCoreClient.sendTo(
                ctx,
                senderId,
                JSONObject()
                    .put("t", "intelLlmRes")
                    .put("jobId", jobId)
                    .put("ok", true)
                    .put("reply", replyText)
                    .put("model_name", modelName)
                    .put("peer_name", myName),
            )
            _state.update {
                it.copy(
                    totalAnalyzedForPeers = it.totalAnalyzedForPeers + 1,
                    lastSyncAtMs = System.currentTimeMillis(),
                    lastPeerName = senderName,
                    lastOffloadSummary = "Analyzed screenshot for $senderName ($modelName)",
                    lastError = "",
                )
            }
        } catch (se: SecurityException) {
            Log.w(TAG, "SI denied run_peer_llm_prompt: ${se.message}")
            _state.update { it.copy(lastError = "Approve BES · Intelligence sync in System Intelligence → Privacy") }
            sendFailure("privacy_locked", "Approve BES · Intelligence sync in System Intelligence → Privacy on $myName")
        } catch (t: Throwable) {
            Log.w(TAG, "run_peer_llm_prompt failed", t)
            sendFailure("error", t.message ?: "Peer LLM error on $myName")
        } finally {
            _state.update { it.copy(isServingPeerCompute = false) }
        }
    }

    private suspend fun maybeAutoStartOffload(ctx: Context) {
        if (!IntelligencePrefs.peerCompute(ctx)) return
        val now = System.currentTimeMillis()
        if (now - lastAutoOffloadAtMs < OFFLOAD_COOLDOWN_MS) return
        val local = queryLocalComputeStatus(ctx)
        if (!local.isNightWindow || local.charging || !local.peerOffloadEnabled) return
        if (local.pendingWork <= 0) return
        lastAutoOffloadAtMs = now
        startOffloadSession(ctx, manual = false)
    }

    private suspend fun startOffloadSession(ctx: Context, manual: Boolean) {
        if (!offloadRunning.compareAndSet(false, true)) return
        try {
            val local = queryLocalComputeStatus(ctx)
            if (!manual && local.charging) return

            val effectivePeers = buildEffectivePeerCapabilities(ctx)
            val core = BesCoreClient.state.value
            val worker = PairComputePlanner.selectChargingWorkerPeer(
                localCharging = local.charging,
                peers = effectivePeers,
                isLocalLink = { id -> core.via(id) == PeerVia.Lan || core.via(id) == PeerVia.Direct },
                forceEvenIfLocalCharging = manual,
            )

            if (worker == null) {
                if (manual) {
                    val hasAnyCharging = effectivePeers.any { it.charging && it.siReady }
                    val msg = when {
                        local.charging && !hasAnyCharging -> "This device is charging; no charging peer on local Wi-Fi"
                        hasAnyCharging -> "Charging peer isn't on the same local Wi-Fi / Wi-Fi Direct yet"
                        else -> "No charging paired device available for Pair compute"
                    }
                    _state.update { it.copy(lastOffloadSummary = msg) }
                }
                return
            }

            _state.update {
                it.copy(
                    isOffloading = true,
                    lastOffloadSummary = "Connecting to ${worker.peerName} (charging)…",
                    lastError = "",
                )
            }

            var sessionItems = 0
            var sessionEmbeddings = 0
            var sessionFaces = 0
            var sessionProposals = 0

            for (batchIdx in 0 until MAX_OFFLOAD_BATCHES_PER_SESSION) {
                if (!manual && readLocalBattery(ctx).first) break
                val via = BesCoreClient.state.value.via(worker.peerId)
                if (via != PeerVia.Lan && via != PeerVia.Direct) break

                val exported = exportRawBatchForOffload(ctx, runLightScan = (batchIdx == 0)) ?: break
                val (batchJson, count) = exported
                if (count <= 0) break

                val jobId = UUID.randomUUID().toString()
                val deferred = CompletableDeferred<JSONObject>()
                pendingJobs[jobId] = deferred

                _state.update {
                    it.copy(lastOffloadSummary = "Sending batch ${batchIdx + 1} ($count items) to ${worker.peerName}…")
                }

                val sent = BesCoreClient.sendTo(
                    ctx,
                    worker.peerId,
                    JSONObject()
                        .put("t", "intelOffloadBatch")
                        .put("jobId", jobId)
                        .put("batch", batchJson)
                        .put("force", manual),
                )
                if (!sent) {
                    pendingJobs.remove(jobId)
                    break
                }

                val reply = withTimeoutOrNull(OFFLOAD_JOB_TIMEOUT_MS) { deferred.await() }
                pendingJobs.remove(jobId)
                if (reply == null) {
                    _state.update { it.copy(lastOffloadSummary = "Timed out waiting for ${worker.peerName}") }
                    break
                }
                if (reply.optString("t") == "intelOffloadBusy") {
                    val reason = reply.optString("reason", "busy")
                    _state.update { it.copy(lastOffloadSummary = "${worker.peerName} paused Pair compute ($reason)") }
                    break
                }

                val resultJson = reply.optString("result")
                if (resultJson.isBlank()) break

                val applied = applyOffloadResult(ctx, resultJson, worker.peerName)
                sessionItems += applied.first
                sessionEmbeddings += applied.second
                sessionFaces += applied.third
                sessionProposals += applied.fourth

                _state.update {
                    it.copy(
                        totalOffloadedItems = it.totalOffloadedItems + applied.first,
                        lastSyncAtMs = System.currentTimeMillis(),
                        lastPeerName = worker.peerName,
                        lastOffloadSummary = "${worker.peerName} analyzed $sessionItems items ($sessionEmbeddings vectors, $sessionFaces faces)",
                    )
                }
                if (count < 4) break
            }

            if (sessionItems > 0) {
                val summary = buildString {
                    append("${worker.peerName} analyzed $sessionItems items")
                    val extras = buildList {
                        if (sessionEmbeddings > 0) add("$sessionEmbeddings vectors")
                        if (sessionFaces > 0) add("$sessionFaces faces")
                        if (sessionProposals > 0) add("$sessionProposals proposals")
                    }
                    if (extras.isNotEmpty()) append(" · ${extras.joinToString(", ")}")
                }
                _state.update {
                    it.copy(
                        lastSyncAtMs = System.currentTimeMillis(),
                        lastPeerName = worker.peerName,
                        lastOffloadSummary = summary,
                    )
                }
                if (IntelligencePrefs.nightIndexSync(ctx)) maybePushIndexToPeer(ctx, worker.peerId, force = true)
                if (IntelligencePrefs.autoSync(ctx)) pushPeopleToPeer(ctx, worker.peerId)
            } else if (manual) {
                _state.update { it.copy(lastOffloadSummary = "Everything is already analyzed — nothing to offload") }
            }
        } finally {
            _state.update { it.copy(isOffloading = false) }
            offloadRunning.set(false)
        }
    }

    private suspend fun handleIncomingOffloadBatch(
        ctx: Context,
        senderId: String,
        senderName: String,
        jobId: String,
        batchJson: String,
        force: Boolean,
    ) {
        if (!IntelligencePrefs.peerCompute(ctx)) {
            BesCoreClient.sendTo(ctx, senderId, JSONObject().put("t", "intelOffloadBusy").put("jobId", jobId).put("reason", "disabled"))
            return
        }
        val (charging, _) = readLocalBattery(ctx)
        if (!charging && !force) {
            BesCoreClient.sendTo(ctx, senderId, JSONObject().put("t", "intelOffloadBusy").put("jobId", jobId).put("reason", "unplugged"))
            return
        }
        if (!workerBusy.compareAndSet(false, true)) {
            BesCoreClient.sendTo(ctx, senderId, JSONObject().put("t", "intelOffloadBusy").put("jobId", jobId).put("reason", "busy"))
            return
        }
        try {
            _state.update {
                it.copy(
                    isServingPeerCompute = true,
                    lastOffloadSummary = "Analyzing batch for $senderName…",
                )
            }
            val extras = Bundle().apply {
                putString("json", batchJson)
                putBoolean("require_charging", !force)
            }
            val res = ctx.contentResolver.call(SI_PROVIDER_URI, METHOD_ANALYZE_OFFLOAD_BATCH, null, extras)
            val ok = res?.getBoolean("ok", false) == true
            val resultJson = res?.getString("json").orEmpty()
            if (!ok || resultJson.isBlank()) {
                val err = res?.getString("error").orEmpty().ifBlank { "unavailable" }
                BesCoreClient.sendTo(ctx, senderId, JSONObject().put("t", "intelOffloadBusy").put("jobId", jobId).put("reason", err))
                return
            }

            val analyzedCount = runCatching { JSONObject(resultJson).optInt("count", 0) }.getOrDefault(0)
            BesCoreClient.sendTo(
                ctx,
                senderId,
                JSONObject().put("t", "intelOffloadResult").put("jobId", jobId).put("result", resultJson),
            )
            _state.update {
                it.copy(
                    totalAnalyzedForPeers = it.totalAnalyzedForPeers + analyzedCount,
                    lastSyncAtMs = System.currentTimeMillis(),
                    lastPeerName = senderName,
                    lastOffloadSummary = "Analyzed $analyzedCount items for $senderName",
                    lastError = "",
                )
            }
        } catch (se: SecurityException) {
            Log.w(TAG, "SI denied analyze_offload_batch: ${se.message}")
            _state.update { it.copy(lastError = "Approve BES · Intelligence sync in System Intelligence → Privacy") }
            BesCoreClient.sendTo(ctx, senderId, JSONObject().put("t", "intelOffloadBusy").put("jobId", jobId).put("reason", "privacy_locked"))
        } catch (t: Throwable) {
            Log.w(TAG, "analyze_offload_batch failed", t)
            BesCoreClient.sendTo(ctx, senderId, JSONObject().put("t", "intelOffloadBusy").put("jobId", jobId).put("reason", "error"))
        } finally {
            _state.update { it.copy(isServingPeerCompute = false) }
            workerBusy.set(false)
        }
    }

    private fun buildEffectivePeerCapabilities(ctx: Context): List<PairComputePlanner.PeerCapability> {
        val merged = LinkedHashMap<String, PairComputePlanner.PeerCapability>()
        for ((id, cap) in peerCaps) merged[id] = cap

        // Optional cross-plugin enrichment from Connected Devices (if installed) for fresh battery/charging state
        val cdRaw = BesCoreClient.callPlugin(ctx, "connected_devices", "get_remote_battery", "{}")
        val cdArr = runCatching { JSONArray(cdRaw.orEmpty()) }.getOrNull()
        val corePeers = BesCoreClient.state.value.peers
        if (cdArr != null) {
            for (i in 0 until cdArr.length()) {
                val o = cdArr.optJSONObject(i) ?: continue
                val id = o.optString("peerId").takeIf { it.isNotBlank() } ?: continue
                if (corePeers[id]?.pc == true) continue
                val charging = o.optBoolean("charging", false)
                val pct = o.optInt("batteryPct", 0)
                val updatedAt = o.optLong("updatedAt", 0L)
                val name = o.optString("peerName").ifBlank { corePeers[id]?.name ?: "Paired device" }
                val existing = merged[id]
                if (existing != null) {
                    if (updatedAt > existing.updatedAtMs) {
                        merged[id] = existing.copy(charging = charging, batteryPct = pct, updatedAtMs = updatedAt)
                    }
                } else {
                    merged[id] = PairComputePlanner.PeerCapability(
                        peerId = id,
                        peerName = name,
                        charging = charging,
                        batteryPct = pct,
                        isNightWindow = false,
                        siReady = true,
                        localLlmReady = true,
                        peerComputeEnabled = true,
                        pendingWork = 0,
                        updatedAtMs = updatedAt,
                    )
                }
            }
        }
        return merged.values.toList()
    }

    private fun sendCapability(ctx: Context, toPeerId: String?) {
        val local = queryLocalComputeStatus(ctx)
        val payload = JSONObject()
            .put("t", "intelCap")
            .put("charging", local.charging)
            .put("batteryPct", local.batteryPct)
            .put("isNightWindow", local.isNightWindow)
            .put("siReady", local.siReady)
            .put("localLlmReady", local.localLlmReady)
            .put("pendingWork", local.pendingWork)
            .put("peerComputeEnabled", local.peerOffloadEnabled && IntelligencePrefs.peerCompute(ctx))
        if (toPeerId == null) BesCoreClient.send(ctx, payload) else BesCoreClient.sendTo(ctx, toPeerId, payload)
    }

    private fun queryLocalComputeStatus(ctx: Context): LocalComputeStatus {
        val (charging, pct) = readLocalBattery(ctx)
        if (!isSystemIntelligenceInstalled(ctx) || !hasSystemPermission(ctx)) {
            return LocalComputeStatus(charging, pct, false, false, false, 0, false, false)
        }
        return runCatching {
            val res = ctx.contentResolver.call(SI_PROVIDER_URI, METHOD_GET_COMPUTE_STATUS, null, null)
            if (res == null) {
                LocalComputeStatus(charging, pct, false, false, false, 0, false, false)
            } else {
                LocalComputeStatus(
                    charging = res.getBoolean("charging", charging),
                    batteryPct = pct,
                    isNightWindow = res.getBoolean("is_night_window", false),
                    siReady = true,
                    localLlmReady = res.getBoolean("local_llm_ready", false),
                    pendingWork = res.getInt("pending_work", 0),
                    peerOffloadEnabled = res.getBoolean("peer_offload_enabled", true),
                    nightSyncEnabled = res.getBoolean("night_sync_enabled", true),
                )
            }
        }.getOrElse {
            LocalComputeStatus(charging, pct, false, false, false, 0, false, false)
        }
    }

    private fun readLocalBattery(ctx: Context): Pair<Boolean, Int> {
        val intent = runCatching {
            ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return false to 0
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val pct = if (level >= 0) (level * 100 / scale).coerceIn(0, 100) else 0
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            (status == BatteryManager.BATTERY_STATUS_FULL && plugged != 0)
        return charging to pct
    }

    private fun broadcastPeopleSnapshot(ctx: Context, reason: String) {
        val exported = exportPeopleSnapshot(ctx) ?: return
        val (json, count) = exported
        BesCoreClient.send(ctx, JSONObject().put("t", "intelligence").put("data", json).put("count", count))
        _state.update {
            it.copy(
                localPeopleCount = count,
                lastSyncAtMs = System.currentTimeMillis(),
                lastSummary = "$reason · $count people",
                lastError = "",
            )
        }
    }

    private fun pushPeopleToPeer(ctx: Context, peerId: String) {
        val exported = exportPeopleSnapshot(ctx) ?: return
        val (json, count) = exported
        BesCoreClient.sendTo(ctx, peerId, JSONObject().put("t", "intelligence").put("data", json).put("count", count))
        _state.update { it.copy(localPeopleCount = count) }
    }

    private fun broadcastProposalsSnapshot(ctx: Context) {
        val exported = exportProposalsSnapshot(ctx) ?: return
        val (json, count) = exported
        BesCoreClient.send(ctx, JSONObject().put("t", "intelProposalsSync").put("data", json).put("count", count))
    }

    private fun pushProposalsToPeer(ctx: Context, peerId: String) {
        val exported = exportProposalsSnapshot(ctx) ?: return
        val (json, count) = exported
        BesCoreClient.sendTo(ctx, peerId, JSONObject().put("t", "intelProposalsSync").put("data", json).put("count", count))
    }

    private fun maybePushIndexToPeer(ctx: Context, peerId: String, force: Boolean): Int {
        val now = System.currentTimeMillis()
        val last = lastIndexSyncByPeer[peerId] ?: 0L
        if (!force && now - last < NIGHT_INDEX_SYNC_COOLDOWN_MS) return 0
        lastIndexSyncByPeer[peerId] = now
        var totalSent = 0
        for (chunkIdx in 0 until MAX_INDEX_SYNC_CHUNKS) {
            val exported = exportIndexChunk(ctx, offset = chunkIdx * INDEX_SYNC_CHUNK_SIZE, limit = INDEX_SYNC_CHUNK_SIZE)
                ?: break
            val (json, count) = exported
            if (count <= 0) break
            BesCoreClient.sendTo(ctx, peerId, JSONObject().put("t", "intelIndexSync").put("data", json).put("count", count))
            totalSent += count
            if (count < INDEX_SYNC_CHUNK_SIZE) break
        }
        return totalSent
    }

    private fun pushIndexToAllPeers(ctx: Context, force: Boolean): Int {
        var totalSent = 0
        for (chunkIdx in 0 until MAX_INDEX_SYNC_CHUNKS) {
            val exported = exportIndexChunk(ctx, offset = chunkIdx * INDEX_SYNC_CHUNK_SIZE, limit = INDEX_SYNC_CHUNK_SIZE)
                ?: break
            val (json, count) = exported
            if (count <= 0) break
            BesCoreClient.send(ctx, JSONObject().put("t", "intelIndexSync").put("data", json).put("count", count))
            totalSent += count
            if (count < INDEX_SYNC_CHUNK_SIZE) break
        }
        if (force) {
            val now = System.currentTimeMillis()
            BesCoreClient.state.value.peers.keys.forEach { lastIndexSyncByPeer[it] = now }
        }
        return totalSent
    }

    private fun exportPeopleSnapshot(ctx: Context): Pair<String, Int>? = try {
        val res = ctx.contentResolver.call(SI_PROVIDER_URI, METHOD_EXPORT_PEOPLE, null, null)
        val json = res?.getString("json")
        val count = res?.getInt("count", 0) ?: 0
        if (json.isNullOrBlank()) null else json to count
    } catch (se: SecurityException) {
        _state.update { it.copy(lastError = "Approve BES · Intelligence sync in System Intelligence → Privacy") }
        null
    } catch (t: Throwable) {
        _state.update { it.copy(lastError = "Could not read System Intelligence: ${t.message}") }
        null
    }

    private fun exportProposalsSnapshot(ctx: Context): Pair<String, Int>? = try {
        val res = ctx.contentResolver.call(SI_PROVIDER_URI, METHOD_EXPORT_PROPOSALS, null, null)
        val json = res?.getString("json")
        val count = res?.getInt("count", 0) ?: 0
        if (json.isNullOrBlank()) null else json to count
    } catch (se: SecurityException) {
        _state.update { it.copy(lastError = "Approve BES · Intelligence sync in System Intelligence → Privacy") }
        null
    } catch (_: Throwable) {
        null
    }

    private fun exportIndexChunk(ctx: Context, offset: Int, limit: Int): Pair<String, Int>? = try {
        val extras = Bundle().apply {
            putInt("offset", offset)
            putInt("limit", limit)
        }
        val res = ctx.contentResolver.call(SI_PROVIDER_URI, METHOD_EXPORT_INDEX, null, extras)
        val json = res?.getString("json")
        val count = res?.getInt("count", 0) ?: 0
        if (json.isNullOrBlank()) null else json to count
    } catch (se: SecurityException) {
        _state.update { it.copy(lastError = "Approve BES · Intelligence sync in System Intelligence → Privacy") }
        null
    } catch (_: Throwable) {
        null
    }

    private fun exportRawBatchForOffload(ctx: Context, runLightScan: Boolean): Pair<String, Int>? = try {
        val extras = Bundle().apply {
            putBoolean("run_light_scan", runLightScan)
            putInt("max_text", 8)
            putInt("max_photos", 2)
        }
        val res = ctx.contentResolver.call(SI_PROVIDER_URI, METHOD_EXPORT_RAW_OFFLOAD, null, extras)
        val json = res?.getString("json")
        val count = res?.getInt("count", 0) ?: 0
        if (json.isNullOrBlank()) null else json to count
    } catch (se: SecurityException) {
        _state.update { it.copy(lastError = "Approve BES · Intelligence sync in System Intelligence → Privacy") }
        null
    } catch (_: Throwable) {
        null
    }

    private data class Quad(val first: Int, val second: Int, val third: Int, val fourth: Int)

    private fun applyOffloadResult(ctx: Context, resultJson: String, peerName: String): Quad = try {
        val extras = Bundle().apply {
            putString("json", resultJson)
            putString("peer_name", peerName)
        }
        val res = ctx.contentResolver.call(SI_PROVIDER_URI, METHOD_APPLY_OFFLOAD_RESULT, null, extras)
        Quad(
            first = res?.getInt("items_updated", 0) ?: 0,
            second = res?.getInt("embeddings_applied", 0) ?: 0,
            third = res?.getInt("faces_applied", 0) ?: 0,
            fourth = res?.getInt("proposals_applied", 0) ?: 0,
        )
    } catch (_: Throwable) {
        Quad(0, 0, 0, 0)
    }

    private fun importPeopleFromPeer(ctx: Context, peerName: String, json: String) {
        try {
            val extras = Bundle().apply {
                putString("json", json)
                putString("peer_name", peerName)
            }
            val res = ctx.contentResolver.call(SI_PROVIDER_URI, METHOD_IMPORT_PEOPLE, json, extras)
            val matched = res?.getInt("matched", 0) ?: 0
            val created = res?.getInt("created", 0) ?: 0
            val merged = res?.getInt("merged", 0) ?: 0
            val summary = buildString {
                append("Synced with $peerName")
                val parts = buildList {
                    if (matched > 0) add("$matched matched")
                    if (merged > 0) add("$merged merged")
                    if (created > 0) add("$created pre-seeded")
                }
                if (parts.isNotEmpty()) append(" · ${parts.joinToString(", ")}")
            }
            _state.update {
                it.copy(
                    lastSyncAtMs = System.currentTimeMillis(),
                    lastPeerName = peerName,
                    lastSummary = summary,
                    lastError = "",
                )
            }
        } catch (se: SecurityException) {
            _state.update { it.copy(lastError = "Approve BES · Intelligence sync in System Intelligence → Privacy") }
        } catch (t: Throwable) {
            _state.update { it.copy(lastError = "Import failed: ${t.message}") }
        }
    }

    private fun importProposalsFromPeer(ctx: Context, peerId: String, peerName: String, json: String) {
        try {
            val extras = Bundle().apply {
                putString("json", json)
                putString("peer_id", peerId)
                putString("peer_name", peerName)
            }
            val res = ctx.contentResolver.call(SI_PROVIDER_URI, METHOD_IMPORT_PROPOSALS, json, extras)
            val inserted = res?.getInt("inserted", 0) ?: 0
            val updated = res?.getInt("updated", 0) ?: 0
            val deleted = res?.getInt("deleted", 0) ?: 0
            if (inserted > 0 || updated > 0 || deleted > 0) {
                val parts = buildList {
                    if (inserted > 0) add("$inserted new")
                    if (updated > 0) add("$updated updated")
                    if (deleted > 0) add("$deleted removed")
                }
                _state.update {
                    it.copy(
                        lastSyncAtMs = System.currentTimeMillis(),
                        lastPeerName = peerName,
                        lastSummary = "Synced actions with $peerName · ${parts.joinToString(", ")}",
                        lastError = "",
                    )
                }
            }
        } catch (se: SecurityException) {
            _state.update { it.copy(lastError = "Approve BES · Intelligence sync in System Intelligence → Privacy") }
        } catch (_: Throwable) {
        }
    }

    private fun importIndexFromPeer(ctx: Context, peerId: String, peerName: String, json: String) {
        try {
            val extras = Bundle().apply {
                putString("json", json)
                putString("peer_id", peerId)
                putString("peer_name", peerName)
            }
            val res = ctx.contentResolver.call(SI_PROVIDER_URI, METHOD_IMPORT_INDEX, null, extras)
            val upserted = res?.getInt("upserted", 0) ?: 0
            val proposals = res?.getInt("proposals", 0) ?: 0
            if (upserted > 0 || proposals > 0) {
                val parts = buildList {
                    if (upserted > 0) add("$upserted scanned items")
                    if (proposals > 0) add("$proposals proposals")
                }
                _state.update {
                    it.copy(
                        lastSyncAtMs = System.currentTimeMillis(),
                        lastPeerName = peerName,
                        totalSyncedIndexItems = it.totalSyncedIndexItems + upserted,
                        lastSummary = "Synced from $peerName · ${parts.joinToString(", ")}",
                        lastError = "",
                    )
                }
            }
        } catch (se: SecurityException) {
            _state.update { it.copy(lastError = "Approve BES · Intelligence sync in System Intelligence → Privacy") }
        } catch (_: Throwable) {
        }
    }
}
