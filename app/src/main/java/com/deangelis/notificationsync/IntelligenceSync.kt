package com.deangelis.notificationsync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import androidx.core.content.ContextCompat
import com.deangelis.bes.plugin.api.BesPluginContract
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
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * End-to-end encrypted People Identity Graph sync between paired devices running
 * System Intelligence, routed over Better Ecosystem Services' existing encrypted link.
 *
 * Only tiny face centroids (512-dim ArcFace), names, relationships, and hidden flags are synced —
 * never raw photos.
 */
object IntelligenceSync {
    private const val TAG = "IntelligenceSync"
    const val SI_PACKAGE = "com.nessuno6.systemintelligence"
    const val SI_PERMISSION = "com.nessuno6.systemintelligence.permission.ACCESS_INDEXED_FILES"
    private val SI_PROVIDER_URI: Uri = Uri.parse("content://com.nessuno6.systemintelligence.provider")
    private const val METHOD_EXPORT = "export_people_sync"
    private const val METHOD_IMPORT = "import_people_sync"
    private const val AUTO_SYNC_COOLDOWN_MS = 5 * 60_000L

    data class SyncState(
        val isSyncing: Boolean = false,
        val lastSyncAtMs: Long = 0L,
        val lastPeerName: String = "",
        val lastSummary: String = "",
        val lastError: String = "",
        val localPeopleCount: Int = 0,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lastHelloSyncByPeer = ConcurrentHashMap<String, Long>()
    private var localChangeJob: Job? = null

    private val _state = MutableStateFlow(SyncState())
    val state: StateFlow<SyncState> = _state.asStateFlow()

    fun isPluginInstalled(): Boolean =
        PluginManager.plugins.value[BesPluginContract.Plugin.Intelligence]?.installed == true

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

    /** Called when a paired device says hello over Wi-Fi, Wi-Fi Direct, or Firebase relay. */
    fun onPeerHello(ctx: Context, peerId: String) {
        if (!isPluginInstalled()) return
        if (!SyncPrefs.intelligenceSync(ctx)) return
        if (!isSystemIntelligenceInstalled(ctx)) return
        val now = System.currentTimeMillis()
        val last = lastHelloSyncByPeer[peerId] ?: 0L
        if (now - last < AUTO_SYNC_COOLDOWN_MS) return
        lastHelloSyncByPeer[peerId] = now
        scope.launch {
            pushToPeer(ctx, peerId)
            SyncEngine.sendTo(peerId, JSONObject().put("type", "intelligenceReq"))
        }
    }

    /**
     * Triggered by System Intelligence right after renaming, merging, hiding, or resetting people,
     * or after a face-indexing run finishes. Debounces rapid edits by 3 seconds before pushing.
     */
    fun onLocalPeopleChanged(ctx: Context) {
        val appCtx = ctx.applicationContext
        if (!isPluginInstalled()) return
        if (!SyncPrefs.intelligenceSync(appCtx)) return
        if (SyncEngine.status.value.paused) return
        if (SyncPrefs.secret(appCtx) == null) return
        localChangeJob?.cancel()
        localChangeJob = scope.launch {
            delay(3_000L)
            val exported = exportLocalSnapshot(appCtx) ?: return@launch
            val (json, count) = exported
            val payload = JSONObject()
                .put("type", "intelligence")
                .put("data", json)
                .put("count", count)
                .put("ts", System.currentTimeMillis())
            SyncEngine.send(payload)
            _state.update {
                it.copy(
                    localPeopleCount = count,
                    lastSyncAtMs = System.currentTimeMillis(),
                    lastSummary = "Auto-synced $count people after local change",
                    lastError = "",
                )
            }
        }
    }

    /** Manually triggers a bidirectional sync with all paired peers. */
    fun syncNow(ctx: Context) {
        if (!isPluginInstalled()) return
        if (!isSystemIntelligenceInstalled(ctx)) {
            _state.update { it.copy(lastError = "System Intelligence is not installed on this device") }
            return
        }
        scope.launch {
            _state.update { it.copy(isSyncing = true, lastError = "") }
            val exported = exportLocalSnapshot(ctx)
            if (exported == null) {
                _state.update { it.copy(isSyncing = false) }
                return@launch
            }
            val (json, count) = exported
            val payload = JSONObject()
                .put("type", "intelligence")
                .put("data", json)
                .put("count", count)
                .put("ts", System.currentTimeMillis())
            SyncEngine.send(payload)
            SyncEngine.send(JSONObject().put("type", "intelligenceReq"))
            _state.update {
                it.copy(
                    isSyncing = false,
                    localPeopleCount = count,
                    lastSyncAtMs = System.currentTimeMillis(),
                    lastSummary = "Sent $count people to paired devices & requested updates",
                    lastError = "",
                )
            }
        }
    }

    /** Handles incoming "intelligence" (snapshot) and "intelligenceReq" (pull request) messages. */
    fun onMessage(ctx: Context, senderId: String, senderName: String, msg: JSONObject) {
        if (!isPluginInstalled()) return
        if (!isSystemIntelligenceInstalled(ctx)) return
        when (msg.optString("type")) {
            "intelligenceReq" -> {
                if (!SyncPrefs.intelligenceSync(ctx)) return
                scope.launch { pushToPeer(ctx, senderId) }
            }
            "intelligence" -> {
                val data = msg.optString("data")
                if (data.isBlank()) return
                scope.launch {
                    importFromPeer(ctx, senderName, data)
                }
            }
        }
    }

    private fun pushToPeer(ctx: Context, peerId: String) {
        val exported = exportLocalSnapshot(ctx) ?: return
        val (json, count) = exported
        val payload = JSONObject()
            .put("type", "intelligence")
            .put("data", json)
            .put("count", count)
            .put("ts", System.currentTimeMillis())
        SyncEngine.sendTo(peerId, payload)
        _state.update { it.copy(localPeopleCount = count) }
    }

    private fun exportLocalSnapshot(ctx: Context): Pair<String, Int>? {
        return try {
            val res = ctx.contentResolver.call(SI_PROVIDER_URI, METHOD_EXPORT, null, null)
            val json = res?.getString("json")
            val count = res?.getInt("count", 0) ?: 0
            if (json.isNullOrBlank()) {
                _state.update { it.copy(lastError = "System Intelligence returned empty data") }
                null
            } else {
                json to count
            }
        } catch (se: SecurityException) {
            Log.w(TAG, "System Intelligence denied access: ${se.message}")
            _state.update {
                it.copy(
                    lastError = "Approve Better Ecosystem Services in System Intelligence → Privacy",
                )
            }
            null
        } catch (t: Throwable) {
            Log.w(TAG, "Export failed", t)
            _state.update { it.copy(lastError = "Could not read System Intelligence: ${t.message}") }
            null
        }
    }

    private fun importFromPeer(ctx: Context, senderName: String, rawJson: String) {
        try {
            val res = ctx.contentResolver.call(SI_PROVIDER_URI, METHOD_IMPORT, rawJson, null)
            val matched = res?.getInt("matched", 0) ?: 0
            val created = res?.getInt("created", 0) ?: 0
            val merged = res?.getInt("merged", 0) ?: 0
            val parts = buildList {
                if (matched > 0) add("$matched matched")
                if (merged > 0) add("$merged merged")
                if (created > 0) add("$created pre-seeded")
            }
            val detail = if (parts.isEmpty()) "Already up to date" else parts.joinToString(", ")
            _state.update {
                it.copy(
                    isSyncing = false,
                    lastSyncAtMs = System.currentTimeMillis(),
                    lastPeerName = senderName,
                    lastSummary = "Synced with $senderName · $detail",
                    lastError = "",
                )
            }
        } catch (se: SecurityException) {
            Log.w(TAG, "Import denied by System Intelligence: ${se.message}")
            _state.update {
                it.copy(
                    lastError = "Approve Better Ecosystem Services in System Intelligence → Privacy",
                )
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Import failed", t)
            _state.update { it.copy(lastError = "Sync import failed: ${t.message}") }
        }
    }
}

/** Receives change notifications from System Intelligence to immediately push updates to paired devices. */
class IntelligenceChangedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == "com.nessuno6.systemintelligence.ACTION_PEOPLE_CHANGED") {
            IntelligenceSync.onLocalPeopleChanged(context)
        }
    }
}
