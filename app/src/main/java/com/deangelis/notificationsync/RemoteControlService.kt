package com.deangelis.notificationsync

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Path
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent

/**
 * Lets another of your devices control this one while it's mirroring its screen there: replays
 * the touches and the Back / Home / Recents buttons it sends. Does nothing else, reads nothing on
 * screen, and is idle unless a mirroring session from a paired device is running.
 *
 * Touches are streamed as one continuing gesture (down → moves → up), so drags and scrolls follow
 * the finger instead of playing back when it lifts.
 */
class RemoteControlService : AccessibilityService() {
    companion object {
        @Volatile var instance: RemoteControlService? = null
            private set

        fun enabled(c: Context): Boolean {
            val me = ComponentName(c, RemoteControlService::class.java).flattenToString()
            val list = Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            return list.split(':').any { it.equals(me, ignoreCase = true) }
        }

        /** Shortest piece of a continuing stroke, in ms. */
        private const val MIN_SEGMENT_MS = 8L
    }

    override fun onServiceConnected() {
        instance = this
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    // ------------------------------------------------------------------ touch replay

    private val lock = Any()
    private var stroke: GestureDescription.StrokeDescription? = null
    private var lastX = 0f
    private var lastY = 0f
    private var lastTime = 0L
    private var dispatching = false
    private val pending = ArrayDeque<FloatArray>()
    private var upPending = false

    /** A touch in screen pixels: [action] is one of [ScreenStream.TOUCH_DOWN] etc. */
    fun touch(action: Byte, x: Float, y: Float) = synchronized(lock) {
        when (action) {
            ScreenStream.TOUCH_DOWN -> {
                pending.clear()
                upPending = false
                lastX = x; lastY = y
                lastTime = SystemClock.uptimeMillis()
                val s = GestureDescription.StrokeDescription(point(x, y), 0, 1, true)
                stroke = s
                dispatch(s)
            }
            ScreenStream.TOUCH_MOVE -> if (stroke != null) {
                pending.addLast(floatArrayOf(x, y))
                if (!dispatching) next()
            }
            ScreenStream.TOUCH_UP -> if (stroke != null) {
                pending.addLast(floatArrayOf(x, y))
                upPending = true
                if (!dispatching) next()
            }
        }
    }

    fun key(key: Byte) {
        performGlobalAction(
            when (key) {
                ScreenStream.KEY_HOME -> GLOBAL_ACTION_HOME
                ScreenStream.KEY_RECENTS -> GLOBAL_ACTION_RECENTS
                ScreenStream.KEY_NOTIFICATIONS -> GLOBAL_ACTION_NOTIFICATIONS
                ScreenStream.KEY_QUICK_SETTINGS -> GLOBAL_ACTION_QUICK_SETTINGS
                else -> GLOBAL_ACTION_BACK
            }
        )
    }

    private fun point(x: Float, y: Float) = Path().apply { moveTo(x, y) }

    /** Continues the stroke through every point that came in meanwhile (called with [lock] held). */
    private fun next() {
        val prev = stroke ?: return
        if (pending.isEmpty()) return
        val path = Path().apply { moveTo(lastX, lastY) }
        while (pending.isNotEmpty()) {
            val p = pending.removeFirst()
            path.lineTo(p[0], p[1])
            lastX = p[0]; lastY = p[1]
        }
        val now = SystemClock.uptimeMillis()
        val duration = (now - lastTime).coerceIn(MIN_SEGMENT_MS, 1000L)
        lastTime = now
        val finish = upPending
        val s = runCatching { prev.continueStroke(path, 0, duration, !finish) }.getOrNull() ?: run {
            stroke = null
            return
        }
        stroke = if (finish) null else s
        dispatch(s)
    }

    private fun dispatch(s: GestureDescription.StrokeDescription) {
        dispatching = true
        val ok = dispatchGesture(GestureDescription.Builder().addStroke(s).build(), object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) = synchronized(lock) {
                dispatching = false
                next()
            }
            override fun onCancelled(g: GestureDescription?) = synchronized(lock) {
                dispatching = false
                stroke = null
                pending.clear()
            }
        }, null)
        if (!ok) {
            dispatching = false
            stroke = null
        }
    }
}
