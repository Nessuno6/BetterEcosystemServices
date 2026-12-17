package com.deangelis.notificationsync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.util.UUID

/**
 * Screen mirroring between paired devices, in either direction: this device's screen shown on
 * another one ("sharing"), or another device's screen shown here ("viewing"). Works only over a
 * local link (same Wi-Fi or Wi-Fi Direct): video is far too much for the internet relay.
 *
 * Signalling rides on the normal encrypted messages:
 * - screenReq (viewer → sharer): please share your screen with me.
 * - screenOffer (sharer → viewer): capture is running, connect to this port.
 * - screenDeny (sharer → viewer): declined (or capture couldn't start).
 * - screenEnd (either way): the session is over.
 * The video itself then flows over its own connection ([ScreenStream]).
 */
object ScreenMirror {
    private const val TAG = "ScreenMirror"
    private const val CHANNEL = "screen"
    private const val REQUEST_ID = 0x5c4ee1
    private const val OFFER_ID = 0x5c4ee2

    data class Session(val id: String, val peer: String, val peerName: String)

    /** This device's screen is being shown on [Session.peer]. */
    private val _sharing = MutableStateFlow<Session?>(null)
    val sharing: StateFlow<Session?> = _sharing

    /** [Session.peer]'s screen is being shown here. */
    private val _viewing = MutableStateFlow<Session?>(null)
    val viewing: StateFlow<Session?> = _viewing

    /** We asked [Session.peer] to share its screen and are waiting for it. */
    private val _waiting = MutableStateFlow<Session?>(null)
    val waiting: StateFlow<Session?> = _waiting

    /** Why the last attempt didn't work, for the mirroring page. */
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    fun canReach(id: String) = SyncEngine.localAddresses(id).isNotEmpty()

    // ------------------------------------------------------------------ sharing this screen

    /** Show this screen on [peer]: asks Android for capture permission, then starts. */
    fun share(ctx: Context, peer: String, peerName: String) {
        _error.value = null
        startConsent(ctx, Session(UUID.randomUUID().toString(), peer, peerName), asked = false)
    }

    private fun startConsent(ctx: Context, s: Session, asked: Boolean) {
        val i = consentIntent(ctx, s, asked)
        if (Privileged.enabled(ctx)) {
            fun q(v: String) = "'${v.replace("'", "'\\''")}'"
            // Root can open the capture screen from the background, and lets it skip the prompt.
            Thread {
                if (!Privileged.run(ctx, "am start -n ${ctx.packageName}/${CaptureConsentActivity::class.java.name} " +
                        "--es peer ${q(s.peer)} --es name ${q(s.peerName)} --es session ${q(s.id)} --ez asked $asked")
                ) ctx.startActivity(i)
            }.start()
        } else {
            ctx.startActivity(i)
        }
    }

