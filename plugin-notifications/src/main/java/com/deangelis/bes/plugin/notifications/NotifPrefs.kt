package com.deangelis.bes.plugin.notifications

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import com.deangelis.bes.plugin.api.BesCoreClient
import com.deangelis.bes.plugin.api.BesPluginContract
import org.json.JSONArray
import org.json.JSONObject

/** Preferences owned exclusively by the Notification sync plugin (with one-time Core migration). */
object NotifPrefs {
    private const val FILE = "bes_plugin_notifications"
    private const val KEY_ENABLED = "sync_enabled"
    private const val KEY_ONGOING_KINDS = "ongoing_kinds"
    private const val KEY_AI_REPLIES = "ai_replies"
    private const val KEY_REMOTE_VOLUME = "remote_volume"
    private const val KEY_KEEP_ON_DISMISS = "keep_on_dismiss"
    private const val KEY_SHOW_SYSTEM = "show_system_apps"
    private const val KEY_AI_STATUS = "ai_status"
    private const val KEY_ALLOWED = "allowed_packages"
    private const val KEY_SEEN = "seen_packages"
    private const val KEY_HISTORY = "keep_history"
    private const val KEY_SHARED_WITH = "shared_with"
    private const val KEY_APP_TARGETS = "app_targets"
    private const val KEY_ALL_TO_PCS = "all_to_pcs"
    private const val KEY_BRIDGE_APPS = "bridge_apps"
    private const val KEY_PEER_APPS = "peer_apps"
    private const val KEY_WEAR_COMPANION = "wear_companion"
    private const val KEY_LIVE_MEDIA = "live_media_notification"

    data class PeerApps(
        val installed: Set<String> = emptySet(),
        val allowed: Set<String> = emptySet(),
        val pending: Map<String, Boolean> = emptyMap(),
    )

    private fun prefs(c: Context): SharedPreferences =
        c.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun migrateIfNeeded(c: Context) {
        BesCoreClient.importLegacyPrefsOnce(c, BesPluginContract.Plugin.Notifications.id) { legacy ->
            val e = prefs(c).edit()
            if (legacy.has(KEY_ENABLED)) e.putBoolean(KEY_ENABLED, legacy.optBoolean(KEY_ENABLED, true))
            if (legacy.has(KEY_ONGOING_KINDS)) e.putStringSet(KEY_ONGOING_KINDS, legacy.optJSONArray(KEY_ONGOING_KINDS).toStringSet())
            if (legacy.has(KEY_AI_REPLIES)) e.putBoolean(KEY_AI_REPLIES, legacy.optBoolean(KEY_AI_REPLIES, true))
            if (legacy.has(KEY_REMOTE_VOLUME)) e.putBoolean(KEY_REMOTE_VOLUME, legacy.optBoolean(KEY_REMOTE_VOLUME, true))
            if (legacy.has(KEY_KEEP_ON_DISMISS)) e.putStringSet(KEY_KEEP_ON_DISMISS, legacy.optJSONArray(KEY_KEEP_ON_DISMISS).toStringSet())
            if (legacy.has(KEY_SHOW_SYSTEM)) e.putBoolean(KEY_SHOW_SYSTEM, legacy.optBoolean(KEY_SHOW_SYSTEM, false))
            if (legacy.has(KEY_AI_STATUS)) e.putInt(KEY_AI_STATUS, legacy.optInt(KEY_AI_STATUS, -1))
            if (legacy.has(KEY_ALLOWED)) e.putStringSet(KEY_ALLOWED, legacy.optJSONArray(KEY_ALLOWED).toStringSet())
            if (legacy.has(KEY_SEEN)) e.putStringSet(KEY_SEEN, legacy.optJSONArray(KEY_SEEN).toStringSet())
            if (legacy.has(KEY_HISTORY)) e.putBoolean(KEY_HISTORY, legacy.optBoolean(KEY_HISTORY, true))
            if (legacy.has(KEY_SHARED_WITH)) e.putStringSet(KEY_SHARED_WITH, legacy.optJSONArray(KEY_SHARED_WITH).toStringSet())
            if (legacy.has(KEY_APP_TARGETS)) e.putStringSet(KEY_APP_TARGETS, legacy.optJSONArray(KEY_APP_TARGETS).toStringSet())
            if (legacy.has(KEY_ALL_TO_PCS)) e.putBoolean(KEY_ALL_TO_PCS, legacy.optBoolean(KEY_ALL_TO_PCS, false))
            if (legacy.has(KEY_BRIDGE_APPS)) e.putStringSet(KEY_BRIDGE_APPS, legacy.optJSONArray(KEY_BRIDGE_APPS).toStringSet())
            e.apply()
        }
    }

