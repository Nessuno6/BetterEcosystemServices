package com.deangelis.notificationsync

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.service.notification.StatusBarNotification
import androidx.annotation.DrawableRes

/** The kinds of persistent (ongoing / non-clearable) notifications the user can sync individually. */
enum class OngoingKind(
    val title: String,
    val summary: String,
    @DrawableRes val icon: Int,
    /** Notification.CATEGORY_* given to the mirror, so the system treats it like the original. */
    val category: String,
    val importance: Int,
) {
    Media("Media playback", "Music, podcasts and video players", R.drawable.ic_ongoing_media,
        Notification.CATEGORY_TRANSPORT, NotificationManager.IMPORTANCE_LOW),
    Video("Video playback", "YouTube, streaming and video players", R.drawable.ic_ongoing_video,
        Notification.CATEGORY_TRANSPORT, NotificationManager.IMPORTANCE_LOW),
    Calls("Calls", "Ongoing voice and video calls", R.drawable.ic_ongoing_calls,
        Notification.CATEGORY_CALL, NotificationManager.IMPORTANCE_DEFAULT),
    Navigation("Navigation", "Turn-by-turn directions", R.drawable.ic_ongoing_navigation,
        Notification.CATEGORY_NAVIGATION, NotificationManager.IMPORTANCE_LOW),
    Progress("Downloads & uploads", "Transfers, installs, backups", R.drawable.ic_ongoing_progress,
        Notification.CATEGORY_PROGRESS, NotificationManager.IMPORTANCE_LOW),
    Activity("Workouts & location sharing", "Fitness tracking, live location", R.drawable.ic_ongoing_activity,
        Notification.CATEGORY_WORKOUT, NotificationManager.IMPORTANCE_LOW),
    Timers("Timers & stopwatches", "Running timers, alarms, stopwatches", R.drawable.ic_ongoing_timers,
        Notification.CATEGORY_STOPWATCH, NotificationManager.IMPORTANCE_DEFAULT),
    Other("Everything else", "Background services, VPNs, charging…", R.drawable.ic_ongoing_other,
        Notification.CATEGORY_SERVICE, NotificationManager.IMPORTANCE_LOW);

    /** Mirrors of this kind go in one channel per kind (not per app), so each can be tuned in system settings. */
    val channelId: String get() = "${Mirror.CHANNEL_PREFIX}ongoing:${name.lowercase()}"

    companion object {
        /** Order matters: e.g. calls and workouts also show a chronometer, so they're checked before timers. */
        fun of(ctx: Context, sbn: StatusBarNotification): OngoingKind {
            val n = sbn.notification
            val e = n.extras
            val template = e.getString(Notification.EXTRA_TEMPLATE).orEmpty()
            return when {
                n.category == Notification.CATEGORY_TRANSPORT || "Media" in template ||
                    e.containsKey(Notification.EXTRA_MEDIA_SESSION) ->
                    if (isVideo(ctx, sbn.packageName, n)) Video else Media
                n.category == Notification.CATEGORY_CALL || template.endsWith("CallStyle") -> Calls
                n.category == Notification.CATEGORY_NAVIGATION -> Navigation
                n.category == Notification.CATEGORY_WORKOUT ||
                    n.category == Notification.CATEGORY_LOCATION_SHARING -> Activity
                n.category == Notification.CATEGORY_PROGRESS || template.endsWith("ProgressStyle") ||
                    e.getInt(Notification.EXTRA_PROGRESS_MAX) > 0 ||
                    e.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE) -> Progress
                n.category == Notification.CATEGORY_STOPWATCH || n.category == Notification.CATEGORY_ALARM ||
                    e.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) || NowBar.hasClock(n) -> Timers
                else -> Other
            }
        }

        /** Apps that play video, for those that don't declare android:appCategory. */
        private val VIDEO_APPS = setOf(
            "com.google.android.youtube", "com.google.android.apps.youtube.kids", "com.google.android.videos",
            "com.netflix.mediaclient", "com.amazon.avod.thirdpartyclient", "com.disney.disneyplus",
            "com.wbd.stream", "com.cbs.app", "tv.twitch.android.app", "com.crunchyroll.crunchyroid",
            "com.dazn", "tv.pluto.android", "com.vimeo.android.videoapp", "com.samsung.android.video",
            "it.rainet.raiplay",
        )

        /**
         * Media sessions don't say whether they're video, so: the app's declared category, then
         * known video apps, then the artwork (video thumbnails are wide, album/podcast art is square).
         */
        private fun isVideo(ctx: Context, pkg: String, n: Notification): Boolean {
            val category = runCatching { ctx.packageManager.getApplicationInfo(pkg, 0).category }
                .getOrDefault(ApplicationInfo.CATEGORY_UNDEFINED)
            if (category == ApplicationInfo.CATEGORY_VIDEO) return true
            if (category == ApplicationInfo.CATEGORY_AUDIO) return false
            if (pkg in VIDEO_APPS) return true
            val art = runCatching { n.getLargeIcon()?.loadDrawable(ctx) }.getOrNull() ?: return false
            return art.intrinsicHeight > 0 && art.intrinsicWidth.toFloat() / art.intrinsicHeight >= 1.25f
        }

        /** Parses the "kind" sent by the peer; older peers didn't send one. */
        fun parse(name: String?): OngoingKind = entries.firstOrNull { it.name == name } ?: Other
    }
}
