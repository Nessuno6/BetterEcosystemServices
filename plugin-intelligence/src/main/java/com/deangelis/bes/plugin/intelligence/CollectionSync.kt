package com.deangelis.bes.plugin.intelligence

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import com.deangelis.bes.plugin.api.BesCoreClient
import com.deangelis.bes.plugin.api.PeerVia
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
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Pure LWW + tombstone diff engine for bidirectional My Collection cross-device sync.
 * Unit-tested on JVM without Android dependencies.
 */
object CollectionSyncPlanner {

    data class CollectionStub(
        val id: String,
        val updatedAtMs: Long,
    )

    data class ItemStub(
        val id: String,
        val updatedAtMs: Long,
        val hasMedia: Boolean,
        val mediaSize: Long,
        val mediaSha256: String,
    )

    data class TombstoneStub(
        val entityType: String,
        val entityId: String,
        val deletedAtMs: Long,
    )

    data class Manifest(
        val collections: Map<String, CollectionStub>,
        val items: Map<String, ItemStub>,
        val tombstones: Map<Pair<String, String>, TombstoneStub>,
    )

    data class SyncPlan(
        val tombstonesToApplyLocally: List<TombstoneStub>,
        val collectionsToRequest: List<String>,
        val itemsToRequest: List<String>,
        val mediaToRequest: List<String>,
        val tombstonesToPush: List<TombstoneStub>,
        val collectionsToPush: List<String>,
        val itemsToPush: List<String>,
        val mediaToPush: List<String>,
    )

    fun parseManifest(obj: JSONObject): Manifest {
        val cols = LinkedHashMap<String, CollectionStub>()
        val cArr = obj.optJSONArray("collections")
        if (cArr != null) {
            for (i in 0 until cArr.length()) {
                val o = cArr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                if (id.isNotBlank()) cols[id] = CollectionStub(id, o.optLong("updatedAtMs", 0L))
            }
        }
        val items = LinkedHashMap<String, ItemStub>()
        val iArr = obj.optJSONArray("items")
        if (iArr != null) {
            for (i in 0 until iArr.length()) {
                val o = iArr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                if (id.isNotBlank()) {
                    items[id] = ItemStub(
                        id = id,
                        updatedAtMs = o.optLong("updatedAtMs", 0L),
                        hasMedia = o.optBoolean("hasMedia", false),
                        mediaSize = o.optLong("mediaSize", 0L),
                        mediaSha256 = o.optString("mediaSha256"),
                    )
                }
            }
        }
        val tombs = LinkedHashMap<Pair<String, String>, TombstoneStub>()
        val tArr = obj.optJSONArray("tombstones")
        if (tArr != null) {
            for (i in 0 until tArr.length()) {
                val o = tArr.optJSONObject(i) ?: continue
                val et = o.optString("entityType")
                val eid = o.optString("entityId")
                val ts = o.optLong("deletedAtMs", 0L)
                if (et.isNotBlank() && eid.isNotBlank() && ts > 0L) {
                    tombs[et to eid] = TombstoneStub(et, eid, ts)
                }
            }
        }
        return Manifest(cols, items, tombs)
    }

