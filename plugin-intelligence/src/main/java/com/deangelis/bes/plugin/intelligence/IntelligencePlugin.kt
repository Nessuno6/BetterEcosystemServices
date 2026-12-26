package com.deangelis.bes.plugin.intelligence

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import com.deangelis.bes.plugin.api.BaseBesPluginService
import com.deangelis.bes.plugin.api.BesPluginContract
import com.deangelis.bes.plugin.api.PeerVia
import com.deangelis.bes.plugin.api.PluginSearchEntry
import com.deangelis.bes.ui.OneUiPluginActivity
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

class IntelligencePluginService : BaseBesPluginService() {
    override val plugin = BesPluginContract.Plugin.Intelligence

    override fun onCreate() {
        super.onCreate()
        IntelligenceSync.ensureStarted(applicationContext)
    }

    override fun hasRequiredPermissions(): Boolean = IntelligenceSync.hasSystemPermission(this)

    override fun homeSubtitle(): String = IntelligenceSync.homeSubtitle(this)

    override fun searchEntries(): List<PluginSearchEntry> = listOf(
        PluginSearchEntry("Intelligence sync", "Services", "main", "people faces embeddings system intelligence"),
        PluginSearchEntry("My Collection sync", "Intelligence sync", "main", "collection screenshots notes voice links sync"),
        PluginSearchEntry("Pair compute offload", "Intelligence sync", "settings", "offload screenshot 5g wifi charging tablet llm"),
        PluginSearchEntry("Nighttime scanned data sync", "Intelligence sync", "settings", "overnight index embeddings"),
    )

    override fun onPeerHello(peerId: String, peerName: String, isPc: Boolean) {
        IntelligenceSync.onPeerHello(applicationContext, peerId)
        CollectionSync.onPeerHello(applicationContext, peerId)
    }

    override fun onCoreMessage(senderId: String, senderName: String, via: PeerVia, jsonPayload: String) {
        val msg = runCatching { JSONObject(jsonPayload) }.getOrNull() ?: return
        val type = msg.optString("t")
        if (type.startsWith("mc")) {
            CollectionSync.onMessage(applicationContext, senderId, senderName, via, msg)
        } else {
            IntelligenceSync.onMessage(applicationContext, senderId, senderName, msg)
        }
    }

    override fun handlePluginCall(callerPackage: String, method: String, argsJson: String): String {
        val args = runCatching { JSONObject(argsJson) }.getOrElse { JSONObject() }
        return when (method) {
            "intel_peer_status" -> {
                val allowInternet = args.optBoolean("allow_internet", true)
                val waitMs = args.optLong("wait_ms", 0L).coerceIn(0L, 4_000L)
                val s = runBlocking {
                    IntelligenceSync.probeChargingLlmPeer(applicationContext, allowInternet = allowInternet, waitForRefreshMs = waitMs)
                }
                JSONObject()
                    .put("ok", true)
                    .put("plugin_installed", s.pluginInstalled)
                    .put("paired", s.paired)
                    .put("has_charging_peer", s.hasChargingPeer)
                    .put("peer_id", s.peerId)
                    .put("peer_name", s.peerName)
                    .put("peer_via", s.peerVia)
                    .put("peer_battery", s.peerBattery)
                    .put("peer_llm_ready", s.peerLlmReady)
                    .put("local_charging", s.localCharging)
                    .toString()
            }
            "intel_run_llm" -> {
                val system = args.optString("system")
                val prompt = args.optString("prompt")
                val imageB64 = args.optString("image_jpeg_b64").takeIf { it.isNotBlank() }
                val allowInternet = args.optBoolean("allow_internet", true)
                val timeoutMs = args.optLong("timeout_ms", 70_000L).coerceIn(10_000L, 120_000L)
                val out = runBlocking {
                    IntelligenceSync.runOnDemandPeerLlm(
                        ctx = applicationContext,
                        system = system,
                        prompt = prompt,
                        imageJpegB64 = imageB64,
                        allowInternet = allowInternet,
                        timeoutMs = timeoutMs,
                    )
                }
                JSONObject()
                    .put("ok", out.ok)
                    .put("reply", out.reply)
                    .put("model_name", out.modelName)
                    .put("peer_name", out.peerName)
                    .put("peer_via", out.via)
                    .put("no_peer", out.noPeer)
                    .put("error", out.error)
                    .toString()
            }
            "si_broadcast" -> {
                when (args.optString("action")) {
                    IntelligenceSync.ACTION_SI_PEOPLE_CHANGED -> IntelligenceSync.onLocalPeopleChanged(applicationContext)
                    IntelligenceSync.ACTION_SI_PROPOSALS_CHANGED -> IntelligenceSync.onLocalProposalsChanged(applicationContext)
                    IntelligenceSync.ACTION_SI_NIGHTTIME_SYNC_READY -> IntelligenceSync.onNighttimeSyncReady(applicationContext)
                    IntelligenceSync.ACTION_SI_REQUEST_PEER_OFFLOAD -> IntelligenceSync.onPeerOffloadRequested(applicationContext, manual = false)
                    CollectionSync.ACTION_COLLECTION_CHANGED -> CollectionSync.onLocalCollectionChanged(applicationContext)
                }
                JSONObject().put("ok", true).toString()
            }
            "mc_sync_status" -> {
                val st = CollectionSync.state.value
                JSONObject()
                    .put("ok", true)
                    .put("enabled", IntelligencePrefs.collectionSync(applicationContext))
                    .put("syncing", st.isSyncing)
                    .put("last_sync_ms", st.lastSyncAtMs)
                    .put("peer_name", st.lastPeerName)
                    .put("item_count", st.localItemCount)
                    .put("summary", CollectionSync.statusSummary(applicationContext))
                    .toString()
            }
            "mc_sync_now" -> {
                val summary = CollectionSync.syncNow(applicationContext)
                JSONObject()
                    .put("ok", true)
                    .put("summary", summary)
                    .toString()
            }
            else -> JSONObject().put("ok", false).toString()
        }
    }
}

class IntelligencePluginActivity : OneUiPluginActivity() {
    override val plugin = BesPluginContract.Plugin.Intelligence

    @Composable
    override fun PluginContent(
        route: String,
        tick: Int,
        onNavigate: (String) -> Unit,
        onBack: () -> Unit,
        onOpenCoreGeneral: () -> Unit,
    ) {
        IntelligenceSync.ensureStarted(applicationContext)
        when (route) {
            "settings" -> IntelligenceSyncSettingsScreen(tick = tick, onBack = onBack)
            else -> IntelligenceSyncScreen(
                tick = tick,
                onBack = onBack,
                onOpenSettings = { onNavigate("settings") },
                onOpenGeneral = onOpenCoreGeneral,
            )
        }
    }
}

class IntelligenceChangedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            IntelligenceSync.ACTION_SI_PEOPLE_CHANGED -> IntelligenceSync.onLocalPeopleChanged(context)
            IntelligenceSync.ACTION_SI_PROPOSALS_CHANGED -> IntelligenceSync.onLocalProposalsChanged(context)
            IntelligenceSync.ACTION_SI_NIGHTTIME_SYNC_READY -> IntelligenceSync.onNighttimeSyncReady(context)
            IntelligenceSync.ACTION_SI_REQUEST_PEER_OFFLOAD -> IntelligenceSync.onPeerOffloadRequested(context, manual = false)
            CollectionSync.ACTION_COLLECTION_CHANGED -> CollectionSync.onLocalCollectionChanged(context)
        }
    }
}
