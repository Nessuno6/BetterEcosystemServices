package com.deangelis.bes.plugin.notifications

import android.Manifest
import android.app.NotificationManager
import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.core.content.ContextCompat
import com.deangelis.bes.plugin.api.BaseBesPluginService
import com.deangelis.bes.plugin.api.BesPluginContract
import com.deangelis.bes.plugin.api.PeerVia
import com.deangelis.bes.plugin.api.PluginSearchEntry
import com.deangelis.bes.ui.OneUiPluginActivity
import org.json.JSONObject

class NotificationsPluginActivity : OneUiPluginActivity() {
    override val plugin = BesPluginContract.Plugin.Notifications

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) Sharing.lockFolder()
    }

    @Composable
    override fun PluginContent(
        route: String,
        tick: Int,
        onNavigate: (String) -> Unit,
        onBack: () -> Unit,
        onOpenCoreGeneral: () -> Unit,
    ) {
        LaunchedEffect(Unit) { NotifHub.init(applicationContext) }
        LaunchedEffect(route) { if (route != "sharedfolder") Sharing.lockFolder() }

        when (route) {
            "apps" -> AppsScreen(onBack = onBack)
            "persistent" -> PersistentScreen(tick = tick, onBack = onBack)
            "history" -> HistoryScreen(onBack = onBack)
            "watch" -> WatchCompanionScreen(onBack = onBack)
            "settings", "set_notifications", "dev", "dev_notifications" -> NotificationSettingsScreen(
                tick = tick,
                onBack = onBack,
                onOpenNotifAccess = { onNavigate("notifaccess") },
                onOpenWatch = { onNavigate("watch") },
            )
            "notifaccess" -> NotifAccessScreen(onBack = onBack, onOpenFolder = { onNavigate("sharedfolder") })
            "sharedfolder" -> SharedFolderScreen(onBack = onBack)
            else -> NotificationSyncScreen(
                tick = tick,
                onBack = onBack,
                onOpenApps = { onNavigate("apps") },
                onOpenPersistent = { onNavigate("persistent") },
                onOpenHistory = { onNavigate("history") },
                onOpenWatch = { onNavigate("watch") },
                onOpenSettings = { onNavigate("settings") },
                onOpenGeneral = onOpenCoreGeneral,
            )
        }
        ShareRequestPrompt()
    }
}

class NotificationsPluginService : BaseBesPluginService() {
    override val plugin = BesPluginContract.Plugin.Notifications

    override fun hasRequiredPermissions(): Boolean {
        val nm = getSystemService(NotificationManager::class.java)
        val listenerOk = nm.isNotificationListenerAccessGranted(ComponentName(this, MirrorListenerService::class.java))
        val postOk = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        return listenerOk && postOk
    }

    override fun onCoreMessage(senderId: String, senderName: String, via: PeerVia, jsonPayload: String) {
        val msg = runCatching { JSONObject(jsonPayload) }.getOrNull() ?: return
        NotifHub.onMessage(this, senderId, senderName, msg)
    }

    override fun onPeerHello(peerId: String, peerName: String, isPc: Boolean) {
        NotifHub.onPeerHello(this, peerId)
    }

    override fun onPeerRemoved(peerId: String) {
        NotifHub.onPeerRemoved(this, peerId)
    }

    override fun onPeerEnabledChanged(peerId: String, enabled: Boolean) {
        NotifHub.onPeerEnabledChanged(this, peerId, enabled)
    }

    override fun onCoreStarted() {
        NotifHub.init(this)
    }

    override fun onUnpaired() {
        NotifHub.onUnpaired(this)
    }

    override fun homeSubtitle(): String {
        NotifHub.init(this)
        val nm = getSystemService(NotificationManager::class.java)
        val listenerOk = nm.isNotificationListenerAccessGranted(ComponentName(this, MirrorListenerService::class.java))
        if (!listenerOk) return "Finish setup"
        if (!NotifPrefs.syncEnabled(this)) return "Paused"
        val count = NotifPrefs.allowed(this).size
        return when (count) {
            0 -> "No apps selected"
            1 -> "1 app"
            else -> "$count apps"
        }
    }

    override fun searchEntries(): List<PluginSearchEntry> = listOf(
        PluginSearchEntry(
            title = "Notification sync",
            path = "Services",
            route = "main",
            keywords = "notifications mirror notifiche now bar",
        ),
        PluginSearchEntry(
            title = "Apps to sync",
            path = "Notification sync",
            route = "apps",
            keywords = "apps whitelist filter per-app routing",
        ),
        PluginSearchEntry(
            title = "Persistent notifications",
            path = "Notification sync",
            route = "persistent",
            keywords = "ongoing media timers live now bar",
        ),
        PluginSearchEntry(
            title = "Notification history",
            path = "Notification sync",
            route = "history",
            keywords = "history log cronologia",
        ),
        PluginSearchEntry(
            title = "AI reply suggestions & remote volume",
            path = "Notification sync",
            route = "settings",
            keywords = "replies risposte gemini nano volume media",
        ),
        PluginSearchEntry(
            title = "Galaxy Watch companion",
            path = "Notification sync",
            route = "watch",
            keywords = "watch wear os now bar install youtube icon companion",
        ),
    )

    override fun handlePluginCall(callerPackage: String, method: String, argsJson: String): String {
        NotifHub.init(this)
        val args = runCatching { JSONObject(argsJson) }.getOrDefault(JSONObject())
        return when (method) {
            "get_pc_outbox_status" -> JSONObject()
                .put("allToPcs", NotifPrefs.allToPcs(this))
                .put("waiting", PcOutbox.waiting.value)
                .toString()
            "set_all_to_pcs" -> {
                val enabled = args.optBoolean("enabled", false)
                NotifPrefs.setAllToPcs(this, enabled)
                NotifHub.resync(this)
                JSONObject().put("ok", true).toString()
            }
            else -> super.handlePluginCall(callerPackage, method, argsJson)
        }
    }
}
