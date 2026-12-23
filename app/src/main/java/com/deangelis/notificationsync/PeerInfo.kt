package com.deangelis.notificationsync

import androidx.annotation.DrawableRes
import com.deangelis.bes.ui.R as UiR
import org.json.JSONArray
import org.json.JSONObject

/**
 * Core peer metadata remembered across restarts (stored in [SyncPrefs.peers]).
 * Feature-specific per-peer state (e.g. notification whitelists) lives in each standalone plugin.
 */
data class PeerInfo(
    val id: String,
    val name: String,
    val enabled: Boolean = true,
    val blocksUs: Boolean = false,
    val tablet: Boolean = false,
    val pc: Boolean = false,
    val account: String? = null,
    val lastSeen: Long = 0,
) {
    val active: Boolean get() = enabled && !blocksUs

    @get:DrawableRes
    val icon: Int get() = when {
        pc -> UiR.drawable.ic_pc
        tablet -> UiR.drawable.ic_tablet
        else -> UiR.drawable.ic_phone
    }

    fun toJson(): JSONObject = JSONObject()
        .put("name", name)
        .put("enabled", enabled)
        .put("blocksUs", blocksUs)
        .put("tablet", tablet)
        .put("pc", pc)
        .put("account", account ?: JSONObject.NULL)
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
            lastSeen = j.optLong("lastSeen"),
        )

        fun JSONArray?.strings(): Set<String> = this?.let { a ->
            (0 until a.length()).mapNotNull { a.optString(it).takeIf(String::isNotEmpty) }.toSet()
        } ?: emptySet()
    }
}