    private fun consentIntent(ctx: Context, s: Session, asked: Boolean) =
        Intent(ctx, CaptureConsentActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("peer", s.peer)
            .putExtra("name", s.peerName)
            .putExtra("session", s.id)
            .putExtra("asked", asked)

    /** Capture permission was refused (or failed) for a session [peer] asked for. */
    fun declined(s: Session, asked: Boolean) {
        if (asked) SyncEngine.sendTo(s.peer, JSONObject().put("t", "screenDeny").put("session", s.id))
    }

    /** [ScreenShareService] is capturing and listening on [port]: tell the viewer to connect. */
    fun started(s: Session, port: Int) {
        _sharing.value = s
        SyncEngine.sendTo(s.peer, JSONObject().put("t", "screenOffer").put("session", s.id).put("streamPort", port))
    }

    /** The share ended here (stopped, the viewer left, or capture was revoked). */
    fun sharingEnded(s: Session, tellPeer: Boolean) {
        if (_sharing.value?.id == s.id) _sharing.value = null
        if (tellPeer) SyncEngine.sendTo(s.peer, JSONObject().put("t", "screenEnd").put("session", s.id))
    }

    fun stopSharing(ctx: Context) = ScreenShareService.stop(ctx)

    // ------------------------------------------------------------------ viewing another screen

    /** Ask [peer] to show its screen here. */
    fun requestView(peer: String, peerName: String) {
        _error.value = null
        val s = Session(UUID.randomUUID().toString(), peer, peerName)
        _waiting.value = s
        SyncEngine.sendTo(peer, JSONObject().put("t", "screenReq").put("session", s.id))
    }

    fun cancelWaiting() {
        val s = _waiting.value ?: return
        _waiting.value = null
        SyncEngine.sendTo(s.peer, JSONObject().put("t", "screenEnd").put("session", s.id))
    }

    /** The viewer screen opened (or closed: null). */
    fun viewerOpened(s: Session?) {
        _viewing.value = s
    }

    /** The viewer was closed here: the sharer stops too. */
    fun stopViewing(s: Session) {
        if (_viewing.value?.id == s.id) _viewing.value = null
        SyncEngine.sendTo(s.peer, JSONObject().put("t", "screenEnd").put("session", s.id))
    }

    fun viewerFailed(message: String) {
        _error.value = message
    }

    // ------------------------------------------------------------------ messages

    fun onMessage(ctx: Context, from: String, name: String, msg: JSONObject) {
        val session = msg.optString("session").ifEmpty { return }
        when (msg.optString("t")) {
            "screenReq" -> {
                val s = Session(session, from, name)
                Log.i(TAG, "$name asks to see this screen")
                if (Privileged.enabled(ctx)) startConsent(ctx, s, asked = true) else postRequest(ctx, s)
            }
            "screenOffer" -> {
                val s = Session(session, from, name)
                val asked = _waiting.value?.let { it.id == session } == true
                _waiting.value = null
                // Not "port": every message already carries the sender's sync port under that name.
                val port = msg.optInt("streamPort")
                Log.i(TAG, "$name is sharing its screen on port $port")
                val viewer = ScreenViewerActivity.intent(ctx, s, port)
                // Open right away when we asked (the app is on screen); otherwise offer it.
                if (!asked || !ScreenViewerActivity.open(ctx, viewer)) postOffer(ctx, s, viewer)
            }
            "screenDeny" -> if (_waiting.value?.id == session) {
                _waiting.value = null
                _error.value = "$name didn't share its screen"
            }
            "screenEnd" -> {
                cancelNotices(ctx)
                if (_waiting.value?.id == session) _waiting.value = null
                if (_sharing.value?.id == session) ScreenShareService.stop(ctx, tellPeer = false)
                if (_viewing.value?.id == session) ScreenViewerActivity.finishSession(session)
            }
        }
    }

    // ------------------------------------------------------------------ notifications

    private fun channel(nm: NotificationManager) {
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Screen mirroring", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Requests to mirror a screen, and screens your devices are sharing"
                }
            )
        }
    }

    private fun postRequest(ctx: Context, s: Session) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        channel(nm)
        val tap = PendingIntent.getActivity(
            ctx, REQUEST_ID, consentIntent(ctx, s, asked = true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        nm.notify(REQUEST_ID, Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_screen_mirroring)
            .setContentTitle("${s.peerName} wants to see this screen")
            .setContentText("Tap to share your screen with it")
            .setCategory(Notification.CATEGORY_CALL)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setTimeoutAfter(60_000)
            .build())
    }

    private fun postOffer(ctx: Context, s: Session, viewer: Intent) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        channel(nm)
        val tap = PendingIntent.getActivity(ctx, OFFER_ID, viewer, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT, ScreenViewerActivity.launchOptions(ctx))
        nm.notify(OFFER_ID, Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_screen_mirroring)
            .setContentTitle("${s.peerName} is sharing its screen")
            .setContentText("Tap to watch it here")
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setTimeoutAfter(60_000)
            .build())
    }

    fun cancelNotices(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.cancel(REQUEST_ID)
        nm.cancel(OFFER_ID)
    }
}
