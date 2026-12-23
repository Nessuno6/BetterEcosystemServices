package com.deangelis.notificationsync

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import com.deangelis.bes.plugin.api.Crypto
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.Firebase
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import com.google.firebase.database.ChildEventListener
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.Query
import com.google.firebase.database.ServerValue
import com.google.firebase.database.ValueEventListener
import com.google.firebase.database.database
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.tasks.await
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicLong

/**
 * Internet relay for when the devices can't reach each other on the local network. Messages go
 * through the user's Firebase Realtime Database already sealed with the pairing key, so Firebase
 * only ever stores ciphertext; each Google account can only read its own rooms (database.rules.json).
 *
 * Layout:
 *   users/{uid}/rooms/{roomId}/members/{deviceId}      = { n: device name, t: serverTime of last connect }
 *   users/{uid}/rooms/{roomId}/inbox/{deviceId}/{push} = { f: senderDeviceId, d: base64 frame, t: serverTime }
 *   presence/{uid}/{deviceId}                          = serverTime, removed on disconnect
 *
 * Each device reads (and deletes) only its own inbox; a message for several devices is written
 * into each of their inboxes in one update.
 *   usage/{yyyy-MM}/{uid}                  = estimated bytes downloaded this month
 *
 * Notifications are never stored: the inbox is only a hand-off. A message is written only for
 * devices connected right now (offline ones get a fresh snapshot when they're back), the sender
 * deletes it after [IN_TRANSIT_MS] and the server does if the sender drops first, and anything
 * older than [MAX_AGE_MS] found in an inbox is thrown away unread.
 */
object CloudSync {
    private const val TAG = "NsCloud" // Samsung already logs under "CloudSync"

    /** Spark (free) plan limits for the Realtime Database. */
    const val FREE_BYTES_PER_MONTH = 10L * 1024 * 1024 * 1024
    const val FREE_CONNECTIONS = 100

    /** Internet sync switches itself off at this much estimated traffic in a month, well before the free 10 GB. */
    const val LIMIT_BYTES = 7_680L * 1024 * 1024 // 7.5 GB

    /** Prevents continuous traffic from resetting the usage flush timer indefinitely. */
    private val flushScheduled = java.util.concurrent.atomic.AtomicBoolean(false)

    /** A message is deleted from Firebase this long after it's sent, read or not (delivery takes well under a second). */
    private const val IN_TRANSIT_MS = 30_000L

    /** Messages older than this are thrown away unread (a leftover; a fresh snapshot replaces them anyway). */
    private const val MAX_AGE_MS = 2 * 60 * 1000L

    /** Rough per-message protocol overhead on top of the payload, for the usage estimate. */
    private const val OVERHEAD_BYTES = 300

    /** How long the connection lingers after nothing needs it, so pending writes are sent. */
    private const val OFFLINE_DELAY_MS = 10_000L

    /**
     * Firebase bills far more than the raw payload we send: TLS framing, the JSON node's own keys,
     * base64 inflation, presence/keepalive traffic, and listeners re-reading. Only relay traffic is
     * ever counted (LAN notifications never reach here), and we scale what we count up by 500% to
     * stay on the safe side of the free 10 GB.
     */
    private const val ESTIMATE_MULTIPLIER = 6

