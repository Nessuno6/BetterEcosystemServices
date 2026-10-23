package com.deangelis.notificationsync

import android.app.Notification
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.Chronometer
import android.widget.FrameLayout
import android.widget.RemoteViews
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/**
 * Samsung's Now Bar (One UI "live notifications"): apps like Clock don't use Android's own Live Updates,
 * they put a private `android.ongoingActivityNoti.*` description in their notification's extras. Read here
 * and turned into the ordinary fields the mirror already knows (title, text, a chronometer, "live"), so the
 * other device shows it as a live notification too.
 */
object NowBar {
    const val PREFIX = "android.ongoingActivityNoti."
    private const val CLOCK_VIEWS = PREFIX + "chronometerRemoteView"
    private const val TAG = "NowBar"

    /** SystemUI posts its own stand-ins for the Now Bar (a "MediaOngoingActivity" for players): not real notifications. */
    private const val SYSTEM_UI = "com.android.systemui"

    /** A timer or stopwatch. [at] is when it ends (counting [down]) or began; a paused one only has [shown]. */
    class Clock(val at: Long, val down: Boolean, val running: Boolean, val shown: String?)

    class Reading(
        val title: String?,
        val text: String?,
        /** The short text of the status bar chip, when it isn't a clock. */
        val chip: String?,
        val clock: Clock?,
        /** (value, max) of a progress bar. */
        val progress: Pair<Int, Int>?,
        /** Labels of the buttons, by position in the notification's actions. */
        val actions: List<String>,
        /** What the peer is told, besides the ordinary fields. */
        val json: JSONObject,
    )

    fun isNowBar(n: Notification): Boolean = n.extras.keySet().any { it.startsWith(PREFIX) }

    /** A timer or stopwatch: its running time is drawn by a view of the app's, not by the notification. */
    fun hasClock(n: Notification): Boolean = n.extras.containsKey(CLOCK_VIEWS)

    fun read(ctx: Context, sbn: StatusBarNotification): Reading? {
        if (sbn.packageName == SYSTEM_UI) return null
        val n = sbn.notification
        val keys = n.extras.keySet().filter { it.startsWith(PREFIX) }
        if (keys.isEmpty()) return null
        val fields = simpleFields(n.extras, keys)
        val now = System.currentTimeMillis()
        val text = (fields["nowbarSecondaryInfo"] ?: fields["secondaryInfo"]) as? String
        // Without the app's clock view (hidden by a future update, say) the end time is still in its text.
        val clock = if (CLOCK_VIEWS in keys) {
            clockOf(ctx, n.extras) ?: endFromText(text, now, ZoneId.systemDefault())?.let { Clock(it, true, true, null) }
        } else null
        val labels = n.actions.orEmpty().map { a -> if (a.actionIntent != null && a.remoteInputs.isNullOrEmpty()) a.title.toString() else "" }
        return reading(fields, clock, labels)
    }

    /** The extras' plain values (text, numbers, flags), by name without the prefix; icons and views can't travel. */
    @Suppress("DEPRECATION")
    private fun simpleFields(e: Bundle, keys: List<String>): Map<String, Any?> = buildMap {
        for (k in keys) when (val v = e.get(k)) {
            is CharSequence -> put(k.removePrefix(PREFIX), v.toString().take(200))
            is Int, is Long, is Boolean -> put(k.removePrefix(PREFIX), v)
        }
    }

    /** Pure part of [read]: what a Now Bar's fields say, in terms of an ordinary notification. */
    internal fun reading(fields: Map<String, Any?>, clock: Clock?, labels: List<String>): Reading {
        fun text(vararg names: String) = names.firstNotNullOfOrNull { (fields[it] as? String)?.trim()?.takeIf(String::isNotEmpty) }
        val max = (fields["progressMax"] as? Number)?.toInt() ?: 0
        val json = JSONObject()
            .put("style", fields["style"] ?: JSONObject.NULL)
            .put("acts", JSONArray(labels))
        clock?.let { json.put("clock", JSONObject().put("down", it.down).put("running", it.running)) }
        return Reading(
            title = text("nowbarPrimaryInfo", "primaryInfo"),
            text = text("nowbarSecondaryInfo", "secondaryInfo"),
            chip = text("chipExpandedText"),
            clock = clock,
            progress = if (max > 0) ((fields["progress"] as? Number)?.toInt() ?: 0) to max else null,
            actions = labels,
            json = json,
        )
    }

    private val END_AFTER_SLASH = Regex("""/\s*(\d{1,2}):(\d{2})(?:\s*([AaPp])\.?[Mm]\.?)?\s*$""")

