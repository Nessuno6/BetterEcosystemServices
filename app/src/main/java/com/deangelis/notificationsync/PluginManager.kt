package com.deangelis.notificationsync

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.RemoteCallbackList
import android.util.Log
import androidx.core.net.toUri
import com.deangelis.bes.plugin.api.BesPluginContract
import com.deangelis.bes.plugin.api.IBesCoreBridge
import com.deangelis.bes.plugin.api.IBesCoreCallback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Binder IPC bridge exposed by Better Ecosystem Services Core to signature-verified plugin APKs.
 * Implements [IBesCoreBridge] v2 with live [IBesCoreCallback] state broadcasts, peer message
 * sending, Wi-Fi Direct session leasing, cross-plugin RPC forwarding, and v3 pref export.
 */
class BesCoreBridgeService : Service() {
    companion object {
        private const val TAG = "BesCoreBridge"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val callbacks = RemoteCallbackList<IBesCoreCallback>()
        @Volatile private var observerStarted = false
        @Volatile private var appCtx: Context? = null

        fun ensureObserver(ctx: Context) {
            appCtx = ctx.applicationContext
            if (observerStarted) return
            synchronized(this) {
                if (observerStarted) return
                observerStarted = true
                scope.launch {
                    combine(
                        SyncEngine.status,
                        SyncEngine.peers,
                        CloudSync.state,
                        WifiDirect.state,
                    ) { status, peers, cloud, _ ->
                        val app = appCtx ?: return@combine null
                        buildPeersJson(status, peers) to buildStatusJson(app, status, peers, cloud)
                    }.collect { snap ->
                        if (snap == null) return@collect
                        pushState(snap.first, snap.second)
                    }
                }
            }
        }

        fun notifyPausedChanged(paused: Boolean) {
            val n = callbacks.beginBroadcast()
            try {
                for (i in 0 until n) {
                    runCatching { callbacks.getBroadcastItem(i).onPausedChanged(paused) }
                }
            } finally {
                callbacks.finishBroadcast()
            }
        }

        fun notifyUnpaired() {
            val n = callbacks.beginBroadcast()
            try {
                for (i in 0 until n) {
                    runCatching { callbacks.getBroadcastItem(i).onUnpaired() }
                }
            } finally {
                callbacks.finishBroadcast()
            }
        }

        private fun pushState(peersJson: String, statusJson: String) {
            val n = callbacks.beginBroadcast()
            try {
                for (i in 0 until n) {
                    runCatching { callbacks.getBroadcastItem(i).onConnectionStateChanged(peersJson, statusJson) }
                }
            } finally {
                callbacks.finishBroadcast()
            }
        }

        internal fun connectedSummary(ctx: Context, status: SyncEngine.Status, peers: Map<String, PeerInfo>): String {
            val online = peers.values.filter { it.active && status.via(it.id) != SyncEngine.Via.Offline }
            return when {
                status.paused -> "Connections paused"
                SyncPrefs.secret(ctx) == null -> "Not paired"
                online.size == 1 -> "Connected to ${online[0].name}"
                online.isNotEmpty() -> "Connected to ${online.size} devices"
                else -> "Looking for your devices…"
            }
        }

        internal fun buildStatusJson(
            ctx: Context,
            status: SyncEngine.Status,
            peers: Map<String, PeerInfo>,
            cloud: CloudSync.State,
        ): String = JSONObject()
            .put("running", status.running)
            .put("paired", SyncPrefs.secret(ctx) != null)
            .put("paused", status.paused)
            .put("cloudActive", cloud.connected)
            .put("wifiDirectCanLink", WifiDirect.canLink())
            .put("connectedSummary", connectedSummary(ctx, status, peers))
            .toString()

        internal fun buildPeersJson(status: SyncEngine.Status, peers: Map<String, PeerInfo>): String {
            val arr = JSONArray()
            peers.values.forEach { p ->
                val via = status.via(p.id)
                val link = status.links[p.id]
                val viaWire = when (via) {
                    SyncEngine.Via.Lan -> "lan"
                    SyncEngine.Via.Direct -> "direct"
                    SyncEngine.Via.Internet -> "internet"
                    SyncEngine.Via.Offline -> "offline"
                }
                arr.put(
                    JSONObject()
                        .put("id", p.id)
                        .put("name", p.name)
                        .put("active", p.active)
                        .put("enabled", p.enabled)
                        .put("tablet", p.tablet)
                        .put("pc", p.pc)
                        .put("account", p.account ?: JSONObject.NULL)
                        .put("via", viaWire)
                        .put("online", via != SyncEngine.Via.Offline)
                        .put("lastSeen", p.lastSeen)
                        .put("hasLan", link?.host != null)
                        .put("hasDirect", link?.direct != null)
                        .put("hasInternet", via == SyncEngine.Via.Internet || CloudSync.state.value.members.containsKey(p.id))
                )
            }
            return arr.toString()
        }
    }

    override fun onCreate() {
        super.onCreate()
        SyncEngine.start(applicationContext)
        ensureObserver(applicationContext)
    }

    private fun callerPackage(): String =
        packageManager.getPackagesForUid(Binder.getCallingUid())?.firstOrNull().orEmpty()

