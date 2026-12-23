package com.deangelis.notificationsync

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import org.json.JSONObject
import java.util.UUID

/** Small wrapper around the app's SharedPreferences. */
object SyncPrefs {
    private const val FILE = "sync"
    private const val KEY_DEVICE_ID = "device_id"
    private const val KEY_SECRET = "pairing_secret"
    private const val KEY_ENABLED = "sync_enabled"
    private const val KEY_SKIP_ONGOING = "skip_ongoing" // legacy, read once for migration
    private const val KEY_ONGOING_KINDS = "ongoing_kinds"
    private const val KEY_VIDEO_SPLIT = "ongoing_video_split"
    private const val KEY_AI_REPLIES = "ai_replies"
    private const val KEY_AI_SEARCH = "ai_search"
    private const val KEY_REMOTE_VOLUME = "remote_volume"
    private const val KEY_KEEP_ON_DISMISS = "keep_on_dismiss"
    private const val KEY_SHOW_SYSTEM = "show_system_apps"
    private const val KEY_CLOUD_SYNC = "cloud_sync"
    private const val KEY_AUTO_CLOUD = "auto_cloud_sync"
    private const val KEY_DEV_OPTIONS = "developer_options"
    private const val KEY_AI_STATUS = "ai_status"
    private const val KEY_ALLOWED = "allowed_packages"
    private const val KEY_SEEN = "seen_packages"
    // Single-peer keys from 1.4 and earlier, removed on first read of [peers].
    private const val KEY_PEER_NAME = "peer_name"
    private const val KEY_PEER_INSTALLED = "peer_installed"
    private const val KEY_PEER_ALLOWED = "peer_allowed"
    private const val KEY_PENDING_REMOTE = "pending_remote_allow"
    private const val KEY_PEERS = "peers"
    private const val KEY_APP_LOCK = "app_lock"
    private const val KEY_LOCK_DELAY = "lock_delay_min"
    private const val KEY_HISTORY = "keep_history"
    private const val KEY_SHARED_WITH = "shared_with"
    private const val KEY_APP_TARGETS = "app_targets"
    private const val KEY_ALL_TO_PCS = "all_to_pcs"
    private const val KEY_TRUSTED_NETWORKS = "trusted_networks"
    private const val KEY_INTRO_SEEN = "intro_seen"
    private const val KEY_BRIDGE_APPS = "bridge_apps"
    private const val KEY_USE_ROOT = "use_root"
    private const val KEY_USE_SHIZUKU = "use_shizuku"
    private const val KEY_VIEWER_WINDOWED = "viewer_windowed"
    private const val KEY_MIRROR_QUALITY = "mirror_quality"
    private const val KEY_MIRROR_AUDIO = "mirror_audio"
    private const val KEY_PAUSED = "connections_paused"
    private const val KEY_STORAGE_SHARE = "storage_share"
    private const val KEY_CONNECTED_DEVICES_SHARE = "connected_devices_share"
    private const val KEY_INTELLIGENCE_SYNC = "intelligence_sync"
    private const val KEY_INTELLIGENCE_NIGHT_INDEX = "intelligence_night_index"
    private const val KEY_INTELLIGENCE_PEER_COMPUTE = "intelligence_peer_compute"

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

    /**
     * The how-it-works intro was shown. Anyone who already paired or picked apps (updating from an
     * older version) knows the app, so they count as having seen it.
     */
    fun introSeen(c: Context): Boolean =
        prefs(c).getBoolean(KEY_INTRO_SEEN, false) || secret(c) != null || allowed(c).isNotEmpty()

    fun setIntroSeen(c: Context) = prefs(c).edit().putBoolean(KEY_INTRO_SEEN, true).apply()

    fun syncEnabled(c: Context): Boolean = prefs(c).getBoolean(KEY_ENABLED, true)
    fun setSyncEnabled(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_ENABLED, v).apply()

    /** Which kinds of persistent notifications are sent. Migrates the old all-or-nothing switch. */
    fun ongoingKinds(c: Context): Set<OngoingKind> {
        val p = prefs(c)
        var names = p.getStringSet(KEY_ONGOING_KINDS, null)
            ?: return if (p.getBoolean(KEY_SKIP_ONGOING, true)) emptySet() else OngoingKind.entries.toSet()
        // Video used to be part of Media: whoever had Media on keeps getting videos.
        if (!p.getBoolean(KEY_VIDEO_SPLIT, false)) {
            if (OngoingKind.Media.name in names) names = names + OngoingKind.Video.name
            p.edit().putStringSet(KEY_ONGOING_KINDS, names).putBoolean(KEY_VIDEO_SPLIT, true).apply()
        }
        return OngoingKind.entries.filter { it.name in names }.toSet()
    }

