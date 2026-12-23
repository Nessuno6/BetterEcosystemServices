package com.deangelis.notificationsync

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.deangelis.bes.plugin.api.BesPluginContract
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Pure-Kotlin wire codec and merge rules for the Connected devices plugin.
 * Shared between BES's SyncEngine protocol ("devices" / "devicesReq") and BesDevicesProvider.
 */
object ConnectedDevicesProtocol {
    const val PROTOCOL_VERSION = 1
    const val MAX_SNAPSHOT_AGE_MS = 30 * 60_000L
    /** Keep BentoBar's rich peripheral push (Watch, Buds case, HID) alive across 15-minute widget ticks. */
    const val PUSH_TTL_MS = 25 * 60_000L
    /** Within this window, prefer pushed percentages over native BT readings; beyond it, refresh BT % from native while keeping rich metadata. */
    const val PUSH_FRESH_PCT_MS = 2 * 60_000L

    enum class Kind(val wire: String) {
        Phone("phone"),
        Tablet("tablet"),
        Pc("pc"),
        Earbuds("earbuds"),
        Headphones("headphones"),
        Case("case"),
        Watch("watch"),
        Mouse("mouse"),
        Keyboard("keyboard"),
        Stylus("stylus"),
        Controller("controller"),
        Other("other");

        companion object {
            fun fromWire(value: String?): Kind =
                entries.firstOrNull { it.wire.equals(value, ignoreCase = true) } ?: Other
        }
    }

    data class Entry(
        val kind: Kind,
        val name: String,
        val percent: Int,
        val charging: Boolean = false,
        val speed: Int = 0,
        val ears: Pair<Int, Int>? = null,
        val chargingEars: Pair<Boolean, Boolean>? = null,
        val casePercent: Int? = null,
        val caseCharging: Boolean = false,
    )

    data class Snapshot(
        val peerId: String,
        val peerName: String,
        val self: Entry?,
        val peripherals: List<Entry>,
        val updatedAt: Long,
    )

    fun encodeEntry(e: Entry): JSONObject = JSONObject().apply {
        put("kind", e.kind.wire)
        put("name", e.name)
        put("pct", e.percent.coerceIn(0, 100))
        if (e.charging) put("chg", true)
        if (e.speed > 0) put("spd", e.speed.coerceIn(0, 2))
        e.ears?.let { (l, r) ->
            put("ears", JSONArray().put(l).put(r))
        }
        e.chargingEars?.let { (lc, rc) ->
            if (lc || rc) put("cears", JSONArray().put(lc).put(rc))
        }
        e.casePercent?.takeIf { it in 0..100 }?.let { cp ->
            put("casePct", cp)
            if (e.caseCharging) put("caseChg", true)
        }
    }

    fun decodeEntry(obj: JSONObject?): Entry? {
        if (obj == null) return null
        val name = obj.optString("name").trim()
        val pct = obj.optInt("pct", -1)
        if (name.isEmpty() || pct !in 0..100) return null
        val kind = Kind.fromWire(obj.optString("kind"))
        val charging = obj.optBoolean("chg", false)
        val speed = obj.optInt("spd", 0).coerceIn(0, 2)
        val earsArr = obj.optJSONArray("ears")
        val ears = if (earsArr != null && earsArr.length() >= 2) {
            val l = earsArr.optInt(0, -1)
            val r = earsArr.optInt(1, -1)
            if (l in 0..100 || r in 0..100) l to r else null
        } else null
        val cearsArr = obj.optJSONArray("cears")
        val cears = if (cearsArr != null && cearsArr.length() >= 2) {
            cearsArr.optBoolean(0, false) to cearsArr.optBoolean(1, false)
        } else null
        val casePct = if (obj.has("casePct")) obj.optInt("casePct", -1).takeIf { it in 0..100 } else null
        val caseChg = obj.optBoolean("caseChg", false)
        return Entry(
            kind = kind,
            name = name,
            percent = pct,
            charging = charging,
            speed = speed,
            ears = ears,
            chargingEars = cears,
            casePercent = casePct,
            caseCharging = caseChg,
        )
    }

    fun encodeMessage(self: Entry?, peripherals: List<Entry>): JSONObject = JSONObject().apply {
        put("t", "devices")
        put("v", PROTOCOL_VERSION)
        if (self != null) put("self", encodeEntry(self))
        put("peripherals", JSONArray().apply { peripherals.forEach { put(encodeEntry(it)) } })
    }