    data class State(
        val signedIn: Boolean = false,
        val email: String? = null,
        val enabled: Boolean = false,
        val connected: Boolean = false,
        /** Whole project, this month, estimated. */
        val monthBytes: Long = 0,
        /** Whole project, right now. */
        val devicesOnline: Int = 0,
        /** This account ignores [LIMIT_BYTES] (unlocked in developer options). */
        val unlimited: Boolean = false,
        /** Devices in our room (signed in with this account and paired with our code): id -> name. */
        val members: Map<String, String> = emptyMap(),
        /** Internet sync is driven automatically by whether we're on a trusted Wi-Fi. */
        val auto: Boolean = true,
        /** The device is currently on Wi-Fi. */
        val onWifi: Boolean = true,
        /** Name of the current Wi-Fi, or null when not on Wi-Fi or it can't be read (no location access). */
        val network: String? = null,
        /** On one of the trusted Wi-Fi networks (so, in auto mode, internet sync is off). */
        val trusted: Boolean = true,
        /** A device we sync with can't be reached locally, so auto mode uses the internet even on a trusted Wi-Fi. */
        val fallback: Boolean = false,
    ) {
        val limitReached: Boolean get() = monthBytes >= LIMIT_BYTES
        /** Over the limit and not unlocked: internet sync stays off until next month. */
        val blocked: Boolean get() = limitReached && !unlimited
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private lateinit var app: Context
    private var crypto: Crypto? = null
    private var deliver: ((ByteArray) -> Unit)? = null
    private var onConnected: (() -> Unit)? = null
    /** Relay listeners: only while internet sync is on. */
    private val listeners = mutableListOf<Pair<Query, Any>>()
    /** Usage and unlock counters, for the limit: while the relay is on or a screen shows them. */
    private val limitListeners = mutableListOf<Pair<Query, Any>>()
    /** "uid/yyyy-MM" the [limitListeners] are attached for, so they move on with a new month or account. */
    private var limitKey: String? = null
    /** The project-wide online counter: only while a screen shows it (it changes whenever anyone connects). */
    private val presenceListeners = mutableListOf<Pair<Query, Any>>()
    /** Screens currently showing the quota (see [watchQuota]). */
    private var quotaWatchers = 0
    private var room: DatabaseReference? = null
    private var member: DatabaseReference? = null
    private var presence: DatabaseReference? = null
    /** Device ids of this account connected to the relay right now. */
    @Volatile private var online: Set<String> = emptySet()
    @Volatile private var serverOffset = 0L

    private val main = Handler(Looper.getMainLooper())
    private val unreported = AtomicLong(0)

    /** Current connectivity, kept up to date by [SyncEngine]'s network callback. Assume a trusted Wi-Fi until told. */
    @Volatile private var onWifi = true
    @Volatile private var trusted = true
    /** Set by [SyncEngine] while a device can't be reached on this network or over Wi-Fi Direct. */
    @Volatile private var fallback = false

    private val auth get() = Firebase.auth
    private val db get() = Firebase.database

    private val myId get() = SyncPrefs.deviceId(app)

    // ------------------------------------------------------------- lifecycle

    /**
     * Starts listening for relayed messages. [deliver] gets each sealed frame from the other
     * device; [onConnected] runs whenever the relay (re)connects, to exchange fresh state.
     */
    @Synchronized
    fun start(ctx: Context, c: Crypto, deliver: (ByteArray) -> Unit, onConnected: () -> Unit) {
        app = ctx.applicationContext
        crypto = c
        this.deliver = deliver
        this.onConnected = onConnected
        restart()
    }

    /**
     * Internet sync is on when: in automatic mode, we're signed in and either not on a trusted
     * Wi-Fi or a device can't be reached locally; otherwise the manual switch. Either way it's off
     * once the monthly limit blocks it.
     */
    private fun effectiveEnabled(signedIn: Boolean): Boolean {
        if (_state.value.blocked) return false
        return if (SyncPrefs.autoCloud(app)) signedIn && (!trusted || fallback) else SyncPrefs.cloudSync(app)
    }

    /**
     * [needed]: some device we sync with can't be reached on this network or over Wi-Fi Direct. In
     * automatic mode that turns internet sync on even on a trusted Wi-Fi, so they stay in touch.
     */
    fun setLocalFallback(needed: Boolean) {
        if (fallback == needed) return
        fallback = needed
        _state.update { it.copy(fallback = needed) }
        if (::app.isInitialized && SyncPrefs.autoCloud(app) && trusted) main.post { restart() }
    }

    /**
     * Connectivity changed. [ssid] is the Wi-Fi's name (null off Wi-Fi or when it can't be read);
     * [trusted] means it's one of the trusted networks. In automatic mode internet sync follows:
     * off on a trusted Wi-Fi, on anywhere else (public Wi-Fi usually keeps devices from seeing each other).
     */
    fun setNetwork(wifi: Boolean, ssid: String?, trusted: Boolean) {
        val changed = this.trusted != trusted
        onWifi = wifi
        this.trusted = trusted
        _state.update { it.copy(onWifi = wifi, network = ssid, trusted = trusted) }
        if (changed && ::app.isInitialized && SyncPrefs.autoCloud(app)) main.post { restart() }
    }

    /** Turn automatic (trusted-Wi-Fi-driven) internet sync on or off. */
    fun setAuto(ctx: Context, on: Boolean) {
        SyncPrefs.setAutoCloud(ctx, on)
        restart()
    }

    /** Re-applies sign-in / the on-off switch / connectivity. */
    @Synchronized
    fun restart() {
        if (!::app.isInitialized) return
        stopRelay()
        val user = auth.currentUser
        val enabled = effectiveEnabled(user != null)
        _state.update {
            it.copy(signedIn = user != null, email = user?.email, enabled = enabled, auto = SyncPrefs.autoCloud(app), onWifi = onWifi, trusted = trusted, fallback = fallback)
        }
        // With the relay off and no screen showing the quota nothing stays attached, so Firebase
        // closes its connection when idle instead of keeping the radio awake all day.
        updateStats()
        if (user == null) return
        // Turned off by the limit at some point (maybe last month): look once more in case it no longer applies.
        if (!enabled && _state.value.blocked && limitKey == null) recheckLimit(user.uid)

        val c = crypto ?: return
        if (!enabled) return

        val roomRef = db.getReference("users").child(user.uid).child("rooms").child(c.roomId)
        val inbox = roomRef.child("inbox").child(myId)
        room = roomRef
        member = roomRef.child("members").child(myId)
        presence = db.getReference("presence").child(user.uid).child(myId)

        listen(db.getReference(".info/connected"), object : ValueEventListener {
            override fun onDataChange(s: DataSnapshot) {
                val connected = s.getValue(Boolean::class.java) == true
                _state.update { it.copy(connected = connected) }
                if (connected) {
                    presence?.onDisconnect()?.removeValue()
                    presence?.setValue(ServerValue.TIMESTAMP)
                    member?.setValue(mapOf("n" to SyncPrefs.deviceName(app), "t" to ServerValue.TIMESTAMP))
                    onConnected?.invoke()
                }
            }
            override fun onCancelled(e: DatabaseError) {}
        })

        listen(roomRef.child("members"), object : ValueEventListener {
            override fun onDataChange(s: DataSnapshot) {
                val members = s.children.mapNotNull { m -> m.key?.let { it to (m.child("n").getValue(String::class.java) ?: "Device") } }.toMap()
                _state.update { it.copy(members = members) }
            }
            override fun onCancelled(e: DatabaseError) {}
        })

        // Server clock minus ours, so message ages are right even if this device's clock is off.
        listen(db.getReference(".info/serverTimeOffset"), object : ValueEventListener {
            override fun onDataChange(s: DataSnapshot) {
                serverOffset = s.getValue(Long::class.java) ?: 0L
            }
            override fun onCancelled(e: DatabaseError) {}
        })

        // Which of this account's devices are connected right now: only they are sent messages.
        listen(db.getReference("presence").child(user.uid), object : ValueEventListener {
            override fun onDataChange(s: DataSnapshot) {
                online = s.children.mapNotNull { it.key }.toSet()
            }
            override fun onCancelled(e: DatabaseError) {}
        })

        listen(inbox, object : ChildEventListener {
            override fun onChildAdded(s: DataSnapshot, previous: String?) {
                val data = s.child("d").getValue(String::class.java)
                s.ref.removeValue()
                if (data == null) return
                // A leftover from before: delete it unread, the sender's fresh snapshot replaces it.
                val sent = s.child("t").getValue(Long::class.java) ?: 0L
                if (System.currentTimeMillis() + serverOffset - sent > MAX_AGE_MS) return
                count((data.length + OVERHEAD_BYTES) * ESTIMATE_MULTIPLIER)
                runCatching { Base64.decode(data, Base64.NO_WRAP) }.getOrNull()?.let { deliver?.invoke(it) }
            }
            override fun onChildChanged(s: DataSnapshot, previous: String?) {}
            override fun onChildRemoved(s: DataSnapshot) {}
            override fun onChildMoved(s: DataSnapshot, previous: String?) {}
            override fun onCancelled(e: DatabaseError) {
                Log.w(TAG, "room listener cancelled: ${e.message}")
            }
        })

    }

    /**
     * The limit counters changed. Over the monthly limit and not unlocked: switch internet sync off.
     * No longer over it (a new month, or unlocked) while automatic sync wants it: switch it back on.
     */
    private fun enforceLimit() {
        if (!::app.isInitialized) return
        val s = _state.value
        if (s.blocked && s.enabled) {
            Log.i(TAG, "estimated traffic reached ${LIMIT_BYTES / (1024 * 1024)} MB: turning internet sync off")
            if (!SyncPrefs.autoCloud(app)) SyncPrefs.setCloudSync(app, false)
            main.post { restart() } // not from inside a listener callback
        } else if (!s.blocked && !s.enabled && effectiveEnabled(s.signedIn)) {
            main.post { restart() }
        }
    }

    /**
     * Settings screens call this with true while they show the quota and false when they leave, so
     * the counters are live on screen without keeping a connection open in the background.
     */
    @Synchronized
    fun watchQuota(on: Boolean) {
        quotaWatchers = (quotaWatchers + if (on) 1 else -1).coerceAtLeast(0)
        updateStats()
    }

    /** Attaches or removes the usage/unlock and online-counter listeners to match what's needed now. */
    @Synchronized
    private fun updateStats() {
        val uid = auth.currentUser?.uid
        val key = uid?.let { "$it/${month()}" }
        val wantLimit = uid != null && (_state.value.enabled || quotaWatchers > 0)
        if (!wantLimit || key != limitKey) {
            remove(limitListeners)
            limitKey = null
        }
        if (wantLimit && limitKey == null) {
            limitKey = key
            listen(limitListeners, db.getReference("usage").child(month()).child(uid!!), object : ValueEventListener {
                override fun onDataChange(s: DataSnapshot) {
                    _state.update { it.copy(monthBytes = s.getValue(Long::class.java) ?: 0L) }
                    enforceLimit()
                }
                override fun onCancelled(e: DatabaseError) {}
            })
            listen(limitListeners, db.getReference("users").child(uid).child("unlimited"), object : ValueEventListener {
                override fun onDataChange(s: DataSnapshot) {
                    _state.update { it.copy(unlimited = s.getValue(Boolean::class.java) == true) }
                    enforceLimit()
                }
                override fun onCancelled(e: DatabaseError) {}
            })
        }
        if (uid == null || quotaWatchers == 0) remove(presenceListeners)
        else if (presenceListeners.isEmpty()) {
            listen(presenceListeners, db.getReference("presence").child(uid), object : ValueEventListener {
                override fun onDataChange(s: DataSnapshot) {
                    _state.update { it.copy(devicesOnline = s.childrenCount.toInt()) }
                }
                override fun onCancelled(e: DatabaseError) {}
            })
        }
        main.removeCallbacks(goOffline)
        if (connectionNeeded()) db.goOnline() else main.postDelayed(goOffline, OFFLINE_DELAY_MS)
    }

    private fun connectionNeeded() = _state.value.enabled || quotaWatchers > 0

    /**
     * Once the relay was on, Firebase never closes its connection by itself (the presence
     * onDisconnect keeps it "busy"), so it would hold the radio awake all day. Go offline instead,
     * a little later so the last writes (presence, usage counter) get out first.
     */
    private val goOffline = Runnable { if (!connectionNeeded()) db.goOffline() }

    /** One-off read of the counters, for when the relay is off and nothing is watching them. */
    private fun recheckLimit(uid: String) {
        db.goOnline()
        main.removeCallbacks(goOffline)
        main.postDelayed(goOffline, OFFLINE_DELAY_MS)
        db.getReference("usage").child(month()).child(uid).get().addOnSuccessListener { s ->
            _state.update { it.copy(monthBytes = s.getValue(Long::class.java) ?: 0L) }
            enforceLimit()
        }
        db.getReference("users").child(uid).child("unlimited").get().addOnSuccessListener { s ->
            _state.update { it.copy(unlimited = s.getValue(Boolean::class.java) == true) }
            enforceLimit()
        }
    }

    private fun total(usage: DataSnapshot): Long = usage.children.sumOf { it.getValue(Long::class.java) ?: 0L }

    /** The Settings switch. Returns false (and stays off) while the monthly limit blocks it. */
    fun setEnabled(ctx: Context, on: Boolean): Boolean {
        if (on && _state.value.blocked) return false
        SyncPrefs.setCloudSync(ctx, on)
        restart()
        return true
    }

    // ------------------------------------------------------- developer unlock

    /** Quota overrides are managed server-side in Firebase RTDB (no hardcoded client password). */
    fun unlock(@Suppress("UNUSED_PARAMETER") password: String): Boolean = false

    fun relock() {
        val uid = auth.currentUser?.uid ?: return
        db.getReference("users").child(uid).child("unlimited").removeValue()
    }

    /** Stops the relay (pairing removed or changed). Quota screens can still watch the counters. */
    @Synchronized
    fun stop() {
        stopRelay()
        _state.update { it.copy(enabled = false) }
        updateStats()
    }

    @Synchronized
    private fun stopRelay() {
        remove(listeners)
        // A pending onDisconnect keeps Firebase from ever closing an idle connection: cancel it.
        presence?.onDisconnect()?.cancel()
        presence?.removeValue()
        presence = null
        member = null
        room = null
        online = emptySet()
        flushUsage()
        _state.update { it.copy(connected = false, members = emptyMap()) }
    }

    private fun listen(q: Query, l: ValueEventListener) = listen(listeners, q, l)

    private fun listen(q: Query, l: ChildEventListener) {
        q.addChildEventListener(l)
        listeners += q to l
    }

    private fun listen(into: MutableList<Pair<Query, Any>>, q: Query, l: ValueEventListener) {
        q.addValueEventListener(l)
        into += q to l
    }

    private fun remove(from: MutableList<Pair<Query, Any>>) {
        from.forEach { (q, l) ->
            when (l) {
                is ValueEventListener -> q.removeEventListener(l)
                is ChildEventListener -> q.removeEventListener(l)
            }
        }
        from.clear()
    }

    // --------------------------------------------------------------- sending

    /**
     * Hands a sealed frame to those of the devices [to] that are connected right now; false if the
     * relay isn't set up or none of them is. Nothing is kept for devices that are offline: they get
     * a fresh snapshot when they're back.
     */
    fun send(frame: ByteArray, to: Collection<String>): Boolean {
        val r = room ?: return false
        val targets = to.filter { it != myId && it in online }
        if (targets.isEmpty()) return false
        val data = Base64.encodeToString(frame, Base64.NO_WRAP)
        val msg = mapOf("f" to myId, "d" to data, "t" to ServerValue.TIMESTAMP)
        val paths = targets.map { id ->
            val key = r.push().key ?: java.util.UUID.randomUUID().toString()
            "inbox/$id/$key"
        }
        // If we drop off before cleaning up below, the server deletes them for us.
        paths.forEach { r.child(it).onDisconnect().removeValue() }
        r.updateChildren(paths.associateWith { msg }).addOnFailureListener { Log.w(TAG, "relay: send failed", it) }
        // The receiver deletes it on arrival; this makes sure it's gone even if it never arrives.
        main.postDelayed({
            paths.forEach {
                r.child(it).removeValue()
                r.child(it).onDisconnect().cancel()
            }
        }, IN_TRANSIT_MS)
        return true
    }

    /** A forgotten device leaves the room list; it rejoins by itself if it still has the code and connects again. */
    fun forget(id: String) {
        room?.child("members")?.child(id)?.removeValue()
        room?.child("inbox")?.child(id)?.removeValue()
    }

    // ----------------------------------------------------------------- usage

    private fun count(bytes: Int) {
        unreported.addAndGet(bytes.toLong())
        // Batch counter writes at most once every 30 s without starving under continuous traffic.
        if (flushScheduled.compareAndSet(false, true)) {
            main.postDelayed(flushTask, 30_000)
        }
    }

    private val flushTask = Runnable {
        flushScheduled.set(false)
        flushUsage()
    }

    private fun flushUsage() {
        val uid = auth.currentUser?.uid ?: return
        val bytes = unreported.getAndSet(0)
        if (bytes <= 0) return
        db.getReference("usage").child(month()).child(uid).setValue(ServerValue.increment(bytes))
            .addOnFailureListener { Log.w(TAG, "usage: write failed", it) }
    }

    private fun month(): String =
        SimpleDateFormat("yyyy-MM", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())

    // --------------------------------------------------------------- account

    /** Google account picker → Firebase sign-in. Returns an error message, or null on success. */
    suspend fun signIn(activity: Activity): String? = try {
        val option = GetSignInWithGoogleOption.Builder(activity.getString(R.string.default_web_client_id)).build()
        val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
        val credential = CredentialManager.create(activity).getCredential(activity, request).credential
        if (credential is CustomCredential && credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            val idToken = GoogleIdTokenCredential.createFrom(credential.data).idToken
            auth.signInWithCredential(GoogleAuthProvider.getCredential(idToken, null)).await()
            SyncPrefs.setCloudSync(activity, true)
            restart()
            null
        } else {
            "Unexpected sign-in response"
        }
    } catch (e: androidx.credentials.exceptions.GetCredentialCancellationException) {
        null
    } catch (e: Exception) {
        Log.w(TAG, "sign-in failed", e)
        e.message ?: "Sign-in failed"
    }

    suspend fun signOut(ctx: Context) {
        stop()
        auth.signOut()
        updateStats() // signed out: drop the counters too
        runCatching { CredentialManager.create(ctx).clearCredentialState(ClearCredentialStateRequest()) }
        _state.update { State() }
    }
}