    private fun JSONArray?.toStringSet(): Set<String> =
        if (this == null) emptySet() else (0 until length()).mapNotNull { optString(it).takeIf(String::isNotEmpty) }.toSet()

    fun syncEnabled(c: Context): Boolean = prefs(c).getBoolean(KEY_ENABLED, true)
    fun setSyncEnabled(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_ENABLED, v).apply()

    fun ongoingKinds(c: Context): Set<OngoingKind> {
        val names = prefs(c).getStringSet(KEY_ONGOING_KINDS, null) ?: return emptySet()
        return OngoingKind.entries.filter { it.name in names }.toSet()
    }

    fun setOngoingKind(c: Context, kind: OngoingKind, on: Boolean) {
        val set = ongoingKinds(c).map { it.name }.toMutableSet()
        if (on) set.add(kind.name) else set.remove(kind.name)
        prefs(c).edit().putStringSet(KEY_ONGOING_KINDS, set).apply()
    }

    fun aiReplies(c: Context): Boolean = prefs(c).getBoolean(KEY_AI_REPLIES, true)
    fun setAiReplies(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_AI_REPLIES, v).apply()

    fun remoteVolume(c: Context): Boolean = prefs(c).getBoolean(KEY_REMOTE_VOLUME, true)
    fun setRemoteVolume(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_REMOTE_VOLUME, v).apply()

    fun wearCompanion(c: Context): Boolean = prefs(c).getBoolean(KEY_WEAR_COMPANION, true)
    fun setWearCompanion(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_WEAR_COMPANION, v).apply()

    fun liveMediaNotification(c: Context, defaultValue: Boolean): Boolean =
        if (prefs(c).contains(KEY_LIVE_MEDIA)) prefs(c).getBoolean(KEY_LIVE_MEDIA, defaultValue)
        else defaultValue

    fun setLiveMediaNotification(c: Context, v: Boolean) =
        prefs(c).edit().putBoolean(KEY_LIVE_MEDIA, v).apply()

    fun aiStatus(c: Context): Int = prefs(c).getInt(KEY_AI_STATUS, -1)
    fun setAiStatus(c: Context, v: Int) = prefs(c).edit().putInt(KEY_AI_STATUS, v).apply()

    fun allowed(c: Context): Set<String> = prefs(c).getStringSet(KEY_ALLOWED, emptySet())!!.toSet()

    fun setAllowed(c: Context, pkg: String, allowed: Boolean) {
        val set = allowed(c).toMutableSet()
        if (allowed) set.add(pkg) else set.remove(pkg)
        prefs(c).edit().putStringSet(KEY_ALLOWED, set).apply()
    }

    fun allToPcs(c: Context): Boolean = prefs(c).getBoolean(KEY_ALL_TO_PCS, false)
    fun setAllToPcs(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_ALL_TO_PCS, on).apply()

    fun forwards(c: Context, pkg: String): Boolean = pkg in allowed(c) || allToPcs(c)

    fun appTargets(c: Context): Map<String, Set<String>> =
        prefs(c).getStringSet(KEY_APP_TARGETS, emptySet())!!.mapNotNull {
            val i = it.indexOf('|')
            if (i < 0) null else it.substring(0, i) to it.substring(i + 1).split(",").filter { s -> s.isNotEmpty() }.toSet()
        }.toMap()

    fun targetsFor(c: Context, pkg: String): Set<String>? = appTargets(c)[pkg]

