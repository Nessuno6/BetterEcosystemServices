package com.deangelis.notificationsync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** What a Samsung Now Bar item (Clock timers…) says, in the ordinary terms the mirror sends. */
class NowBarTest {
    private val zone = ZoneId.of("Europe/Rome")
    private fun at(hour: Int, minute: Int, second: Int = 0, day: Int = 23) =
        ZonedDateTime.of(2026, 10, day, hour, minute, second, 0, zone).toInstant().toEpochMilli()

    @Test
    fun theEndTimeIsInTheSecondLine() {
        val now = at(18, 13, 48)
        assertEquals(at(18, 24), NowBar.endFromText("BEStest / 18:24", now, zone))
        assertEquals(at(18, 18), NowBar.endFromText("2 h / 18:18", now, zone))
        assertEquals(at(20, 5), NowBar.endFromText("Pasta / 8:05 PM", now, zone))
        assertEquals(at(12, 0, day = 24), NowBar.endFromText("Lunch / 12:00 pm", now, zone)) // noon today has passed
        assertEquals(at(0, 30, day = 24), NowBar.endFromText("Sleep / 12:30 AM", now, zone))
    }

    @Test
    fun anEndTimeThatAlreadyPassedIsTomorrows() {
        assertEquals(at(6, 30, day = 24), NowBar.endFromText("Alarm / 06:30", at(23, 50), zone))
    }

    @Test
    fun otherTextsHaveNoEndTime() {
        val now = at(18, 0)
        assertNull(NowBar.endFromText(null, now, zone))
        assertNull(NowBar.endFromText("BEStest / Paused", now, zone))
        assertNull(NowBar.endFromText("18:24", now, zone)) // no label and slash: not Clock's line
        assertNull(NowBar.endFromText("Timer / 25:61", now, zone))
        assertNull(NowBar.endFromText("Timer / 13:00 PM", now, zone))
    }

    @Test
    fun aPausedClockShowsATimeItsBaseDoesntGive() {
        val now = 103_157_861L
        assertTrue(NowBar.isRunning("05:11", now + 311_767, now)) // counting down to its base
        assertTrue(NowBar.isRunning("00:42", now - 42_300, now)) // counting up from its base
        assertTrue(NowBar.isRunning("1:02:03", now + 3_723_000, now))
        assertFalse(NowBar.isRunning("02:23", now - 1, now)) // Samsung's paused timer: the left time as text, base "now"
        assertFalse(NowBar.isRunning("1:00:00", now, now))
        assertTrue(NowBar.isRunning(null, now, now))
        assertTrue(NowBar.isRunning("soon", now, now))
    }

    @Test
    fun theWallClockTimeSurvivesRereading() {
        assertEquals(1_800_000_001_000L, NowBar.wallClock(1_000_500, 1_000_000, 1_800_000_000_123))
        // Two reads a few milliseconds apart agree, so an unchanged item isn't sent again.
        assertEquals(NowBar.wallClock(1_000_500, 1_000_000, 1_800_000_000_123), NowBar.wallClock(1_000_500, 1_000_000, 1_800_000_000_126))
    }

    @Test
    fun anItemIsDescribedInOrdinaryTerms() {
        val clock = NowBar.Clock(1_000, down = true, running = true, shown = "05:11")
        val r = NowBar.reading(
            mapOf("nowbarPrimaryInfo" to "Timer", "secondaryInfo" to "BEStest / 18:24", "style" to 1, "chipExpandedText" to " 5 min "),
            clock, listOf("Cancel", "", "Pause"),
        )
        assertEquals("Timer", r.title)
        assertEquals("BEStest / 18:24", r.text)
        assertEquals("5 min", r.chip)
        assertSame(clock, r.clock)
        assertNull(r.progress)
        assertEquals(listOf("Cancel", "", "Pause"), r.actions)
        assertEquals(3, r.json.getJSONArray("acts").length())
        assertEquals(1, r.json.getInt("style"))
        assertTrue(r.json.getJSONObject("clock").getBoolean("down"))
    }

    @Test
    fun theNowBarWordingWinsAndProgressIsRead() {
        val r = NowBar.reading(
            mapOf("primaryInfo" to "Run", "nowbarPrimaryInfo" to "Morning run", "secondaryInfo" to "a", "nowbarSecondaryInfo" to "5 km", "progress" to 3, "progressMax" to 10),
            null, emptyList(),
        )
        assertEquals("Morning run", r.title)
        assertEquals("5 km", r.text)
        assertEquals(3 to 10, r.progress)
        assertNull(r.clock)
        assertFalse(r.json.has("clock"))
    }

    @Test
    fun blankFieldsSayNothing() {
        val r = NowBar.reading(mapOf("primaryInfo" to "  ", "progressMax" to 0), null, emptyList())
        assertNull(r.title)
        assertNull(r.text)
        assertNull(r.progress)
    }
}
