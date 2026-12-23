package com.deangelis.bes.plugin.api

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Process-wide reactive client for communicating with BES Core's [IBesCoreBridge] over Binder.
 * Every standalone plugin APK binds through this singleton to send/receive peer messages, query
 * peer reachability, lease Wi-Fi Direct, and migrate legacy v3 preferences once.
 */
object BesCoreClient {
    private const val TAG = "BesCoreClient"
    private const val MIGRATION_PREFS = "bes_plugin_migration"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(CoreLinkState())
    val state: StateFlow<CoreLinkState> = _state.asStateFlow()

    @Volatile private var appContext: Context? = null
    @Volatile private var pluginId: String = ""
    @Volatile private var bridge: IBesCoreBridge? = null
    @Volatile private var bindingRequested = false
    @Volatile private var cachedSecret: String? = null
    @Volatile private var cachedCrypto: Crypto? = null

    private val pendingConnect = java.util.concurrent.CopyOnWriteArrayList<CompletableDeferred<IBesCoreBridge?>>()

    private val callback = object : IBesCoreCallback.Stub() {
        override fun onConnectionStateChanged(peersJson: String?, statusJson: String?) {
            applySnapshot(peersJson, statusJson)
        }

        override fun onPausedChanged(paused: Boolean) {
            _state.update { it.copy(paused = paused) }
        }

        override fun onUnpaired() {
            cachedSecret = null
            cachedCrypto = null
            _state.update {
                it.copy(
                    paired = false,
                    peers = emptyMap(),
                    connectedSummary = "Not paired",
                )
            }
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val b = IBesCoreBridge.Stub.asInterface(service)
            bridge = b
            val pid = pluginId.ifBlank { appContext?.packageName.orEmpty() }
            runCatching { b.registerCallback(pid, callback) }
            refreshFromBridge(b)
            val waiters = pendingConnect.toList()
            pendingConnect.clear()
            waiters.forEach { it.complete(b) }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bridge = null
            bindingRequested = false
            _state.update { it.copy(connectedToCore = false) }
            // Attempt lazy rebind after a brief backoff
            val ctx = appContext ?: return
            scope.launch {
                delay(1_500L)
                ensureBound(ctx, pluginId)
            }
        }
    }

