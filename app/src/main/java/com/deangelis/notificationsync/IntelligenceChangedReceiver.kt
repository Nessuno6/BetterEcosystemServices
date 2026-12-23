package com.deangelis.notificationsync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.deangelis.bes.plugin.api.BesPluginContract
import org.json.JSONObject

/**
 * Thin zero-logic broadcast proxy preserving System Intelligence's explicit BES broadcast target
 * and forwarding all events directly into the standalone Intelligence sync plugin APK via [PluginBus].
 */
class IntelligenceChangedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val pending = goAsync()
        val app = context.applicationContext
        SyncEngine.start(app)
        PluginBus.callPluginAsync(
            ctx = app,
            targetPluginId = BesPluginContract.Plugin.Intelligence.id,
            callerPackage = app.packageName,
            method = "si_broadcast",
            argsJson = JSONObject().put("action", action).toString(),
        ) {
            runCatching { pending.finish() }
        }
    }
}
