package com.deangelis.notificationsync

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.IBinder
import androidx.core.net.toUri
import com.deangelis.bes.plugin.api.BesPluginContract
import com.deangelis.bes.plugin.api.IBesCoreBridge
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Binder IPC service exposed by the core app to signature-verified plugin APKs.
 */
class BesCoreBridgeService : Service() {
    private val binder = object : IBesCoreBridge.Stub() {
        override fun getApiVersion(): Int = BesPluginContract.API_VERSION

        override fun isPaired(): Boolean = SyncPrefs.secret(this@BesCoreBridgeService) != null

        override fun isPaused(): Boolean = SyncEngine.status.value.paused

        override fun getConnectedSummary(): String {
            val status = SyncEngine.status.value
            val peers = SyncEngine.peers.value.values.filter { it.active && status.via(it.id) != SyncEngine.Via.Offline }
            return when {
                status.paused -> "Connections paused"
                SyncPrefs.secret(this@BesCoreBridgeService) == null -> "Not paired"
                peers.size == 1 -> "Connected to ${peers[0].name}"
                peers.isNotEmpty() -> "Connected to ${peers.size} devices"
                else -> "Looking for your devices…"
            }
        }

        override fun getPeersJson(): String {
            val status = SyncEngine.status.value
            val arr = JSONArray()
            SyncEngine.peers.value.values.forEach { p ->
                arr.put(
                    JSONObject()
                        .put("id", p.id)
                        .put("name", p.name)
                        .put("active", p.active)
                        .put("pc", p.pc)
                        .put("online", status.via(p.id) != SyncEngine.Via.Offline)
                )
            }
            return arr.toString()
        }

        override fun sendMessageToPeer(peerId: String, jsonPayload: String): Boolean {
            val json = runCatching { JSONObject(jsonPayload) }.getOrNull() ?: return false
            SyncEngine.sendTo(peerId, json)
            return true
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder
}

/**
 * Tracks installation and signing-key verification state of the 5 Better Ecosystem Services plugins.
 */
object PluginManager {
    data class InstalledPlugin(
        val plugin: BesPluginContract.Plugin,
        val installed: Boolean,
        val versionCode: Int,
        val versionName: String?,
        val signatureValid: Boolean,
    )

    private val _plugins = MutableStateFlow<Map<BesPluginContract.Plugin, InstalledPlugin>>(emptyMap())
    val plugins: StateFlow<Map<BesPluginContract.Plugin, InstalledPlugin>> = _plugins.asStateFlow()

    fun refresh(ctx: Context) {
        val pm = ctx.packageManager
        val map = BesPluginContract.Plugin.entries.associateWith { p ->
            val info = runCatching { pm.getPackageInfo(p.packageName, 0) }.getOrNull()
            if (info == null) {
                InstalledPlugin(p, installed = false, versionCode = 0, versionName = null, signatureValid = false)
            } else {
                InstalledPlugin(
                    plugin = p,
                    installed = true,
                    versionCode = info.longVersionCode.toInt(),
                    versionName = info.versionName,
                    signatureValid = BesPluginContract.hasMatchingSignature(ctx, p.packageName),
                )
            }
        }
        _plugins.value = map
    }

    fun descriptorFor(service: com.deangelis.notificationsync.Service): BesPluginContract.Plugin = when (service) {
        com.deangelis.notificationsync.Service.Notifications -> BesPluginContract.Plugin.Notifications
        com.deangelis.notificationsync.Service.Calendar -> BesPluginContract.Plugin.Calendar
        com.deangelis.notificationsync.Service.Sharing -> BesPluginContract.Plugin.Sharing
        com.deangelis.notificationsync.Service.SecondScreen -> BesPluginContract.Plugin.SecondScreen
        com.deangelis.notificationsync.Service.Files -> BesPluginContract.Plugin.Storage
        com.deangelis.notificationsync.Service.ConnectedDevices -> BesPluginContract.Plugin.ConnectedDevices
        com.deangelis.notificationsync.Service.Intelligence -> BesPluginContract.Plugin.Intelligence
    }

    fun stateOf(service: com.deangelis.notificationsync.Service): InstalledPlugin? =
        _plugins.value[descriptorFor(service)]

    fun isInstalled(service: com.deangelis.notificationsync.Service): Boolean =
        stateOf(service)?.installed == true

    /** Returns true if [route] belongs to the core app or to an installed plugin. */
    fun isRouteAvailable(route: String): Boolean {
        val plugin = when (route) {
            "notifications", "apps", "persistent", "history", "set_notifications",
            "dev_notifications", "notifaccess", "sharedfolder" -> BesPluginContract.Plugin.Notifications
            "calendar", "summaries", "review", "ask", "set_calendar",
            "dev_calendar" -> BesPluginContract.Plugin.Calendar
            "sharing", "set_sharing" -> BesPluginContract.Plugin.Sharing
            "second_screen", "set_second_screen" -> BesPluginContract.Plugin.SecondScreen
            "files", "set_files" -> BesPluginContract.Plugin.Storage
            "connected_devices", "set_connected_devices" -> BesPluginContract.Plugin.ConnectedDevices
            "intelligence", "set_intelligence" -> BesPluginContract.Plugin.Intelligence
            else -> return true
        }
        return _plugins.value[plugin]?.installed == true
    }

    fun uninstall(ctx: Context, plugin: BesPluginContract.Plugin) {
        runCatching {
            ctx.startActivity(
                Intent(Intent.ACTION_DELETE, "package:${plugin.packageName}".toUri())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    fun openPluginInfo(ctx: Context, plugin: BesPluginContract.Plugin) {
        runCatching {
            ctx.startActivity(
                Intent(BesPluginContract.ACTION_OPEN_PLUGIN)
                    .setPackage(plugin.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