    fun setOngoingKind(c: Context, kind: OngoingKind, on: Boolean) {
        val set = ongoingKinds(c).map { it.name }.toMutableSet()
        if (on) set.add(kind.name) else set.remove(kind.name)
        prefs(c).edit().putStringSet(KEY_ONGOING_KINDS, set).apply()
    }

    /** User switch for on-device AI reply suggestions. */
    fun aiReplies(c: Context): Boolean = prefs(c).getBoolean(KEY_AI_REPLIES, true)
    fun setAiReplies(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_AI_REPLIES, v).apply()

    /** Settings search also asks Gemini Nano which setting a plain-language search means. */
    fun aiSearch(c: Context): Boolean = prefs(c).getBoolean(KEY_AI_SEARCH, true)
    fun setAiSearch(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_AI_SEARCH, v).apply()

    /** Volume keys here control the other device while one of its players is mirrored. */
    fun remoteVolume(c: Context): Boolean = prefs(c).getBoolean(KEY_REMOTE_VOLUME, true)
    fun setRemoteVolume(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_REMOTE_VOLUME, v).apply()

    /** Last known Prompt API FeatureStatus, so notifications can be built without an async check. -1 = unknown. */
    fun aiStatus(c: Context): Int = prefs(c).getInt(KEY_AI_STATUS, -1)
    fun setAiStatus(c: Context, v: Int) = prefs(c).edit().putInt(KEY_AI_STATUS, v).apply()

    /** Whitelist: only notifications from these packages are sent to the peer. */
    fun allowed(c: Context): Set<String> = prefs(c).getStringSet(KEY_ALLOWED, emptySet())!!.toSet()

    fun setAllowed(c: Context, pkg: String, allowed: Boolean) {
        val set = allowed(c).toMutableSet()
        if (allowed) set.add(pkg) else set.remove(pkg)
        prefs(c).edit().putStringSet(KEY_ALLOWED, set).apply()
    }

    /**
     * Every app's notifications also go to the PCs (the Windows app), new apps included, for Smart
     * Calendar Sync and the daily summary there. The apps in [allowed] still go to every device.
     */
    fun allToPcs(c: Context): Boolean = prefs(c).getBoolean(KEY_ALL_TO_PCS, false)

    fun setAllToPcs(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_ALL_TO_PCS, on).apply()

    /** [pkg]'s notifications leave this device at all: chosen to sync, or every app to the PCs. */
    fun forwards(c: Context, pkg: String): Boolean = pkg in allowed(c) || allToPcs(c)

    /**
     * Per-app routing: which devices an app's notifications are sent to. A package with no entry
     * goes to every device (the default); an entry lists the only device ids it's sent to (an empty
     * entry means none). Stored as "pkg|id1,id2"; '|' is safe since package names and the hex device
     * ids never contain it (and, unlike a control char, it's valid inside SharedPreferences' XML).
     */
    fun appTargets(c: Context): Map<String, Set<String>> =
        prefs(c).getStringSet(KEY_APP_TARGETS, emptySet())!!.mapNotNull {
            val i = it.indexOf('|')
            if (i < 0) null else it.substring(0, i) to it.substring(i + 1).split(",").filter { s -> s.isNotEmpty() }.toSet()
        }.toMap()

    /** The devices [pkg] syncs to, or null when it goes to all of them. */
    fun targetsFor(c: Context, pkg: String): Set<String>? = appTargets(c)[pkg]

    /** [ids] null removes the restriction (syncs to all); a set (even empty) pins it to those devices. */
    fun setAppTarget(c: Context, pkg: String, ids: Set<String>?) {
        val map = appTargets(c).toMutableMap()
        if (ids == null) map.remove(pkg) else map[pkg] = ids
        prefs(c).edit().putStringSet(KEY_APP_TARGETS, map.map { (p, s) -> "$p|${s.joinToString(",")}" }.toSet()).apply()
    }

    /** Apps whose notifications stay on the other device when dismissed on one (default: cleared on both). */
    fun keepOnDismiss(c: Context): Set<String> = prefs(c).getStringSet(KEY_KEEP_ON_DISMISS, emptySet())!!.toSet()

    fun setKeepOnDismiss(c: Context, pkg: String, keep: Boolean) {
        val set = keepOnDismiss(c).toMutableSet()
        if (keep) set.add(pkg) else set.remove(pkg)
        prefs(c).edit().putStringSet(KEY_KEEP_ON_DISMISS, set).apply()
    }

