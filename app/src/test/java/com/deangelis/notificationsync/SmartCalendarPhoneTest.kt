package com.deangelis.notificationsync

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone's side of Smart Calendar Sync that runs without a device: parsing what the PC sends. */
class SmartCalendarPhoneTest {

    private fun digest(headline: String = "Una giornata tranquilla") = JSONObject()
        .put("t", "calDigest")
        .put("title", "Your day · 18:00")
        .put("headline", headline)
        .put("lines", JSONArray(listOf("Marco: cena sabato · WhatsApp")))
        .put("byAi", true)
        .put("note", JSONObject.NULL)

    @Test
    fun `a summary becomes an entry and survives a round trip`() {
        val e = Summaries.entryOf("I7-9700K", digest(), 1000L)
        assertEquals("Your day · 18:00", e.title)
        assertEquals(listOf("Marco: cena sabato · WhatsApp"), e.lines)
        assertNull(e.note)
        assertTrue(e.byAi)
        assertEquals(e, Summaries.Entry.fromJson(e.toJson()))
    }

    @Test
    fun `a summary without a title still gets one`() {
        assertEquals("Your day", Summaries.entryOf("PC", JSONObject().put("headline", "x"), 0).title)
    }

    @Test
    fun `the same summary again moments later is kept once, a new one or a later one is not a repeat`() {
        val first = Summaries.entryOf("PC", digest(), 0)
        assertFalse(Summaries.isRepeat(null, first))
        assertTrue(Summaries.isRepeat(first, Summaries.entryOf("PC", digest(), 60_000)))
        assertFalse(Summaries.isRepeat(first, Summaries.entryOf("PC", digest("Altro"), 60_000)))
        assertFalse(Summaries.isRepeat(first, Summaries.entryOf("PC", digest(), 10 * 60_000)))
        assertFalse(Summaries.isRepeat(first, Summaries.entryOf("Other PC", digest(), 60_000)))
    }

    @Test
    fun `the review list from the PC is read with its optional fields`() {
        val msg = JSONObject()
            .put("t", "calReview")
            .put("target", "Calendar on S25")
            .put("error", JSONObject.NULL)
            .put("items", JSONArray()
                .put(JSONObject().put("id", 12).put("action", "UPDATE").put("title", "Cena").put("when", "Fri 16 Oct · 21:00–22:00")
                    .put("was", "Fri 16 Oct · 20:00–22:00").put("location", "Da Marco").put("description", "").put("source", "WhatsApp · Marco")
                    .put("snippet", "Marco: alle 21").put("error", JSONObject.NULL))
                .put(JSONObject().put("id", 13).put("action", "CREATE").put("title", "Pranzo").put("when", "Sat").put("was", JSONObject.NULL)
                    .put("location", JSONObject.NULL).put("description", "x").put("source", "s").put("snippet", "").put("error", "Phone not connected")))
        val r = PhoneCalendar.parseReview("I7-9700K", msg)
        assertEquals(2, r.items.size)
        assertEquals("Calendar on S25", r.target)
        assertNull(r.error)
        assertEquals("I7-9700K", r.pc)
        assertFalse(r.loading)
        with(r.items[0]) {
            assertEquals(12L, id)
            assertEquals("UPDATE", action)
            assertEquals("Fri 16 Oct · 20:00–22:00", was)
            assertEquals("Da Marco", location)
            assertNull(error)
        }
        with(r.items[1]) {
            assertNull(was)
            assertNull(location)
            assertEquals("Phone not connected", error)
        }
    }

    @Test
    fun `an empty or broken review list is just empty`() {
        assertTrue(PhoneCalendar.parseReview("PC", JSONObject().put("t", "calReview")).items.isEmpty())
    }

    // ------------------------------------------------------------- asking the PC's AI

