package com.deangelis.bes.wear

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Posts bridged BES mirrored ongoing/media notifications as native Wear OS Ongoing Activities
 * & Promoted Ongoing notifications so the Galaxy Watch Now Bar shows the exact synced app icon
 * (e.g. YouTube) and title on the left instead of "BES · Notification sync".
 */
object WearLiveUpdateNotifier {

    private const val TAG = "BesWear"
    private const val CHANNEL_ID = "bes_wear_live_updates"
    private const val NOTIF_ID_OFFSET = 10_000

    private val activePayloads = ConcurrentHashMap<Int, BesWearProtocol.LiveUpdatePayload>()
    private val _activeUpdates = MutableStateFlow<List<BesWearProtocol.LiveUpdatePayload>>(emptyList())
    val activeUpdates: StateFlow<List<BesWearProtocol.LiveUpdatePayload>> = _activeUpdates.asStateFlow()
    private val sendExecutor = Executors.newSingleThreadExecutor()

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.live_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(channel)
    }

    @SuppressLint("MissingPermission")
    fun post(context: Context, payload: BesWearProtocol.LiveUpdatePayload) {
        val app = context.applicationContext
        ensureChannel(app)

        val notifId = mapNotificationId(payload.id)
        val touchIntent = PendingIntent.getActivity(
            app,
            notifId,
            Intent(app, WearActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val dismissIntent = PendingIntent.getBroadcast(
            app,
            notifId,
            Intent(app, WearDismissReceiver::class.java).apply {
                action = WearDismissReceiver.ACTION_DISMISS
                putExtra(WearDismissReceiver.EXTRA_SOURCE_ID, payload.id)
                putExtra(WearDismissReceiver.EXTRA_REMOTE_KEY, payload.key)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val decodedBitmap = payload.iconPng?.let { bytes ->
            runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
        }
        val smallIconCompat = if (decodedBitmap != null) {
            IconCompat.createWithBitmap(decodedBitmap)
        } else {
            IconCompat.createWithResource(app, R.drawable.ic_stat_sync)
        }
        val ongoingIcon = if (decodedBitmap != null) {
            toAdaptiveWatchIcon(decodedBitmap, payload.accentColor)
        } else {
            Icon.createWithResource(app, R.drawable.ic_stat_sync)
        }

        val title = payload.title.ifBlank { payload.appName.ifBlank { app.getString(R.string.app_name) } }
        val chipText = payload.chipText.ifBlank { payload.appName.ifBlank { title } }.take(24)

        val builder = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(smallIconCompat)
            .setContentTitle(title)
            .setContentText(payload.text)
            .setSubText(payload.subText.takeIf { it.isNotBlank() })
            .setContentIntent(touchIntent)
            .setDeleteIntent(dismissIntent)
            .setCategory(if (payload.isMedia) Notification.CATEGORY_TRANSPORT else Notification.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setColor(payload.accentColor)
            .setShortCriticalText(chipText)
            .setRequestPromotedOngoing(true)

        if (payload.isMedia && payload.key.isNotEmpty()) {
            builder.addAction(0, "Prev", mediaActionIntent(app, notifId, payload.key, "prev", 1))
            val toggleCmd = if (payload.isPlaying) "pause" else "play"
            val toggleLabel = if (payload.isPlaying) "Pause" else "Play"
            builder.addAction(0, toggleLabel, mediaActionIntent(app, notifId, payload.key, toggleCmd, 2))
            builder.addAction(0, "Next", mediaActionIntent(app, notifId, payload.key, "next", 3))
        } else {
            builder.addAction(0, "Dismiss", dismissIntent)
        }

        if (payload.indeterminate) {
            builder.setProgress(0, 0, true)
            builder.setStyle(
                NotificationCompat.ProgressStyle()
                    .setProgressIndeterminate(true)
                    .setStyledByProgress(true)
            )
        } else if (payload.progress >= 0 && payload.progressMax > 0) {
            val pct = ((payload.progress.toFloat() / payload.progressMax.toFloat()) * 100f)
                .toInt()
                .coerceIn(0, 100)
            builder.setProgress(100, pct, false)
            builder.setStyle(
                NotificationCompat.ProgressStyle()
                    .setProgress(pct)
                    .setStyledByProgress(true)
                    .addProgressSegment(
                        NotificationCompat.ProgressStyle.Segment(100).setColor(payload.accentColor)
                    )
            )
        }

        // Attach Wear OS OngoingActivity with the exact synced app icon + chip text so the
        // Galaxy Watch Now Bar renders the source app icon (e.g. YouTube) on the left.
        runCatching {
            val status = Status.Builder()
                .addTemplate("#text#")
                .addPart("text", Status.TextPart(chipText))
                .build()
            OngoingActivity.Builder(app, notifId, builder)
                .setStaticIcon(ongoingIcon)
                .setAnimatedIcon(ongoingIcon)
                .setTitle(title)
                .setTouchIntent(touchIntent)
                .setStatus(status)
                .build()
                .apply(app)
        }.onFailure {
            Log.w(TAG, "OngoingActivity.apply failed: ${it.message}")
        }

        runCatching {
            NotificationManagerCompat.from(app).notify(notifId, builder.build())
            activePayloads[notifId] = payload
            publishSnapshot()
        }.onFailure {
            Log.w(TAG, "Failed to post watch live update $notifId", it)
        }
    }

    private fun mediaActionIntent(
        app: Context,
        notifId: Int,
        key: String,
        cmd: String,
        slot: Int,
    ): PendingIntent = PendingIntent.getBroadcast(
        app,
        notifId * 10 + slot,
        Intent(app, WearMediaActionReceiver::class.java).apply {
            action = WearMediaActionReceiver.ACTION_MEDIA
            putExtra(WearMediaActionReceiver.EXTRA_REMOTE_KEY, key)
            putExtra(WearMediaActionReceiver.EXTRA_CMD, cmd)
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    fun cancel(context: Context, sourceId: Int) {
        val notifId = mapNotificationId(sourceId)
        runCatching { NotificationManagerCompat.from(context.applicationContext).cancel(notifId) }
        activePayloads.remove(notifId)
        publishSnapshot()
    }

    fun dismissFromWatch(context: Context, sourceId: Int, key: String = "") {
        val app = context.applicationContext
        val notifId = mapNotificationId(sourceId)
        val resolvedKey = key.ifEmpty { activePayloads[notifId]?.key.orEmpty() }
        cancel(app, sourceId)
        sendMessage(app, BesWearProtocol.PATH_LIVE_DISMISS_FROM_WATCH, BesWearProtocol.encodeCancel(sourceId, resolvedKey))
    }

    fun sendMediaCommand(context: Context, key: String, cmd: String) {
        if (key.isEmpty() || cmd.isEmpty()) return
        val app = context.applicationContext
        // Optimistically toggle play/pause state in the watch card UI for instant feedback.
        if (cmd == "play" || cmd == "pause") {
            val entry = activePayloads.entries.firstOrNull { it.value.key == key }
            if (entry != null) {
                val updated = entry.value.copy(isPlaying = cmd == "play")
                activePayloads[entry.key] = updated
                publishSnapshot()
            }
        }
        sendMessage(app, BesWearProtocol.PATH_MEDIA_CMD_FROM_WATCH, BesWearProtocol.encodeMediaCommand(key, cmd))
    }

    fun clearAll(context: Context) {
        val manager = NotificationManagerCompat.from(context.applicationContext)
        val ids = activePayloads.keys.toList()
        activePayloads.clear()
        ids.forEach { id -> runCatching { manager.cancel(id) } }
        publishSnapshot()
    }

    private fun sendMessage(app: Context, path: String, data: ByteArray) {
        sendExecutor.execute {
            val nodes = runCatching {
                Tasks.await(Wearable.getNodeClient(app).connectedNodes, 5, TimeUnit.SECONDS)
            }.getOrNull().orEmpty()
            val client = Wearable.getMessageClient(app)
            for (node in nodes) {
                runCatching {
                    Tasks.await(client.sendMessage(node.id, path, data), 5, TimeUnit.SECONDS)
                }.onFailure {
                    Log.w(TAG, "Failed to send $path to ${node.displayName}", it)
                }
            }
        }
    }

    private fun publishSnapshot() {
        _activeUpdates.value = activePayloads.entries
            .sortedBy { it.key }
            .map { it.value }
    }

    /**
     * Wraps a bridged phone app icon into a 108x108 full-bleed AdaptiveIcon bitmap, filling the
     * outer bleed zone with the icon's own edge color (e.g. white for YouTube) so Wear OS /
     * Samsung Watch Now Bar masks it cleanly edge-to-edge with no mismatched border ring.
     */
    private fun toAdaptiveWatchIcon(source: Bitmap, accentColor: Int): Icon {
        return runCatching {
            val size = 108
            val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            canvas.drawColor(sampleEdgeColor(source) ?: accentColor)
            val inset = 10
            val dst = Rect(inset, inset, size - inset, size - inset)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(source, null, dst, paint)
            Icon.createWithAdaptiveBitmap(out)
        }.getOrElse {
            Icon.createWithBitmap(source)
        }
    }

    private fun sampleEdgeColor(bmp: Bitmap): Int? {
        val w = bmp.width
        val h = bmp.height
        if (w < 4 || h < 4) return null
        val samples = listOf(
            bmp.getPixel(w / 2, 1),
            bmp.getPixel(w / 2, h - 2),
            bmp.getPixel(1, h / 2),
            bmp.getPixel(w - 2, h / 2),
        ).filter { ((it ushr 24) and 0xFF) >= 220 }
        return samples.firstOrNull()
    }

    private fun mapNotificationId(sourceId: Int): Int =
        NOTIF_ID_OFFSET + (sourceId and 0x00FFFFFF)
}