    fun setAppTarget(c: Context, pkg: String, ids: Set<String>?) {
        val map = appTargets(c).toMutableMap()
        if (ids == null) map.remove(pkg) else map[pkg] = ids
        prefs(c).edit().putStringSet(KEY_APP_TARGETS, map.map { (p, s) -> "$p|${s.joinToString(",")}" }.toSet()).apply()
    }

    fun keepOnDismiss(c: Context): Set<String> = prefs(c).getStringSet(KEY_KEEP_ON_DISMISS, emptySet())!!.toSet()

    fun setKeepOnDismiss(c: Context, pkg: String, keep: Boolean) {
        val set = keepOnDismiss(c).toMutableSet()
        if (keep) set.add(pkg) else set.remove(pkg)
        prefs(c).edit().putStringSet(KEY_KEEP_ON_DISMISS, set).apply()
    }

    fun bridgeApps(c: Context): Set<String> = prefs(c).getStringSet(KEY_BRIDGE_APPS, emptySet())!!.toSet()

    fun markBridgeApp(c: Context, pkg: String): Boolean {
        val current = bridgeApps(c)
        if (pkg in current) return false
        prefs(c).edit().putStringSet(KEY_BRIDGE_APPS, current + pkg).apply()
        return true
    }

    fun seen(c: Context): Set<String> = prefs(c).getStringSet(KEY_SEEN, emptySet())!!.toSet()

    fun markSeen(c: Context, pkg: String) {
        val current = seen(c)
        if (pkg in current) return
        prefs(c).edit().putStringSet(KEY_SEEN, current + pkg).apply()
    }

    fun keepHistory(c: Context): Boolean = prefs(c).getBoolean(KEY_HISTORY, true)
    fun setKeepHistory(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_HISTORY, v).apply()

    fun sharedWith(c: Context): Set<String> = prefs(c).getStringSet(KEY_SHARED_WITH, emptySet())!!.toSet()

    fun setSharedWith(c: Context, id: String, on: Boolean) {
        val set = sharedWith(c).toMutableSet()
        if (on) set.add(id) else set.remove(id)
        prefs(c).edit().putStringSet(KEY_SHARED_WITH, set).apply()
    }

    fun showSystemApps(c: Context): Boolean = prefs(c).getBoolean(KEY_SHOW_SYSTEM, false)
    fun setShowSystemApps(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_SHOW_SYSTEM, v).apply()

    fun peerApps(c: Context): Map<String, PeerApps> {
        val raw = prefs(c).getString(KEY_PEER_APPS, null) ?: return emptyMap()
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        return buildMap {
            obj.keys().forEach { id ->
                val p = obj.optJSONObject(id) ?: return@forEach
                val pendObj = p.optJSONObject("pending")
                val pend = buildMap {
                    pendObj?.keys()?.forEach { k -> put(k, pendObj.optBoolean(k)) }
                }
                put(
                    id,
                    PeerApps(
                        installed = p.optJSONArray("installed").toStringSet(),
                        allowed = p.optJSONArray("allowed").toStringSet(),
                        pending = pend,
                    ),
                )
            }
        }
    }

    fun setPeerApps(c: Context, map: Map<String, PeerApps>) {
        val root = JSONObject()
        map.forEach { (id, pa) ->
            val pend = JSONObject()
            pa.pending.forEach { (k, v) -> pend.put(k, v) }
            root.put(
                id,
                JSONObject()
                    .put("installed", JSONArray(pa.installed.toList()))
                    .put("allowed", JSONArray(pa.allowed.toList()))
                    .put("pending", pend),
            )
        }
        prefs(c).edit().putString(KEY_PEER_APPS, root.toString()).apply()
    }

    fun clearPeerApps(c: Context) = prefs(c).edit().remove(KEY_PEER_APPS).apply()

    fun installedPackages(c: Context): Set<String> =
        c.packageManager.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
            .map { it.packageName }.filter { it != c.packageName && it != BesPluginContract.CORE_PACKAGE }.toSet()

    fun launcherPackages(c: Context): Set<String> =
        c.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
            PackageManager.ResolveInfoFlags.of(0),
        ).map { it.activityInfo.packageName }.filter { it != c.packageName && it != BesPluginContract.CORE_PACKAGE }.toSet()
}
