package com.deangelis.notificationsync

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import androidx.core.net.toUri
import kotlinx.coroutines.runBlocking

/**
 * Exported ContentProvider bridge for the Connected devices plugin.
 * Lets companion apps such as BentoBar read paired devices' batteries & accessories,
 * observe live updates via ContentObserver, and push richer local peripheral snapshots
 * into Better Ecosystem Services' end-to-end encrypted SyncEngine.
 */
class BesDevicesProvider : ContentProvider() {
    companion object {
        const val AUTHORITY = "com.deangelis.betterecosystemservices.devices"
        val URI_DEVICES: Uri = "content://$AUTHORITY/devices".toUri()

        const val METHOD_PUSH = "push"
        const val METHOD_REFRESH = "refresh"
        const val METHOD_INTEL_PEER_STATUS = "intel_peer_status"
        const val METHOD_INTEL_RUN_LLM = "intel_run_llm"
        const val EXTRA_PAYLOAD = "payload"
        const val EXTRA_OK = "ok"

        private val TRUSTED_INTEL_CALLERS = setOf(
            "com.nessuno6.systemintelligence",
            "com.nessuno6.mycollection",
            "com.deangelis.betterecosystemservices",
        )

        // Cursor extras describing overall BES Connected devices state.
        const val EXTRA_PROTOCOL_VERSION = "protocol_version"
        const val EXTRA_PLUGIN_INSTALLED = "plugin_installed"
        const val EXTRA_PAIRED = "paired"
        const val EXTRA_PAUSED = "paused"
        const val EXTRA_SHARING_ENABLED = "sharing_enabled"
        const val EXTRA_PEER_COUNT = "peer_count"
        const val EXTRA_ONLINE_COUNT = "online_count"
        const val EXTRA_PEER_NAMES = "peer_names"

        val COLUMNS = arrayOf(
            "peer_id",
            "peer_name",
            "peer_via",
            "is_self",
            "kind",
            "name",
            "percent",
            "charging",
            "speed",
            "ear_left",
            "ear_right",
            "ear_left_chg",
            "ear_right_chg",
            "case_percent",
            "case_charging",
            "updated_at",
        )

        fun notifyChanged(ctx: Context) {
            runCatching {
                ctx.applicationContext.contentResolver.notifyChange(URI_DEVICES, null)
            }
        }
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val ctx = context?.applicationContext ?: return MatrixCursor(COLUMNS)
        PluginManager.refresh(ctx)
        val pluginInstalled = ConnectedDevices.isPluginInstalled(ctx)
        val paired = SyncPrefs.secret(ctx) != null
        val paused = SyncPrefs.paused(ctx)
        val sharing = SyncPrefs.connectedDevicesShare(ctx)

        if (pluginInstalled && paired && !paused) {
            SyncEngine.start(ctx)
            ConnectedDevices.start(ctx)
        }

        val status = SyncEngine.status.value
        val activePeers = SyncEngine.peers.value.values.filter { it.active }
        val onlineCount = activePeers.count { status.via(it.id) != SyncEngine.Via.Offline }
        val snapshots = if (pluginInstalled && paired && !paused) {
            ConnectedDevices.activeRemoteSnapshots()
        } else {
            emptyList()
        }

        val cursor = MatrixCursor(COLUMNS)
        val peerNames = ArrayList<String>(snapshots.size)
        for (snap in snapshots) {
            peerNames.add(snap.peerName)
            val via = when (status.via(snap.peerId)) {
                SyncEngine.Via.Lan -> "lan"
                SyncEngine.Via.Direct -> "direct"
                SyncEngine.Via.Internet -> "internet"
                SyncEngine.Via.Offline -> "offline"
            }
            snap.self?.let { e -> addRow(cursor, snap.peerId, snap.peerName, via, isSelf = 1, e, snap.updatedAt) }
            for (p in snap.peripherals) {
                addRow(cursor, snap.peerId, snap.peerName, via, isSelf = 0, p, snap.updatedAt)
            }
        }

        cursor.extras = Bundle().apply {
            putInt(EXTRA_PROTOCOL_VERSION, ConnectedDevicesProtocol.PROTOCOL_VERSION)
            putBoolean(EXTRA_PLUGIN_INSTALLED, pluginInstalled)
            putBoolean(EXTRA_PAIRED, paired)
            putBoolean(EXTRA_PAUSED, paused)
            putBoolean(EXTRA_SHARING_ENABLED, sharing)
            putInt(EXTRA_PEER_COUNT, activePeers.size)
            putInt(EXTRA_ONLINE_COUNT, onlineCount)
            putStringArrayList(EXTRA_PEER_NAMES, peerNames)
        }
        cursor.setNotificationUri(ctx.contentResolver, URI_DEVICES)
        return cursor
    }