    /** "BEStest / 18:24": Samsung Clock's second line ends with the time the timer ends; the next time it's that. */
    internal fun endFromText(text: String?, nowMs: Long, zone: ZoneId): Long? {
        val m = END_AFTER_SLASH.find(text ?: return null) ?: return null
        var hour = m.groupValues[1].toInt()
        val minute = m.groupValues[2].toInt()
        m.groupValues[3].lowercase().takeIf { it.isNotEmpty() }?.let { ap ->
            if (hour !in 1..12) return null
            hour = hour % 12 + if (ap == "p") 12 else 0
        }
        if (hour > 23 || minute > 59) return null
        val now = Instant.ofEpochMilli(nowMs).atZone(zone)
        var end = now.toLocalDate().atTime(hour, minute).atZone(zone)
        if (end.toInstant().toEpochMilli() <= nowMs) end = end.plusDays(1)
        return end.toInstant().toEpochMilli()
    }

    /** A chronometer's base is on the elapsed-realtime clock; the peer needs wall-clock time, rounded so re-reads agree. */
    internal fun wallClock(base: Long, nowElapsed: Long, nowWall: Long): Long = (nowWall + (base - nowElapsed) + 500) / 1000 * 1000

    // ---------------------------------------------------------------- the app's clock view

    private fun clockOf(ctx: Context, e: Bundle): Clock? {
        val views = e.getParcelable(CLOCK_VIEWS, RemoteViews::class.java) ?: return null
        val chronometer = onMainThread { runCatching { find(views.apply(ctx, FrameLayout(ctx))) }.onFailure { Log.w(TAG, "clock view", it) }.getOrNull() }
            ?: return null
        val nowElapsed = SystemClock.elapsedRealtime()
        val shown = chronometer.text?.toString()?.takeIf { it.isNotBlank() }
        return Clock(
            wallClock(chronometer.base, nowElapsed, System.currentTimeMillis()),
            chronometer.isCountDown,
            running = isRunning(shown, chronometer.base, nowElapsed),
            shown = shown,
        )
    }

    /**
     * Whether a clock is ticking. Its view can't say (the field is private), but a view that was told the
     * time and then stopped shows that time instead of the one its base gives: Samsung Clock pauses a timer
     * by writing the remaining time as text next to a base of "now".
     */
    internal fun isRunning(shown: String?, base: Long, nowElapsed: Long): Boolean {
        val seconds = shown?.split(':')?.map { it.trim().toIntOrNull() ?: return true }?.takeIf { it.size in 2..3 } ?: return true
        val shownSeconds = seconds.fold(0) { acc, part -> acc * 60 + part }
        return kotlin.math.abs(shownSeconds - kotlin.math.abs(base - nowElapsed) / 1000) <= 3
    }

    private fun find(v: View): Chronometer? {
        if (v is Chronometer) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))?.let { return it }
        return null
    }

    /** Views are made on the main thread; notifications are read on a worker. */
    private fun <T> onMainThread(block: () -> T?): T? {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val task = FutureTask { block() }
        Handler(Looper.getMainLooper()).post(task)
        return runCatching { task.get(2, TimeUnit.SECONDS) }.getOrNull()
    }

    // ---------------------------------------------------------------- the buttons

    const val EXTRA_KEY = "com.deangelis.notificationsync.NOWBAR_KEY"
    const val EXTRA_INDEX = "com.deangelis.notificationsync.NOWBAR_INDEX"

    /**
     * A button of the mirror was pressed: press the same one on the original, on the device it is on. A Now Bar
     * item's buttons (Pause, Cancel…) are plain broadcasts, so they work from a distance.
     */
    fun press(ctx: Context, key: String, index: Int) {
        // We may have been started cold by the tap, so give discovery a moment to find the device.
        SyncEngine.start(ctx.applicationContext)
        SyncEngine.sendBackWhenConnected(key, JSONObject().put("t", "act").put("i", index)) {}
    }

    /** The original's button [index], if [sbn] is a Now Bar item and the button is a plain press (not a reply field). */
    fun action(sbn: StatusBarNotification, index: Int): Notification.Action? =
        sbn.notification.takeIf(::isNowBar)?.actions?.getOrNull(index)
            ?.takeIf { it.actionIntent != null && it.remoteInputs.isNullOrEmpty() }
}

/** Receives the presses of a mirrored Now Bar item's buttons. */
class NowBarActionReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val key = intent.getStringExtra(NowBar.EXTRA_KEY) ?: return
        NowBar.press(ctx, key, intent.getIntExtra(NowBar.EXTRA_INDEX, -1))
    }
}
