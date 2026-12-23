package com.deangelis.notificationsync

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Core-only SharedPreferences wrapper (connections, pairing, peers, cloud relay, trusted Wi-Fi,
 * app lock, developer options, and GitHub auto-update check cadence).
 *
 * Also retains read-only one-time export of legacy v3.x feature keys via [exportLegacyForPlugin]
 * so standalone v4.0+ plugin APKs inherit existing user settings seamlessly on upgrade.
 */
object SyncPrefs {
    private const val FILE = "sync"
    private const val KEY_DEVICE_ID = "device_id"
    private const val KEY_SECRET = "pairing_secret"
    private const val KEY_CLOUD_SYNC = "cloud_sync"
    private const val KEY_AUTO_CLOUD = "auto_cloud_sync"
    private const val KEY_DEV_OPTIONS = "developer_options"
    private const val KEY_PEERS = "peers"
    private const val KEY_PEER_NAME = "peer_name"
    private const val KEY_PEER_INSTALLED = "peer_installed"
    private const val KEY_PEER_ALLOWED = "peer_allowed"
    private const val KEY_PENDING_REMOTE = "pending_remote_allow"
    private const val KEY_APP_LOCK = "app_lock"
    private const val KEY_LOCK_DELAY = "lock_delay_min"
    private const val KEY_TRUSTED_NETWORKS = "trusted_networks"
    private const val KEY_INTRO_SEEN = "intro_seen"
    private const val KEY_PAUSED = "connections_paused"
    private const val KEY_LAST_UPDATE_CHECK = "last_update_check_ms"

    private fun prefs(c: Context): SharedPreferences =
        c.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun deviceId(c: Context): String {
        val p = prefs(c)
        p.getString(KEY_DEVICE_ID, null)?.let { return it }
        val id = UUID.randomUUID().toString().replace("-", "")
        p.edit().putString(KEY_DEVICE_ID, id).apply()
        return id
    }

    fun deviceName(c: Context): String =
        Settings.Global.getString(c.contentResolver, Settings.Global.DEVICE_NAME)
            ?.takeIf { it.isNotBlank() } ?: Build.MODEL

    fun secret(c: Context): String? = prefs(c).getString(KEY_SECRET, null)

    fun setSecret(c: Context, secret: String?) {
        prefs(c).edit().apply {
            if (secret == null) remove(KEY_SECRET) else putString(KEY_SECRET, secret)
        }.apply()
    }

    fun introSeen(c: Context): Boolean =
        prefs(c).getBoolean(KEY_INTRO_SEEN, false) || secret(c) != null

    fun setIntroSeen(c: Context) = prefs(c).edit().putBoolean(KEY_INTRO_SEEN, true).apply()

    // ---- paired peers

    fun peers(c: Context): Map<String, PeerInfo> {
        val p = prefs(c)
        if (p.contains(KEY_PEER_NAME)) {
            p.edit().remove(KEY_PEER_NAME).remove(KEY_PEER_INSTALLED).remove(KEY_PEER_ALLOWED).remove(KEY_PENDING_REMOTE).apply()
        }
        val json = runCatching { JSONObject(p.getString(KEY_PEERS, null) ?: return emptyMap()) }.getOrNull() ?: return emptyMap()
        return json.keys().asSequence().mapNotNull { id -> json.optJSONObject(id)?.let { id to PeerInfo.fromJson(id, it) } }.toMap()
    }

    fun setPeers(c: Context, peers: Map<String, PeerInfo>) {
        val json = JSONObject()
        peers.forEach { (id, info) -> json.put(id, info.toJson()) }
        prefs(c).edit().putString(KEY_PEERS, json.toString()).apply()
    }

    fun clearPeers(c: Context) = prefs(c).edit().remove(KEY_PEERS).apply()

    // ---- security

    fun appLock(c: Context): Boolean = prefs(c).getBoolean(KEY_APP_LOCK, false)
    fun setAppLock(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_APP_LOCK, v).apply()

    fun lockDelayMin(c: Context): Int = prefs(c).getInt(KEY_LOCK_DELAY, 0)
    fun setLockDelayMin(c: Context, m: Int) = prefs(c).edit().putInt(KEY_LOCK_DELAY, m).apply()
    fun lockDelayMs(c: Context): Long = lockDelayMin(c) * 60_000L

    // ---- internet sync & trusted Wi-Fi

    fun cloudSync(c: Context): Boolean = prefs(c).getBoolean(KEY_CLOUD_SYNC, false)
    fun setCloudSync(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_CLOUD_SYNC, v).apply()

    fun trustedNetworks(c: Context): Set<String> = prefs(c).getStringSet(KEY_TRUSTED_NETWORKS, emptySet())!!.toSet()

    fun setTrustedNetwork(c: Context, ssid: String, trusted: Boolean) {
        val set = trustedNetworks(c).toMutableSet()
        if (trusted) set.add(ssid) else set.remove(ssid)
        prefs(c).edit().putStringSet(KEY_TRUSTED_NETWORKS, set).apply()
    }

    fun autoCloud(c: Context): Boolean = prefs(c).getBoolean(KEY_AUTO_CLOUD, true)
    fun setAutoCloud(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_AUTO_CLOUD, v).apply()

    // ---- developer options, pause tile, updater cadence

    fun devOptions(c: Context): Boolean = prefs(c).getBoolean(KEY_DEV_OPTIONS, false)
    fun setDevOptions(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_DEV_OPTIONS, v).apply()

    fun paused(c: Context): Boolean = prefs(c).getBoolean(KEY_PAUSED, false)
    fun setPaused(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_PAUSED, v).commit()

    fun lastUpdateCheckMs(c: Context): Long = prefs(c).getLong(KEY_LAST_UPDATE_CHECK, 0L)
    fun setLastUpdateCheckMs(c: Context, ms: Long) = prefs(c).edit().putLong(KEY_LAST_UPDATE_CHECK, ms).apply()

    // ---- one-time v3 -> v4 plugin preference migration export

    fun exportLegacyForPlugin(c: Context, pluginId: String): String =
        exportLegacyFromMap(pluginId, prefs(c).all).toString()

    /** Pure JVM-testable helper selecting legacy v3 keys owned by [pluginId]. */
    internal fun exportLegacyFromMap(pluginId: String, all: Map<String, *>): JSONObject {
        val keys = when (pluginId) {
            "notifications" -> listOf(
                "sync_enabled", "ongoing_kinds", "ai_replies", "remote_volume",
                "keep_on_dismiss", "show_system_apps", "ai_status", "allowed_packages",
                "seen_packages", "keep_history", "shared_with", "app_targets",
                "all_to_pcs", "bridge_apps",
            )
            "sharing" -> listOf("mirror_quality", "mirror_audio", "viewer_windowed", "use_root", "use_shizuku")
            "second_screen" -> listOf("receiver_mode", "receiver_scale", "receiver_fill", "use_root", "use_shizuku")
            "files" -> listOf("storage_share")
            "connected_devices" -> listOf("connected_devices_share")
            "intelligence" -> listOf("intelligence_sync", "intelligence_night_index", "intelligence_peer_compute")
            else -> emptyList()
        }
        val out = JSONObject()
        for (k in keys) {
            val v = all[k] ?: continue
            when (v) {
                is Boolean, is Int, is Long, is String -> out.put(k, v)
                is Set<*> -> out.put(k, JSONArray(v.filterIsInstance<String>()))
            }
        }
        return out
    }
}
