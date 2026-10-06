package com.deangelis.notificationsync

import org.junit.Assert.assertEquals
import org.junit.Test

class ReceiverConfigTest {
    @Test
    fun edidChecksumsAndFormats() {
        for (m in ReceiverConfig.modes) {
            val edid = ReceiverConfig.edid(m, 150).removePrefix("0001 ")
            val bytes = edid.chunked(2).map { it.toInt(16) }
            assertEquals(128, bytes.size)
            assertEquals(0, bytes.sum() % 256)
            // Preferred timing reads back as the mode.
            val d = bytes.subList(54, 72)
            assertEquals(m.width, d[2] or ((d[4] shr 4) shl 8))
            assertEquals(m.height, d[5] or ((d[7] shr 4) shl 8))
            println("${m.label}\n  wfd:  ${ReceiverConfig.videoFormats(m)}\n  wfd2: ${ReceiverConfig.video2Formats(m)}\n  edid: $edid")
        }
    }
}
