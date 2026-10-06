package com.deangelis.notificationsync

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Wi-Fi Direct: a private Wi-Fi link between the devices themselves, with no router or internet,
 * for when they can't see each other on a network (public Wi-Fi, no Wi-Fi at all).
 *
 * Every device derives the same group name and password from the pairing code, so one device
 * hosts the group and the others join it like a known Wi-Fi network, with no invitation to
 * accept. Once linked, the usual encrypted messages travel over it ([SyncEngine] sees it as one
 * more address). It only runs in short windows when a device is missing, and closes when nobody
 * is using it, so the Wi-Fi radio isn't kept busy for nothing.
 */
object WifiDirect {
    private const val TAG = "WifiDirect"

    /** How long a window of trying lasts before giving up until the next trigger. */
    private const val WINDOW_MS = 120_000L

    /** Retry interval while joining. */
    private const val JOIN_RETRY_MS = 20_000L

    /** Failed joins after which a device hosts the group itself (the expected host may be away). */
    private const val JOINS_BEFORE_HOSTING = 3

    /** A hosted group with nobody in it closes after this long. */
    private const val HOST_IDLE_MS = 90_000L

    /**
     * After a window that linked nobody, wait this long before the next (doubling each time, up to
     * [MAX_QUIET_MS]). Trying keeps the radio scanning and switching channels, which breaks Samsung's
     * Auto Hotspot and other Wi-Fi Direct features if it goes on for long.
     */
    private const val FIRST_QUIET_MS = 5 * 60_000L
    private const val MAX_QUIET_MS = 60 * 60_000L

    enum class Phase {
        /** Turned off in Settings, or not paired. */
        Off,
        /** Needs the "Nearby devices" permission. */
        NoPermission,
        /** Wi-Fi is turned off (Wi-Fi Direct needs the Wi-Fi radio). */
        WifiOff,
        /** Ready; starts when a device can't be reached otherwise. */
        Idle,
        /** Looking for the group to join. */
        Joining,
        /** This device hosts the group. */
        Hosting,
        /** Joined the group hosted by another device. */
        Joined,
        /** Another app (Quick Share, screen mirroring…) is using Wi-Fi Direct right now. */
        Busy,
    }

    data class State(
        val phase: Phase = Phase.Off,
        /** Devices in the group besides this one (hosting: its clients; joined: the host). */
        val members: Int = 0,
        val error: String? = null,
    ) {
        val linked get() = (phase == Phase.Hosting && members > 0) || phase == Phase.Joined
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private lateinit var app: Context
    private var manager: WifiP2pManager? = null
    private var channel: WifiP2pManager.Channel? = null
    private var receiver: BroadcastReceiver? = null
    private val main = Handler(Looper.getMainLooper())

    private var name: String? = null
    private var passphrase: String? = null
    /** Group formed: [onLinked] gets the host's address (null on the host itself). */
    private var onLinked: ((InetAddress?) -> Unit)? = null

    private var windowEnd = 0L
    /** Windows in a row that linked nobody, and until when no new one opens on its own. */
    private var failedWindows = 0
    @Volatile private var quietUntil = 0L
    /** Someone linked during the current window. */
    private var linkedThisWindow = false
    private var joinAttempts = 0
    private var hostIdleSince = 0L
    /** Wi-Fi Direct needs the Wi-Fi radio on. (Its own "disabled" state just means no app is using it yet.) */
    private val wifiEnabled get() = app.getSystemService(WifiManager::class.java)?.isWifiEnabled == true

    /** Group addresses Android uses for Wi-Fi Direct (192.168.49.x): a link on one is a direct link. */
    fun isDirectAddress(a: InetAddress?): Boolean {
        val b = (a as? Inet4Address)?.address ?: return false
        return b[0] == 192.toByte() && b[1] == 168.toByte() && b[2] == 49.toByte()
    }

    /** Wi-Fi Direct can be brought up on this device now (on in Settings, permitted, Wi-Fi on, not taken by another app). */
    fun canLink(): Boolean = _state.value.phase !in setOf(Phase.Off, Phase.NoPermission, Phase.WifiOff, Phase.Busy)

    fun hasPermission(c: Context) =
        ContextCompat.checkSelfPermission(c, Manifest.permission.NEARBY_WIFI_DEVICES) == PackageManager.PERMISSION_GRANTED

    /** Called by [SyncEngine] once paired. Doesn't touch the radio until [want] is called. */
    fun start(context: Context, crypto: Crypto, linked: (InetAddress?) -> Unit) = main.post {
        app = context.applicationContext
        name = crypto.directName
        passphrase = crypto.directPassphrase
        onLinked = linked
        if (manager == null) {
            manager = app.getSystemService(WifiP2pManager::class.java)
            channel = manager?.initialize(app, Looper.getMainLooper()) {
                Log.w(TAG, "channel lost")
                channel = null
                setPhase(Phase.Idle)
            }
            val r = object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) = onBroadcast(i)
            }
            receiver = r
            ContextCompat.registerReceiver(
                app, r,
                IntentFilter().apply {
                    addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
                    addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
                    addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
                },
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
        refresh()
        adoptExisting()
    }

    /**
     * Unpaired, paused or stopping: leave our group and release everything. Our group is looked up
     * rather than trusted to the phase, so one left over from a lost callback is closed too.
     */
    @Suppress("MissingPermission") // requestGroupInfo needs it; without it there's no group of ours
    fun stop() = main.post {
        val m = manager
        val ch = channel
        val ours = name
        leave()
        receiver?.let { runCatching { app.unregisterReceiver(it) } }
        receiver = null
        channel = null
        manager = null
        onLinked = null
        _state.value = State()
        if (m == null || ch == null) return@post
        m.cancelConnect(ch, null)
        if (!hasPermission(app)) { ch.close(); return@post }
        m.requestGroupInfo(ch) { group ->
            if (group != null && (group.networkName == ours || (!group.passphrase.isNullOrEmpty() && group.passphrase == passphrase))) {
                Log.i(TAG, "closing our group on stop")
                m.removeGroup(ch, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() = ch.close()
                    override fun onFailure(reason: Int) = ch.close()
                })
            } else {
                ch.close()
            }
        }
    }

