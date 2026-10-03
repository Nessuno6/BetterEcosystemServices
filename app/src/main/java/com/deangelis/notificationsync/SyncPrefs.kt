package com.deangelis.notificationsync

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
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
    private const val KEY_REMOTE_VOLUME = "remote_volume"
    private const val KEY_KEEP_ON_DISMISS = "keep_on_dismiss"
    private const val KEY_SHOW_SYSTEM = "show_system_apps"
    private const val KEY_AI_STATUS = "ai_status"
    private const val KEY_ALLOWED = "allowed_packages"
    private const val KEY_SEEN = "seen_packages"
    private const val KEY_PEER_NAME = "peer_name"
    private const val KEY_PEER_INSTALLED = "peer_installed"
    private const val KEY_PEER_ALLOWED = "peer_allowed"
    private const val KEY_PENDING_REMOTE = "pending_remote_allow"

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

    /** Apps whose notifications stay on the other device when dismissed on one (default: cleared on both). */
    fun keepOnDismiss(c: Context): Set<String> = prefs(c).getStringSet(KEY_KEEP_ON_DISMISS, emptySet())!!.toSet()

    fun setKeepOnDismiss(c: Context, pkg: String, keep: Boolean) {
        val set = keepOnDismiss(c).toMutableSet()
        if (keep) set.add(pkg) else set.remove(pkg)
        prefs(c).edit().putStringSet(KEY_KEEP_ON_DISMISS, set).apply()
    }

    fun seen(c: Context): Set<String> = prefs(c).getStringSet(KEY_SEEN, emptySet())!!.toSet()

    fun markSeen(c: Context, pkg: String) {
        val current = seen(c)
        if (pkg in current) return
        prefs(c).edit().putStringSet(KEY_SEEN, current + pkg).apply()
    }

    // ---- what we know about the paired device (survives restarts / the peer being offline)

    fun peerName(c: Context): String? = prefs(c).getString(KEY_PEER_NAME, null)
    fun peerInstalled(c: Context): Set<String> = prefs(c).getStringSet(KEY_PEER_INSTALLED, emptySet())!!.toSet()
    fun peerAllowed(c: Context): Set<String> = prefs(c).getStringSet(KEY_PEER_ALLOWED, emptySet())!!.toSet()

    fun setPeerName(c: Context, name: String) = prefs(c).edit().putString(KEY_PEER_NAME, name).apply()

    fun setPeerApps(c: Context, installed: Set<String>, allowed: Set<String>) {
        prefs(c).edit().putStringSet(KEY_PEER_INSTALLED, installed).putStringSet(KEY_PEER_ALLOWED, allowed).apply()
    }

    /** Remote toggles not yet confirmed by the peer: package -> desired state. */
    fun pendingRemote(c: Context): Map<String, Boolean> =
        prefs(c).getStringSet(KEY_PENDING_REMOTE, emptySet())!!.associate {
            it.substringBeforeLast('=') to it.endsWith("=1")
        }

    fun setPendingRemote(c: Context, pending: Map<String, Boolean>) {
        prefs(c).edit().putStringSet(KEY_PENDING_REMOTE, pending.map { (k, v) -> "$k=${if (v) 1 else 0}" }.toSet()).apply()
    }

    /** Forget everything about the old peer when unpairing. */
    fun clearPeer(c: Context) {
        prefs(c).edit().remove(KEY_PEER_NAME).remove(KEY_PEER_INSTALLED).remove(KEY_PEER_ALLOWED).remove(KEY_PENDING_REMOTE).apply()
    }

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
