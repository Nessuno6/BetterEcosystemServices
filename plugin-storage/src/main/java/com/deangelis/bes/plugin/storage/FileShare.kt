package com.deangelis.bes.plugin.storage

import android.content.Context
import android.util.Log
import com.deangelis.bes.plugin.api.BesCoreClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object FileShare {
    private const val TAG = "FileShare"
    private const val ACCEPT_TIMEOUT_MS = 30_000

    data class Session(val peer: String, val peerName: String, val client: FileClient)

    private val _session = MutableStateFlow<Session?>(null)
    val session: StateFlow<Session?> = _session

    private val _waiting = MutableStateFlow<String?>(null)
    val waiting: StateFlow<String?> = _waiting

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val io = Executors.newCachedThreadPool()
    @Volatile private var server: ServerSocket? = null
    private val pendingOffers = ConcurrentHashMap<String, CompletableFuture<Int>>()

    fun canReach(ctx: Context, peer: String): Boolean =
        BesCoreClient.peerAddresses(ctx, peer).isNotEmpty() ||
            BesCoreClient.state.value.peers[peer]?.isLocalLink == true

    fun openBlocking(ctx: Context, peer: String, peerName: String, timeoutMs: Long = 8_000L): FileClient? {
        val app = ctx.applicationContext
        _session.value?.takeIf { it.peer == peer }?.let { return it.client }
        runBlocking { BesCoreClient.awaitBridge(app) }
        val crypto = BesCoreClient.cryptoOrNull(app) ?: return null
        val future = CompletableFuture<Int>()
        pendingOffers[peer] = future
        BesCoreClient.sendTo(app, peer, JSONObject().put("t", "fileReq"))
        val port = runCatching { future.get(timeoutMs, TimeUnit.MILLISECONDS) }.getOrNull()
        pendingOffers.remove(peer, future)
        if (port == null || port <= 0) return null
        for (a in BesCoreClient.peerAddresses(app, peer)) {
            val socket = runCatching { Socket().apply { connect(InetSocketAddress(a, port), 5000) } }.getOrNull()
            if (socket != null) {
                val client = FileClient(FileStream(socket, crypto))
                _session.value = Session(peer, peerName, client)
                return client
            }
        }
        return null
    }

    fun browse(ctx: Context, peer: String, peerName: String) {
        _error.value = null
        _waiting.value = peer
        BesCoreClient.sendTo(ctx, peer, JSONObject().put("t", "fileReq"))
    }

    fun cancelWaiting() {
        _waiting.value = null
    }

    fun closeSession(ctx: Context? = null, tellPeer: Boolean = true) {
        val s = _session.value ?: return
        _session.value = null
        runCatching { s.client.close() }
        if (tellPeer && ctx != null) BesCoreClient.sendTo(ctx, s.peer, JSONObject().put("t", "fileEnd"))
    }

    fun clearError() {
        _error.value = null
    }

    private fun connect(ctx: Context, peer: String, name: String, port: Int) = io.execute {
        val crypto = BesCoreClient.cryptoOrNull(ctx) ?: run { _error.value = "Not paired"; return@execute }
        val addresses = BesCoreClient.peerAddresses(ctx, peer)
        var socket: Socket? = null
        for (a in addresses) {
            socket = runCatching { Socket().apply { connect(InetSocketAddress(a, port), 5000) } }.getOrNull()
            if (socket != null) break
        }
        if (socket == null) { _error.value = "Couldn't connect to $name"; return@execute }
        _session.value = Session(peer, name, FileClient(FileStream(socket, crypto)))
    }

    private fun startServer(ctx: Context): Int? {
        val crypto = BesCoreClient.cryptoOrNull(ctx) ?: return null
        runCatching { server?.close() }
        val ss = ServerSocket(0)
        server = ss
        ss.soTimeout = ACCEPT_TIMEOUT_MS
        io.execute {
            val socket = try { ss.accept() } catch (e: Exception) { Log.w(TAG, "no browser connected", e); return@execute }
            runCatching { ss.close() }
            runCatching { FileServer.handle(ctx, socket, crypto) }.onFailure { Log.w(TAG, "serve failed", it) }
        }
        return ss.localPort
    }

    fun onMessage(ctx: Context, from: String, name: String, msg: JSONObject) {
        StoragePrefs.migrateFromCoreIfNeeded(ctx)
        when (msg.optString("t")) {
            "fileReq" -> {
                val myName = BesCoreClient.deviceName(ctx)
                val why = when {
                    !StoragePrefs.share(ctx) -> "Storage sharing is off on $myName"
                    !FileServer.available() -> "$myName needs All files access turned on"
                    else -> null
                }
                if (why != null) { BesCoreClient.sendTo(ctx, from, JSONObject().put("t", "fileDeny").put("why", why)); return }
                val port = startServer(ctx)
                if (port == null) BesCoreClient.sendTo(ctx, from, JSONObject().put("t", "fileDeny").put("why", "Couldn't start"))
                else BesCoreClient.sendTo(ctx, from, JSONObject().put("t", "fileOffer").put("filePort", port))
            }
            "fileOffer" -> {
                val port = msg.optInt("filePort")
                val waiter = pendingOffers.remove(from)
                if (waiter != null) {
                    waiter.complete(port)
                } else if (_waiting.value == from) {
                    _waiting.value = null
                    connect(ctx, from, name, port)
                }
            }
            "fileDeny" -> {
                val waiter = pendingOffers.remove(from)
                if (waiter != null) {
                    waiter.complete(-1)
                } else if (_waiting.value == from) {
                    _waiting.value = null
                    _error.value = msg.optString("why", "$name didn't allow it")
                }
            }
            "fileEnd" -> closeSession(tellPeer = false)
        }
    }
}
