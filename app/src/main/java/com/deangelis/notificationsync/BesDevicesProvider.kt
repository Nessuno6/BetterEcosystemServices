package com.deangelis.notificationsync

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import androidx.core.net.toUri
import com.deangelis.bes.plugin.api.BesPluginContract
import org.json.JSONArray
import org.json.JSONObject

/**
 * Thin zero-logic ContentProvider proxy preserving the exact external companion contracts for:
 * - BentoBar (query devices/batteries, METHOD_PUSH, METHOD_REFRESH) → forwards to `:plugin-connected-devices`
 * - System Intelligence / My Collection (METHOD_INTEL_PEER_STATUS, METHOD_INTEL_RUN_LLM) → forwards to `:plugin-intelligence`
 */
class BesDevicesProvider : ContentProvider() {
    companion object {
        const val AUTHORITY = "com.deangelis.betterecosystemservices.devices"
        val URI_DEVICES: Uri = "content://$AUTHORITY/devices".toUri()

        const val METHOD_PUSH = "push"
        const val METHOD_REFRESH = "refresh"
        const val METHOD_INTEL_PEER_STATUS = "intel_peer_status"
        const val METHOD_INTEL_RUN_LLM = "intel_run_llm"
        const val METHOD_MC_SYNC_STATUS = "mc_sync_status"
        const val METHOD_MC_SYNC_NOW = "mc_sync_now"
        const val EXTRA_PAYLOAD = "payload"
        const val EXTRA_OK = "ok"

        private val TRUSTED_INTEL_CALLERS = setOf(
            "com.nessuno6.systemintelligence",
            "com.nessuno6.mycollection",
            "com.deangelis.betterecosystemservices",
        )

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
        val pluginInstalled = PluginManager.isInstalled(BesPluginContract.Plugin.ConnectedDevices)
        val paired = SyncPrefs.secret(ctx) != null
        val paused = SyncPrefs.paused(ctx)

        if (pluginInstalled && paired && !paused) {
            SyncEngine.start(ctx)
        }

        val status = SyncEngine.status.value
        val activePeers = SyncEngine.peers.value.values.filter { it.active }
        val onlineCount = activePeers.count { status.via(it.id) != SyncEngine.Via.Offline }

        val cursor = MatrixCursor(COLUMNS)
        val peerNames = ArrayList<String>()
        var protocolVersion = 1
        var sharingEnabled = false

        if (pluginInstalled && paired && !paused) {
            val raw = PluginBus.callPlugin(
                ctx = ctx,
                targetPluginId = BesPluginContract.Plugin.ConnectedDevices.id,
                callerPackage = callingPackage.orEmpty(),
                method = "query_devices",
                argsJson = "{}",
                timeoutMs = 4_000L,
            )
            val json = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
            if (json != null) {
                protocolVersion = json.optInt("protocolVersion", 1)
                sharingEnabled = json.optBoolean("sharingEnabled", false)
                val snaps = json.optJSONArray("snapshots") ?: JSONArray()
                for (i in 0 until snaps.length()) {
                    val s = snaps.optJSONObject(i) ?: continue
                    val peerId = s.optString("peerId")
                    val peerName = s.optString("peerName")
                    val via = s.optString("via", "offline")
                    val updatedAt = s.optLong("updatedAt", 0L)
                    peerNames.add(peerName)
                    s.optJSONObject("self")?.let { addEntryRow(cursor, peerId, peerName, via, 1, it, updatedAt) }
                    val periphs = s.optJSONArray("peripherals")
                    if (periphs != null) {
                        for (j in 0 until periphs.length()) {
                            periphs.optJSONObject(j)?.let { addEntryRow(cursor, peerId, peerName, via, 0, it, updatedAt) }
                        }
                    }
                }
            }
        }

        cursor.extras = Bundle().apply {
            putInt(EXTRA_PROTOCOL_VERSION, protocolVersion)
            putBoolean(EXTRA_PLUGIN_INSTALLED, pluginInstalled)
            putBoolean(EXTRA_PAIRED, paired)
            putBoolean(EXTRA_PAUSED, paused)
            putBoolean(EXTRA_SHARING_ENABLED, sharingEnabled)
            putInt(EXTRA_PEER_COUNT, activePeers.size)
            putInt(EXTRA_ONLINE_COUNT, onlineCount)
            putStringArrayList(EXTRA_PEER_NAMES, peerNames)
        }
        cursor.setNotificationUri(ctx.contentResolver, URI_DEVICES)
        return cursor
    }

