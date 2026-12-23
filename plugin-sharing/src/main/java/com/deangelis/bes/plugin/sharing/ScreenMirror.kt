package com.deangelis.bes.plugin.sharing

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import com.deangelis.bes.plugin.api.BesCoreClient
import com.deangelis.bes.ui.R as UiR
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.util.UUID

object ScreenMirror {
    private const val TAG = "ScreenMirror"
    private const val CHANNEL = "screen"
    private const val REQUEST_ID = 0x5c4ee1
    private const val OFFER_ID = 0x5c4ee2
    private const val LEASE_SHARE = "sharing:mirror_share"
    private const val LEASE_VIEW = "sharing:mirror_view"
    private const val LEASE_WAIT = "sharing:mirror_wait"

    data class Session(val id: String, val peer: String, val peerName: String)

    private val _sharing = MutableStateFlow<Session?>(null)
    val sharing: StateFlow<Session?> = _sharing

    private val _viewing = MutableStateFlow<Session?>(null)
    val viewing: StateFlow<Session?> = _viewing

    private val _waiting = MutableStateFlow<Session?>(null)
    val waiting: StateFlow<Session?> = _waiting

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    fun canReach(ctx: Context, id: String): Boolean {
        val peer = BesCoreClient.state.value.peers[id]
        return peer?.isLocalLink == true || BesCoreClient.peerAddresses(ctx, id).isNotEmpty()
    }

    fun share(ctx: Context, peer: String, peerName: String) {
        _error.value = null
        startConsent(ctx, Session(UUID.randomUUID().toString(), peer, peerName), asked = false)
    }

    private fun startConsent(ctx: Context, s: Session, asked: Boolean) {
        val i = consentIntent(ctx, s, asked)
        if (Privileged.enabled(ctx)) {
            fun q(v: String) = "'${v.replace("'", "'\\''")}'"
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

    fun declined(ctx: Context, s: Session, asked: Boolean) {
        if (asked) BesCoreClient.sendTo(ctx, s.peer, JSONObject().put("t", "screenDeny").put("session", s.id))
    }

    fun started(ctx: Context, s: Session, port: Int) {
        _sharing.value = s
        BesCoreClient.setDirectStreamSession(ctx, LEASE_SHARE, s.peer, true)
        BesCoreClient.sendTo(ctx, s.peer, JSONObject().put("t", "screenOffer").put("session", s.id).put("streamPort", port))
    }

    fun sharingEnded(ctx: Context, s: Session, tellPeer: Boolean) {
        if (_sharing.value?.id == s.id) _sharing.value = null
        BesCoreClient.setDirectStreamSession(ctx, LEASE_SHARE, s.peer, false)
        if (tellPeer) BesCoreClient.sendTo(ctx, s.peer, JSONObject().put("t", "screenEnd").put("session", s.id))
    }

    fun stopSharing(ctx: Context) = ScreenShareService.stop(ctx)

    fun requestView(ctx: Context, peer: String, peerName: String) {
        _error.value = null
        val s = Session(UUID.randomUUID().toString(), peer, peerName)
        _waiting.value = s
        BesCoreClient.setDirectStreamSession(ctx, LEASE_WAIT, peer, true)
        BesCoreClient.sendTo(ctx, peer, JSONObject().put("t", "screenReq").put("session", s.id))
    }

    fun cancelWaiting(ctx: Context) {
        val s = _waiting.value ?: return
        _waiting.value = null
        BesCoreClient.setDirectStreamSession(ctx, LEASE_WAIT, s.peer, false)
        BesCoreClient.sendTo(ctx, s.peer, JSONObject().put("t", "screenEnd").put("session", s.id))
    }

    fun viewerOpened(ctx: Context, s: Session?) {
        val prev = _viewing.value
        _viewing.value = s
        if (s != null) {
            BesCoreClient.setDirectStreamSession(ctx, LEASE_VIEW, s.peer, true)
        } else if (prev != null) {
            BesCoreClient.setDirectStreamSession(ctx, LEASE_VIEW, prev.peer, false)
        }
    }

    fun stopViewing(ctx: Context, s: Session) {
        if (_viewing.value?.id == s.id) _viewing.value = null
        BesCoreClient.setDirectStreamSession(ctx, LEASE_VIEW, s.peer, false)
        BesCoreClient.sendTo(ctx, s.peer, JSONObject().put("t", "screenEnd").put("session", s.id))
    }

    fun viewerFailed(message: String) {
        _error.value = message
    }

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
                BesCoreClient.setDirectStreamSession(ctx, LEASE_WAIT, from, false)
                val port = msg.optInt("streamPort")
                Log.i(TAG, "$name is sharing its screen on port $port")
                val viewer = ScreenViewerActivity.intent(ctx, s, port)
                if (!asked || !ScreenViewerActivity.open(ctx, viewer)) postOffer(ctx, s, viewer)
            }
            "screenDeny" -> if (_waiting.value?.id == session) {
                _waiting.value = null
                BesCoreClient.setDirectStreamSession(ctx, LEASE_WAIT, from, false)
                _error.value = "$name didn't share its screen"
            }
            "screenEnd" -> {
                cancelNotices(ctx)
                if (_waiting.value?.id == session) {
                    _waiting.value = null
                    BesCoreClient.setDirectStreamSession(ctx, LEASE_WAIT, from, false)
                }
                if (_sharing.value?.id == session) ScreenShareService.stop(ctx, tellPeer = false)
                if (_viewing.value?.id == session) ScreenViewerActivity.finishSession(session)
            }
        }
    }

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
            .setSmallIcon(UiR.drawable.ic_screen_mirroring)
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
            .setSmallIcon(UiR.drawable.ic_screen_mirroring)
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
