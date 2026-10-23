package com.deangelis.notificationsync

import android.app.Notification
import android.app.NotificationManager
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/** Posts mirrors on a real device and checks what the system made of them. */
@RunWith(AndroidJUnit4::class)
class MirrorLiveTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val nm = ctx.getSystemService(NotificationManager::class.java)

    private fun payload(key: String, kind: OngoingKind, live: Boolean) = JSONObject()
        .put("key", key).put("pkg", "com.example.test").put("app", "Test")
        .put("title", "Head north on Via Roma").put("text", "200 m")
        .put("ongoing", true).put("kind", kind.name).put("live", live).put("critical", "5 min")

    /** notify() is asynchronous, so give the system a moment to list it. */
    private fun posted(key: String): Notification {
        repeat(30) {
            nm.activeNotifications.firstOrNull { it.tag == key }?.let { return it.notification }
            Thread.sleep(100)
        }
        throw AssertionError("$key was never posted")
    }

    @Test
    fun liveOriginalBecomesLiveMirror() {
        assertTrue("Live notifications permission missing", nm.canPostPromotedNotifications())
        Mirror.post(ctx, payload("test-live", OngoingKind.Navigation, live = true), silent = true)
        val n = posted("test-live")
        assertEquals(OngoingKind.Navigation.channelId, n.channelId)
        assertTrue("not ongoing", n.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertTrue("not promoted to a Live Update", n.flags and Notification.FLAG_PROMOTED_ONGOING != 0)
        assertEquals("5 min", n.shortCriticalText)
    }

    @Test
    fun normalOriginalStaysNormal() {
        Mirror.post(ctx, payload("test-plain", OngoingKind.Video, live = false), silent = true)
        val n = posted("test-plain")
        assertEquals(OngoingKind.Video.channelId, n.channelId)
        assertTrue("promoted without being live", n.flags and Notification.FLAG_PROMOTED_ONGOING == 0)
    }

    @Test
    fun nowBarTimerBecomesALiveCountdownWithItsButtons() {
        assertTrue("Live notifications permission missing", nm.canPostPromotedNotifications())
        val end = System.currentTimeMillis() + 5 * 60_000
        // What the phone sends for a Samsung Clock timer: the end as "when", a counting-down chronometer, its buttons.
        val timer = JSONObject()
            .put("key", "test-timer").put("pkg", "com.sec.android.app.clockpackage").put("app", "Clock")
            .put("title", "Timer").put("text", "Pasta / 18:24").put("when", end)
            .put("ongoing", true).put("kind", OngoingKind.Timers.name).put("live", true)
            .put("chrono", JSONObject().put("down", true))
            .put("nowbar", JSONObject().put("acts", JSONArray(listOf("Cancel", "Pause"))))
        Mirror.post(ctx, timer, silent = true)
        val n = posted("test-timer")
        assertEquals(OngoingKind.Timers.channelId, n.channelId)
        assertTrue("not promoted to a Live Update", n.flags and Notification.FLAG_PROMOTED_ONGOING != 0)
        assertTrue(n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertTrue(n.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        assertEquals(end, n.`when`)
        assertEquals(listOf("Cancel", "Pause"), n.actions.map { it.title.toString() })
    }

    private fun png(size: Int): String {
        val out = ByteArrayOutputStream()
        Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun chipIconWidth(n: Notification): Int =
        n.extras.getParcelable(NowBar.PREFIX + "chipIcon", Icon::class.java)!!.loadDrawable(ctx)!!.intrinsicWidth

    private fun nowBarItem(key: String) = JSONObject()
        .put("key", key).put("pkg", "com.sec.android.app.clockpackage").put("app", "Clock")
        .put("title", "Timer").put("text", "Pasta / 18:24").put("large", png(8))
        .put("ongoing", true).put("kind", OngoingKind.Timers.name).put("live", true)

    @Test
    fun nowBarChipShowsTheAppsIconNotTheLargeImage() {
        // No icon of its own sent: the large icon is the app's.
        Mirror.post(ctx, nowBarItem("test-chip-a").put("nowbar", JSONObject().put("acts", JSONArray())), silent = true)
        assertEquals(8, chipIconWidth(posted("test-chip-a")))
        // The app's icon sent beside a large image of its own: the chip takes the app's.
        Mirror.post(ctx, nowBarItem("test-chip-b").put("nowbar", JSONObject().put("acts", JSONArray()).put("icon", png(16))), silent = true)
        assertEquals(16, chipIconWidth(posted("test-chip-b")))
    }

    @After
    fun cleanUp() {
        Mirror.cancel(ctx, "test-live")
        Mirror.cancel(ctx, "test-plain")
        Mirror.cancel(ctx, "test-timer")
        Mirror.cancel(ctx, "test-chip-a")
        Mirror.cancel(ctx, "test-chip-b")
    }
}
