package com.deangelis.bes.plugin.notifications

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PcOutboxTest {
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
        assertEquals(1, PcOutbox.nextChunk(entries(3, text = "z".repeat(5_000)), 1_000))
    }
}