    fun ensureBound(ctx: Context, id: String = pluginId) {
        val app = ctx.applicationContext
        appContext = app
        if (id.isNotBlank()) pluginId = id
        if (bridge?.asBinder()?.isBinderAlive == true) {
            refreshFromBridge(bridge!!)
            return
        }
        if (bindingRequested) return
        if (!BesPluginContract.hasMatchingSignature(app, BesPluginContract.CORE_PACKAGE)) {
            _state.update {
                it.copy(
                    connectedToCore = false,
                    connectedSummary = "Install Better Ecosystem Services core app first",
                )
            }
            return
        }
        bindingRequested = true
        val intent = Intent(BesPluginContract.ACTION_CORE_BRIDGE).setPackage(BesPluginContract.CORE_PACKAGE)
        val ok = runCatching { app.bindService(intent, connection, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
        if (!ok) {
            bindingRequested = false
            _state.update {
                it.copy(
                    connectedToCore = false,
                    connectedSummary = "Open Better Ecosystem Services to activate",
                )
            }
        }
    }

    suspend fun awaitBridge(ctx: Context, id: String = pluginId, timeoutMs: Long = 4_000L): IBesCoreBridge? {
        ensureBound(ctx, id)
        bridge?.takeIf { it.asBinder().isBinderAlive }?.let { return it }
        val deferred = CompletableDeferred<IBesCoreBridge?>()
        pendingConnect.add(deferred)
        // Re-check after adding waiter to avoid race
        bridge?.takeIf { it.asBinder().isBinderAlive }?.let {
            pendingConnect.remove(deferred)
            return it
        }
        return withTimeoutOrNull(timeoutMs) { deferred.await() }
    }

    fun bridgeOrNull(ctx: Context? = null): IBesCoreBridge? {
        if (ctx != null) ensureBound(ctx)
        return bridge?.takeIf { it.asBinder().isBinderAlive }
    }

    fun refreshNow(ctx: Context) {
        ensureBound(ctx)
        bridge?.takeIf { it.asBinder().isBinderAlive }?.let { refreshFromBridge(it) }
    }

    private fun refreshFromBridge(b: IBesCoreBridge) {
        scope.launch {
            runCatching {
                val peersJson = b.peersJson
                val statusJson = b.statusJson
                applySnapshot(peersJson, statusJson)
            }.onFailure {
                Log.w(TAG, "refreshFromBridge failed: ${it.message}")
            }
        }
    }

    private fun applySnapshot(peersJson: String?, statusJson: String?) {
        val peers = RemotePeer.listFromJson(peersJson)
        val status = runCatching { JSONObject(statusJson.orEmpty()) }.getOrNull()
        val running = status?.optBoolean("running", false) ?: false
        val paired = status?.optBoolean("paired", false) ?: false
        val paused = status?.optBoolean("paused", false) ?: false
        val cloudActive = status?.optBoolean("cloudActive", false) ?: false
        val wifiDirectCanLink = status?.optBoolean("wifiDirectCanLink", false) ?: false
        val summary = status?.optString("connectedSummary").orEmpty().ifBlank {
            val connected = peers.values.filter { it.active && it.online }
            when {
                paused -> "Connections paused"
                !paired -> "Not paired"
                connected.size == 1 -> "Connected to ${connected[0].name}"
                connected.isNotEmpty() -> "Connected to ${connected.size} devices"
                else -> "Looking for your devices…"
            }
        }
        _state.value = CoreLinkState(
            connectedToCore = true,
            running = running,
            paired = paired,
            paused = paused,
            cloudActive = cloudActive,
            wifiDirectCanLink = wifiDirectCanLink,
            connectedSummary = summary,
            peers = peers,
        )
    }

    // ─── Messaging & Transport Helpers ────────────────────────────────────────

    fun send(ctx: Context, payload: JSONObject): Boolean {
        val b = bridgeOrNull(ctx)
        if (b != null) return runCatching { b.sendMessage(payload.toString()) }.getOrDefault(false)
        scope.launch {
            awaitBridge(ctx)?.let { runCatching { it.sendMessage(payload.toString()) } }
        }
        return false
    }

    fun sendTo(ctx: Context, peerId: String, payload: JSONObject): Boolean {
        val b = bridgeOrNull(ctx)
        if (b != null) return runCatching { b.sendMessageToPeer(peerId, payload.toString()) }.getOrDefault(false)
        scope.launch {
            awaitBridge(ctx)?.let { runCatching { it.sendMessageToPeer(peerId, payload.toString()) } }
        }
        return false
    }

    fun sendToPeers(ctx: Context, peerIds: Collection<String>, payload: JSONObject): Boolean {
        val list = peerIds.toList()
        if (list.isEmpty()) return false
        val b = bridgeOrNull(ctx)
        if (b != null) return runCatching { b.sendMessageToPeers(list, payload.toString()) }.getOrDefault(false)
        scope.launch {
            awaitBridge(ctx)?.let { runCatching { it.sendMessageToPeers(list, payload.toString()) } }
        }
        return false
    }

    fun sendToPcs(ctx: Context, payload: JSONObject): Boolean {
        val b = bridgeOrNull(ctx)
        if (b != null) return runCatching { b.sendMessageToPcs(payload.toString()) }.getOrDefault(false)
        scope.launch {
            awaitBridge(ctx)?.let { runCatching { it.sendMessageToPcs(payload.toString()) } }
        }
        return false
    }

    fun wakeAndStart(ctx: Context) {
        val b = bridgeOrNull(ctx)
        if (b != null) {
            runCatching { b.wakeAndStart() }
        } else {
            scope.launch { awaitBridge(ctx)?.let { runCatching { it.wakeAndStart() } } }
        }
    }

    fun deviceId(ctx: Context): String =
        runCatching { bridgeOrNull(ctx)?.deviceId }.getOrNull().orEmpty()

    fun deviceName(ctx: Context): String =
        runCatching { bridgeOrNull(ctx)?.deviceName }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: android.os.Build.MODEL

    fun peerAddresses(ctx: Context, peerId: String): List<String> {
        val raw = runCatching { bridgeOrNull(ctx)?.getPeerAddressesJson(peerId) }.getOrNull() ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                arr.optString(i).takeIf { it.isNotBlank() }?.let(::add)
            }
        }
    }