    fun computePlan(
        local: Manifest,
        remote: Manifest,
        maxMediaBytes: Long = Long.MAX_VALUE,
    ): SyncPlan {
        val tombstonesToApply = mutableListOf<TombstoneStub>()
        for ((key, rTomb) in remote.tombstones) {
            val lTomb = local.tombstones[key]
            if (lTomb != null && lTomb.deletedAtMs >= rTomb.deletedAtMs) continue
            val localUpdated = when (rTomb.entityType) {
                "item" -> local.items[rTomb.entityId]?.updatedAtMs ?: 0L
                "collection" -> local.collections[rTomb.entityId]?.updatedAtMs ?: 0L
                else -> 0L
            }
            if (rTomb.deletedAtMs >= localUpdated) {
                tombstonesToApply.add(rTomb)
            }
        }

        val tombstonesToPush = mutableListOf<TombstoneStub>()
        for ((key, lTomb) in local.tombstones) {
            val rTomb = remote.tombstones[key]
            if (rTomb != null && rTomb.deletedAtMs >= lTomb.deletedAtMs) continue
            val remoteUpdated = when (lTomb.entityType) {
                "item" -> remote.items[lTomb.entityId]?.updatedAtMs ?: 0L
                "collection" -> remote.collections[lTomb.entityId]?.updatedAtMs ?: 0L
                else -> 0L
            }
            if (lTomb.deletedAtMs >= remoteUpdated) {
                tombstonesToPush.add(lTomb)
            }
        }

        val colsToRequest = mutableListOf<String>()
        for ((id, rCol) in remote.collections) {
            val lTomb = local.tombstones["collection" to id]
            if (lTomb != null && lTomb.deletedAtMs >= rCol.updatedAtMs) continue
            val lCol = local.collections[id]
            if (lCol == null || rCol.updatedAtMs > lCol.updatedAtMs) {
                colsToRequest.add(id)
            }
        }

        val colsToPush = mutableListOf<String>()
        for ((id, lCol) in local.collections) {
            val rTomb = remote.tombstones["collection" to id]
            if (rTomb != null && rTomb.deletedAtMs >= lCol.updatedAtMs) continue
            val rCol = remote.collections[id]
            if (rCol == null || lCol.updatedAtMs > rCol.updatedAtMs) {
                colsToPush.add(id)
            }
        }

        val itemsToRequest = mutableListOf<String>()
        val mediaToRequest = mutableListOf<String>()
        for ((id, rItem) in remote.items) {
            val lTomb = local.tombstones["item" to id]
            if (lTomb != null && lTomb.deletedAtMs >= rItem.updatedAtMs) continue
            val lItem = local.items[id]
            val itemNeedsUpdate = lItem == null || rItem.updatedAtMs > lItem.updatedAtMs
            if (itemNeedsUpdate) {
                itemsToRequest.add(id)
            }
            val withinLimit = rItem.mediaSize <= maxMediaBytes
            val mediaMissingOrDiff = rItem.hasMedia && withinLimit && (
                lItem == null ||
                    !lItem.hasMedia ||
                    (rItem.updatedAtMs >= lItem.updatedAtMs &&
                        rItem.mediaSha256.isNotBlank() &&
                        rItem.mediaSha256 != lItem.mediaSha256)
                )
            if (mediaMissingOrDiff && !itemNeedsUpdate) {
                // If item metadata is already up-to-date, request media directly;
                // if item metadata is also being requested, import_item will request media after saving.
                mediaToRequest.add(id)
            }
        }

        val itemsToPush = mutableListOf<String>()
        val mediaToPush = mutableListOf<String>()
        for ((id, lItem) in local.items) {
            val rTomb = remote.tombstones["item" to id]
            if (rTomb != null && rTomb.deletedAtMs >= lItem.updatedAtMs) continue
            val rItem = remote.items[id]
            val remoteNeedsUpdate = rItem == null || lItem.updatedAtMs > rItem.updatedAtMs
            if (remoteNeedsUpdate) {
                itemsToPush.add(id)
            }
            val withinLimit = lItem.mediaSize <= maxMediaBytes
            val remoteNeedsMedia = lItem.hasMedia && withinLimit && (
                rItem == null ||
                    !rItem.hasMedia ||
                    (lItem.updatedAtMs >= rItem.updatedAtMs &&
                        lItem.mediaSha256.isNotBlank() &&
                        lItem.mediaSha256 != rItem.mediaSha256)
                )
            if (remoteNeedsMedia && !remoteNeedsUpdate) {
                mediaToPush.add(id)
            }
        }

        return SyncPlan(
            tombstonesToApplyLocally = tombstonesToApply,
            collectionsToRequest = colsToRequest,
            itemsToRequest = itemsToRequest,
            mediaToRequest = mediaToRequest,
            tombstonesToPush = tombstonesToPush,
            collectionsToPush = colsToPush,
            itemsToPush = itemsToPush,
            mediaToPush = mediaToPush,
        )
    }
}

/**
 * End-to-end encrypted bidirectional sync for every element saved in My Collection
 * (items, collections, deletion tombstones, and attached screenshots/audio/files).
 */
