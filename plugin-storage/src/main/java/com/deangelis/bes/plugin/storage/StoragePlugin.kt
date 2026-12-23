package com.deangelis.bes.plugin.storage

import androidx.compose.runtime.Composable
import com.deangelis.bes.plugin.api.BaseBesPluginService
import com.deangelis.bes.plugin.api.BesPluginContract
import com.deangelis.bes.plugin.api.PeerVia
import com.deangelis.bes.plugin.api.PluginSearchEntry
import com.deangelis.bes.ui.OneUiPluginActivity
import org.json.JSONObject

class StoragePluginService : BaseBesPluginService() {
    override val plugin = BesPluginContract.Plugin.Storage

    override fun onCreate() {
        super.onCreate()
        StoragePrefs.migrateFromCoreIfNeeded(applicationContext)
    }

    override fun hasRequiredPermissions(): Boolean = FileServer.available()

    override fun homeSubtitle(): String = when {
        !StoragePrefs.share(this) -> "Browse other devices over Wi-Fi"
        FileServer.available() -> "Sharing internal storage on Wi-Fi"
        else -> "All files access needed"
    }

    override fun searchEntries(): List<PluginSearchEntry> = listOf(
        PluginSearchEntry("Storage", "Services", "main", "files browse transfer wayfinder wifi"),
        PluginSearchEntry("Let your devices browse this one", "Storage", "settings", "storage share all files access"),
    )

    override fun onCoreMessage(senderId: String, senderName: String, via: PeerVia, jsonPayload: String) {
        val msg = runCatching { JSONObject(jsonPayload) }.getOrNull() ?: return
        FileShare.onMessage(applicationContext, senderId, senderName, msg)
    }

    override fun onUnpaired() {
        FileShare.closeSession(tellPeer = false)
    }
}

class StoragePluginActivity : OneUiPluginActivity() {
    override val plugin = BesPluginContract.Plugin.Storage

    @Composable
    override fun PluginContent(
        route: String,
        tick: Int,
        onNavigate: (String) -> Unit,
        onBack: () -> Unit,
        onOpenCoreGeneral: () -> Unit,
    ) {
        StoragePrefs.migrateFromCoreIfNeeded(applicationContext)
        when (route) {
            "settings" -> FilesSettingsScreen(tick = tick, onBack = onBack)
            else -> FilesScreen(tick = tick, onBack = onBack, onOpenSettings = { onNavigate("settings") })
        }
    }
}
