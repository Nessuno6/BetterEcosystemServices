package com.deangelis.bes.plugin.api

import org.json.JSONArray
import org.json.JSONObject

enum class PeerVia(val wire: String) {
    Lan("lan"),
    Direct("direct"),
    Internet("internet"),
    Offline("offline");

    companion object {
        fun fromWire(value: String?): PeerVia = when (value?.lowercase()) {
            "lan" -> Lan
            "direct" -> Direct
            "internet" -> Internet
            else -> Offline
        }
    }
}

data class RemotePeer(
    val id: String,
    val name: String,
    val active: Boolean = true,
    val enabled: Boolean = true,
    val tablet: Boolean = false,
    val pc: Boolean = false,
    val account: String? = null,
    val via: PeerVia = PeerVia.Offline,
    val lastSeen: Long = 0L,
    val hasLan: Boolean = false,
    val hasDirect: Boolean = false,
    val hasInternet: Boolean = false,
    val hasApps: Boolean = false,
    val installed: List<String> = emptyList(),
) {
    val online: Boolean get() = via != PeerVia.Offline
    val isLocalLink: Boolean get() = via == PeerVia.Lan || via == PeerVia.Direct

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("active", active)
        .put("enabled", enabled)
        .put("tablet", tablet)
        .put("pc", pc)
        .put("account", account ?: JSONObject.NULL)
        .put("via", via.wire)
        .put("online", online)
        .put("lastSeen", lastSeen)
        .put("hasLan", hasLan)
        .put("hasDirect", hasDirect)
        .put("hasInternet", hasInternet)
        .put("hasApps", hasApps)
        .put("installed", JSONArray(installed))

    companion object {
        fun fromJson(obj: JSONObject): RemotePeer? {
            val id = obj.optString("id").takeIf { it.isNotBlank() } ?: return null
            val via = PeerVia.fromWire(obj.optString("via"))
            return RemotePeer(
                id = id,
                name = obj.optString("name", "Device"),
                active = obj.optBoolean("active", true),
                enabled = obj.optBoolean("enabled", true),
                tablet = obj.optBoolean("tablet", false),
                pc = obj.optBoolean("pc", false),
                account = obj.optString("account").takeIf { !obj.isNull("account") && it.isNotBlank() },
                via = via,
                lastSeen = obj.optLong("lastSeen", 0L),
                hasLan = obj.optBoolean("hasLan", via == PeerVia.Lan),
                hasDirect = obj.optBoolean("hasDirect", via == PeerVia.Direct),
                hasInternet = obj.optBoolean("hasInternet", via == PeerVia.Internet),
                hasApps = obj.optBoolean("hasApps", false),
                installed = obj.optJSONArray("installed")?.let { a ->
                    buildList(a.length()) { for (i in 0 until a.length()) a.optString(i).takeIf { it.isNotBlank() }?.let(::add) }
                }.orEmpty(),
            )
        }

        fun listFromJson(raw: String?): Map<String, RemotePeer> {
            if (raw.isNullOrBlank()) return emptyMap()
            val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyMap()
            val out = LinkedHashMap<String, RemotePeer>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val peer = fromJson(obj) ?: continue
                out[peer.id] = peer
            }
            return out
        }
    }
}

data class CoreLinkState(
    val connectedToCore: Boolean = false,
    val running: Boolean = false,
    val paired: Boolean = false,
    val paused: Boolean = false,
    val cloudActive: Boolean = false,
    val wifiDirectCanLink: Boolean = false,
    val connectedSummary: String = "Connecting to Better Ecosystem Services…",
    val peers: Map<String, RemotePeer> = emptyMap(),
) {
    fun via(peerId: String): PeerVia = peers[peerId]?.via ?: PeerVia.Offline
    fun onlinePeers(): List<RemotePeer> = peers.values.filter { it.active && it.online }
}

data class PluginSearchEntry(
    val title: String,
    val path: String,
    val route: String,
    val keywords: String = "",
    val itemKey: String? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("title", title)
        .put("path", path)
        .put("route", route)
        .put("keywords", keywords)
        .apply { if (itemKey != null) put("itemKey", itemKey) }

    companion object {
        fun listToJson(entries: List<PluginSearchEntry>): String =
            JSONArray().apply { entries.forEach { put(it.toJson()) } }.toString()

        fun listFromJson(raw: String?): List<PluginSearchEntry> {
            if (raw.isNullOrBlank()) return emptyList()
            val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
            return buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val title = o.optString("title").takeIf { it.isNotBlank() } ?: continue
                    val route = o.optString("route").takeIf { it.isNotBlank() } ?: continue
                    add(
                        PluginSearchEntry(
                            title = title,
                            path = o.optString("path", ""),
                            route = route,
                            keywords = o.optString("keywords", ""),
                            itemKey = o.optString("itemKey").takeIf { it.isNotBlank() },
                        ),
                    )
                }
            }
        }
    }
}