    fun decodeMessage(peerId: String, peerName: String, msg: JSONObject, now: Long): Snapshot? {
        val self = decodeEntry(msg.optJSONObject("self"))
        val arr = msg.optJSONArray("peripherals")
        val peripherals = buildList {
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    decodeEntry(arr.optJSONObject(i))?.let(::add)
                }
            }
        }
        if (self == null && peripherals.isEmpty()) return null
        val resolvedName = peerName.ifBlank { self?.name ?: "Device" }
        return Snapshot(
            peerId = peerId,
            peerName = resolvedName,
            self = self,
            peripherals = peripherals,
            updatedAt = now,
        )
    }

    fun encodeBridgePush(self: Entry?, peripherals: List<Entry>): String =
        encodeMessage(self, peripherals).toString()

    fun decodeBridgePush(json: String): Pair<Entry?, List<Entry>>? {
        val obj = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val self = decodeEntry(obj.optJSONObject("self"))
        val arr = obj.optJSONArray("peripherals")
        val peripherals = buildList {
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    decodeEntry(arr.optJSONObject(i))?.let(::add)
                }
            }
        }
        if (self == null && peripherals.isEmpty()) return null
        return self to peripherals
    }

    /**
     * Merges native Android BT readings with richer readings pushed by BentoBar (which can see
     * Samsung Buds L/R/case, Galaxy Watch via Shizuku/root, and HID input devices).
     * When [pushedIsRecent] is false (pushed >2 min ago, e.g. between 15-min phone widget refreshes),
     * live native BT percentages refresh matching pushed entries while keeping Watch, case, and earbud metadata.
     */
    fun mergePeripherals(
        native: List<Entry>,
        pushed: List<Entry>,
        pushedIsRecent: Boolean = true,
    ): List<Entry> {
        if (pushed.isEmpty()) return native.distinctBy { norm(it.name) }
        val nativeByName = native.associateBy { norm(it.name) }
        val seenDevices = mutableSetOf<String>()
        val seenCases = mutableSetOf<String>()
        val out = mutableListOf<Entry>()
        for (p in pushed) {
            val key = norm(p.name)
            if (p.kind == Kind.Case) {
                if (!seenCases.add(key)) continue
                // If a live native/pushed earbud with the same name exists, attach the case there instead of duplicating.
                val existingIdx = out.indexOfFirst { it.kind != Kind.Case && norm(it.name) == key }
                if (existingIdx >= 0) {
                    val existing = out[existingIdx]
                    if (existing.casePercent == null) {
                        out[existingIdx] = existing.copy(
                            casePercent = p.casePercent ?: p.percent,
                            caseCharging = p.caseCharging || p.charging,
                        )
                    }
                    continue
                }
                val liveNative = nativeByName[key]
                if (liveNative != null && seenDevices.add(key)) {
                    out += liveNative.copy(
                        kind = Kind.Earbuds,
                        casePercent = p.casePercent ?: p.percent,
                        caseCharging = p.caseCharging || p.charging,
                    )
                    continue
                }
                out += p
            } else {
                if (!seenDevices.add(key)) continue
                val liveNative = nativeByName[key]
                val merged = if (!pushedIsRecent && liveNative != null) {
                    p.copy(percent = liveNative.percent)
                } else {
                    p
                }
                if (merged.casePercent != null) seenCases.add(key)
                out += merged
            }
        }
        for (n in native) {
            val key = norm(n.name)
            if (seenDevices.add(key)) out += n
        }
        return out
    }

    fun isFresh(updatedAt: Long, now: Long, maxAgeMs: Long = MAX_SNAPSHOT_AGE_MS): Boolean =
        updatedAt > 0L && now - updatedAt <= maxAgeMs

    private fun norm(name: String): String = name.trim().lowercase(Locale.ROOT)
}

/**
 * Runtime manager for the Connected devices plugin: tracks this device's battery + accessories,
 * merges optional rich pushes from BentoBar, exchanges encrypted snapshots with paired devices
 * over [SyncEngine], and notifies [BesDevicesProvider] observers immediately on change.
 */
