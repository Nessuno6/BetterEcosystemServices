package com.deangelis.notificationsync

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log
import com.deangelis.bes.plugin.api.BesPluginContract
import com.deangelis.bes.plugin.api.IBesPluginService
import com.deangelis.bes.plugin.api.PeerVia
import com.deangelis.bes.plugin.api.PluginSearchEntry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Signature-verified Binder router between BES Core and all installed standalone plugin APKs.
 * Lazily binds each plugin's [IBesPluginService] on demand, delivers peer messages and lifecycle
 * events, forwards cross-plugin RPC calls, and collects live Home subtitles + Settings search entries.
 */
object PluginBus {
    private const val TAG = "PluginBus"
    private const val MAX_QUEUED_PER_PLUGIN = 64

    data class PluginSearchItem(
        val plugin: BesPluginContract.Plugin,
        val entry: PluginSearchEntry,
    )

    private class Binding(val plugin: BesPluginContract.Plugin) {
        @Volatile var service: IBesPluginService? = null
        @Volatile var connecting: Boolean = false
        val waiters = CopyOnWriteArrayList<CompletableDeferred<IBesPluginService?>>()
        val pendingActions = CopyOnWriteArrayList<(IBesPluginService) -> Unit>()
        var connection: ServiceConnection? = null
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val bindings = ConcurrentHashMap<BesPluginContract.Plugin, Binding>()
    private val dynamicRoutes = ConcurrentHashMap<String, BesPluginContract.Plugin>()

    @Volatile private var appContext: Context? = null

    private val _subtitles = MutableStateFlow<Map<BesPluginContract.Plugin, String>>(emptyMap())
    val subtitles: StateFlow<Map<BesPluginContract.Plugin, String>> = _subtitles.asStateFlow()

    private val _searchItems = MutableStateFlow<List<PluginSearchItem>>(emptyList())
    val searchItems: StateFlow<List<PluginSearchItem>> = _searchItems.asStateFlow()

    /** Pure routing table lookup (dynamic override → static contract map). Unit-tested on JVM. */
    fun routeMessageType(type: String): BesPluginContract.Plugin? =
        dynamicRoutes[type] ?: BesPluginContract.Plugin.ownerOfMessage(type)

    fun init(ctx: Context) {
        appContext = ctx.applicationContext
    }

    /** Refreshes subtitles and search entries from all installed, signature-verified plugins. */
    fun refreshMetadata(ctx: Context) {
        val app = ctx.applicationContext
        appContext = app
        PluginManager.refresh(app)
        val installed = PluginManager.plugins.value
        for ((plugin, st) in installed) {
            if (!st.installed || !st.signatureValid) {
                unbind(plugin)
                _subtitles.update { it - plugin }
                _searchItems.update { list -> list.filterNot { it.plugin == plugin } }
                continue
            }
            scope.launch {
                val svc = awaitService(app, plugin, timeoutMs = 3_000L) ?: return@launch
                pullMetadata(plugin, svc)
            }
        }
    }

    /** Dispatches an incoming peer message [jsonPayload] of type [type] to its owning plugin. */
    fun dispatchMessage(
        ctx: Context,
        type: String,
        senderId: String,
        senderName: String,
        via: PeerVia,
        jsonPayload: String,
    ) {
        val plugin = routeMessageType(type) ?: return
        enqueue(ctx.applicationContext, plugin) { svc ->
            svc.onCoreMessage(senderId, senderName, via.wire, jsonPayload)
        }
    }

    fun onPeerHello(ctx: Context, peerId: String, peerName: String, isPc: Boolean) {
        broadcastLifecycle(ctx) { svc -> svc.onPeerHello(peerId, peerName, isPc) }
    }

    fun onPeerRemoved(ctx: Context, peerId: String) {
        broadcastLifecycle(ctx) { svc -> svc.onPeerRemoved(peerId) }
    }

    fun onPeerEnabledChanged(ctx: Context, peerId: String, enabled: Boolean) {
        broadcastLifecycle(ctx) { svc -> svc.onPeerEnabledChanged(peerId, enabled) }
    }

    fun onCoreStarted(ctx: Context) {
        broadcastLifecycle(ctx) { svc -> svc.onCoreStarted() }
    }

    fun onCoreStopped(ctx: Context) {
        broadcastLifecycle(ctx) { svc -> svc.onCoreStopped() }
    }

    fun onUnpaired(ctx: Context) {
        broadcastLifecycle(ctx) { svc -> svc.onUnpaired() }
    }

    /**
     * Synchronous RPC call into an installed plugin's [IBesPluginService.handlePluginCall].
     * Safe to invoke from Binder/ContentProvider worker threads.
     */
    fun callPlugin(
        ctx: Context,
        targetPluginId: String,
        callerPackage: String,
        method: String,
        argsJson: String = "{}",
        timeoutMs: Long = 10_000L,
    ): String? {
        val app = ctx.applicationContext
        val plugin = BesPluginContract.Plugin.byId(targetPluginId) ?: return null
        if (!isInstalledAndTrusted(app, plugin)) return null
        val svc = runBlocking { awaitService(app, plugin, timeoutMs = timeoutMs.coerceAtMost(5_000L)) } ?: return null
        return runCatching {
            svc.handlePluginCall(callerPackage, method, argsJson)
        }.onFailure {
            Log.w(TAG, "callPlugin($targetPluginId, $method) failed: ${it.message}")
        }.getOrNull()
    }