    /**
     * The Miracast receiver needs Wi-Fi Direct to itself while it's on (a device has one group at a
     * time): our links between devices stay off until it gives the radio back.
     */
    @Volatile var lent = false
        private set

    fun lend(on: Boolean) {
        lent = on
        refresh()
    }

    private val releaseHold = Runnable { lend(false) }

    /**
     * Another of your devices asked for Wi-Fi Direct to be left free (its Miracast receiver is on).
     * Expires on its own in case that device never says it's done.
     */
    fun hold(on: Boolean) {
        main.removeCallbacks(releaseHold)
        lend(on)
        if (on) main.postDelayed(releaseHold, 3 * 60 * 60 * 1000L)
    }

    /** The setting or the permission changed: re-check whether we can run. */
    fun refresh() = main.post {
        if (!::app.isInitialized || name == null) return@post
        when {
            !SyncPrefs.wifiDirect(app) || lent -> { leave(); setPhase(Phase.Off) }
            !hasPermission(app) -> setPhase(Phase.NoPermission)
            !wifiEnabled -> setPhase(Phase.WifiOff)
            _state.value.phase in setOf(Phase.Off, Phase.NoPermission, Phase.WifiOff) -> setPhase(Phase.Idle)
        }
    }

    /**
     * Some device can't be reached otherwise: open a window of trying to link. [host] says whether
     * this device is the one expected to host (the others join). Returns true while this device is
     * hosting or looking (a new window, or one already open), so the caller can ask the others in.
     * After windows that linked nobody it holds off for a while, unless [force]d (the user asked, or
     * another device is trying right now).
     */
    fun want(host: Boolean, force: Boolean = false): Boolean {
        if (!::app.isInitialized || manager == null) return false
        val s = _state.value.phase
        if (s == Phase.Hosting || s == Phase.Joining) return true
        if (s !in setOf(Phase.Idle, Phase.Busy)) return false
        if (!force && System.currentTimeMillis() < quietUntil) return false
        main.post {
            windowEnd = System.currentTimeMillis() + WINDOW_MS
            joinAttempts = 0
            linkedThisWindow = false
            if (host) host() else join()
        }
        return true
    }

    /** Everyone is reachable another way: close the group if we have one. */
    fun release() = main.post {
        if (_state.value.phase in setOf(Phase.Hosting, Phase.Joined, Phase.Joining)) {
            Log.i(TAG, "not needed any more, leaving")
            leave()
            setPhase(Phase.Idle)
        }
    }

