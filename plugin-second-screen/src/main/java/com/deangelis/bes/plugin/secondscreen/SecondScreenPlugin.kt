package com.deangelis.bes.plugin.secondscreen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.deangelis.bes.plugin.api.BaseBesPluginService
import com.deangelis.bes.plugin.api.BesPluginContract
import com.deangelis.bes.plugin.api.PeerVia
import com.deangelis.bes.plugin.api.PluginSearchEntry
import com.deangelis.bes.ui.OneUiPluginActivity

class SecondScreenPluginService : BaseBesPluginService() {
    override val plugin = BesPluginContract.Plugin.SecondScreen

    override fun onCreate() {
        super.onCreate()
        SecondScreenPrefs.migrateLegacyOnce(this)
    }

    override fun hasRequiredPermissions(): Boolean = Privileged.enabled(this)

    override fun homeSubtitle(): String = when (val s = MiracastReceiver.state.value) {
        MiracastReceiver.State.Off -> if (Privileged.enabled(this)) "Wireless display ready when opened" else "Needs root or Shizuku"
        MiracastReceiver.State.Starting -> "Starting wireless display…"
        is MiracastReceiver.State.Waiting -> "Discoverable as ${s.name}"
        is MiracastReceiver.State.Connecting -> "Connecting…"
        is MiracastReceiver.State.Showing -> "Showing ${s.source}"
    }

    override fun searchEntries(): List<PluginSearchEntry> = listOf(
        PluginSearchEntry("Second screen", "Services · Second screen", "main", "miracast wireless display win+k dex"),
        PluginSearchEntry("Second screen settings", "Settings · Second screen", "settings", "resolution edid scaling shizuku root"),
    )

    override fun onCoreMessage(senderId: String, senderName: String, via: PeerVia, jsonPayload: String) = Unit
}

class SecondScreenPluginActivity : OneUiPluginActivity() {
    override val plugin = BesPluginContract.Plugin.SecondScreen

    @Composable
    override fun PluginContent(
        route: String,
        tick: Int,
        onNavigate: (String) -> Unit,
        onBack: () -> Unit,
        onOpenCoreGeneral: () -> Unit,
    ) {
        LaunchedEffect(Unit) { SecondScreenPrefs.migrateLegacyOnce(this@SecondScreenPluginActivity) }
        when (route) {
            "settings" -> ReceiverSettingsScreen(onBack = onBack)
            else -> SecondScreenScreen(
                tick = tick,
                onBack = onBack,
                onOpenSettings = { onNavigate("settings") },
            )
        }
    }
}
