package com.deangelis.bes.plugin.intelligence

import android.content.Context
import com.deangelis.bes.plugin.api.BesCoreClient
import com.deangelis.bes.plugin.api.BesPluginContract

object IntelligencePrefs {
    private const val FILE = "bes_intelligence"
    private const val KEY_AUTO_SYNC = "intelligence_sync"
    private const val KEY_NIGHT_INDEX = "intelligence_night_index"
    private const val KEY_PEER_COMPUTE = "intelligence_peer_compute"
    private const val KEY_COLLECTION_SYNC = "collection_sync"

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun autoSync(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_AUTO_SYNC, true)
    fun setAutoSync(ctx: Context, v: Boolean) = prefs(ctx).edit().putBoolean(KEY_AUTO_SYNC, v).apply()

    fun nightIndexSync(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_NIGHT_INDEX, true)
    fun setNightIndexSync(ctx: Context, v: Boolean) = prefs(ctx).edit().putBoolean(KEY_NIGHT_INDEX, v).apply()

    fun peerCompute(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_PEER_COMPUTE, true)
    fun setPeerCompute(ctx: Context, v: Boolean) = prefs(ctx).edit().putBoolean(KEY_PEER_COMPUTE, v).apply()

    fun collectionSync(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_COLLECTION_SYNC, true)
    fun setCollectionSync(ctx: Context, v: Boolean) = prefs(ctx).edit().putBoolean(KEY_COLLECTION_SYNC, v).apply()

    fun migrateFromCoreIfNeeded(ctx: Context) {
        BesCoreClient.importLegacyPrefsOnce(ctx, BesPluginContract.Plugin.Intelligence.id) { json ->
            val edit = prefs(ctx).edit()
            if (json.has(KEY_AUTO_SYNC)) edit.putBoolean(KEY_AUTO_SYNC, json.optBoolean(KEY_AUTO_SYNC, true))
            if (json.has(KEY_NIGHT_INDEX)) edit.putBoolean(KEY_NIGHT_INDEX, json.optBoolean(KEY_NIGHT_INDEX, true))
            if (json.has(KEY_PEER_COMPUTE)) edit.putBoolean(KEY_PEER_COMPUTE, json.optBoolean(KEY_PEER_COMPUTE, true))
            edit.apply()
        }
    }
}