    // ------------------------------------------------------------------ internals (main thread)

    private fun config(): WifiP2pConfig = WifiP2pConfig.Builder()
        .setNetworkName(name!!)
        .setPassphrase(passphrase!!)
        .enablePersistentMode(false)
        .build()

    @Suppress("MissingPermission") // checked in canRun()
    private fun host() {
        if (!canRun()) return
        setPhase(Phase.Hosting, members = 0)
        hostIdleSince = System.currentTimeMillis()
        manager!!.createGroup(channel!!, config(), object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                Log.i(TAG, "hosting $name")
                main.postDelayed(hostIdleCheck, HOST_IDLE_MS)
            }
            override fun onFailure(reason: Int) = failed("host", reason)
        })
    }

    @Suppress("MissingPermission")
    private fun join() {
        if (!canRun()) return
        if (System.currentTimeMillis() > windowEnd) {
            Log.i(TAG, "window over, giving up for now")
            cancelJoin()
            setPhase(Phase.Idle)
            windowFailed()
            return
        }
        if (joinAttempts >= JOINS_BEFORE_HOSTING) {
            // The expected host isn't there (maybe it's the one that's away): host it here instead.
            cancelJoin()
            host()
            return
        }
        joinAttempts++
        setPhase(Phase.Joining)
        manager!!.connect(channel, config(), object : WifiP2pManager.ActionListener {
            override fun onSuccess() { Log.i(TAG, "joining $name (attempt $joinAttempts)") }
            override fun onFailure(reason: Int) = failed("join", reason)
        })
        // connect() only starts it; if no group shows up in time, try again.
        main.removeCallbacks(retryJoin)
        main.postDelayed(retryJoin, JOIN_RETRY_MS)
    }

    private val retryJoin = Runnable {
        if (_state.value.phase == Phase.Joining) {
            cancelJoin()
            join()
        }
    }

    private fun cancelJoin() {
        main.removeCallbacks(retryJoin)
        manager?.cancelConnect(channel, null)
    }

    private fun failed(what: String, reason: Int) {
        Log.w(TAG, "$what failed ($reason)")
        when (reason) {
            // Wi-Fi Direct is in use by something else (Quick Share, Smart View…): don't fight it.
            WifiP2pManager.BUSY -> {
                setPhase(Phase.Busy, error = "Wi-Fi Direct is in use by another app")
                // Leave it to the other app for a while (Samsung's own features use it too).
                windowFailed()
                // Often it's our own group, left over from before: then it's not busy at all.
                adoptExisting()
            }
            WifiP2pManager.P2P_UNSUPPORTED -> setPhase(Phase.Off, error = "This device doesn't support Wi-Fi Direct")
            else -> if (what == "join" && System.currentTimeMillis() < windowEnd) {
                // Retried by retryJoin.
            } else {
                cancelJoin()
                setPhase(Phase.Idle, error = "Couldn't start Wi-Fi Direct ($reason)")
                windowFailed()
            }
        }
    }

    /** A window linked nobody: hold off longer before the next one opens on its own. */
    private fun windowFailed() {
        failedWindows++
        val quiet = (FIRST_QUIET_MS shl (failedWindows - 1).coerceAtMost(4)).coerceAtMost(MAX_QUIET_MS)
        quietUntil = System.currentTimeMillis() + quiet
        Log.i(TAG, "linked nobody ($failedWindows in a row), next try in ${quiet / 60_000} min unless asked")
    }

    private fun linked() {
        linkedThisWindow = true
        failedWindows = 0
        quietUntil = 0L
    }

    private val hostIdleCheck = Runnable { checkHostIdle() }

    /** A hosted group nobody joined (or everyone left) closes after a while. */
    private fun checkHostIdle() {
        if (_state.value.phase != Phase.Hosting) return
        if (_state.value.members > 0) {
            hostIdleSince = System.currentTimeMillis()
        } else if (System.currentTimeMillis() - hostIdleSince >= HOST_IDLE_MS) {
            Log.i(TAG, "nobody joined, closing the group")
            leave()
            setPhase(Phase.Idle)
            if (!linkedThisWindow) windowFailed()
            return
        }
        main.postDelayed(hostIdleCheck, HOST_IDLE_MS / 3)
    }

    /** Leave or close our group, never another app's. */
    private fun leave() {
        main.removeCallbacks(retryJoin)
        main.removeCallbacks(hostIdleCheck)
        val m = manager ?: return
        when (_state.value.phase) {
            Phase.Joining -> m.cancelConnect(channel, null)
            // We only get here with our own group (another app's turns us Busy).
            Phase.Hosting, Phase.Joined -> m.removeGroup(channel, null)
            else -> {}
        }
    }

    private fun canRun(): Boolean = when {
        manager == null || channel == null -> false
        !SyncPrefs.wifiDirect(app) || lent -> { setPhase(Phase.Off); false }
        !hasPermission(app) -> { setPhase(Phase.NoPermission); false }
        !wifiEnabled -> { setPhase(Phase.WifiOff); false }
        else -> true
    }

    private fun onBroadcast(i: Intent) {
        when (i.action) {
            // Wi-Fi turned on or off.
            WifiManager.WIFI_STATE_CHANGED_ACTION, WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> refresh()
            WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                val info = i.getParcelableExtra(WifiP2pManager.EXTRA_WIFI_P2P_INFO, WifiP2pInfo::class.java)
                val group = i.getParcelableExtra(WifiP2pManager.EXTRA_WIFI_P2P_GROUP, WifiP2pGroup::class.java)
                onConnection(info, group)
            }
        }
    }

    /**
     * Our group: matched by name, or by password, because Android sometimes reports the group's
     * name as empty to the device hosting it.
     */
    private fun isOurs(group: WifiP2pGroup?): Boolean =
        group != null && (group.networkName == name || (!group.passphrase.isNullOrEmpty() && group.passphrase == passphrase))

    /**
     * A group of ours may still be up from before the app restarted or updated, with nothing
     * managing it (it keeps the Wi-Fi radio split between two channels). Take it back over, so it's
     * used while needed and closed when it isn't.
     */
    @Suppress("MissingPermission") // checked just below
    private fun adoptExisting() {
        val m = manager ?: return
        if (!hasPermission(app)) return
        m.requestConnectionInfo(channel) { info ->
            m.requestGroupInfo(channel) { group ->
                if (info?.groupFormed == true && isOurs(group)) {
                    Log.i(TAG, "found our group still up, taking it over")
                    onConnection(info, group)
                }
            }
        }
    }

    private fun onConnection(info: WifiP2pInfo?, group: WifiP2pGroup?) {
        val ours = isOurs(group)
        val phase = _state.value.phase
        when {
            info?.groupFormed == true && ours && info.isGroupOwner -> {
                val clients = group!!.clientList.size
                if (clients > 0) hostIdleSince = System.currentTimeMillis()
                val wasLinked = _state.value.linked
                // Our group may outlive the app (it was restarted or updated): watch it either way.
                if (phase != Phase.Hosting) {
                    hostIdleSince = System.currentTimeMillis()
                    main.removeCallbacks(hostIdleCheck)
                    main.postDelayed(hostIdleCheck, HOST_IDLE_MS / 3)
                }
                setPhase(Phase.Hosting, members = clients)
                if (clients > 0) linked()
                if (!wasLinked && clients > 0) Log.i(TAG, "$clients joined")
                onLinked?.invoke(null)
            }
            info?.groupFormed == true && ours -> {
                main.removeCallbacks(retryJoin)
                if (phase != Phase.Joined) Log.i(TAG, "joined, host at ${info.groupOwnerAddress}")
                setPhase(Phase.Joined, members = 1)
                linked()
                info.groupOwnerAddress?.let { onLinked?.invoke(it) }
            }
            info?.groupFormed == true -> {
                // Another app's group: Wi-Fi Direct is taken until it's done.
                if (phase in setOf(Phase.Joining, Phase.Hosting, Phase.Joined)) setPhase(Phase.Busy, error = "Wi-Fi Direct is in use by another app")
            }
            // No group any more.
            phase == Phase.Joined || phase == Phase.Busy -> setPhase(Phase.Idle)
            phase == Phase.Hosting -> setPhase(Phase.Hosting, members = 0) // createGroup still in progress
        }
    }

    private fun setPhase(phase: Phase, members: Int = 0, error: String? = null) {
        _state.update { State(phase, members, error ?: if (phase == it.phase) it.error else null) }
    }
}