object ConnectedDevices {
    private const val TAG = "ConnectedDevices"
    const val ACTION_REQUEST_PUSH = "com.deangelis.betterecosystemservices.action.DEVICES_REFRESH_REQUEST"
    private const val BENTOBAR_PACKAGE = "com.meridian11.books.bentobar"
    private const val MIN_BROADCAST_GAP_MS = 3_000L
    private const val RESEND_IDENTICAL_AFTER_MS = 120_000L
    private const val MIN_REQUEST_GAP_MS = 4_000L
    private const val MIN_COMPANION_PING_GAP_MS = 10_000L
    private const val FORCE_COMPANION_PING_GAP_MS = 3_000L
    private const val BATTERY_COMPANION_PING_AGE_MS = 3 * 60_000L

    private val worker = Executors.newSingleThreadExecutor()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var app: Context? = null
    @Volatile private var started = false
    @Volatile private var receiver: BroadcastReceiver? = null
    @Volatile private var statusJob: Job? = null
    @Volatile private var pluginJob: Job? = null

    @Volatile private var pushedSelf: ConnectedDevicesProtocol.Entry? = null
    @Volatile private var pushedPeripherals: List<ConnectedDevicesProtocol.Entry> = emptyList()
    @Volatile private var pushedAt: Long = 0L

    @Volatile private var lastSentJson: String? = null
    @Volatile private var lastSentAt: Long = 0L
    @Volatile private var lastReqAt: Long = 0L
    @Volatile private var lastCompanionPingAt: Long = 0L

    private val _local = MutableStateFlow<ConnectedDevicesProtocol.Snapshot?>(null)
    val local: StateFlow<ConnectedDevicesProtocol.Snapshot?> = _local.asStateFlow()

    private val _remote = MutableStateFlow<Map<String, ConnectedDevicesProtocol.Snapshot>>(emptyMap())
    val remote: StateFlow<Map<String, ConnectedDevicesProtocol.Snapshot>> = _remote.asStateFlow()

    val hasRecentExternalPush: Boolean
        get() = pushedAt > 0L && System.currentTimeMillis() - pushedAt <= ConnectedDevicesProtocol.PUSH_TTL_MS