object CollectionSync {
    private const val TAG = "CollectionSync"
    const val MC_PACKAGE = "com.nessuno6.mycollection"
    const val MC_SYNC_AUTHORITY = "com.nessuno6.mycollection.sync"
    private val MC_SYNC_URI: Uri = Uri.parse("content://$MC_SYNC_AUTHORITY")

    const val ACTION_COLLECTION_CHANGED = "com.nessuno6.mycollection.ACTION_COLLECTION_CHANGED"

    private const val METHOD_GET_MANIFEST = "get_sync_manifest"
    private const val METHOD_EXPORT_COLLECTION = "export_collection"
    private const val METHOD_EXPORT_ITEM = "export_item"
    private const val METHOD_READ_MEDIA_CHUNK = "read_media_chunk"
    private const val METHOD_IMPORT_COLLECTION = "import_collection"
    private const val METHOD_IMPORT_ITEM = "import_item"
    private const val METHOD_WRITE_MEDIA_CHUNK = "write_media_chunk"
    private const val METHOD_APPLY_TOMBSTONE = "apply_tombstone"
    private const val METHOD_NOTIFY_SYNC_STATE = "notify_sync_state"

    private const val CHUNK_BYTES = 128 * 1024
    private const val MAX_MEDIA_BYTES_LAN = 16L * 1024 * 1024
    private const val MAX_MEDIA_BYTES_INTERNET = 4L * 1024 * 1024
    private const val HELLO_COOLDOWN_MS = 10_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lastHelloByPeer = ConcurrentHashMap<String, Long>()
    private val activeMediaRequests = ConcurrentHashMap<String, Long>()

    @Volatile private var localChangeJob: Job? = null

    data class SyncState(
        val isSyncing: Boolean = false,
        val lastSyncAtMs: Long = 0L,
        val lastPeerName: String = "",
        val localItemCount: Int = 0,
        val totalReceived: Int = 0,
        val totalSent: Int = 0,
        val lastSummary: String = "",
        val lastError: String = "",
    )

    private val _state = MutableStateFlow(SyncState())
    val state: StateFlow<SyncState> = _state.asStateFlow()

    fun isMyCollectionInstalled(ctx: Context): Boolean = runCatching {
        ctx.packageManager.getPackageInfo(MC_PACKAGE, 0)
        true
    }.getOrDefault(false)

