package com.deangelis.bes.plugin.notifications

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

object NowBar {
    const val PREFIX = "android.ongoingActivityNoti."
    private const val CLOCK_VIEWS = PREFIX + "chronometerRemoteView"
    private const val TAG = "NowBar"
    private const val SYSTEM_UI = "com.android.systemui"

    class Clock(val at: Long, val down: Boolean, val running: Boolean, val shown: String?)

    class Reading(
        val title: String?,
        val text: String?,
        val chip: String?,
        val clock: Clock?,
        val progress: Pair<Int, Int>?,
        val actions: List<String>,
        val json: JSONObject,
    )

    fun isNowBar(n: Notification): Boolean = n.extras.keySet().any { it.startsWith(PREFIX) }
    fun hasClock(n: Notification): Boolean = n.extras.containsKey(CLOCK_VIEWS)

    fun read(ctx: Context, sbn: StatusBarNotification): Reading? {
        if (sbn.packageName == SYSTEM_UI) return null
        val n = sbn.notification
        val keys = n.extras.keySet().filter { it.startsWith(PREFIX) }
        if (keys.isEmpty()) return null
        val fields = simpleFields(n.extras, keys)
        val now = System.currentTimeMillis()
        val text = (fields["nowbarSecondaryInfo"] ?: fields["secondaryInfo"]) as? String
        val clock = if (CLOCK_VIEWS in keys) {
            clockOf(ctx, n.extras) ?: endFromText(text, now, ZoneId.systemDefault())?.let { Clock(it, true, true, null) }
        } else null
        val labels = n.actions.orEmpty().map { a -> if (a.actionIntent != null && a.remoteInputs.isNullOrEmpty()) a.title.toString() else "" }
        return reading(fields, clock, labels)
    }

    @Suppress("DEPRECATION")
    private fun simpleFields(e: Bundle, keys: List<String>): Map<String, Any?> = buildMap {
        for (k in keys) when (val v = e.get(k)) {
            is CharSequence -> put(k.removePrefix(PREFIX), v.toString().take(200))
            is Int, is Long, is Boolean -> put(k.removePrefix(PREFIX), v)
        }
    }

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

    internal fun wallClock(base: Long, nowElapsed: Long, nowWall: Long): Long = (nowWall + (base - nowElapsed) + 500) / 1000 * 1000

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

    private fun <T> onMainThread(block: () -> T?): T? {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val task = FutureTask { block() }
        Handler(Looper.getMainLooper()).post(task)
        return runCatching { task.get(2, TimeUnit.SECONDS) }.getOrNull()
    }

    const val EXTRA_KEY = "com.deangelis.bes.plugin.notifications.NOWBAR_KEY"
    const val EXTRA_INDEX = "com.deangelis.bes.plugin.notifications.NOWBAR_INDEX"

    fun press(ctx: Context, key: String, index: Int) {
        NotifHub.sendBackWhenConnected(ctx.applicationContext, key, JSONObject().put("t", "act").put("i", index)) {}
    }

    fun action(sbn: StatusBarNotification, index: Int): Notification.Action? =
        sbn.notification.takeIf(::isNowBar)?.actions?.getOrNull(index)
            ?.takeIf { it.actionIntent != null && it.remoteInputs.isNullOrEmpty() }
}

class NowBarActionReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val key = intent.getStringExtra(NowBar.EXTRA_KEY) ?: return
        NowBar.press(ctx, key, intent.getIntExtra(NowBar.EXTRA_INDEX, -1))
    }
}