    private val binder = object : IBesCoreBridge.Stub() {
        override fun getApiVersion(): Int = BesPluginContract.API_VERSION

        override fun getDeviceId(): String = SyncPrefs.deviceId(this@BesCoreBridgeService)

        override fun getDeviceName(): String = SyncPrefs.deviceName(this@BesCoreBridgeService)

        override fun isPaired(): Boolean = SyncPrefs.secret(this@BesCoreBridgeService) != null

        override fun isPaused(): Boolean = SyncEngine.status.value.paused

        override fun getConnectedSummary(): String =
            connectedSummary(this@BesCoreBridgeService, SyncEngine.status.value, SyncEngine.peers.value)

        override fun getStatusJson(): String =
            buildStatusJson(this@BesCoreBridgeService, SyncEngine.status.value, SyncEngine.peers.value, CloudSync.state.value)

        override fun getPeersJson(): String =
            buildPeersJson(SyncEngine.status.value, SyncEngine.peers.value)

        override fun getPeerAddressesJson(peerId: String): String {
            val arr = JSONArray()
            SyncEngine.localAddresses(peerId).forEach { addr ->
                addr.hostAddress?.let(arr::put)
            }
            return arr.toString()
        }

        override fun getPairingSecret(): String = SyncPrefs.secret(this@BesCoreBridgeService).orEmpty()

        override fun sendMessage(jsonPayload: String): Boolean {
            val json = runCatching { JSONObject(jsonPayload) }.getOrNull() ?: return false
            SyncEngine.start(applicationContext)
            SyncEngine.send(json)
            return true
        }

        override fun sendMessageToPeer(peerId: String, jsonPayload: String): Boolean {
            val json = runCatching { JSONObject(jsonPayload) }.getOrNull() ?: return false
            SyncEngine.start(applicationContext)
            SyncEngine.sendTo(peerId, json)
            return true
        }

        override fun sendMessageToPeers(peerIds: MutableList<String>?, jsonPayload: String): Boolean {
            val ids = peerIds?.filter { it.isNotBlank() }?.toSet() ?: return false
            if (ids.isEmpty()) return false
            val json = runCatching { JSONObject(jsonPayload) }.getOrNull() ?: return false
            SyncEngine.start(applicationContext)
            SyncEngine.sendToPeers(ids, json)
            return true
        }

        override fun sendMessageToPcs(jsonPayload: String): Boolean {
            val json = runCatching { JSONObject(jsonPayload) }.getOrNull() ?: return false
            SyncEngine.start(applicationContext)
            SyncEngine.sendToPcs(json)
            return true
        }

        override fun wakeAndStart() {
            SyncEngine.start(applicationContext)
            SyncEngine.wake()
        }

        override fun setDirectStreamSession(pluginId: String, peerId: String, active: Boolean) {
            SyncEngine.setDirectStreamSession(pluginId, peerId, active)
        }

        override fun setWifiDirectLend(pluginId: String, lent: Boolean) {
            SyncEngine.setWifiDirectLend(pluginId, lent)
        }

        override fun notifyDevicesProviderChanged() {
            BesDevicesProvider.notifyChanged(applicationContext)
        }

        override fun registerCallback(pluginId: String?, callback: IBesCoreCallback?) {
            if (callback == null) return
            callbacks.register(callback)
            ensureObserver(applicationContext)
            runCatching {
                callback.onConnectionStateChanged(
                    buildPeersJson(SyncEngine.status.value, SyncEngine.peers.value),
                    buildStatusJson(this@BesCoreBridgeService, SyncEngine.status.value, SyncEngine.peers.value, CloudSync.state.value),
                )
            }
        }

        override fun unregisterCallback(pluginId: String?, callback: IBesCoreCallback?) {
            if (callback != null) callbacks.unregister(callback)
        }

        override fun callPlugin(targetPluginId: String, method: String, argsJson: String?): String {
            return PluginBus.callPlugin(
                ctx = applicationContext,
                targetPluginId = targetPluginId,
                callerPackage = callerPackage(),
                method = method,
                argsJson = argsJson ?: "{}",
            ) ?: JSONObject().put("ok", false).toString()
        }

        override fun exportLegacyPluginPrefs(pluginId: String): String {
            return SyncPrefs.exportLegacyForPlugin(applicationContext, pluginId)
        }

        override fun openCoreRoute(route: String) {
            runCatching {
                val i = Intent(applicationContext, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_PAGE, route)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                applicationContext.startActivity(i)
            }.onFailure { Log.w(TAG, "openCoreRoute($route) failed", it) }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder
}

/**
 * Tracks installation and signing-key verification state of all 7 standalone BES plugins.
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

    fun isInstalled(plugin: BesPluginContract.Plugin): Boolean =
        _plugins.value[plugin]?.installed == true

    fun isInstalled(service: com.deangelis.notificationsync.Service): Boolean =
        isInstalled(descriptorFor(service))

    fun uninstall(ctx: Context, plugin: BesPluginContract.Plugin) {
        runCatching {
            ctx.startActivity(
                Intent(Intent.ACTION_DELETE, "package:${plugin.packageName}".toUri())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    /** Launches the standalone plugin APK directly, optionally targeting an internal [route]. */
    fun openPlugin(ctx: Context, plugin: BesPluginContract.Plugin, route: String = "main"): Boolean {
        val intent = Intent(BesPluginContract.ACTION_OPEN_PLUGIN)
            .setPackage(plugin.packageName)
            .putExtra(BesPluginContract.EXTRA_ROUTE, route)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            ctx.startActivity(intent)
            true
        }.getOrElse {
            // Fallback to launcher intent if plugin is older v3 stub without EXTRA_ROUTE handling
            val launch = ctx.packageManager.getLaunchIntentForPackage(plugin.packageName)
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (launch != null) {
                runCatching { ctx.startActivity(launch); true }.getOrDefault(false)
            } else {
                false
            }
        }
    }
}
