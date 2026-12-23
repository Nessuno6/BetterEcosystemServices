package com.deangelis.bes.plugin.sharing

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.deangelis.bes.plugin.api.BaseBesPluginService
import com.deangelis.bes.plugin.api.BesPluginContract
import com.deangelis.bes.plugin.api.PeerVia
import com.deangelis.bes.plugin.api.PluginSearchEntry
import com.deangelis.bes.ui.OneUiPluginActivity
import org.json.JSONObject

class SharingPluginService : BaseBesPluginService() {
    override val plugin = BesPluginContract.Plugin.Sharing

    override fun onCreate() {
        super.onCreate()
        SharingPrefs.migrateLegacyOnce(this)
    }

    override fun hasRequiredPermissions(): Boolean = true

    override fun homeSubtitle(): String = when {
        ScreenMirror.sharing.value != null -> "Sharing this screen with ${ScreenMirror.sharing.value!!.peerName}"
        ScreenMirror.viewing.value != null -> "Watching ${ScreenMirror.viewing.value!!.peerName}"
        AppCast.casting.value != null -> "Casting ${AppCast.casting.value!!.appLabel}"
        AppCast.viewing.value != null -> "Using ${AppCast.viewing.value!!.appLabel}"
        else -> "Screen mirroring & app casting ready"
    }

    override fun searchEntries(): List<PluginSearchEntry> = listOf(
        PluginSearchEntry("Screen sharing", "Services · Screen sharing", "main", "mirror screen share app cast stream"),
        PluginSearchEntry("Screen sharing settings", "Settings · Screen sharing", "settings", "quality 720p 1080p audio remote control popup shizuku root"),
    )

    override fun onCoreMessage(senderId: String, senderName: String, via: PeerVia, jsonPayload: String) {
        val msg = runCatching { JSONObject(jsonPayload) }.getOrNull() ?: return
        when (msg.optString("t")) {
            "screenReq", "screenOffer", "screenDeny", "screenEnd" ->
                ScreenMirror.onMessage(this, senderId, senderName, msg)
            "castReq", "castOffer", "castDeny", "castEnd" ->
                AppCast.onMessage(this, senderId, senderName, msg)
        }
    }
}

class SharingPluginActivity : OneUiPluginActivity() {
    override val plugin = BesPluginContract.Plugin.Sharing

    @Composable
    override fun PluginContent(
        route: String,
        tick: Int,
        onNavigate: (String) -> Unit,
        onBack: () -> Unit,
        onOpenCoreGeneral: () -> Unit,
    ) {
        LaunchedEffect(Unit) { SharingPrefs.migrateLegacyOnce(this@SharingPluginActivity) }
        when (route) {
            "settings" -> SharingSettingsScreen(tick = tick, onBack = onBack, onOpenCoreGeneral = onOpenCoreGeneral)
            else -> ScreenSharingScreen(
                tick = tick,
                onBack = onBack,
                onOpenSettings = { onNavigate("settings") },
                onOpenCoreGeneral = onOpenCoreGeneral,
            )
        }
    }
}
