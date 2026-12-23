package com.deangelis.bes.plugin.calendar

import androidx.compose.runtime.Composable
import com.deangelis.bes.plugin.api.BaseBesPluginService
import com.deangelis.bes.plugin.api.BesCoreClient
import com.deangelis.bes.plugin.api.BesPluginContract
import com.deangelis.bes.plugin.api.PeerVia
import com.deangelis.bes.plugin.api.PluginSearchEntry
import com.deangelis.bes.ui.OneUiPluginActivity
import org.json.JSONObject

class CalendarPluginService : BaseBesPluginService() {
    override val plugin = BesPluginContract.Plugin.Calendar

    override fun onCreate() {
        super.onCreate()
        Summaries.load(this)
    }

    override fun hasRequiredPermissions(): Boolean = PhoneCalendar.granted(this)

    override fun homeSubtitle(): String {
        val core = BesCoreClient.state.value
        val pcs = core.peers.values.filter { it.pc && it.active }
        val online = pcs.firstOrNull { core.via(it.id) != PeerVia.Offline }
        val count = Summaries.entries.value.size
        return when {
            online != null -> if (count > 0) "Connected to ${online.name} · $count summaries" else "Connected to ${online.name}"
            pcs.isNotEmpty() -> "PC offline"
            else -> "Pair your PC to review plans & daily summaries"
        }
    }

    override fun searchEntries(): List<PluginSearchEntry> = listOf(
        PluginSearchEntry("Smart Calendar Sync", "Services · Smart Calendar Sync", "main", "calendar review plans summary"),
        PluginSearchEntry("Ask about your plans", "Smart Calendar Sync", "ask", "ask ai assistant chat plans"),
        PluginSearchEntry("To review", "Smart Calendar Sync", "review", "proposals confirm dismiss events"),
        PluginSearchEntry("Past summaries", "Smart Calendar Sync", "summaries", "digest daily summary history"),
        PluginSearchEntry("Smart Calendar settings", "Settings · Smart Calendar Sync", "settings", "calendar access permission pc"),
    )

    override fun onCoreMessage(senderId: String, senderName: String, via: PeerVia, jsonPayload: String) {
        val msg = runCatching { JSONObject(jsonPayload) }.getOrNull() ?: return
        when (msg.optString("t")) {
            "calList", "calPut", "calDel", "calCheck", "calEvents" ->
                PhoneCalendar.onMessage(this, senderId, senderName, msg)
            "calDigest", "calRunDone", "calReview" ->
                PhoneCalendar.onPcMessage(this, senderName, msg)
            "calAnswer" ->
                PcAssistant.onAnswer(senderName, msg)
        }
    }
}

class CalendarPluginActivity : OneUiPluginActivity() {
    override val plugin = BesPluginContract.Plugin.Calendar

    @Composable
    override fun PluginContent(
        route: String,
        tick: Int,
        onNavigate: (String) -> Unit,
        onBack: () -> Unit,
        onOpenCoreGeneral: () -> Unit,
    ) {
        when (route) {
            "review" -> ReviewScreen(onBack = onBack)
            "summaries" -> SummariesScreen(onBack = onBack)
            "ask" -> AskScreen(onBack = onBack)
            "settings" -> CalendarSettingsScreen(tick = tick, onBack = onBack)
            "dev" -> DevCalendarScreen(onBack = onBack)
            else -> SmartCalendarScreen(
                tick = tick,
                onBack = onBack,
                onOpenReview = { onNavigate("review") },
                onOpenSummaries = { onNavigate("summaries") },
                onOpenAsk = { onNavigate("ask") },
                onOpenSettings = { onNavigate("settings") },
                onOpenDev = { onNavigate("dev") },
                onOpenGeneral = onOpenCoreGeneral,
            )
        }
    }
}
