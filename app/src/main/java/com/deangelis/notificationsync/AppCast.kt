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
 * App casting: send one of this device's apps to another device and use it there, on its own
 * virtual display, while the rest of this device stays free. Built on the same encrypted video
 * stream as [ScreenMirror] ([ScreenStream]), but the source runs the chosen app on a new display
 * (with root) instead of mirroring the whole screen.
 *
 * Directions mirror [ScreenMirror]:
 * - castReq (viewer → host): please cast app <pkg> to me.
 * - castOffer (host → viewer): the app is running, connect to this port.
 * - castDeny (host → viewer): couldn't start (no root, app missing…).
 * - castEnd (either way): the cast is over.
 */
object AppCast {
    private const val TAG = "AppCast"

    data class Session(val id: String, val peer: String, val peerName: String, val pkg: String, val appLabel: String)

    /** One of this device's apps is running on [Session.peer]. */
    private val _casting = MutableStateFlow<Session?>(null)
    val casting: StateFlow<Session?> = _casting

    /** [Session.peer]'s app is open here. */
    private val _viewing = MutableStateFlow<Session?>(null)
    val viewing: StateFlow<Session?> = _viewing

    /** We asked [Session.peer] to cast one of its apps and are waiting. */
    private val _waiting = MutableStateFlow<Session?>(null)
    val waiting: StateFlow<Session?> = _waiting

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    fun canReach(id: String) = SyncEngine.localAddresses(id).isNotEmpty()

    // ------------------------------------------------------------------ casting one of our apps

    /** Run [pkg] on [peer] and stream it there. */
    fun cast(ctx: Context, peer: String, peerName: String, pkg: String, label: String) {
        _error.value = null
        startConsent(ctx, Session(UUID.randomUUID().toString(), peer, peerName, pkg, label), asked = false)
    }

    /** A media-projection token makes a trusted display the cast app renders on; then the service runs. */
    private fun startConsent(ctx: Context, s: Session, asked: Boolean) {
        val i = Intent(ctx, CaptureConsentActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("peer", s.peer).putExtra("name", s.peerName).putExtra("session", s.id)
            .putExtra("asked", asked).putExtra("cast", true).putExtra("pkg", s.pkg).putExtra("label", s.appLabel)
        ctx.startActivity(i)
    }

    /** The cast app is running and [AppCastService] is listening on [port]. */
    fun started(s: Session, port: Int) {
        _casting.value = s
        SyncEngine.sendTo(s.peer, JSONObject().put("t", "castOffer").put("session", s.id)
            .put("streamPort", port).put("label", s.appLabel))
    }

    fun failed(s: Session, reason: String, tellPeer: Boolean) {
        _error.value = reason
        if (tellPeer) SyncEngine.sendTo(s.peer, JSONObject().put("t", "castDeny").put("session", s.id).put("why", reason))
    }

    fun castingEnded(s: Session, tellPeer: Boolean) {
        if (_casting.value?.id == s.id) _casting.value = null
        if (tellPeer) SyncEngine.sendTo(s.peer, JSONObject().put("t", "castEnd").put("session", s.id))
    }

    fun stopCasting(ctx: Context) = AppCastService.stop(ctx)

    // ------------------------------------------------------------------ viewing a cast app

    /** Ask [peer] to cast [pkg] here. */
    fun requestCast(peer: String, peerName: String, pkg: String, label: String) {
        _error.value = null
        val s = Session(UUID.randomUUID().toString(), peer, peerName, pkg, label)
        _waiting.value = s
        SyncEngine.sendTo(peer, JSONObject().put("t", "castReq").put("session", s.id).put("pkg", pkg))
    }

    fun cancelWaiting() {
        val s = _waiting.value ?: return
        _waiting.value = null
        SyncEngine.sendTo(s.peer, JSONObject().put("t", "castEnd").put("session", s.id))
    }

    fun viewerOpened(s: Session?) { _viewing.value = s }

    fun stopViewing(s: Session) {
        if (_viewing.value?.id == s.id) _viewing.value = null
        SyncEngine.sendTo(s.peer, JSONObject().put("t", "castEnd").put("session", s.id))
    }

    fun viewerFailed(message: String) { _error.value = message }

    // ------------------------------------------------------------------ messages

    fun onMessage(ctx: Context, from: String, name: String, msg: JSONObject) {
        val session = msg.optString("session").ifEmpty { return }
        when (msg.optString("t")) {
            "castReq" -> {
                val pkg = msg.optString("pkg")
                val label = Mirror.appLabel(ctx, pkg)
                Log.i(TAG, "$name asks to run $pkg here")
                val s = Session(session, from, name, pkg, label)
                if (!SyncPrefs.useRoot(ctx)) return failed(s, "needs root on ${deviceSelf(ctx)}", tellPeer = true)
                startConsent(ctx, s, asked = true)
            }
            "castOffer" -> {
                val s = Session(session, from, name, "", msg.optString("label"))
                val asked = _waiting.value?.id == session
                _waiting.value = null
                val viewer = ScreenViewerActivity.intent(ctx, s.id, s.peer, s.peerName, msg.optInt("streamPort"), cast = true, title = s.appLabel)
                if (asked) runCatching { ctx.startActivity(viewer) } else postOffer(ctx, s, viewer)
            }
            "castDeny" -> if (_waiting.value?.id == session) {
                _waiting.value = null
                _error.value = "$name couldn't cast the app" + msg.optString("why").let { if (it.isNotEmpty()) " ($it)" else "" }
            }
            "castEnd" -> {
                if (_waiting.value?.id == session) _waiting.value = null
                if (_casting.value?.id == session) AppCastService.stop(ctx, tellPeer = false)
                if (_viewing.value?.id == session) ScreenViewerActivity.finishSession(session)
            }
        }
    }

    private const val CHANNEL = "app_cast_offer"
    private const val OFFER_ID = 0x5c4ee6

    private fun postOffer(ctx: Context, s: Session, viewer: Intent) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "App casting", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "A device is casting one of its apps to this one"
            })
        }
        val tap = PendingIntent.getActivity(ctx, OFFER_ID, viewer, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(OFFER_ID, Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_app_casting)
            .setContentTitle("${s.peerName} is casting ${s.appLabel}")
            .setContentText("Tap to use it here")
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setTimeoutAfter(60_000)
            .build())
    }

    private fun deviceSelf(ctx: Context) = SyncPrefs.deviceName(ctx)
}
