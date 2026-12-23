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

object AppCast {
    private const val TAG = "AppCast"
    private const val LEASE_CAST = "sharing:cast_host"
    private const val LEASE_VIEW = "sharing:cast_view"
    private const val LEASE_WAIT = "sharing:cast_wait"

    data class Session(val id: String, val peer: String, val peerName: String, val pkg: String, val appLabel: String)

    private val _casting = MutableStateFlow<Session?>(null)
    val casting: StateFlow<Session?> = _casting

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

    fun cast(ctx: Context, peer: String, peerName: String, pkg: String, label: String) {
        _error.value = null
        AppCastService.start(ctx, Session(UUID.randomUUID().toString(), peer, peerName, pkg, label))
    }

    fun started(ctx: Context, s: Session, port: Int) {
        _casting.value = s
        BesCoreClient.setDirectStreamSession(ctx, LEASE_CAST, s.peer, true)
        BesCoreClient.sendTo(ctx, s.peer, JSONObject().put("t", "castOffer").put("session", s.id)
            .put("streamPort", port).put("label", s.appLabel))
    }

    fun failed(ctx: Context, s: Session, reason: String, tellPeer: Boolean) {
        _error.value = reason
        if (tellPeer) BesCoreClient.sendTo(ctx, s.peer, JSONObject().put("t", "castDeny").put("session", s.id).put("why", reason))
    }

    fun castingEnded(ctx: Context, s: Session, tellPeer: Boolean, switching: Boolean = false) {
        if (_casting.value?.id == s.id) _casting.value = null
        if (!switching) BesCoreClient.setDirectStreamSession(ctx, LEASE_CAST, s.peer, false)
        if (tellPeer) BesCoreClient.sendTo(ctx, s.peer, JSONObject().put("t", "castEnd").put("session", s.id).put("switching", switching))
    }

    fun stopCasting(ctx: Context) = AppCastService.stop(ctx)

    fun requestCast(ctx: Context, peer: String, peerName: String, pkg: String, label: String) {
        _error.value = null
        val s = Session(UUID.randomUUID().toString(), peer, peerName, pkg, label)
        _waiting.value = s
        BesCoreClient.setDirectStreamSession(ctx, LEASE_WAIT, peer, true)
        BesCoreClient.sendTo(ctx, peer, JSONObject().put("t", "castReq").put("session", s.id).put("pkg", pkg))
    }

    fun cancelWaiting(ctx: Context) {
        val s = _waiting.value ?: return
        _waiting.value = null
        BesCoreClient.setDirectStreamSession(ctx, LEASE_WAIT, s.peer, false)
        BesCoreClient.sendTo(ctx, s.peer, JSONObject().put("t", "castEnd").put("session", s.id))
    }

    @Volatile private var lastViewedPeer: String? = null
    @Volatile private var lastViewedAt = 0L
    private const val REOPEN_WINDOW_MS = 15_000L

    fun viewerOpened(ctx: Context, s: Session?) {
        val prev = _viewing.value
        _viewing.value = s
        if (s != null) {
            lastViewedPeer = s.peer
            lastViewedAt = System.currentTimeMillis()
            BesCoreClient.setDirectStreamSession(ctx, LEASE_VIEW, s.peer, true)
        } else if (prev != null) {
            BesCoreClient.setDirectStreamSession(ctx, LEASE_VIEW, prev.peer, false)
        }
    }

    fun stopViewing(ctx: Context, s: Session) {
        if (_viewing.value?.id == s.id) _viewing.value = null
        lastViewedPeer = s.peer
        lastViewedAt = System.currentTimeMillis()
        BesCoreClient.setDirectStreamSession(ctx, LEASE_VIEW, s.peer, false)
        BesCoreClient.sendTo(ctx, s.peer, JSONObject().put("t", "castEnd").put("session", s.id))
    }

    fun viewerFailed(message: String) { _error.value = message }

    fun onMessage(ctx: Context, from: String, name: String, msg: JSONObject) {
        val session = msg.optString("session").ifEmpty { return }
        when (msg.optString("t")) {
            "castReq" -> {
                val pkg = msg.optString("pkg")
                val label = SharingAppInfo.label(ctx, pkg)
                Log.i(TAG, "$name asks to run $pkg here")
                val s = Session(session, from, name, pkg, label)
                if (!Privileged.enabled(ctx)) return failed(ctx, s, "needs root or Shizuku on ${BesCoreClient.deviceName(ctx)}", tellPeer = true)
                AppCastService.start(ctx, s)
            }
            "castOffer" -> {
                val s = Session(session, from, name, "", msg.optString("label"))
                val asked = _waiting.value?.id == session
                _waiting.value = null
                BesCoreClient.setDirectStreamSession(ctx, LEASE_WAIT, from, false)
                val port = msg.optInt("streamPort")
                if (ScreenViewerActivity.switchSession(from, s.id, port, s.appLabel)) return
                val viewer = ScreenViewerActivity.intent(ctx, s.id, s.peer, s.peerName, port, cast = true, title = s.appLabel)
                val switched = from == lastViewedPeer && System.currentTimeMillis() - lastViewedAt < REOPEN_WINDOW_MS
                if (asked || switched) {
                    val opened = ScreenViewerActivity.open(ctx, viewer)
                    if (!opened) postOffer(ctx, s, viewer)
                } else {
                    postOffer(ctx, s, viewer)
                }
            }
            "castDeny" -> if (_waiting.value?.id == session) {
                _waiting.value = null
                BesCoreClient.setDirectStreamSession(ctx, LEASE_WAIT, from, false)
                _error.value = "$name couldn't cast the app" + msg.optString("why").let { if (it.isNotEmpty()) " ($it)" else "" }
            }
            "castEnd" -> {
                if (_waiting.value?.id == session) {
                    _waiting.value = null
                    BesCoreClient.setDirectStreamSession(ctx, LEASE_WAIT, from, false)
                }
                if (_casting.value?.id == session) AppCastService.stop(ctx, tellPeer = false)
                if (_viewing.value?.id == session && !msg.optBoolean("switching")) ScreenViewerActivity.finishSession(session)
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
        val tap = PendingIntent.getActivity(ctx, OFFER_ID, viewer, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT, ScreenViewerActivity.launchOptions(ctx))
        nm.notify(OFFER_ID, Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(UiR.drawable.ic_app_casting)
            .setContentTitle("${s.peerName} is casting ${s.appLabel}")
            .setContentText("Tap to use it here")
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setTimeoutAfter(60_000)
            .build())
    }

    fun cancelOffer(ctx: Context) = ctx.getSystemService(NotificationManager::class.java).cancel(OFFER_ID)
}
