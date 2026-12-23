package com.deangelis.bes.plugin.secondscreen

import android.content.Context
import androidx.core.content.edit
import com.deangelis.bes.plugin.api.BesCoreClient
import com.deangelis.bes.plugin.api.BesPluginContract

object SecondScreenPrefs {
    private const val FILE = "plugin_second_screen"
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun migrateLegacyOnce(c: Context) {
        BesCoreClient.importLegacyPrefsOnce(c, BesPluginContract.Plugin.SecondScreen.id) { legacy ->
            prefs(c).edit {
                if (legacy.has("receiver_mode")) putInt("receiver_mode", legacy.optInt("receiver_mode", -1))
                if (legacy.has("receiver_scale")) putInt("receiver_scale", legacy.optInt("receiver_scale", 150))
                if (legacy.has("receiver_fill")) putBoolean("receiver_fill", legacy.optBoolean("receiver_fill", false))
                if (legacy.has("use_root")) putBoolean("use_root", legacy.optBoolean("use_root", false))
                if (legacy.has("use_shizuku")) putBoolean("use_shizuku", legacy.optBoolean("use_shizuku", false))
            }
        }
    }

    fun receiverMode(c: Context): Int = prefs(c).getInt("receiver_mode", -1)
    fun setReceiverMode(c: Context, i: Int) = prefs(c).edit { putInt("receiver_mode", i) }

    fun receiverScale(c: Context): Int = prefs(c).getInt("receiver_scale", 150)
    fun setReceiverScale(c: Context, percent: Int) = prefs(c).edit { putInt("receiver_scale", percent) }

    fun receiverFill(c: Context): Boolean = prefs(c).getBoolean("receiver_fill", false)
    fun setReceiverFill(c: Context, on: Boolean) = prefs(c).edit { putBoolean("receiver_fill", on) }

    fun useRoot(c: Context): Boolean = prefs(c).getBoolean("use_root", false)
    fun setUseRoot(c: Context, on: Boolean) = prefs(c).edit { putBoolean("use_root", on) }

    fun useShizuku(c: Context): Boolean = prefs(c).getBoolean("use_shizuku", false)
    fun setUseShizuku(c: Context, on: Boolean) = prefs(c).edit { putBoolean("use_shizuku", on) }
}