    fun cryptoOrNull(ctx: Context): Crypto? {
        val secret = runCatching { bridgeOrNull(ctx)?.pairingSecret }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: return null
        if (secret == cachedSecret && cachedCrypto != null) return cachedCrypto
        return Crypto(secret).also {
            cachedSecret = secret
            cachedCrypto = it
        }
    }

    fun setDirectStreamSession(ctx: Context, id: String, peerId: String, active: Boolean) {
        val b = bridgeOrNull(ctx)
        if (b != null) {
            runCatching { b.setDirectStreamSession(id, peerId, active) }
        } else {
            scope.launch { awaitBridge(ctx)?.let { runCatching { it.setDirectStreamSession(id, peerId, active) } } }
        }
    }

    fun setWifiDirectLend(ctx: Context, id: String, lent: Boolean) {
        val b = bridgeOrNull(ctx)
        if (b != null) {
            runCatching { b.setWifiDirectLend(id, lent) }
        } else {
            scope.launch { awaitBridge(ctx)?.let { runCatching { it.setWifiDirectLend(id, lent) } } }
        }
    }

    fun notifyDevicesProviderChanged(ctx: Context) {
        val b = bridgeOrNull(ctx)
        if (b != null) {
            runCatching { b.notifyDevicesProviderChanged() }
        } else {
            scope.launch { awaitBridge(ctx)?.let { runCatching { it.notifyDevicesProviderChanged() } } }
        }
    }

    fun callPlugin(ctx: Context, targetPluginId: String, method: String, argsJson: String = "{}"): String? =
        runCatching { bridgeOrNull(ctx)?.callPlugin(targetPluginId, method, argsJson) }.getOrNull()

    suspend fun callPluginAsync(ctx: Context, targetPluginId: String, method: String, argsJson: String = "{}"): String? {
        val b = awaitBridge(ctx) ?: return null
        return runCatching { b.callPlugin(targetPluginId, method, argsJson) }.getOrNull()
    }

    fun openCoreRoute(ctx: Context, route: String) {
        val b = bridgeOrNull(ctx)
        if (b != null) {
            runCatching { b.openCoreRoute(route) }
            return
        }
        val launch = ctx.packageManager.getLaunchIntentForPackage(BesPluginContract.CORE_PACKAGE) ?: return
        launch.putExtra("page", route).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(launch) }
    }

    /**
     * One-time automatic migration of v3.x Core preferences into this plugin's own SharedPreferences.
     */
    fun importLegacyPrefsOnce(ctx: Context, id: String, onImport: (JSONObject) -> Unit) {
        val app = ctx.applicationContext
        val prefs = app.getSharedPreferences(MIGRATION_PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean("migrated_$id", false)) return
        scope.launch {
            val b = awaitBridge(app, id) ?: return@launch
            val raw = runCatching { b.exportLegacyPluginPrefs(id) }.getOrNull() ?: return@launch
            val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return@launch
            if (obj.length() > 0) {
                runCatching { onImport(obj) }
            }
            prefs.edit().putBoolean("migrated_$id", true).apply()
        }
    }
}
