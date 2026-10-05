package com.deangelis.notificationsync

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.IconCompat

/**
 * The visible safeguards on the device that is sharing all its notifications: a request alert when
 * another device asks, and a persistent, ongoing notification for as long as sharing is on (with a
 * Stop action), so the owner always knows and can cut it off instantly.
 */
object SharingNotice {
    private const val CHANNEL = "sharing"
    private const val ACTIVE_ID = 7001
    private const val REQUEST_ID = 7002

    const val ACTION_STOP_ALL = "com.deangelis.notificationsync.STOP_SHARING"

    private fun channel(nm: NotificationManager) {
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Notification sharing", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Shown while this device is sharing all its notifications with another device"
                }
            )
        }
    }

    /** Someone asked to see all notifications here: alert the user to open the app and decide. */
    fun postRequest(ctx: Context, name: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled()) return
        channel(nm)
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        nm.notify(REQUEST_ID, NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(IconCompat.createWithResource(ctx, R.drawable.ic_eye))
            .setContentTitle("Your device wants to see your notifications")
            .setContentText("Tap to review the request.")
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                "Your device is asking to see all notifications on this device. " +
                    "Nothing is shared until you open Better Ecosystem Services and allow it with your fingerprint, face or screen lock."))
            .setAutoCancel(true)
            .setContentIntent(open)
            .build())
    }

    fun cancelRequest(ctx: Context) =
        ctx.getSystemService(NotificationManager::class.java).cancel(REQUEST_ID)

    /** Refreshes (or removes) the ongoing "you are sharing" notification to match [names]. */
    fun refreshActive(ctx: Context, names: List<String>) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (names.isEmpty()) {
            nm.cancel(ACTIVE_ID)
            return
        }
        if (!nm.areNotificationsEnabled()) return
        channel(nm)
        val open = PendingIntent.getActivity(
            ctx, 1, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getBroadcast(
            ctx, 2, Intent(ctx, StopSharingReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val who = when (names.size) {
            1 -> names[0]
            else -> "${names.size} devices"
        }
        nm.notify(ACTIVE_ID, NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(IconCompat.createWithResource(ctx, R.drawable.ic_eye))
            .setContentTitle("Sharing all notifications")
            .setContentText("With your devices · tap to manage")
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                "This device is sharing every notification with your devices. Tap to manage, or Stop to end it."))
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(R.drawable.ic_close, "Stop", stop)
            .build())
    }
}

/** The Stop action on the ongoing sharing notification: ends all sharing from this device. */
class StopSharingReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        SyncEngine.stopAllSharing(ctx)
    }
}
