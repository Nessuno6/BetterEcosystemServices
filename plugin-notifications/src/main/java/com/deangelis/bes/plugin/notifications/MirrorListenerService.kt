package com.deangelis.bes.plugin.notifications

import android.app.Notification
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Intent
import android.media.session.MediaController
import android.os.Bundle
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.deangelis.bes.plugin.api.BesCoreClient
import com.deangelis.bes.plugin.api.BesPluginContract
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class MirrorListenerService : NotificationListenerService() {

    private val worker = Executors.newSingleThreadExecutor()

    private val sent = object : LinkedHashMap<String, Int>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?) = size > 300
    }

    override fun onListenerConnected() {
        instance = this
        NotifHub.init(this)
        BesCoreClient.ensureBound(applicationContext, BesPluginContract.Plugin.Notifications.id)
        BesCoreClient.wakeAndStart(applicationContext)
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

    private val players = ConcurrentHashMap<String, Pair<MediaController, MediaController.Callback>>()

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != packageName) shareIfNeeded(sbn)
        noteBridge(sbn)
        if (!shouldMirror(sbn)) return
        NotifPrefs.markSeen(this, sbn.packageName)
        if (!NotifPrefs.forwards(this, sbn.packageName)) return
        followPlayer(sbn)
        forward(sbn)
    }

    private val lastForward = ConcurrentHashMap<String, Long>()
    private val catchUp = ConcurrentHashMap.newKeySet<String>()
    private val handler by lazy { android.os.Handler(mainLooper) }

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
            markForReadingOnly(msg, sbn.packageName, NotifPrefs.allowed(this))
            val hash = msg.toString().hashCode()
            synchronized(sent) {
                if (sent[sbn.key] == hash) return@execute
                sent[sbn.key] = hash
            }
            val pkg = sbn.packageName
            NotifHub.sendForAppTracked(this, pkg, msg) { reached ->
                if (!msg.optBoolean("ongoing")) PcOutbox.missed(this, NotifHub.pcsFor(this, pkg) - reached, msg)
            }
            val targets = NotifHub.routeFor(this, pkg)
            History.record(this, History.Direction.Sent, null, NotifHub.recipientSummary(targets), msg)
        }
    }

    private fun shareIfNeeded(sbn: StatusBarNotification) {
        if (NotifPrefs.sharedWith(this).isEmpty()) return
        if (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        worker.execute {
            val e = sbn.notification.extras
            val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            val text = e.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            if (title.isNullOrBlank() && text.isNullOrBlank()) return@execute
            NotifHub.shareNotification(
                this,
                JSONObject()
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
        if (shouldMirror(sbn) && NotifPrefs.forwards(this, sbn.packageName)) forward(sbn)
    }

    fun mediaCommand(key: String, cmd: String, pos: Long) {
        val sbn = runCatching { activeNotifications }.getOrNull()?.firstOrNull { it.key == key } ?: return
        MediaMirror.execute(this, sbn.notification, cmd, pos)
    }

    fun pressAction(key: String, index: Int) {
        val sbn = runCatching { activeNotifications }.getOrNull()?.firstOrNull { it.key == key } ?: return
        val action = NowBar.action(sbn, index) ?: return
        runCatching { action.actionIntent.send() }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: RankingMap, reason: Int) {
        if (sbn.packageName == packageName) {
            if (Mirror.isMirror(sbn) && sbn.tag != null && reason in USER_DISMISS_REASONS) {
                if (Mirror.keepsOnDismiss(sbn)) Mirror.dismissedLocally(sbn.tag)
                else NotifHub.sendBack(this, sbn.tag, JSONObject().put("t", "dismiss"))
            }
            return
        }
        unfollowPlayer(sbn.key)
        lastForward.remove(sbn.key)
        val wasSent = synchronized(sent) { sent.remove(sbn.key) != null }
        if (!wasSent) return
        val userCleared = reason == REASON_CANCEL || reason == REASON_CANCEL_ALL || reason == REASON_GROUP_SUMMARY_CANCELED
        val t = if (userCleared && sbn.packageName in NotifPrefs.keepOnDismiss(this)) "detach" else "remove"
        BesCoreClient.send(this, JSONObject().put("t", t).put("key", sbn.key))
    }

    fun dismissOriginal(key: String) {
        if (key.isEmpty()) return
        val active = runCatching { activeNotifications.toList() }.getOrNull().orEmpty()
        val copy = active.firstOrNull { it.key == key }?.takeIf { bridgedFrom(it) != null }
        copy?.let { c -> sourcesOf(c, active).forEach { runCatching { cancelNotification(it.key) } } }
        runCatching { cancelNotification(key) }
        handler.postDelayed({
            val sbn = runCatching { activeNotifications }.getOrNull()?.firstOrNull { it.key == key } ?: return@postDelayed
            if (copy != null) {
                runCatching { snoozeNotification(key, BRIDGE_SNOOZE_MS) }
                return@postDelayed
            }
            synchronized(sent) { sent.remove(key) }
            if (shouldMirror(sbn) && NotifPrefs.forwards(this, sbn.packageName)) forward(sbn)
        }, 800)
    }

    private fun bridgedFrom(sbn: StatusBarNotification): String? =
        sbn.notification.contentIntent?.creatorPackage?.takeIf { it != sbn.packageName && it != "android" }

    private fun noteBridge(sbn: StatusBarNotification) {
        if (bridgedFrom(sbn) != null && NotifPrefs.markBridgeApp(this, sbn.packageName)) NotifHub.resync(this)
    }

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

    private fun smartReplies(key: String): List<CharSequence> {
        val r = Ranking()
        val found = runCatching { currentRanking.getRanking(key, r) }.getOrDefault(false)
        return if (found) r.smartReplies else emptyList()
    }

    private fun markForReadingOnly(msg: JSONObject, pkg: String, allowed: Set<String>) {
        if (pkg !in allowed) msg.put("show", false)
    }

    fun snapshot(): List<JSONObject> {
        if (!NotifPrefs.syncEnabled(this)) {
            synchronized(sent) { sent.clear() }
            return emptyList()
        }
        val allToPcs = NotifPrefs.allToPcs(this)
        val allowed = NotifPrefs.allowed(this)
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
        if (sbn.packageName == packageName || sbn.packageName == BesPluginContract.CORE_PACKAGE) return false
        if (!NotifPrefs.syncEnabled(this)) return false
        val flags = sbn.notification.flags
        if (flags and Notification.FLAG_GROUP_SUMMARY != 0) return false
        if (flags and Notification.FLAG_FOREGROUND_SERVICE != 0 && sbn.packageName in NotifPrefs.bridgeApps(this)) return false
        if (sbn.isOngoing || !sbn.isClearable) {
            return OngoingKind.of(this, sbn) in NotifPrefs.ongoingKinds(this)
        }
        if (flags and Notification.FLAG_LOCAL_ONLY != 0) return false
        return true
    }

    companion object {
        @Volatile var instance: MirrorListenerService? = null
            private set

        private const val ONGOING_INTERVAL_MS = 1000L
        private const val BRIDGE_SNOOZE_MS = 72 * 60 * 60 * 1000L
        private val USER_DISMISS_REASONS = setOf(REASON_CANCEL, REASON_CLICK, REASON_CANCEL_ALL, REASON_GROUP_SUMMARY_CANCELED)
    }
}