    @Synchronized
    fun start(context: Context) {
        val ctx = context.applicationContext
        app = ctx
        if (started) {
            worker.execute { refreshLocal(ctx, broadcast = false) }
            return
        }
        started = true
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                val action = intent.action
                worker.execute {
                    val isBt = action == BluetoothDevice.ACTION_ACL_CONNECTED ||
                        action == BluetoothDevice.ACTION_ACL_DISCONNECTED ||
                        action == BluetoothAdapter.ACTION_STATE_CHANGED
                    if (isBt) {
                        pingCompanionApp(ctx, force = false)
                    } else if (action == Intent.ACTION_BATTERY_CHANGED) {
                        val now = System.currentTimeMillis()
                        if (pushedAt == 0L || now - pushedAt >= BATTERY_COMPANION_PING_AGE_MS) {
                            pingCompanionApp(ctx, force = false)
                        }
                    } else if (action == Intent.ACTION_POWER_CONNECTED || action == Intent.ACTION_POWER_DISCONNECTED) {
                        IntelligenceSync.onLocalPowerChanged(ctx, charging = action == Intent.ACTION_POWER_CONNECTED)
                    }
                    refreshLocal(ctx, broadcast = true)
                }
            }
        }
        receiver = r
        runCatching {
            ContextCompat.registerReceiver(ctx, r, filter, ContextCompat.RECEIVER_EXPORTED)
        }.onFailure { Log.w(TAG, "registerReceiver failed", it) }

        statusJob?.cancel()
        statusJob = scope.launch {
            var prevRunning = false
            var prevPaused = false
            var prevLinks = emptyMap<String, SyncEngine.Via>()
            SyncEngine.status.collect { st ->
                val vias = SyncEngine.peers.value.keys.associateWith { st.via(it) }
                if (st.running != prevRunning || st.paused != prevPaused || vias != prevLinks) {
                    prevRunning = st.running
                    prevPaused = st.paused
                    prevLinks = vias
                    BesDevicesProvider.notifyChanged(ctx)
                }
            }
        }
        pluginJob?.cancel()
        pluginJob = scope.launch {
            PluginManager.plugins.collect {
                BesDevicesProvider.notifyChanged(ctx)
            }
        }
        worker.execute { refreshLocal(ctx, broadcast = true) }
    }

    @Synchronized
    fun stop() {
        val ctx = app
        receiver?.let { r ->
            if (ctx != null) runCatching { ctx.unregisterReceiver(r) }
        }
        receiver = null
        statusJob?.cancel()
        statusJob = null
        pluginJob?.cancel()
        pluginJob = null
        started = false
        lastSentJson = null
        lastSentAt = 0L
        if (ctx != null) BesDevicesProvider.notifyChanged(ctx)
    }

    fun isPluginInstalled(ctx: Context): Boolean {
        if (PluginManager.plugins.value.isEmpty()) PluginManager.refresh(ctx)
        return PluginManager.plugins.value[BesPluginContract.Plugin.ConnectedDevices]?.installed == true
    }

    fun hasBluetoothPermission(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    /** Called by SyncEngine when a peer greets us ("hello"). */
    fun onPeerHello(peerId: String) {
        val ctx = app ?: return
        worker.execute {
            if (!isPluginInstalled(ctx)) return@execute
            pingCompanionApp(ctx, force = false)
            refreshLocal(ctx, broadcast = false)
            if (SyncPrefs.connectedDevicesShare(ctx)) {
                sendSnapshot(ctx, to = peerId, force = true)
            }
            SyncEngine.sendTo(peerId, JSONObject().put("t", "devicesReq").put("v", ConnectedDevicesProtocol.PROTOCOL_VERSION))
        }
    }

    /** Handles incoming "devices" and "devicesReq" messages from SyncEngine. */
    fun onMessage(senderId: String, senderName: String, msg: JSONObject) {
        val ctx = app ?: return
        when (msg.optString("t")) {
            "devices" -> {
                if (!isPluginInstalled(ctx)) return
                val snap = ConnectedDevicesProtocol.decodeMessage(
                    peerId = senderId,
                    peerName = senderName,
                    msg = msg,
                    now = System.currentTimeMillis(),
                ) ?: return
                _remote.update { it + (senderId to snap) }
                BesDevicesProvider.notifyChanged(ctx)
            }
            "devicesReq" -> {
                worker.execute {
                    if (!isPluginInstalled(ctx) || !SyncPrefs.connectedDevicesShare(ctx)) return@execute
                    pingCompanionApp(ctx, force = true)
                    refreshLocal(ctx, broadcast = false)
                    sendSnapshot(ctx, to = senderId, force = true)
                }
            }
        }
    }

    /** Called when BentoBar (or another local bridge client) pushes its richer local reading. */
    fun onExternalPush(ctx: Context, payloadJson: String): Boolean {
        val appCtx = ctx.applicationContext
        start(appCtx)
        if (!isPluginInstalled(appCtx)) return false
        val decoded = ConnectedDevicesProtocol.decodeBridgePush(payloadJson) ?: return false
        pushedSelf = decoded.first
        pushedPeripherals = decoded.second
        pushedAt = System.currentTimeMillis()
        worker.execute {
            refreshLocal(appCtx, broadcast = true)
        }
        return true
    }

    /** Refreshes local readings, pushes to all paired peers, and asks peers for fresh snapshots. */
    fun requestAll(ctx: Context, force: Boolean = false) {
        val appCtx = ctx.applicationContext
        start(appCtx)
        if (SyncPrefs.secret(appCtx) != null && !SyncPrefs.paused(appCtx)) {
            SyncEngine.start(appCtx)
            SyncEngine.wake()
        }
        worker.execute {
            if (!isPluginInstalled(appCtx)) return@execute
            if (force) pingCompanionApp(appCtx, force = true)
            refreshLocal(appCtx, broadcast = false)
            val now = System.currentTimeMillis()
            if (SyncPrefs.connectedDevicesShare(appCtx)) {
                sendSnapshot(appCtx, to = null, force = force)
            }
            if (force || now - lastReqAt >= MIN_REQUEST_GAP_MS) {
                lastReqAt = now
                SyncEngine.send(JSONObject().put("t", "devicesReq").put("v", ConnectedDevicesProtocol.PROTOCOL_VERSION))
            }
        }
    }

    fun onSharingChanged(ctx: Context, enabled: Boolean) {
        val appCtx = ctx.applicationContext
        if (enabled) {
            worker.execute {
                refreshLocal(appCtx, broadcast = false)
                sendSnapshot(appCtx, to = null, force = true)
            }
        }
        BesDevicesProvider.notifyChanged(appCtx)
    }

    fun forgetPeer(peerId: String) {
        _remote.update { it - peerId }
        app?.let(BesDevicesProvider::notifyChanged)
    }

    fun clearRemote() {
        _remote.value = emptyMap()
        app?.let(BesDevicesProvider::notifyChanged)
    }

    /** Current remote snapshots, excluding stale ones when their peer is offline. */
    fun activeRemoteSnapshots(now: Long = System.currentTimeMillis()): List<ConnectedDevicesProtocol.Snapshot> {
        val status = SyncEngine.status.value
        val peers = SyncEngine.peers.value
        return _remote.value.values
            .filter { snap ->
                val peer = peers[snap.peerId]
                val enabled = peer?.enabled ?: true
                val online = status.via(snap.peerId) != SyncEngine.Via.Offline
                enabled && (online || ConnectedDevicesProtocol.isFresh(snap.updatedAt, now))
            }
            .sortedBy { it.peerName.lowercase(Locale.ROOT) }
    }

    private fun refreshLocal(ctx: Context, broadcast: Boolean) {
        val now = System.currentTimeMillis()
        val nativeSelf = readLocalSelf(ctx)
        val nativePeripherals = readNativePeripherals(ctx)
        val pushedAge = if (pushedAt > 0L) now - pushedAt else Long.MAX_VALUE
        val usePushed = pushedAge in 0L..ConnectedDevicesProtocol.PUSH_TTL_MS
        val pushedIsRecent = pushedAge in 0L..ConnectedDevicesProtocol.PUSH_FRESH_PCT_MS
        val self = if (usePushed && pushedSelf != null) {
            val ps = pushedSelf!!
            ps.copy(
                name = SyncPrefs.deviceName(ctx).ifBlank { ps.name },
                percent = nativeSelf?.percent ?: ps.percent,
                charging = nativeSelf?.charging ?: ps.charging,
                speed = maxOf(nativeSelf?.speed ?: 0, ps.speed),
            )
        } else {
            nativeSelf
        }
        val peripherals = if (usePushed) {
            ConnectedDevicesProtocol.mergePeripherals(nativePeripherals, pushedPeripherals, pushedIsRecent = pushedIsRecent)
        } else {
            nativePeripherals
        }
        _local.value = ConnectedDevicesProtocol.Snapshot(
            peerId = SyncPrefs.deviceId(ctx),
            peerName = SyncPrefs.deviceName(ctx),
            self = self,
            peripherals = peripherals,
            updatedAt = now,
        )
        if (broadcast && isPluginInstalled(ctx) && SyncPrefs.connectedDevicesShare(ctx)) {
            sendSnapshot(ctx, to = null, force = false)
        }
    }

    /** Wakes companion apps (such as BentoBar on widget-only phones) to push fresh Watch/Buds/case levels. */
    private fun pingCompanionApp(ctx: Context, force: Boolean) {
        if (!isPluginInstalled(ctx) || !SyncPrefs.connectedDevicesShare(ctx)) return
        val now = System.currentTimeMillis()
        val gap = if (force) FORCE_COMPANION_PING_GAP_MS else MIN_COMPANION_PING_GAP_MS
        if (now - lastCompanionPingAt < gap) return
        lastCompanionPingAt = now
        runCatching {
            ctx.sendBroadcast(Intent(ACTION_REQUEST_PUSH).setPackage(BENTOBAR_PACKAGE))
        }
    }

    private fun sendSnapshot(ctx: Context, to: String?, force: Boolean) {
        if (!SyncEngine.status.value.running || SyncEngine.status.value.paused) return
        val snap = _local.value ?: return
        val msg = ConnectedDevicesProtocol.encodeMessage(snap.self, snap.peripherals)
        val serialized = msg.toString()
        val now = System.currentTimeMillis()
        if (to == null && !force) {
            if (serialized == lastSentJson && now - lastSentAt < RESEND_IDENTICAL_AFTER_MS) return
            if (now - lastSentAt < MIN_BROADCAST_GAP_MS) return
        }
        if (to == null) {
            lastSentJson = serialized
            lastSentAt = now
            SyncEngine.send(msg)
        } else {
            SyncEngine.sendTo(to, msg)
        }
    }

    private fun readLocalSelf(ctx: Context): ConnectedDevicesProtocol.Entry? {
        val intent = runCatching {
            ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return null
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        if (level < 0) return null
        val pct = (level * 100 / scale).coerceIn(0, 100)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            (status == BatteryManager.BATTERY_STATUS_FULL && plugged != 0)
        val speed = if (charging) chargingSpeed(intent) else 0
        val kind = if (ctx.resources.configuration.smallestScreenWidthDp >= 600) {
            ConnectedDevicesProtocol.Kind.Tablet
        } else {
            ConnectedDevicesProtocol.Kind.Phone
        }
        return ConnectedDevicesProtocol.Entry(
            kind = kind,
            name = SyncPrefs.deviceName(ctx),
            percent = pct,
            charging = charging,
            speed = speed,
        )
    }

    private fun chargingSpeed(intent: Intent): Int {
        // Android's hidden extras report max charging current (uA) and voltage (uV).
        val ua = intent.getIntExtra("max_charging_current", 0).toLong()
        val uv = intent.getIntExtra("max_charging_voltage", 0).toLong()
        if (ua > 0 && uv > 0) {
            val mw = (ua * uv) / 1_000_000_000L
            return when {
                mw >= 22_000L -> 2
                mw >= 14_000L -> 1
                else -> 0
            }
        }
        return 0
    }

    @SuppressLint("MissingPermission")
    private fun readNativePeripherals(ctx: Context): List<ConnectedDevicesProtocol.Entry> {
        if (!hasBluetoothPermission(ctx)) return emptyList()
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
        if (!adapter.isEnabled) return emptyList()
        val bonded = runCatching { adapter.bondedDevices }.getOrNull().orEmpty()
        val out = mutableListOf<ConnectedDevicesProtocol.Entry>()
        for (dev in bonded) {
            if (!isBtConnected(dev)) continue
            val pct = btBatteryLevel(dev)
            if (pct !in 0..100) continue
            val name = runCatching { dev.name }.getOrNull()?.trim().orEmpty()
            if (name.isEmpty()) continue
            val kind = classifyBluetooth(dev, name)
            out += ConnectedDevicesProtocol.Entry(kind = kind, name = name, percent = pct)
        }
        return out
    }

    private fun isBtConnected(dev: BluetoothDevice): Boolean = runCatching {
        BluetoothDevice::class.java.getMethod("isConnected").invoke(dev) as? Boolean ?: false
    }.getOrDefault(false)

    private fun btBatteryLevel(dev: BluetoothDevice): Int = runCatching {
        BluetoothDevice::class.java.getMethod("getBatteryLevel").invoke(dev) as? Int ?: -1
    }.getOrDefault(-1)

    @SuppressLint("MissingPermission")
    private fun classifyBluetooth(dev: BluetoothDevice, name: String): ConnectedDevicesProtocol.Kind {
        val lower = name.lowercase(Locale.ROOT)
        if ("buds" in lower || "airpods" in lower || "earbud" in lower || "pods" in lower || "ear (" in lower) {
            return ConnectedDevicesProtocol.Kind.Earbuds
        }
        if ("watch" in lower || "galaxy fit" in lower || "mi band" in lower || "smart band" in lower || "ring" in lower) {
            return ConnectedDevicesProtocol.Kind.Watch
        }
        if ("mouse" in lower || "trackpad" in lower || "mx master" in lower || "mx anywhere" in lower) {
            return ConnectedDevicesProtocol.Kind.Mouse
        }
        if ("keyboard" in lower || "keychron" in lower || "k380" in lower) {
            return ConnectedDevicesProtocol.Kind.Keyboard
        }
        if ("s pen" in lower || "stylus" in lower || "pencil" in lower) {
            return ConnectedDevicesProtocol.Kind.Stylus
        }
        if ("controller" in lower || "gamepad" in lower || "dualsense" in lower || "xbox" in lower || "joy-con" in lower) {
            return ConnectedDevicesProtocol.Kind.Controller
        }
        val btClass = runCatching { dev.bluetoothClass }.getOrNull()
        val major = btClass?.majorDeviceClass ?: 0
        val full = btClass?.deviceClass ?: 0
        return when (major) {
            BluetoothClass.Device.Major.WEARABLE -> ConnectedDevicesProtocol.Kind.Watch
            BluetoothClass.Device.Major.AUDIO_VIDEO -> ConnectedDevicesProtocol.Kind.Headphones
            BluetoothClass.Device.Major.PERIPHERAL -> when {
                full == 0x540 || full == 0x5C0 -> ConnectedDevicesProtocol.Kind.Keyboard
                full == 0x580 -> ConnectedDevicesProtocol.Kind.Mouse
                full == 0x508 || full == 0x504 -> ConnectedDevicesProtocol.Kind.Controller
                else -> ConnectedDevicesProtocol.Kind.Other
            }
            else -> ConnectedDevicesProtocol.Kind.Other
        }
    }
}
