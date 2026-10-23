package com.deangelis.notificationsync

import android.app.Notification
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Intent
import android.media.session.MediaController
import android.os.Bundle
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Sees every notification on this device. Forwards new/updated/removed ones to the peer, and
 * when the user dismisses one of our mirrors, asks the peer to dismiss the original.
 */
class MirrorListenerService : NotificationListenerService() {

    private val worker = Executors.newSingleThreadExecutor()

    /** key -> hash of what we last sent, to skip identical re-posts and know what the peer has. */
    private val sent = object : LinkedHashMap<String, Int>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?) = size > 300
    }

    override fun onListenerConnected() {
        instance = this
        SyncEngine.start(this)
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
        requestRebind(ComponentName(this, MirrorListenerService::class.java))
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        players.keys.toList().forEach(::unfollowPlayer)
        handler.removeCallbacksAndMessages(null)
        worker.shutdown()
        super.onDestroy()
    }

    /** Media sessions we follow, so seeks and play/pause reach the peer even when the notification doesn't change. */
    private val players = ConcurrentHashMap<String, Pair<MediaController, MediaController.Callback>>()

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        // Debug sharing (consented on the other side): stream every app's notifications, not just synced ones.
        if (sbn.packageName != packageName) shareIfNeeded(sbn)
        noteBridge(sbn)
        if (!shouldMirror(sbn)) return
        SyncPrefs.markSeen(this, sbn.packageName)
        if (!SyncPrefs.forwards(this, sbn.packageName)) return
        followPlayer(sbn)
        forward(sbn)
    }

    /** When each persistent notification was last forwarded, and which have a catch-up send queued. */
    private val lastForward = ConcurrentHashMap<String, Long>()
    private val catchUp = ConcurrentHashMap.newKeySet<String>()
    private val handler by lazy { android.os.Handler(mainLooper) }

    /**
     * Downloads, players and navigation can update several times a second. Forward those at most
     * once per [ONGOING_INTERVAL_MS]: the first change goes at once, the rest collapse into one
     * catch-up send of the latest state, which saves encoding, radio wake-ups and relay quota.
     */
    private fun throttled(sbn: StatusBarNotification): Boolean {
        if (!sbn.isOngoing) return false
        val key = sbn.key
        val now = SystemClock.elapsedRealtime()
        val wait = (lastForward[key] ?: 0L) + ONGOING_INTERVAL_MS - now
        if (wait <= 0) {
            lastForward[key] = now
            return false
        }
        if (catchUp.add(key)) handler.postDelayed({ catchUp.remove(key); refresh(key) }, wait)
        return true
    }

    private fun forward(sbn: StatusBarNotification) {
        if (throttled(sbn)) return
        worker.execute {
            val msg = Mirror.encode(this, sbn, smartReplies(sbn.key)) ?: return@execute
            markForReadingOnly(msg, sbn.packageName, SyncPrefs.allowed(this))
            val hash = msg.toString().hashCode()
            synchronized(sent) {
                if (sent[sbn.key] == hash) return@execute
                sent[sbn.key] = hash
            }
            // Routed to only the devices chosen for this app (all of them by default; just the PCs for the rest).
            // A PC it didn't reach (off, away) gets it later from the outbox, for its calendar and summary.
            val pkg = sbn.packageName
            SyncEngine.sendForAppTracked(pkg, msg) { reached ->
                if (!msg.optBoolean("ongoing")) PcOutbox.missed(this, SyncEngine.pcsFor(pkg) - reached, msg)
            }
            val targets = SyncEngine.routeFor(sbn.packageName)
            // Logged whether or not a device was reachable, with where it went (or "Not delivered").
            History.record(this, History.Direction.Sent, null, SyncEngine.recipientSummary(targets), msg)
        }
    }

    /** While another device has been granted sharing, forward this notification to it, any app. */
    private fun shareIfNeeded(sbn: StatusBarNotification) {
        if (SyncPrefs.sharedWith(this).isEmpty()) return
        if (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        worker.execute {
            val e = sbn.notification.extras
            val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            val text = e.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            if (title.isNullOrBlank() && text.isNullOrBlank()) return@execute
            SyncEngine.shareNotification(
                org.json.JSONObject()
                    .put("pkg", sbn.packageName)
                    .put("app", Mirror.appLabel(this, sbn.packageName))
                    .put("title", title ?: "")
                    .put("text", text ?: "")
            )
        }
    }

    private fun followPlayer(sbn: StatusBarNotification) {
        val controller = MediaMirror.controller(this, sbn.notification) ?: return
        if (players[sbn.key]?.first?.sessionToken == controller.sessionToken) return
        unfollowPlayer(sbn.key)
        val key = sbn.key
        val cb = object : MediaController.Callback() {
            override fun onPlaybackStateChanged(state: android.media.session.PlaybackState?) = refresh(key)
            override fun onMetadataChanged(metadata: android.media.MediaMetadata?) = refresh(key)
            override fun onSessionDestroyed() = unfollowPlayer(key)
        }
        controller.registerCallback(cb, android.os.Handler(mainLooper))
        players[key] = controller to cb
    }

    private fun unfollowPlayer(key: String) {
        players.remove(key)?.let { (c, cb) -> c.unregisterCallback(cb) }
    }

    private fun refresh(key: String) {
        val sbn = runCatching { activeNotifications }.getOrNull()?.firstOrNull { it.key == key } ?: return
        if (shouldMirror(sbn) && SyncPrefs.forwards(this, sbn.packageName)) forward(sbn)
    }

    /** A button on the peer's mirrored player (play, pause, next, seek…). */
    fun mediaCommand(key: String, cmd: String, pos: Long) {
        val sbn = runCatching { activeNotifications }.getOrNull()?.firstOrNull { it.key == key } ?: return
        MediaMirror.execute(this, sbn.notification, cmd, pos)
    }

    /** A button pressed on the peer's mirror of a Now Bar item (Pause, Cancel…): press it here, on the original. */
    fun pressAction(key: String, index: Int) {
        val sbn = runCatching { activeNotifications }.getOrNull()?.firstOrNull { it.key == key } ?: return
        val action = NowBar.action(sbn, index) ?: return
        runCatching { action.actionIntent.send() }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: RankingMap, reason: Int) {
        if (sbn.packageName == packageName) {
            // The user swiped/tapped/cleared one of our mirrors: dismiss the original on the peer.
            // If the original can't be dismissed there (calls, players…), the peer sends it back.
            if (Mirror.isMirror(sbn) && sbn.tag != null && reason in USER_DISMISS_REASONS) {
                if (Mirror.keepsOnDismiss(sbn)) Mirror.dismissedLocally(sbn.tag)
                else SyncEngine.sendBack(sbn.tag, JSONObject().put("t", "dismiss"))
            }
            return
        }
        unfollowPlayer(sbn.key)
        lastForward.remove(sbn.key)
        val wasSent = synchronized(sent) { sent.remove(sbn.key) != null }
        if (!wasSent) return
        // Swiped away / cleared by the user here, and this app keeps mirrors: the peer holds on to its copy.
        // If the app removed it itself (e.g. the chat was read), the mirror goes too.
        val userCleared = reason == REASON_CANCEL || reason == REASON_CANCEL_ALL || reason == REASON_GROUP_SUMMARY_CANCELED
        val t = if (userCleared && sbn.packageName in SyncPrefs.keepOnDismiss(this)) "detach" else "remove"
        SyncEngine.send(JSONObject().put("t", t).put("key", sbn.key))
    }

    /**
     * The peer's user dismissed our notification over there. Persistent ones are only as
     * dismissible as here: if the system refused (calls, media, some services), re-send it so the
     * mirror comes back.
     *
     * A bridged copy (see [bridgedFrom]) is dismissed through the notification it copied, as if
     * the user had dismissed that one here: the bridge app then removes its copy itself. If the
     * original is already gone (LiveBridge's "Remove original message"), the copy is hidden instead.
     */
    fun dismissOriginal(key: String) {
        if (key.isEmpty()) return
        val active = runCatching { activeNotifications.toList() }.getOrNull().orEmpty()
        val copy = active.firstOrNull { it.key == key }?.takeIf { bridgedFrom(it) != null }
        copy?.let { c -> sourcesOf(c, active).forEach { runCatching { cancelNotification(it.key) } } }
        runCatching { cancelNotification(key) }
        handler.postDelayed({
            val sbn = runCatching { activeNotifications }.getOrNull()?.firstOrNull { it.key == key } ?: return@postDelayed
            if (copy != null) {
                // Bridges post their copies as ongoing Live Updates, which listeners can't cancel,
                // but can snooze. The copy follows its original anyway, so this is what "dismissed" means.
                runCatching { snoozeNotification(key, BRIDGE_SNOOZE_MS) }
                return@postDelayed
            }
            synchronized(sent) { sent.remove(key) }
            if (shouldMirror(sbn) && SyncPrefs.forwards(this, sbn.packageName)) forward(sbn)
        }, 800)
    }

    /**
     * The app whose notification [sbn] is a copy of, or null. Bridges like LiveBridge re-post another
     * app's notification (to make it a Live Update) and keep its tap action, a PendingIntent that
     * only the original app could have created.
     */
    private fun bridgedFrom(sbn: StatusBarNotification): String? =
        sbn.notification.contentIntent?.creatorPackage?.takeIf { it != sbn.packageName && it != "android" }

    /**
     * Learns which apps are bridges from their copies. The first time one is spotted, re-send the
     * full set so its keep-alive notification, if it was already synced, disappears from the others.
     */
    private fun noteBridge(sbn: StatusBarNotification) {
        if (bridgedFrom(sbn) != null && SyncPrefs.markBridgeApp(this, sbn.packageName)) SyncEngine.resync()
    }

    /** The notifications [copy] was made from that are still showing: same tap action, or same app and text. */
    private fun sourcesOf(copy: StatusBarNotification, active: List<StatusBarNotification>): List<StatusBarNotification> {
        val app = bridgedFrom(copy) ?: return emptyList()
        val n = copy.notification
        fun text(s: StatusBarNotification, k: String) = s.notification.extras.getCharSequence(k)?.toString()
        return active.filter { s ->
            s.packageName == app && s.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 && (
                s.notification.contentIntent == n.contentIntent ||
                    (text(s, Notification.EXTRA_TITLE) == text(copy, Notification.EXTRA_TITLE) &&
                        text(s, Notification.EXTRA_TEXT) == text(copy, Notification.EXTRA_TEXT))
                )
        }
    }

    /**
     * The user replied to our mirror on the peer: fill in the original notification's reply
     * field and fire it, exactly as if they had typed into it here. Returns false if it's gone.
     */
    fun reply(key: String, text: String): Boolean {
        val sbn = runCatching { activeNotifications }.getOrNull()?.firstOrNull { it.key == key } ?: return false
        val action = Mirror.replyAction(sbn.notification) ?: return false
        val inputs = action.remoteInputs
        val results = Bundle().apply {
            inputs.filter { it.allowFreeFormInput }.forEach { putCharSequence(it.resultKey, text) }
        }
        val intent = Intent()
        RemoteInput.addResultsToIntent(inputs, intent, results)
        RemoteInput.setResultsSource(intent, RemoteInput.SOURCE_FREE_FORM_INPUT)
        return runCatching { action.actionIntent.send(this, 0, intent) }.isSuccess
    }

    /** System-generated suggestions (Android's own smart replies), when the device provides them. */
    private fun smartReplies(key: String): List<CharSequence> {
        val r = Ranking()
        val found = runCatching { currentRanking.getRanking(key, r) }.getOrDefault(false)
        return if (found) r.smartReplies else emptyList()
    }

    /**
     * An app not chosen to sync only goes to the PCs because of "All notifications to your PCs", for
     * Smart Calendar Sync and the summary: they keep it without showing it.
     */
    private fun markForReadingOnly(msg: org.json.JSONObject, pkg: String, allowed: Set<String>) {
        if (pkg !in allowed) msg.put("show", false)
    }

    /** Everything currently on screen that the peer should be showing (or, for the PCs, reading). */
    fun snapshot(): List<JSONObject> {
        if (!SyncPrefs.syncEnabled(this)) {
            synchronized(sent) { sent.clear() }
            return emptyList()
        }
        val allToPcs = SyncPrefs.allToPcs(this)
        val allowed = SyncPrefs.allowed(this)
        val active = runCatching { activeNotifications }.getOrNull() ?: return emptyList()
        active.forEach(::noteBridge)
        val items = active
            .filter { shouldMirror(it) && (allToPcs || it.packageName in allowed) }
            .onEach { followPlayer(it) }
            .mapNotNull { sbn -> Mirror.encode(this, sbn, smartReplies(sbn.key))?.also { markForReadingOnly(it, sbn.packageName, allowed) } }
        synchronized(sent) {
            sent.clear()
            items.forEach { sent[it.getString("key")] = it.toString().hashCode() }
        }
        return items
    }

    private fun shouldMirror(sbn: StatusBarNotification): Boolean {
        if (sbn.packageName == packageName) return false
        if (!SyncPrefs.syncEnabled(this)) return false
        val flags = sbn.notification.flags
        if (flags and Notification.FLAG_GROUP_SUMMARY != 0) return false
        // A bridge app's own "keep me running" notification (e.g. LiveBridge's background mode)
        // isn't something to see on another device; its copies of other apps' notifications are.
        if (flags and Notification.FLAG_FOREGROUND_SERVICE != 0 && sbn.packageName in SyncPrefs.bridgeApps(this)) return false
        if (sbn.isOngoing || !sbn.isClearable) {
            // LOCAL_ONLY is ignored here: apps like Maps set it on navigation just to keep it off
            // watches, and persistent kinds are an explicit opt-in anyway.
            return OngoingKind.of(this, sbn) in SyncPrefs.ongoingKinds(this)
        }
        if (flags and Notification.FLAG_LOCAL_ONLY != 0) return false
        return true
    }

    companion object {
        @Volatile var instance: MirrorListenerService? = null
            private set

        private const val ONGOING_INTERVAL_MS = 1000L

        /** How long a dismissed bridged copy stays hidden; LiveBridge drops its copies after 72 h anyway. */
        private const val BRIDGE_SNOOZE_MS = 72 * 60 * 60 * 1000L

        // Swiping a whole group away reaches each child as GROUP_SUMMARY_CANCELED.
        private val USER_DISMISS_REASONS = setOf(REASON_CANCEL, REASON_CLICK, REASON_CANCEL_ALL, REASON_GROUP_SUMMARY_CANCELED)
    }
}