    private fun addRow(
        cursor: MatrixCursor,
        peerId: String,
        peerName: String,
        via: String,
        isSelf: Int,
        entry: ConnectedDevicesProtocol.Entry,
        updatedAt: Long,
    ) {
        cursor.addRow(
            arrayOf(
                peerId,
                peerName,
                via,
                isSelf,
                entry.kind.wire,
                entry.name,
                entry.percent,
                if (entry.charging) 1 else 0,
                entry.speed,
                entry.ears?.first ?: -1,
                entry.ears?.second ?: -1,
                if (entry.chargingEars?.first == true) 1 else 0,
                if (entry.chargingEars?.second == true) 1 else 0,
                entry.casePercent ?: -1,
                if (entry.caseCharging) 1 else 0,
                updatedAt,
            ),
        )
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = context?.applicationContext ?: return Bundle().apply { putBoolean(EXTRA_OK, false) }
        return when (method) {
            METHOD_PUSH -> {
                val payload = extras?.getString(EXTRA_PAYLOAD).orEmpty()
                val ok = payload.isNotEmpty() && ConnectedDevices.onExternalPush(ctx, payload)
                Bundle().apply { putBoolean(EXTRA_OK, ok) }
            }
            METHOD_REFRESH -> {
                ConnectedDevices.requestAll(ctx, force = true)
                Bundle().apply { putBoolean(EXTRA_OK, true) }
            }
            METHOD_INTEL_PEER_STATUS -> {
                val allowInternet = extras?.getBoolean("allow_internet", true) ?: true
                val waitMs = extras?.getLong("wait_ms", 0L) ?: 0L
                val status = runBlocking {
                    IntelligenceSync.probeChargingLlmPeer(
                        ctx = ctx,
                        allowInternet = allowInternet,
                        waitForRefreshMs = waitMs.coerceIn(0L, 4_000L),
                    )
                }
                Bundle().apply {
                    putBoolean(EXTRA_OK, true)
                    putBoolean("plugin_installed", status.pluginInstalled)
                    putBoolean("paired", status.paired)
                    putBoolean("has_charging_peer", status.hasChargingPeer)
                    putString("peer_id", status.peerId)
                    putString("peer_name", status.peerName)
                    putString("peer_via", status.peerVia)
                    putInt("peer_battery", status.peerBattery)
                    putBoolean("peer_llm_ready", status.peerLlmReady)
                    putBoolean("local_charging", status.localCharging)
                }
            }
            METHOD_INTEL_RUN_LLM -> {
                val caller = callingPackage.orEmpty()
                if (caller !in TRUSTED_INTEL_CALLERS) {
                    throw SecurityException("Package $caller is not authorized for BES peer LLM offload")
                }
                val system = extras?.getString("system").orEmpty()
                val prompt = arg ?: extras?.getString("prompt").orEmpty()
                val imageB64 = extras?.getString("image_jpeg_b64")?.takeIf { it.isNotBlank() }
                val allowInternet = extras?.getBoolean("allow_internet", true) ?: true
                val timeoutMs = (extras?.getLong("timeout_ms", 70_000L) ?: 70_000L).coerceIn(10_000L, 120_000L)
                val outcome = runBlocking {
                    IntelligenceSync.runOnDemandPeerLlm(
                        ctx = ctx,
                        system = system,
                        prompt = prompt,
                        imageJpegB64 = imageB64,
                        allowInternet = allowInternet,
                        timeoutMs = timeoutMs,
                    )
                }
                Bundle().apply {
                    putBoolean(EXTRA_OK, outcome.ok)
                    putString("reply", outcome.reply)
                    putString("model_name", outcome.modelName)
                    putString("peer_name", outcome.peerName)
                    putString("peer_via", outcome.via)
                    putBoolean("no_peer", outcome.noPeer)
                    putString("error", outcome.error)
                }
            }
            else -> Bundle().apply { putBoolean(EXTRA_OK, false) }
        }
    }

    override fun getType(uri: Uri): String = "vnd.android.cursor.dir/vnd.$AUTHORITY.devices"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
