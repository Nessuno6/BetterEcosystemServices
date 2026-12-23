package com.deangelis.bes.plugin.connecteddevices

import android.content.Context
import com.deangelis.bes.plugin.api.BesCoreClient
import com.deangelis.bes.plugin.api.BesPluginContract

object ConnectedDevicesPrefs {
    private const val FILE = "bes_connected_devices"
    private const val KEY_SHARE = "connected_devices_share"

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun share(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_SHARE, true)
    fun setShare(ctx: Context, v: Boolean) = prefs(ctx).edit().putBoolean(KEY_SHARE, v).apply()

    fun migrateFromCoreIfNeeded(ctx: Context) {
        BesCoreClient.importLegacyPrefsOnce(ctx, BesPluginContract.Plugin.ConnectedDevices.id) { json ->
            if (json.has(KEY_SHARE)) {
                prefs(ctx).edit().putBoolean(KEY_SHARE, json.optBoolean(KEY_SHARE, true)).apply()
            }
        }
    }
}
