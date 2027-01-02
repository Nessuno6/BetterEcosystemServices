package com.deangelis.bes.plugin.notifications

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.IconCompat
import com.deangelis.bes.ui.R as UiR

/**
 * Posts, cancels, and schedules expiry alarms for approval request notifications.
 * Uses its own high-importance channel ("approval_requests", not prefixed with "mirror:")
 * so MirrorListenerService ignores these notifications.
 */
object ApprovalNotification {
    const val CHANNEL_ID = "approval_requests"
    private const val NOTIFICATION_ID = 7100
    private const val TAG_PREFIX = "approval:"

    const val EXTRA_ID = "com.deangelis.bes.plugin.notifications.APPROVAL_ID"
    const val EXTRA_DECISION = "com.deangelis.bes.plugin.notifications.APPROVAL_DECISION"
    const val EXTRA_ORIGIN_PEER = "com.deangelis.bes.plugin.notifications.APPROVAL_ORIGIN_PEER"

    private fun tag(id: String) = TAG_PREFIX + id

    private fun ensureChannel(nm: NotificationManager) {
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Approval requests",
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = "Approval requests from your PC and paired devices"
                    enableVibration(true)
                },
            )
        }
    }

    fun show(
        ctx: Context,
        id: String,
        title: String,
        text: String,
        originPeerId: String?,
        originPeerName: String?,
        expiresAt: Long,
    ) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled()) return
        ensureChannel(nm)

        val timeoutMs = (expiresAt - System.currentTimeMillis()).coerceAtLeast(1_000L)
        val approvePi = PendingIntent.getBroadcast(
            ctx,
            "approve:$id".hashCode(),
            Intent(ctx, ApprovalActionReceiver::class.java)
                .putExtra(EXTRA_ID, id)
                .putExtra(EXTRA_DECISION, ApprovalStore.ApprovalDecision.Approved.wire)
                .apply { if (!originPeerId.isNullOrBlank()) putExtra(EXTRA_ORIGIN_PEER, originPeerId) },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val rejectPi = PendingIntent.getBroadcast(
            ctx,
            "reject:$id".hashCode(),
            Intent(ctx, ApprovalActionReceiver::class.java)
                .putExtra(EXTRA_ID, id)
                .putExtra(EXTRA_DECISION, ApprovalStore.ApprovalDecision.Rejected.wire)
                .apply { if (!originPeerId.isNullOrBlank()) putExtra(EXTRA_ORIGIN_PEER, originPeerId) },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val approveAction = NotificationCompat.Action.Builder(
            IconCompat.createWithResource(ctx, UiR.drawable.ic_check),
            "Approve",
            approvePi,
        )
            .setAuthenticationRequired(true)
            .setShowsUserInterface(false)
            .build()

        val rejectAction = NotificationCompat.Action.Builder(
            IconCompat.createWithResource(ctx, UiR.drawable.ic_close),
            "Reject",
            rejectPi,
        )
            .setShowsUserInterface(false)
            .build()

        val subText = originPeerName?.takeIf { it.isNotBlank() }?.let { "Approval · $it" } ?: "Approval request"
        val notification = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(IconCompat.createWithResource(ctx, UiR.drawable.ic_lock))
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSubText(subText)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(true)
            .setAutoCancel(false)
            .setTimeoutAfter(timeoutMs)
            .addAction(approveAction)
            .addAction(rejectAction)
            .build()

        nm.notify(tag(id), NOTIFICATION_ID, notification)
    }

    fun cancel(ctx: Context, id: String) {
        if (id.isBlank()) return
        ctx.getSystemService(NotificationManager::class.java).cancel(tag(id), NOTIFICATION_ID)
    }

    private fun expiryPendingIntent(ctx: Context, id: String): PendingIntent =
        PendingIntent.getBroadcast(
            ctx,
            "expiry:$id".hashCode(),
            Intent(ctx, ApprovalExpiryReceiver::class.java).putExtra(EXTRA_ID, id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    fun scheduleExpiryAlarm(ctx: Context, id: String, expiresAt: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val triggerAt = maxOf(expiresAt, System.currentTimeMillis() + 1_000L)
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, expiryPendingIntent(ctx, id))
    }

    fun cancelExpiryAlarm(ctx: Context, id: String) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        am.cancel(expiryPendingIntent(ctx, id))
    }
}