    /** Apps seen re-posting other apps' notifications (like LiveBridge): their own keep-alive isn't synced. */
    fun bridgeApps(c: Context): Set<String> = prefs(c).getStringSet(KEY_BRIDGE_APPS, emptySet())!!.toSet()

    /** Remembers [pkg] as a bridge app; true if it's new. */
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

    // ---- what we know about the other devices (survives restarts / them being offline)

    /** Every device that has talked to us with our pairing code, as stored JSON (see [PeerInfo]). */
    fun peers(c: Context): Map<String, PeerInfo> {
        val p = prefs(c)
        // 1.4 and earlier knew a single nameless peer: drop it, it introduces itself again on the next hello.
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

    /** Forget every other device when unpairing. */
    fun clearPeers(c: Context) = prefs(c).edit().remove(KEY_PEERS).apply()

    /** Ask for fingerprint, face or the screen lock before showing the app. */
    fun appLock(c: Context): Boolean = prefs(c).getBoolean(KEY_APP_LOCK, false)
    fun setAppLock(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_APP_LOCK, v).apply()

    /** How long after leaving the app it locks: 0 = immediately, else minutes. */
    fun lockDelayMin(c: Context): Int = prefs(c).getInt(KEY_LOCK_DELAY, 0)
    fun setLockDelayMin(c: Context, m: Int) = prefs(c).edit().putInt(KEY_LOCK_DELAY, m).apply()
    fun lockDelayMs(c: Context): Long = lockDelayMin(c) * 60_000L

    /** Keep a local list of synced notifications (the History tab). */
    fun keepHistory(c: Context): Boolean = prefs(c).getBoolean(KEY_HISTORY, true)
    fun setKeepHistory(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_HISTORY, v).apply()

    /**
     * Devices this one is actively sharing ALL its notifications with (debug "Notification access").
     * Only ever added after the user here grants a request with biometric auth; removable any time.
     */
    fun sharedWith(c: Context): Set<String> = prefs(c).getStringSet(KEY_SHARED_WITH, emptySet())!!.toSet()

    fun setSharedWith(c: Context, pkg: String, on: Boolean) {
        val set = sharedWith(c).toMutableSet()
        if (on) set.add(pkg) else set.remove(pkg)
        prefs(c).edit().putStringSet(KEY_SHARED_WITH, set).apply()
    }

    /** Use the Firebase relay when the devices aren't on the same network (needs Google sign-in). */
    fun cloudSync(c: Context): Boolean = prefs(c).getBoolean(KEY_CLOUD_SYNC, false)
    fun setCloudSync(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_CLOUD_SYNC, v).apply()

    /**
     * Wi-Fi networks (by name) where the devices can reach each other directly. On any other
     * network — public Wi-Fi usually isolates its clients — automatic internet sync stays on.
     */
    fun trustedNetworks(c: Context): Set<String> = prefs(c).getStringSet(KEY_TRUSTED_NETWORKS, emptySet())!!.toSet()

    fun setTrustedNetwork(c: Context, ssid: String, trusted: Boolean) {
        val set = trustedNetworks(c).toMutableSet()
        if (trusted) set.add(ssid) else set.remove(ssid)
        prefs(c).edit().putStringSet(KEY_TRUSTED_NETWORKS, set).apply()
    }

    /** Automatic internet sync: off on a trusted Wi-Fi (LAN handles it), on anywhere else. Overrides [cloudSync]. */
    fun autoCloud(c: Context): Boolean = prefs(c).getBoolean(KEY_AUTO_CLOUD, true)
    fun setAutoCloud(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_AUTO_CLOUD, v).apply()

    /** Unlocked by tapping the version 7 times, like Android's build number. */
    fun devOptions(c: Context): Boolean = prefs(c).getBoolean(KEY_DEV_OPTIONS, false)
    fun setDevOptions(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_DEV_OPTIONS, v).apply()

    /** Developer option: let screen mirroring and app casting use root (granted by the root manager). */
    fun useRoot(c: Context): Boolean = prefs(c).getBoolean(KEY_USE_ROOT, false)
    fun setUseRoot(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_USE_ROOT, v).apply()

    /** Developer option: the same as [useRoot], through Shizuku (the ADB shell) instead. See [Privileged]. */
    fun useShizuku(c: Context): Boolean = prefs(c).getBoolean(KEY_USE_SHIZUKU, false)
    fun setUseShizuku(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_USE_SHIZUKU, v).apply()

    /**
     * Open a mirrored screen or a cast app in a pop-up window instead of full screen. Defaults to on
     * for tablets, where there's room for it.
     */
    fun viewerWindowed(c: Context): Boolean =
        prefs(c).getBoolean(KEY_VIEWER_WINDOWED, c.resources.configuration.smallestScreenWidthDp >= 600)
    fun setViewerWindowed(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_VIEWER_WINDOWED, v).apply()

    /** Screen mirroring picture: 0 = 720p, 1 = 1080p (default), 2 = full resolution. */
    /** Second screen receiver: the resolution offered (index into ReceiverConfig.available; -1 = native). */
    fun receiverMode(c: Context): Int = prefs(c).getInt("receiver_mode", -1)
    fun setReceiverMode(c: Context, v: Int) = prefs(c).edit().putInt("receiver_mode", v).apply()

    /** Second screen receiver: the scaling Windows should use for it, in percent. */
    fun receiverScale(c: Context): Int = prefs(c).getInt("receiver_scale", 150)
    fun setReceiverScale(c: Context, v: Int) = prefs(c).edit().putInt("receiver_scale", v).apply()

    /** Second screen receiver: stretch a picture of another shape to fill the screen instead of fitting it. */
    fun receiverFill(c: Context): Boolean = prefs(c).getBoolean("receiver_fill", false)
    fun setReceiverFill(c: Context, v: Boolean) = prefs(c).edit().putBoolean("receiver_fill", v).apply()

    fun mirrorQuality(c: Context): Int = prefs(c).getInt(KEY_MIRROR_QUALITY, 1)
    fun setMirrorQuality(c: Context, v: Int) = prefs(c).edit().putInt(KEY_MIRROR_QUALITY, v).apply()

    /** Send this device's sound along when its screen is mirrored. On by default. */
    fun mirrorAudio(c: Context): Boolean = prefs(c).getBoolean(KEY_MIRROR_AUDIO, true)
    fun setMirrorAudio(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_MIRROR_AUDIO, v).apply()

    /** Every connection is cut (quick panel tile): no Wi-Fi, Wi-Fi Direct or internet links until turned back on. */
    fun paused(c: Context): Boolean = prefs(c).getBoolean(KEY_PAUSED, false)
    fun setPaused(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_PAUSED, v).commit()


    /** Let paired devices browse this device's shared storage (Android/data and obb stay private). Off by default. */
    fun storageShare(c: Context): Boolean = prefs(c).getBoolean(KEY_STORAGE_SHARE, false)
    fun setStorageShare(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_STORAGE_SHARE, v).apply()

    /** Share this device's battery and connected accessories with paired devices. On by default once installed. */
    fun connectedDevicesShare(c: Context): Boolean = prefs(c).getBoolean(KEY_CONNECTED_DEVICES_SHARE, true)
    fun setConnectedDevicesShare(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_CONNECTED_DEVICES_SHARE, v).apply()

    /** Auto-sync System Intelligence people & face embeddings with paired devices. On by default once installed. */
    fun intelligenceSync(c: Context): Boolean = prefs(c).getBoolean(KEY_INTELLIGENCE_SYNC, true)
    fun setIntelligenceSync(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_INTELLIGENCE_SYNC, v).apply()

    /** Sync scanned & analyzed System Intelligence items across paired devices during the night. On by default. */
    fun intelligenceNightIndexSync(c: Context): Boolean = prefs(c).getBoolean(KEY_INTELLIGENCE_NIGHT_INDEX, true)
    fun setIntelligenceNightIndexSync(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_INTELLIGENCE_NIGHT_INDEX, v).apply()

    /** Nvidia Pair-style compute offload: an unplugged device sends raw items to a charging peer for NPU/LLM analysis and receives results back. */
    fun intelligencePeerCompute(c: Context): Boolean = prefs(c).getBoolean(KEY_INTELLIGENCE_PEER_COMPUTE, true)
    fun setIntelligencePeerCompute(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_INTELLIGENCE_PEER_COMPUTE, v).apply()

    fun showSystemApps(c: Context): Boolean = prefs(c).getBoolean(KEY_SHOW_SYSTEM, false)
    fun setShowSystemApps(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_SHOW_SYSTEM, v).apply()

    /** Every installed package, system ones included. */
    fun installedPackages(c: Context): Set<String> =
        c.packageManager.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
            .map { it.packageName }.filter { it != c.packageName }.toSet()

    /** Packages with a launcher icon, i.e. the apps a user would recognise. */
    fun launcherPackages(c: Context): Set<String> =
        c.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
            PackageManager.ResolveInfoFlags.of(0),
        ).map { it.activityInfo.packageName }.filter { it != c.packageName }.toSet()
}
