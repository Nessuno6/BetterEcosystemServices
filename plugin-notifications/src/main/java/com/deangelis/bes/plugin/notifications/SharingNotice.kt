package com.deangelis.bes.plugin.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.IconCompat
import com.deangelis.bes.plugin.api.BesPluginContract
import com.deangelis.bes.ui.R as UiR

object SharingNotice {
    private const val CHANNEL = "sharing"
    private const val ACTIVE_ID = 7001
    private const val REQUEST_ID = 7002

    private fun channel(nm: NotificationManager) {
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Notification sharing", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Shown while this device is sharing all its notifications with another device"
                }
            )
        }
    }

    fun postRequest(ctx: Context, name: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled()) return
        channel(nm)
        val open = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, NotificationsPluginActivity::class.java)
                .putExtra(BesPluginContract.EXTRA_ROUTE, "main")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        nm.notify(
            REQUEST_ID,
            NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(IconCompat.createWithResource(ctx, UiR.drawable.ic_eye))
                .setContentTitle("$name wants to see your notifications")
                .setContentText("Tap to review the request.")
                .setStyle(
                    NotificationCompat.BigTextStyle().bigText(
                        "$name is asking to see all notifications on this device. " +
                            "Nothing is shared until you open Notification sync and allow it with your fingerprint, face or screen lock."
                    )
                )
                .setAutoCancel(true)
                .setContentIntent(open)
                .build()
        )
    }

    fun cancelRequest(ctx: Context) =
        ctx.getSystemService(NotificationManager::class.java).cancel(REQUEST_ID)

    fun refreshActive(ctx: Context, names: List<String>) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (names.isEmpty()) {
            nm.cancel(ACTIVE_ID)
            return
        }
        if (!nm.areNotificationsEnabled()) return
        channel(nm)
        val open = PendingIntent.getActivity(
            ctx, 1,
            Intent(ctx, NotificationsPluginActivity::class.java)
                .putExtra(BesPluginContract.EXTRA_ROUTE, "settings")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getBroadcast(
            ctx, 2, Intent(ctx, StopSharingReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        nm.notify(
            ACTIVE_ID,
            NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(IconCompat.createWithResource(ctx, UiR.drawable.ic_eye))
                .setContentTitle("Sharing all notifications")
                .setContentText("With your devices · tap to manage")
                .setStyle(
                    NotificationCompat.BigTextStyle().bigText(
                        "This device is sharing every notification with your devices. Tap to manage, or Stop to end it."
                    )
                )
                .setOngoing(true)
                .setContentIntent(open)
                .addAction(UiR.drawable.ic_close, "Stop", stop)
                .build()
        )
    }
}

class StopSharingReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        NotifHub.stopAllSharing(ctx)
    }
}
