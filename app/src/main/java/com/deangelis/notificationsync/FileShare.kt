package com.deangelis.notificationsync

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/**
 * Storage sharing between paired devices: browse another device's shared storage and move files
 * either way. Works only over a local link (same Wi-Fi or Wi-Fi Direct) — bulk file transfer would
 * blow the internet relay's quota.
 *
 * Signalling rides the normal encrypted messages, like screen sharing:
 *  - fileReq  (browser → host): please let me browse your storage.
 *  - fileOffer{filePort} (host → browser): a server is listening, connect to it.
 *  - fileDeny{why} (host → browser): declined (sharing off, or no "All files access").
 *  - fileEnd (either way): the session is over.
 * The files themselves then travel over their own connection ([FileStream]).
 */
object FileShare {
    private const val TAG = "FileShare"
    private const val ACCEPT_TIMEOUT_MS = 30_000

    data class Session(val peer: String, val peerName: String, val client: FileClient)

    /** The browsing session open on this device (we're the browser). */
    private val _session = MutableStateFlow<Session?>(null)
    val session: StateFlow<Session?> = _session

    /** Id of the device we asked and are waiting on, for the UI spinner. */
    private val _waiting = MutableStateFlow<String?>(null)
    val waiting: StateFlow<String?> = _waiting

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val io = Executors.newCachedThreadPool()
    @Volatile private var server: ServerSocket? = null
    private val pendingOffers = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.CompletableFuture<Int>>()

    fun canReach(peer: String) = SyncEngine.localAddresses(peer).isNotEmpty()

    /**
     * Synchronously opens a [FileClient] to [peer] for background/DocumentsProvider callers (e.g. Wayfinder).
     * Reuses the active session if already open to [peer], otherwise negotiates a fresh encrypted stream.
     */
    fun openBlocking(peer: String, peerName: String, timeoutMs: Long = 8_000L): FileClient? {
        _session.value?.takeIf { it.peer == peer }?.let { return it.client }
        val crypto = SyncEngine.cryptoOrNull() ?: return null
        val future = java.util.concurrent.CompletableFuture<Int>()
        pendingOffers[peer] = future
        SyncEngine.sendTo(peer, JSONObject().put("t", "fileReq"))
        val port = runCatching { future.get(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrNull()
        pendingOffers.remove(peer, future)
        if (port == null || port <= 0) return null
        for (a in SyncEngine.localAddresses(peer)) {
            val socket = runCatching { Socket().apply { connect(InetSocketAddress(a, port), 5000) } }.getOrNull()
            if (socket != null) {
                val client = FileClient(FileStream(socket, crypto))
                _session.value = Session(peer, peerName, client)
                return client
            }
        }
        return null
    }

    // ------------------------------------------------------------------ browsing another device

    /** Ask [peer] to let us browse its storage. */
    fun browse(peer: String, peerName: String) {
        _error.value = null
        _waiting.value = peer
        SyncEngine.sendTo(peer, JSONObject().put("t", "fileReq"))
    }

    fun cancelWaiting() {
        _waiting.value = null
    }

    fun closeSession(tellPeer: Boolean = true) {
        val s = _session.value ?: return
        _session.value = null
        runCatching { s.client.close() }
        if (tellPeer) SyncEngine.sendTo(s.peer, JSONObject().put("t", "fileEnd"))
    }

    fun clearError() { _error.value = null }

    private fun connect(ctx: Context, peer: String, name: String, port: Int) = io.execute {
        val crypto = SyncEngine.cryptoOrNull() ?: run { _error.value = "Not paired"; return@execute }
        val addresses = SyncEngine.localAddresses(peer)
        var socket: Socket? = null
        for (a in addresses) {
            socket = runCatching { Socket().apply { connect(InetSocketAddress(a, port), 5000) } }.getOrNull()
            if (socket != null) break
        }
        if (socket == null) { _error.value = "Couldn't connect to $name"; return@execute }
        _session.value = Session(peer, name, FileClient(FileStream(socket, crypto)))
    }

    // ------------------------------------------------------------------ serving our storage (host)

    private fun startServer(ctx: Context, peer: String): Int? {
        val crypto = SyncEngine.cryptoOrNull() ?: return null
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

    // ------------------------------------------------------------------ messages

    fun onMessage(ctx: Context, from: String, name: String, msg: JSONObject) {
        when (msg.optString("t")) {
            "fileReq" -> {
                val why = when {
                    !SyncPrefs.storageShare(ctx) -> "Storage sharing is off on ${SyncPrefs.deviceName(ctx)}"
                    !FileServer.available() -> "${SyncPrefs.deviceName(ctx)} needs All files access turned on"
                    else -> null
                }
                if (why != null) { SyncEngine.sendTo(from, JSONObject().put("t", "fileDeny").put("why", why)); return }
                val port = startServer(ctx, from)
                if (port == null) SyncEngine.sendTo(from, JSONObject().put("t", "fileDeny").put("why", "Couldn't start"))
                else SyncEngine.sendTo(from, JSONObject().put("t", "fileOffer").put("filePort", port))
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
