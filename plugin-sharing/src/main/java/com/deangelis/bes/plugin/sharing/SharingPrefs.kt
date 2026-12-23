package com.deangelis.bes.plugin.sharing

import android.content.Context
import android.graphics.drawable.Drawable
import androidx.core.content.edit
import com.deangelis.bes.plugin.api.BesCoreClient
import com.deangelis.bes.plugin.api.BesPluginContract

object SharingPrefs {
    private const val FILE = "plugin_sharing"
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun migrateLegacyOnce(c: Context) {
        BesCoreClient.importLegacyPrefsOnce(c, BesPluginContract.Plugin.Sharing.id) { legacy ->
            prefs(c).edit {
                if (legacy.has("mirror_quality")) putInt("mirror_quality", legacy.optInt("mirror_quality", 1))
                if (legacy.has("mirror_audio")) putBoolean("mirror_audio", legacy.optBoolean("mirror_audio", true))
                if (legacy.has("viewer_windowed")) putBoolean("viewer_windowed", legacy.optBoolean("viewer_windowed", true))
                if (legacy.has("use_root")) putBoolean("use_root", legacy.optBoolean("use_root", false))
                if (legacy.has("use_shizuku")) putBoolean("use_shizuku", legacy.optBoolean("use_shizuku", false))
            }
        }
    }

    fun mirrorQuality(c: Context): Int = prefs(c).getInt("mirror_quality", 1)
    fun setMirrorQuality(c: Context, q: Int) = prefs(c).edit { putInt("mirror_quality", q.coerceIn(0, 2)) }

    fun mirrorAudio(c: Context): Boolean = prefs(c).getBoolean("mirror_audio", true)
    fun setMirrorAudio(c: Context, on: Boolean) = prefs(c).edit { putBoolean("mirror_audio", on) }

    fun viewerWindowed(c: Context): Boolean = prefs(c).getBoolean("viewer_windowed", true)
    fun setViewerWindowed(c: Context, on: Boolean) = prefs(c).edit { putBoolean("viewer_windowed", on) }

    fun useRoot(c: Context): Boolean = prefs(c).getBoolean("use_root", false)
    fun setUseRoot(c: Context, on: Boolean) = prefs(c).edit { putBoolean("use_root", on) }

    fun useShizuku(c: Context): Boolean = prefs(c).getBoolean("use_shizuku", false)
    fun setUseShizuku(c: Context, on: Boolean) = prefs(c).edit { putBoolean("use_shizuku", on) }
}

internal object SharingAppInfo {
    fun label(c: Context, pkg: String): String = runCatching {
        val pm = c.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    fun icon(c: Context, pkg: String): Drawable? = runCatching {
        c.packageManager.getApplicationIcon(pkg)
    }.getOrNull()
}
