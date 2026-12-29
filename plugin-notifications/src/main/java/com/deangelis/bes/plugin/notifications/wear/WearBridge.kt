package com.deangelis.bes.plugin.notifications.wear

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.deangelis.bes.plugin.notifications.NotifPrefs
import com.deangelis.bes.wear.BesWearProtocol
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Wearable
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Streams active mirrored ongoing/media notifications to paired Wear OS watches running
 * the BES Watch companion so they appear in the Galaxy Watch Now Bar with the synced app's
 * full-color icon (e.g. YouTube) and playback controls instead of "BES · Notification sync".
 */
object WearBridge {

    private const val TAG = "BesWearBridge"
    private const val ICON_MAX_PX = 64
    private const val PREFS_FILE = "bes_wear_bridge"
    private const val KEY_WATCH_INSTALLED = "watch_installed"

    private val executor = Executors.newSingleThreadExecutor()
    private val lastSentDigest = ConcurrentHashMap<String, Int>()
    private val keyById = ConcurrentHashMap<Int, String>()

    fun idForKey(key: String): Int {
        val h = key.hashCode()
        return if (h == Int.MIN_VALUE) 0 else abs(h)
    }

    fun keyForId(id: Int): String? = keyById[id]

    fun markWatchInstalled(context: Context, installed: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_WATCH_INSTALLED, installed)
            .apply()
    }

    /**
     * Returns true when Wear companion bridging is enabled and a watch companion is known
     * to be installed, so mirrored phone notifications can set FLAG_LOCAL_ONLY and avoid
     * duplicate "[bell] BES · Noti..." pills on the watch.
     */
    fun isWatchCompanionReady(context: Context): Boolean {
        if (!NotifPrefs.wearCompanion(context)) return false
        if (WatchInstaller.hasInstalledWatch()) return true
        return context.applicationContext
            .getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_WATCH_INSTALLED, false)
    }

    fun publish(
        context: Context,
        key: String,
        title: String,
        text: String,
        subText: String,
        appName: String,
        chipText: String,
        accentColor: Int,
        progress: Int,
        progressMax: Int,
        indeterminate: Boolean,
        isMedia: Boolean,
        isPlaying: Boolean,
        iconBitmap: Bitmap?,
    ) {
        val app = context.applicationContext
        if (!NotifPrefs.wearCompanion(app)) return

        val id = idForKey(key)
        keyById[id] = key

        val digest = listOf(
            title, text, subText, appName, chipText, accentColor,
            progress, progressMax, indeterminate, isMedia, isPlaying,
        ).hashCode()
        if (lastSentDigest[key] == digest) return
        lastSentDigest[key] = digest

        val iconPng = iconBitmap?.let(::compressIcon)
        val payload = BesWearProtocol.LiveUpdatePayload(
            key = key,
            id = id,
            title = title,
            text = text,
            subText = subText,
            appName = appName,
            chipText = chipText,
            accentColor = accentColor,
            progress = progress,
            progressMax = progressMax,
            indeterminate = indeterminate,
            isMedia = isMedia,
            isPlaying = isPlaying,
            iconPng = iconPng,
        )
        val bytes = payload.toBytes()
        executor.execute {
            sendToConnectedNodes(app, BesWearProtocol.PATH_LIVE_UPDATE, bytes)
        }
    }

    fun cancel(context: Context, key: String) {
        val id = idForKey(key)
        keyById.remove(id)
        val wasTracked = lastSentDigest.remove(key) != null
        if (!wasTracked) return
        val app = context.applicationContext
        val bytes = BesWearProtocol.encodeCancel(id, key)
        executor.execute {
            sendToConnectedNodes(app, BesWearProtocol.PATH_LIVE_CANCEL, bytes)
        }
    }

    fun cancelAllExcept(context: Context, prefix: String, keep: Set<String>) {
        lastSentDigest.keys
            .filter { it.startsWith(prefix) && it !in keep }
            .forEach { cancel(context, it) }
    }

    fun clearAll(context: Context) {
        lastSentDigest.clear()
        keyById.clear()
        val app = context.applicationContext
        executor.execute {
            sendToConnectedNodes(app, BesWearProtocol.PATH_LIVE_CLEAR, ByteArray(0))
        }
    }

    private fun sendToConnectedNodes(app: Context, path: String, data: ByteArray) {
        val nodes = runCatching {
            Tasks.await(Wearable.getNodeClient(app).connectedNodes, 5, TimeUnit.SECONDS)
        }.getOrNull().orEmpty()
        if (nodes.isEmpty()) return
        val client = Wearable.getMessageClient(app)
        for (node in nodes) {
            runCatching {
                Tasks.await(client.sendMessage(node.id, path, data), 5, TimeUnit.SECONDS)
            }.onFailure {
                Log.w(TAG, "sendMessage($path) to ${node.displayName} failed: ${it.message}")
            }
        }
    }

    private fun compressIcon(source: Bitmap): ByteArray? = runCatching {
        val scaled = if (source.width > ICON_MAX_PX || source.height > ICON_MAX_PX) {
            Bitmap.createScaledBitmap(source, ICON_MAX_PX, ICON_MAX_PX, true)
        } else {
            source
        }
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.PNG, 90, out)
        if (scaled !== source) scaled.recycle()
        out.toByteArray()
    }.getOrNull()
}