    @Test
    fun `the PC's answer is read with its sources`() {
        val msg = JSONObject().put("t", "calAnswer").put("req", "a1").put("answer", "Sabato alle 20.").put("error", JSONObject.NULL)
            .put("sources", JSONArray()
                .put(JSONObject().put("label", "M12").put("title", "Marco · WhatsApp").put("detail", "Fri 20:00 Marco: cena?"))
                .put(JSONObject().put("label", "E4").put("title", "Cena").put("detail", "Sat 20:00"))
                .put(JSONObject().put("label", "D2026-10-15").put("title", "Summary").put("detail", "x")))
        val e = PcAssistant.parseAnswer("I7-9700K", msg)
        assertEquals("a1", e.req)
        assertEquals("Sabato alle 20.", e.answer)
        assertNull(e.error)
        assertFalse(e.waiting)
        assertEquals("I7-9700K", e.pc)
        assertEquals(listOf(PcAssistant.Kind.Message, PcAssistant.Kind.Event, PcAssistant.Kind.Summary), e.sources.map { it.kind })
        assertEquals("Marco · WhatsApp", e.sources[0].title)
    }

    @Test
    fun `an answer that failed shows the PC's reason`() {
        val e = PcAssistant.parseAnswer("PC", JSONObject().put("t", "calAnswer").put("req", "a2").put("answer", "").put("error", "Couldn't reach the AI"))
        assertNull(e.answer)
        assertEquals("Couldn't reach the AI", e.error)
        assertTrue(e.sources.isEmpty())
        assertFalse(e.waiting)
    }

    // ------------------------------------------------------------- outbox for PCs that were off

    @Test
    fun `the outbox keeps only what the PC reads`() {
        val post = JSONObject().put("t", "post").put("key", "k").put("pkg", "com.whatsapp").put("app", "WhatsApp")
            .put("title", "Marco").put("text", "Cena?").put("when", 5L).put("ongoing", false)
            .put("conv", JSONObject().put("msgs", JSONArray()))
            .put("large", "BASE64ICON").put("small", "x").put("media", JSONObject.NULL).put("from", "me").put("id", "uuid")
        val slim = PcOutbox.strip(post)
        assertEquals(setOf("t", "key", "pkg", "app", "title", "text", "when", "ongoing", "conv"), slim.keys().asSequence().toSet())
        assertEquals("Cena?", slim.getString("text"))
    }

    private fun entries(n: Int, time: (Int) -> Long = { it.toLong() }, text: String = "x") =
        (0 until n).map { PcOutbox.Entry(time(it), JSONObject().put("text", text)) }

    @Test
    fun `the outbox drops what's older than a week and keeps the newest when full`() {
        val now = PcOutbox.MAX_AGE_MS * 2
        val kept = PcOutbox.prune(entries(3, { if (it == 0) 0L else now - 1000 }), now)
        assertEquals(2, kept.size)
        val full = PcOutbox.prune(entries(PcOutbox.MAX_PER_PC + 10, { now - 10_000 + it }), now)
        assertEquals(PcOutbox.MAX_PER_PC, full.size)
        assertEquals(now - 10_000 + 10, full.first().time)
    }

    @Test
    fun `backlog chunks fit the size limit but always move forward`() {
        val small = entries(100, text = "y".repeat(100))
        val n = PcOutbox.nextChunk(small, 2_000)
        assertTrue(n in 1..20)
        assertEquals(100, PcOutbox.nextChunk(small, PcOutbox.CHUNK_BYTES))
        assertEquals(1, PcOutbox.nextChunk(entries(3, text = "z".repeat(5_000)), 1_000)) // one too big still goes
    }

    @Test
    fun `calendar accounts are named the way Samsung Calendar shows them`() {
        assertEquals("Samsung account", PhoneCalendar.accountLabel("x@samsung.com", "com.osp.app.signin"))
        assertEquals("Google · me@gmail.com", PhoneCalendar.accountLabel("me@gmail.com", "com.google"))
        assertEquals("This phone only", PhoneCalendar.accountLabel("My calendar", "LOCAL"))
        assertEquals("Exchange", PhoneCalendar.accountLabel("Exchange", "com.android.exchange"))
        assertEquals("", PhoneCalendar.accountLabel(null, null))
    }
}