    private fun addEntryRow(
        cursor: MatrixCursor,
        peerId: String,
        peerName: String,
        via: String,
        isSelf: Int,
        e: JSONObject,
        updatedAt: Long,
    ) {
        val ears = e.optJSONArray("ears")
        val earL = ears?.optInt(0, -1) ?: -1
        val earR = ears?.optInt(1, -1) ?: -1
        val chgEars = e.optJSONArray("chgEars")
        val chgL = if (chgEars?.optBoolean(0, false) == true) 1 else 0
        val chgR = if (chgEars?.optBoolean(1, false) == true) 1 else 0
        cursor.addRow(
            arrayOf(
                peerId,
                peerName,
                via,
                isSelf,
                e.optString("kind", "other"),
                e.optString("name", ""),
                e.optInt("pct", 0),
                if (e.optBoolean("chg", false)) 1 else 0,
                e.optInt("spd", 0),
                earL,
                earR,
                chgL,
                chgR,
                if (e.has("casePct") && !e.isNull("casePct")) e.optInt("casePct", -1) else -1,
                if (e.optBoolean("caseChg", false)) 1 else 0,
                updatedAt,
            ),
        )
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = context?.applicationContext ?: return Bundle().apply { putBoolean(EXTRA_OK, false) }
        val caller = callingPackage.orEmpty()
        return when (method) {
            METHOD_PUSH -> {
                val payload = extras?.getString(EXTRA_PAYLOAD).orEmpty()
                val res = PluginBus.callPlugin(
                    ctx, BesPluginContract.Plugin.ConnectedDevices.id, caller,
                    "push", JSONObject().put("payload", payload).toString(),
                )?.let { runCatching { JSONObject(it) }.getOrNull() }
                Bundle().apply { putBoolean(EXTRA_OK, res?.optBoolean("ok", false) == true) }
            }
            METHOD_REFRESH -> {
                val res = PluginBus.callPlugin(
                    ctx, BesPluginContract.Plugin.ConnectedDevices.id, caller, "refresh", "{}",
                )?.let { runCatching { JSONObject(it) }.getOrNull() }
                Bundle().apply { putBoolean(EXTRA_OK, res?.optBoolean("ok", false) == true) }
            }
            METHOD_INTEL_PEER_STATUS -> {
                val args = JSONObject()
                    .put("allow_internet", extras?.getBoolean("allow_internet", true) ?: true)
                    .put("wait_ms", extras?.getLong("wait_ms", 0L) ?: 0L)
                val res = PluginBus.callPlugin(
                    ctx, BesPluginContract.Plugin.Intelligence.id, caller,
                    "intel_peer_status", args.toString(), timeoutMs = 8_000L,
                )?.let { runCatching { JSONObject(it) }.getOrNull() }
                if (res == null) {
                    Bundle().apply {
                        putBoolean(EXTRA_OK, true)
                        putBoolean("plugin_installed", PluginManager.isInstalled(BesPluginContract.Plugin.Intelligence))
                        putBoolean("paired", SyncPrefs.secret(ctx) != null)
                        putBoolean("has_charging_peer", false)
                    }
                } else {
                    Bundle().apply {
                        putBoolean(EXTRA_OK, res.optBoolean("ok", true))
                        putBoolean("plugin_installed", res.optBoolean("plugin_installed", true))
                        putBoolean("paired", res.optBoolean("paired", false))
                        putBoolean("has_charging_peer", res.optBoolean("has_charging_peer", false))
                        putString("peer_id", res.optString("peer_id"))
                        putString("peer_name", res.optString("peer_name"))
                        putString("peer_via", res.optString("peer_via"))
                        putInt("peer_battery", res.optInt("peer_battery", -1))
                        putBoolean("peer_llm_ready", res.optBoolean("peer_llm_ready", false))
                        putBoolean("local_charging", res.optBoolean("local_charging", false))
                    }
                }
            }
            METHOD_INTEL_RUN_LLM -> {
                if (caller !in TRUSTED_INTEL_CALLERS) {
                    throw SecurityException("Package $caller is not authorized for BES peer LLM offload")
                }
                val timeoutMs = (extras?.getLong("timeout_ms", 70_000L) ?: 70_000L).coerceIn(10_000L, 120_000L)
                val args = JSONObject()
                    .put("system", extras?.getString("system").orEmpty())
                    .put("prompt", arg ?: extras?.getString("prompt").orEmpty())
                    .put("allow_internet", extras?.getBoolean("allow_internet", true) ?: true)
                    .put("timeout_ms", timeoutMs)
                extras?.getString("image_jpeg_b64")?.takeIf { it.isNotBlank() }?.let { args.put("image_jpeg_b64", it) }
                val res = PluginBus.callPlugin(
                    ctx, BesPluginContract.Plugin.Intelligence.id, caller,
                    "intel_run_llm", args.toString(), timeoutMs = timeoutMs + 5_000L,
                )?.let { runCatching { JSONObject(it) }.getOrNull() }
                if (res == null) {
                    Bundle().apply {
                        putBoolean(EXTRA_OK, false)
                        putBoolean("no_peer", true)
                        putString("error", "Intelligence sync plugin is not installed or unavailable")
                    }
                } else {
                    Bundle().apply {
                        putBoolean(EXTRA_OK, res.optBoolean("ok", false))
                        putString("reply", res.optString("reply"))
                        putString("model_name", res.optString("model_name"))
                        putString("peer_name", res.optString("peer_name"))
                        putString("peer_via", res.optString("peer_via"))
                        putBoolean("no_peer", res.optBoolean("no_peer", false))
                        putString("error", res.optString("error"))
                    }
                }
            }
            METHOD_MC_SYNC_STATUS -> {
                val res = PluginBus.callPlugin(
                    ctx, BesPluginContract.Plugin.Intelligence.id, caller,
                    "mc_sync_status", "{}", timeoutMs = 4_000L,
                )?.let { runCatching { JSONObject(it) }.getOrNull() }
                Bundle().apply {
                    putBoolean(EXTRA_OK, res?.optBoolean("ok", false) == true)
                    putBoolean("enabled", res?.optBoolean("enabled", false) == true)
                    putBoolean("syncing", res?.optBoolean("syncing", false) == true)
                    putLong("last_sync_ms", res?.optLong("last_sync_ms", 0L) ?: 0L)
                    putString("peer_name", res?.optString("peer_name").orEmpty())
                    putInt("item_count", res?.optInt("item_count", 0) ?: 0)
                    putString("summary", res?.optString("summary").orEmpty())
                }
            }
            METHOD_MC_SYNC_NOW -> {
                val res = PluginBus.callPlugin(
                    ctx, BesPluginContract.Plugin.Intelligence.id, caller,
                    "mc_sync_now", "{}", timeoutMs = 6_000L,
                )?.let { runCatching { JSONObject(it) }.getOrNull() }
                Bundle().apply {
                    putBoolean(EXTRA_OK, res?.optBoolean("ok", false) == true)
                    putString("summary", res?.optString("summary").orEmpty())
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
