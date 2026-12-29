package com.deangelis.bes.wear

import android.util.Base64
import org.json.JSONObject

/**
 * Shared phone <-> watch protocol for BES Notification sync Wear OS bridging,
 * remote media controls, dismissals, and companion self-updates.
 * Included in both `:plugin-notifications` and `:wear` source sets.
 */
object BesWearProtocol {
    const val PATH_WATCH_INFO_REQUEST = "/bes/watch_info_request"
    const val PATH_WATCH_INFO = "/bes/watch_info"
    const val PATH_APK = "/bes/apk"
    const val PATH_LIVE_UPDATE = "/bes/live_update"
    const val PATH_LIVE_CANCEL = "/bes/live_cancel"
    const val PATH_LIVE_CLEAR = "/bes/live_clear"
    const val PATH_LIVE_DISMISS_FROM_WATCH = "/bes/live_dismiss_from_watch"
    const val PATH_MEDIA_CMD_FROM_WATCH = "/bes/media_cmd_from_watch"

    const val KEY_VERSION_CODE = "version_code"
    const val KEY_VERSION_NAME = "version_name"
    const val KEY_APK_SHA256 = "apk_sha256"
    const val KEY_TIMESTAMP = "timestamp"

    data class LiveUpdatePayload(
        val key: String,
        val id: Int,
        val title: String,
        val text: String,
        val subText: String,
        val appName: String,
        val chipText: String,
        val accentColor: Int,
        val progress: Int,
        val progressMax: Int,
        val indeterminate: Boolean,
        val isMedia: Boolean,
        val isPlaying: Boolean,
        val iconPng: ByteArray?,
    ) {
        fun toBytes(): ByteArray {
            val json = JSONObject().apply {
                put("key", key)
                put("id", id)
                put("title", title)
                put("text", text)
                put("subText", subText)
                put("appName", appName)
                put("chipText", chipText)
                put("accentColor", accentColor)
                put("progress", progress)
                put("progressMax", progressMax)
                put("indeterminate", indeterminate)
                put("isMedia", isMedia)
                put("isPlaying", isPlaying)
                if (iconPng != null && iconPng.isNotEmpty()) {
                    put("icon", Base64.encodeToString(iconPng, Base64.NO_WRAP))
                }
            }
            return json.toString().toByteArray(Charsets.UTF_8)
        }

        companion object {
            fun fromBytes(bytes: ByteArray): LiveUpdatePayload? = runCatching {
                val json = JSONObject(String(bytes, Charsets.UTF_8))
                val iconB64 = json.optString("icon", "")
                val iconBytes = if (iconB64.isNotEmpty()) {
                    runCatching { Base64.decode(iconB64, Base64.NO_WRAP) }.getOrNull()
                } else {
                    null
                }
                LiveUpdatePayload(
                    key = json.optString("key", ""),
                    id = json.getInt("id"),
                    title = json.optString("title", ""),
                    text = json.optString("text", ""),
                    subText = json.optString("subText", ""),
                    appName = json.optString("appName", ""),
                    chipText = json.optString("chipText", ""),
                    accentColor = json.optInt("accentColor", 0xFF387AFF.toInt()),
                    progress = json.optInt("progress", -1),
                    progressMax = json.optInt("progressMax", 0),
                    indeterminate = json.optBoolean("indeterminate", false),
                    isMedia = json.optBoolean("isMedia", false),
                    isPlaying = json.optBoolean("isPlaying", false),
                    iconPng = iconBytes,
                )
            }.getOrNull()
        }
    }

    fun encodeCancel(id: Int, key: String = ""): ByteArray =
        JSONObject().put("id", id).put("key", key).toString().toByteArray(Charsets.UTF_8)

    fun decodeCancel(bytes: ByteArray): Pair<Int, String>? = runCatching {
        val j = JSONObject(String(bytes, Charsets.UTF_8))
        j.getInt("id") to j.optString("key", "")
    }.getOrNull()

    fun encodeMediaCommand(key: String, cmd: String): ByteArray =
        JSONObject().put("key", key).put("cmd", cmd).toString().toByteArray(Charsets.UTF_8)

    fun decodeMediaCommand(bytes: ByteArray): Pair<String, String>? = runCatching {
        val j = JSONObject(String(bytes, Charsets.UTF_8))
        val key = j.optString("key", "")
        val cmd = j.optString("cmd", "")
        if (key.isEmpty() || cmd.isEmpty()) null else key to cmd
    }.getOrNull()
}
