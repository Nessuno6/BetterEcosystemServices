package com.deangelis.notificationsync

import androidx.annotation.DrawableRes
import org.json.JSONArray
import org.json.JSONObject

/**
 * What this device remembers about another device in the group (every device that knows the
 * pairing code). Stored in [SyncPrefs.peers].
 */
data class PeerInfo(
    val id: String,
    val name: String,
    /** The user's choice here: sync with it. Off = nothing is sent to it and its notifications are hidden. */
    val enabled: Boolean = true,
    /** It turned sync with us off over there, so we don't send it anything. */
    val blocksUs: Boolean = false,
    val tablet: Boolean = false,
    /** The Windows app (it can't share its screen or cast yet). */
    val pc: Boolean = false,
    /** The Google account it's signed in with for internet sync, if any (for grouping in the UI). */
    val account: String? = null,
    val installed: Set<String> = emptySet(),
    val allowed: Set<String> = emptySet(),
    /** Remote app toggles it hasn't confirmed yet: package -> desired state. */
    val pending: Map<String, Boolean> = emptyMap(),
    val lastSeen: Long = 0,
) {
    /** Notifications travel between us in both directions. */
    val active: Boolean get() = enabled && !blocksUs

    /** Its kind of device, for lists. */
    @get:DrawableRes
    val icon: Int get() = when {
        pc -> R.drawable.ic_pc
        tablet -> R.drawable.ic_tablet
        else -> R.drawable.ic_phone
    }

    fun toJson(): JSONObject = JSONObject()
        .put("name", name)
        .put("enabled", enabled)
        .put("blocksUs", blocksUs)
        .put("tablet", tablet)
        .put("pc", pc)
        .put("account", account ?: JSONObject.NULL)
        .put("installed", JSONArray(installed.toList()))
        .put("allowed", JSONArray(allowed.toList()))
        .put("pending", JSONObject().apply { pending.forEach { (pkg, on) -> put(pkg, on) } })
        .put("lastSeen", lastSeen)

    companion object {
        fun fromJson(id: String, j: JSONObject) = PeerInfo(
            id = id,
            name = j.optString("name", "Device"),
            enabled = j.optBoolean("enabled", true),
            blocksUs = j.optBoolean("blocksUs"),
            tablet = j.optBoolean("tablet"),
            pc = j.optBoolean("pc"),
            account = j.optString("account").takeIf { !j.isNull("account") && it.isNotEmpty() },
            installed = j.optJSONArray("installed").strings(),
            allowed = j.optJSONArray("allowed").strings(),
            pending = j.optJSONObject("pending")?.let { p -> p.keys().asSequence().associateWith { p.optBoolean(it) } }.orEmpty(),
            lastSeen = j.optLong("lastSeen"),
        )

        fun JSONArray?.strings(): Set<String> = this?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: emptySet()
    }
}
