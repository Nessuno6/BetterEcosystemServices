package com.deangelis.bes.plugin.connecteddevices

import androidx.compose.runtime.Composable
import com.deangelis.bes.plugin.api.BaseBesPluginService
import com.deangelis.bes.plugin.api.BesPluginContract
import com.deangelis.bes.plugin.api.PeerVia
import com.deangelis.bes.plugin.api.PluginSearchEntry
import com.deangelis.bes.ui.OneUiPluginActivity
import org.json.JSONObject

class ConnectedDevicesPluginService : BaseBesPluginService() {
    override val plugin = BesPluginContract.Plugin.ConnectedDevices

    override fun onCreate() {
        super.onCreate()
        ConnectedDevices.start(applicationContext)
    }

    override fun hasRequiredPermissions(): Boolean = ConnectedDevices.hasBluetoothPermission(this)

    override fun homeSubtitle(): String = ConnectedDevices.homeSubtitle(this)

    override fun searchEntries(): List<PluginSearchEntry> = listOf(
        PluginSearchEntry("Connected devices", "Services", "main", "battery earbuds watch accessories bentobar"),
        PluginSearchEntry("Share this device's batteries", "Connected devices", "settings", "battery bluetooth share"),
    )

    override fun onCoreStarted() {
        ConnectedDevices.start(applicationContext)
    }

    override fun onCoreStopped() {
        ConnectedDevices.stop()
    }

    override fun onUnpaired() {
        ConnectedDevices.clearRemote()
    }

    override fun onPeerRemoved(peerId: String) {
        ConnectedDevices.forgetPeer(peerId)
    }

    override fun onPeerHello(peerId: String, peerName: String, isPc: Boolean) {
        ConnectedDevices.onPeerHello(applicationContext, peerId)
    }

    override fun onCoreMessage(senderId: String, senderName: String, via: PeerVia, jsonPayload: String) {
        val msg = runCatching { JSONObject(jsonPayload) }.getOrNull() ?: return
        ConnectedDevices.onMessage(applicationContext, senderId, senderName, msg)
    }

    override fun handlePluginCall(callerPackage: String, method: String, argsJson: String): String {
        val args = runCatching { JSONObject(argsJson) }.getOrElse { JSONObject() }
        return when (method) {
            "query_devices" -> ConnectedDevices.exportQueryJson(applicationContext)
            "get_remote_battery" -> ConnectedDevices.exportRemoteBatteryJson()
            "push" -> {
                val payload = args.optString("payload")
                val ok = payload.isNotEmpty() && ConnectedDevices.onExternalPush(applicationContext, payload)
                JSONObject().put("ok", ok).toString()
            }
            "refresh" -> {
                ConnectedDevices.requestAll(applicationContext, force = true)
                JSONObject().put("ok", true).toString()
            }
            else -> JSONObject().put("ok", false).toString()
        }
    }
}

class ConnectedDevicesPluginActivity : OneUiPluginActivity() {
    override val plugin = BesPluginContract.Plugin.ConnectedDevices

    @Composable
    override fun PluginContent(
        route: String,
        tick: Int,
        onNavigate: (String) -> Unit,
        onBack: () -> Unit,
        onOpenCoreGeneral: () -> Unit,
    ) {
        ConnectedDevices.start(applicationContext)
        when (route) {
            "settings" -> ConnectedDevicesSettingsScreen(tick = tick, onBack = onBack)
            else -> ConnectedDevicesScreen(
                tick = tick,
                onBack = onBack,
                onOpenSettings = { onNavigate("settings") },
                onOpenGeneral = onOpenCoreGeneral,
            )
        }
    }
}