    /** Fire-and-forget async RPC call into a plugin (used by broadcast proxies). */
    fun callPluginAsync(
        ctx: Context,
        targetPluginId: String,
        callerPackage: String,
        method: String,
        argsJson: String = "{}",
        onDone: (() -> Unit)? = null,
    ) {
        val app = ctx.applicationContext
        scope.launch {
            try {
                callPlugin(app, targetPluginId, callerPackage, method, argsJson)
            } finally {
                onDone?.invoke()
            }
        }
    }

    // ─── Internal Binder Lifecycle ────────────────────────────────────────────

    private fun broadcastLifecycle(ctx: Context, action: (IBesPluginService) -> Unit) {
        val app = ctx.applicationContext
        appContext = app
        if (PluginManager.plugins.value.isEmpty()) PluginManager.refresh(app)
        for ((plugin, st) in PluginManager.plugins.value) {
            if (!st.installed || !st.signatureValid) continue
            enqueue(app, plugin, action)
        }
    }

    private fun enqueue(ctx: Context, plugin: BesPluginContract.Plugin, action: (IBesPluginService) -> Unit) {
        if (!isInstalledAndTrusted(ctx, plugin)) return
        val binding = bindings.computeIfAbsent(plugin) { Binding(it) }
        val live = binding.service?.takeIf { it.asBinder().isBinderAlive }
        if (live != null) {
            scope.launch { runCatching { action(live) }.onFailure { Log.w(TAG, "${plugin.id} call failed: ${it.message}") } }
            return
        }
        while (binding.pendingActions.size >= MAX_QUEUED_PER_PLUGIN) {
            binding.pendingActions.removeAt(0)
        }
        binding.pendingActions.add(action)
        ensureBound(ctx, binding)
    }

    private suspend fun awaitService(
        ctx: Context,
        plugin: BesPluginContract.Plugin,
        timeoutMs: Long,
    ): IBesPluginService? {
        if (!isInstalledAndTrusted(ctx, plugin)) return null
        val binding = bindings.computeIfAbsent(plugin) { Binding(it) }
        binding.service?.takeIf { it.asBinder().isBinderAlive }?.let { return it }
        val deferred = CompletableDeferred<IBesPluginService?>()
        binding.waiters.add(deferred)
        ensureBound(ctx, binding)
        binding.service?.takeIf { it.asBinder().isBinderAlive }?.let {
            binding.waiters.remove(deferred)
            return it
        }
        return withTimeoutOrNull(timeoutMs) { deferred.await() }
    }

    private fun ensureBound(ctx: Context, binding: Binding) {
        if (binding.service?.asBinder()?.isBinderAlive == true) return
        if (binding.connecting) return
        synchronized(binding) {
            if (binding.service?.asBinder()?.isBinderAlive == true || binding.connecting) return
            binding.connecting = true
        }
        val app = ctx.applicationContext
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                val svc = IBesPluginService.Stub.asInterface(binder)
                binding.service = svc
                binding.connecting = false
                val waiters = binding.waiters.toList()
                binding.waiters.clear()
                waiters.forEach { it.complete(svc) }
                val queued = binding.pendingActions.toList()
                binding.pendingActions.clear()
                scope.launch {
                    pullMetadata(binding.plugin, svc)
                    queued.forEach { act ->
                        runCatching { act(svc) }.onFailure {
                            Log.w(TAG, "${binding.plugin.id} queued action failed: ${it.message}")
                        }
                    }
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                binding.service = null
                binding.connecting = false
                val waiters = binding.waiters.toList()
                binding.waiters.clear()
                waiters.forEach { it.complete(null) }
            }

            override fun onBindingDied(name: ComponentName?) {
                onServiceDisconnected(name)
            }
        }
        binding.connection = conn
        val intent = Intent(BesPluginContract.ACTION_PLUGIN_SERVICE).setPackage(binding.plugin.packageName)
        val ok = runCatching { app.bindService(intent, conn, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
        if (!ok) {
            binding.connecting = false
            binding.connection = null
            val waiters = binding.waiters.toList()
            binding.waiters.clear()
            waiters.forEach { it.complete(null) }
            binding.pendingActions.clear()
        }
    }

    private fun unbind(plugin: BesPluginContract.Plugin) {
        val binding = bindings.remove(plugin) ?: return
        binding.service = null
        binding.connecting = false
        binding.pendingActions.clear()
        binding.waiters.forEach { it.complete(null) }
        binding.waiters.clear()
        val app = appContext
        binding.connection?.let { conn ->
            if (app != null) runCatching { app.unbindService(conn) }
        }
        binding.connection = null
    }

    private fun pullMetadata(plugin: BesPluginContract.Plugin, svc: IBesPluginService) {
        runCatching {
            val handled = svc.handledMessageTypes.orEmpty()
            for (t in handled) {
                if (t.isNotBlank()) dynamicRoutes[t] = plugin
            }
            val sub = svc.homeSubtitle.orEmpty().ifBlank { svc.statusSummary.orEmpty() }
            if (sub.isNotBlank()) {
                _subtitles.update { it + (plugin to sub) }
            }
            val entries = PluginSearchEntry.listFromJson(svc.searchEntriesJson)
            _searchItems.update { list ->
                list.filterNot { it.plugin == plugin } + entries.map { PluginSearchItem(plugin, it) }
            }
        }.onFailure {
            Log.w(TAG, "pullMetadata(${plugin.id}) failed: ${it.message}")
        }
    }

    private fun isInstalledAndTrusted(ctx: Context, plugin: BesPluginContract.Plugin): Boolean {
        val cached = PluginManager.plugins.value[plugin]
        if (cached != null) return cached.installed && cached.signatureValid
        return BesPluginContract.hasMatchingSignature(ctx, plugin.packageName)
    }
}