    fun openMyCollection(ctx: Context) {
        val intent = ctx.packageManager.getLaunchIntentForPackage(MC_PACKAGE) ?: return
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(intent) }
    }

    fun onPeerHello(ctx: Context, peerId: String) {
        val app = ctx.applicationContext
        if (!IntelligencePrefs.collectionSync(app) || !isMyCollectionInstalled(app)) return
        val core = BesCoreClient.state.value
        if (core.paused || !core.paired) return
        val now = System.currentTimeMillis()
        val last = lastHelloByPeer[peerId] ?: 0L
        if (now - last < HELLO_COOLDOWN_MS) return
        lastHelloByPeer[peerId] = now
        scope.launch {
            sendManifest(app, toPeerId = peerId, replyExpected = true)
        }
    }

    fun onLocalCollectionChanged(ctx: Context) {
        val app = ctx.applicationContext
        if (!IntelligencePrefs.collectionSync(app) || !isMyCollectionInstalled(app)) return
        BesCoreClient.wakeAndStart(app)
        localChangeJob?.cancel()
        localChangeJob = scope.launch {
            delay(1_200L)
            BesCoreClient.awaitBridge(app)
            val core = BesCoreClient.state.value
            if (core.paused || !core.paired) return@launch
            sendManifest(app, toPeerId = null, replyExpected = true)
        }
    }

    fun syncNow(ctx: Context): String {
        val app = ctx.applicationContext
        if (!isMyCollectionInstalled(app)) {
            val msg = "My Collection is not installed on this device"
            _state.update { it.copy(lastError = msg) }
            return msg
        }
        BesCoreClient.wakeAndStart(app)
        scope.launch {
            _state.update { it.copy(isSyncing = true, lastError = "") }
            try {
                BesCoreClient.awaitBridge(app)
                val sent = sendManifest(app, toPeerId = null, replyExpected = true)
                if (sent) {
                    BesCoreClient.send(app, JSONObject().put("t", "mcManifestReq"))
                    val count = _state.value.localItemCount
                    val summary = "Syncing $count Collection items with paired devices…"
                    _state.update { it.copy(lastSummary = summary) }
                }
            } finally {
                delay(1_200L)
                _state.update { it.copy(isSyncing = false) }
            }
        }
        return "Syncing My Collection with paired devices…"
    }

    fun statusSummary(ctx: Context): String {
        val s = _state.value
        return when {
            !isMyCollectionInstalled(ctx) -> "My Collection not installed"
            s.isSyncing -> "Syncing My Collection…"
            s.lastError.isNotBlank() -> s.lastError
            s.lastSummary.isNotBlank() -> s.lastSummary
            else -> "Ready · auto-syncs every saved item & attachment"
        }
    }

    fun onMessage(ctx: Context, senderId: String, senderName: String, via: PeerVia, msg: JSONObject) {
        val app = ctx.applicationContext
        if (!IntelligencePrefs.collectionSync(app) || !isMyCollectionInstalled(app)) return
        val peerLabel = senderName.ifBlank { "Paired device" }
        when (msg.optString("t")) {
            "mcManifestReq" -> {
                scope.launch { sendManifest(app, toPeerId = senderId, replyExpected = false) }
            }
            "mcManifest" -> {
                val dataStr = msg.optString("data")
                val replyExpected = msg.optBoolean("reply", false)
                if (dataStr.isBlank()) return
                scope.launch {
                    handleRemoteManifest(app, senderId, peerLabel, via, dataStr, replyExpected)
                }
            }
            "mcReq" -> {
                val colIds = jsonStringList(msg.optJSONArray("collections"))
                val itemIds = jsonStringList(msg.optJSONArray("items"))
                val mediaIds = jsonStringList(msg.optJSONArray("media"))
                scope.launch {
                    handleRemoteRequest(app, senderId, peerLabel, via, colIds, itemIds, mediaIds)
                }
            }
            "mcCollection" -> {
                val dataStr = msg.optString("data")
                if (dataStr.isBlank()) return
                scope.launch {
                    val applied = callImportCollection(app, dataStr)
                    if (applied) recordSyncProgress(app, peerLabel, receivedDelta = 1)
                }
            }
            "mcItem" -> {
                val dataStr = msg.optString("data")
                if (dataStr.isBlank()) return
                scope.launch {
                    val (applied, needsMedia) = callImportItem(app, dataStr)
                    if (applied) recordSyncProgress(app, peerLabel, receivedDelta = 1)
                    if (needsMedia) {
                        val itemId = runCatching { JSONObject(dataStr).optString("id") }.getOrDefault("")
                        if (itemId.isNotBlank() && shouldRequestMedia(itemId)) {
                            BesCoreClient.sendTo(
                                app,
                                senderId,
                                JSONObject().put("t", "mcReq").put("media", JSONArray().put(itemId)),
                            )
                        }
                    }
                }
            }
            "mcMediaChunk" -> {
                scope.launch {
                    val ok = callWriteMediaChunk(
                        ctx = app,
                        itemId = msg.optString("itemId"),
                        chunkIndex = msg.optInt("chunkIndex", 0),
                        isLast = msg.optBoolean("isLast", false),
                        dataB64 = msg.optString("data"),
                        sha256 = msg.optString("sha256"),
                        ext = msg.optString("ext"),
                        mimeType = msg.optString("mimeType"),
                    )
                    if (ok && msg.optBoolean("isLast", false)) {
                        activeMediaRequests.remove(msg.optString("itemId"))
                        recordSyncProgress(app, peerLabel, receivedDelta = 0, note = "Synced attachment from $peerLabel")
                    }
                }
            }
            "mcDelete" -> {
                val entityType = msg.optString("entityType")
                val entityId = msg.optString("entityId")
                val deletedAtMs = msg.optLong("deletedAtMs", 0L)
                if (entityType.isNotBlank() && entityId.isNotBlank() && deletedAtMs > 0L) {
                    scope.launch {
                        if (callApplyTombstone(app, entityType, entityId, deletedAtMs)) {
                            recordSyncProgress(app, peerLabel, receivedDelta = 0, note = "Synced deletion from $peerLabel")
                        }
                    }
                }
            }
        }
    }

    // ─── Sync Handlers ────────────────────────────────────────────────────────

    private suspend fun sendManifest(ctx: Context, toPeerId: String?, replyExpected: Boolean): Boolean {
        val localRaw = callGetManifest(ctx) ?: return false
        val payload = JSONObject()
            .put("t", "mcManifest")
            .put("data", localRaw.first)
            .put("reply", replyExpected)
        _state.update { it.copy(localItemCount = localRaw.second, lastError = "") }
        return if (toPeerId == null) {
            BesCoreClient.send(ctx, payload)
        } else {
            BesCoreClient.sendTo(ctx, toPeerId, payload)
        }
    }

    private suspend fun handleRemoteManifest(
        ctx: Context,
        senderId: String,
        senderName: String,
        via: PeerVia,
        remoteJson: String,
        replyExpected: Boolean,
    ) {
        val localRaw = callGetManifest(ctx) ?: return
        val localObj = runCatching { JSONObject(localRaw.first) }.getOrNull() ?: return
        val remoteObj = runCatching { JSONObject(remoteJson) }.getOrNull() ?: return
        val localManifest = CollectionSyncPlanner.parseManifest(localObj)
        val remoteManifest = CollectionSyncPlanner.parseManifest(remoteObj)
        val maxMedia = if (via == PeerVia.Internet) MAX_MEDIA_BYTES_INTERNET else MAX_MEDIA_BYTES_LAN
        val plan = CollectionSyncPlanner.computePlan(localManifest, remoteManifest, maxMediaBytes = maxMedia)

        var appliedDeletes = 0
        for (t in plan.tombstonesToApplyLocally) {
            if (callApplyTombstone(ctx, t.entityType, t.entityId, t.deletedAtMs)) appliedDeletes++
        }

        if (plan.collectionsToRequest.isNotEmpty() || plan.itemsToRequest.isNotEmpty() || plan.mediaToRequest.isNotEmpty()) {
            val mediaFiltered = plan.mediaToRequest.filter { shouldRequestMedia(it) }
            val req = JSONObject().put("t", "mcReq")
            if (plan.collectionsToRequest.isNotEmpty()) req.put("collections", JSONArray(plan.collectionsToRequest))
            if (plan.itemsToRequest.isNotEmpty()) req.put("items", JSONArray(plan.itemsToRequest))
            if (mediaFiltered.isNotEmpty()) req.put("media", JSONArray(mediaFiltered))
            BesCoreClient.sendTo(ctx, senderId, req)
        }

        // Push our newer deletes, collections, items & missing media directly to sender
        for (t in plan.tombstonesToPush) {
            BesCoreClient.sendTo(
                ctx,
                senderId,
                JSONObject()
                    .put("t", "mcDelete")
                    .put("entityType", t.entityType)
                    .put("entityId", t.entityId)
                    .put("deletedAtMs", t.deletedAtMs),
            )
        }
        var sentCount = 0
        for (colId in plan.collectionsToPush) {
            val colJson = callExportCollection(ctx, colId) ?: continue
            if (BesCoreClient.sendTo(ctx, senderId, JSONObject().put("t", "mcCollection").put("data", colJson))) {
                sentCount++
            }
        }
        for (itemId in plan.itemsToPush) {
            val itemJson = callExportItem(ctx, itemId) ?: continue
            if (BesCoreClient.sendTo(ctx, senderId, JSONObject().put("t", "mcItem").put("data", itemJson))) {
                sentCount++
            }
            delay(20L)
        }
        for (mediaId in plan.mediaToPush) {
            streamItemMediaToPeer(ctx, senderId, mediaId, maxMedia)
        }

        if (replyExpected && sentCount == 0 && plan.tombstonesToPush.isEmpty() && plan.mediaToPush.isEmpty()) {
            // Already in sync — update status cleanly
            val count = callGetManifest(ctx)?.second ?: localRaw.second
            val summary = "Up to date with $senderName · $count items"
            updateSyncedState(ctx, senderName, count, summary)
        } else if (sentCount > 0 || appliedDeletes > 0) {
            val count = callGetManifest(ctx)?.second ?: localRaw.second
            val parts = buildList {
                if (sentCount > 0) add("sent $sentCount")
                if (appliedDeletes > 0) add("removed $appliedDeletes")
            }
            val summary = "Synced with $senderName · ${parts.joinToString(", ")}"
            _state.update { it.copy(totalSent = it.totalSent + sentCount) }
            updateSyncedState(ctx, senderName, count, summary)
        }
    }

    private suspend fun handleRemoteRequest(
        ctx: Context,
        senderId: String,
        senderName: String,
        via: PeerVia,
        colIds: List<String>,
        itemIds: List<String>,
        mediaIds: List<String>,
    ) {
        val maxMedia = if (via == PeerVia.Internet) MAX_MEDIA_BYTES_INTERNET else MAX_MEDIA_BYTES_LAN
        var sent = 0
        for (colId in colIds) {
            val colJson = callExportCollection(ctx, colId) ?: continue
            if (BesCoreClient.sendTo(ctx, senderId, JSONObject().put("t", "mcCollection").put("data", colJson))) sent++
        }
        for (itemId in itemIds) {
            val itemJson = callExportItem(ctx, itemId) ?: continue
            if (BesCoreClient.sendTo(ctx, senderId, JSONObject().put("t", "mcItem").put("data", itemJson))) sent++
            delay(20L)
        }
        for (mediaId in mediaIds) {
            streamItemMediaToPeer(ctx, senderId, mediaId, maxMedia)
        }
        if (sent > 0) {
            val count = callGetManifest(ctx)?.second ?: _state.value.localItemCount
            _state.update { it.copy(totalSent = it.totalSent + sent) }
            updateSyncedState(ctx, senderName, count, "Sent $sent elements to $senderName")
        }
    }

    private suspend fun streamItemMediaToPeer(ctx: Context, peerId: String, itemId: String, maxBytes: Long) {
        var offset = 0L
        var chunkIndex = 0
        while (true) {
            val res = runCatching {
                val extras = Bundle().apply {
                    putString("id", itemId)
                    putLong("offset", offset)
                    putInt("length", CHUNK_BYTES)
                }
                ctx.contentResolver.call(MC_SYNC_URI, METHOD_READ_MEDIA_CHUNK, itemId, extras)
            }.getOrNull() ?: return
            if (!res.getBoolean("ok", false)) return
            val totalSize = res.getLong("total_size", 0L)
            if (totalSize <= 0L || totalSize > maxBytes) return
            val dataB64 = res.getString("data_b64").orEmpty()
            val bytesRead = res.getInt("bytes_read", 0)
            val eof = res.getBoolean("eof", true)
            val sha256 = res.getString("sha256").orEmpty()
            val ext = res.getString("ext").orEmpty()
            val mimeType = res.getString("mime_type").orEmpty()

            val sent = BesCoreClient.sendTo(
                ctx,
                peerId,
                JSONObject()
                    .put("t", "mcMediaChunk")
                    .put("itemId", itemId)
                    .put("chunkIndex", chunkIndex)
                    .put("isLast", eof)
                    .put("data", dataB64)
                    .put("sha256", sha256)
                    .put("ext", ext)
                    .put("mimeType", mimeType),
            )
            if (!sent) return
            if (eof || bytesRead <= 0) break
            offset += bytesRead
            chunkIndex++
            delay(25L)
        }
    }

    private fun shouldRequestMedia(itemId: String): Boolean {
        val now = System.currentTimeMillis()
        val prev = activeMediaRequests[itemId]
        if (prev != null && now - prev < 30_000L) return false
        activeMediaRequests[itemId] = now
        return true
    }

    private fun recordSyncProgress(ctx: Context, peerName: String, receivedDelta: Int, note: String = "") {
        val count = callGetManifest(ctx)?.second ?: _state.value.localItemCount
        val totalRecv = _state.value.totalReceived + receivedDelta
        val summary = note.ifBlank { "Synced with $peerName · $count items" }
        _state.update { it.copy(totalReceived = totalRecv) }
        updateSyncedState(ctx, peerName, count, summary)
    }

    private fun updateSyncedState(ctx: Context, peerName: String, itemCount: Int, summary: String) {
        val now = System.currentTimeMillis()
        _state.update {
            it.copy(
                isSyncing = false,
                lastSyncAtMs = now,
                lastPeerName = peerName,
                localItemCount = itemCount,
                lastSummary = summary,
                lastError = "",
            )
        }
        runCatching {
            val extras = Bundle().apply {
                putLong("last_sync_ms", now)
                putString("peer_name", peerName)
                putString("summary", summary)
                putInt("synced_items", itemCount)
            }
            ctx.contentResolver.call(MC_SYNC_URI, METHOD_NOTIFY_SYNC_STATE, null, extras)
        }
    }

    // ─── ContentProvider IPC Wrappers ─────────────────────────────────────────

    private fun callGetManifest(ctx: Context): Pair<String, Int>? = try {
        val res = ctx.contentResolver.call(MC_SYNC_URI, METHOD_GET_MANIFEST, null, null)
        val ok = res?.getBoolean("ok", false) == true
        val json = res?.getString("json").orEmpty()
        val count = res?.getInt("item_count", 0) ?: 0
        if (!ok || json.isBlank()) null else json to count
    } catch (t: Throwable) {
        Log.w(TAG, "get_sync_manifest failed: ${t.message}")
        _state.update { it.copy(lastError = "Update My Collection to enable cross-device sync") }
        null
    }

    private fun callExportCollection(ctx: Context, id: String): String? = runCatching {
        val res = ctx.contentResolver.call(MC_SYNC_URI, METHOD_EXPORT_COLLECTION, id, null)
        if (res?.getBoolean("ok", false) == true) res.getString("json") else null
    }.getOrNull()

    private fun callExportItem(ctx: Context, id: String): String? = runCatching {
        val res = ctx.contentResolver.call(MC_SYNC_URI, METHOD_EXPORT_ITEM, id, null)
        if (res?.getBoolean("ok", false) == true) res.getString("json") else null
    }.getOrNull()

    private fun callImportCollection(ctx: Context, json: String): Boolean = runCatching {
        val res = ctx.contentResolver.call(MC_SYNC_URI, METHOD_IMPORT_COLLECTION, json, null)
        res?.getBoolean("applied", false) == true
    }.getOrDefault(false)

    private fun callImportItem(ctx: Context, json: String): Pair<Boolean, Boolean> = runCatching {
        val res = ctx.contentResolver.call(MC_SYNC_URI, METHOD_IMPORT_ITEM, json, null)
        val applied = res?.getBoolean("applied", false) == true
        val needsMedia = res?.getBoolean("needs_media", false) == true
        applied to needsMedia
    }.getOrDefault(false to false)

    private fun callWriteMediaChunk(
        ctx: Context,
        itemId: String,
        chunkIndex: Int,
        isLast: Boolean,
        dataB64: String,
        sha256: String,
        ext: String,
        mimeType: String,
    ): Boolean = runCatching {
        val extras = Bundle().apply {
            putString("id", itemId)
            putInt("chunk_index", chunkIndex)
            putBoolean("is_last", isLast)
            putString("data_b64", dataB64)
            putString("sha256", sha256)
            putString("ext", ext)
            putString("mime_type", mimeType)
        }
        val res = ctx.contentResolver.call(MC_SYNC_URI, METHOD_WRITE_MEDIA_CHUNK, itemId, extras)
        res?.getBoolean("ok", false) == true
    }.getOrDefault(false)

    private fun callApplyTombstone(ctx: Context, entityType: String, entityId: String, deletedAtMs: Long): Boolean = runCatching {
        val extras = Bundle().apply {
            putString("entity_type", entityType)
            putString("entity_id", entityId)
            putLong("deleted_at_ms", deletedAtMs)
        }
        val res = ctx.contentResolver.call(MC_SYNC_URI, METHOD_APPLY_TOMBSTONE, null, extras)
        res?.getBoolean("applied", false) == true
    }.getOrDefault(false)

    private fun jsonStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i)
                if (s.isNotBlank()) add(s)
            }
        }
    }
}
