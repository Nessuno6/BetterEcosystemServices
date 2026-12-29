package com.deangelis.bes.plugin.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppAccentColorPolicyTest {

    @Test
    fun extractsYoutubeRedFromWhiteIconBackground() {
        val pixels = IntArray(24 * 24) { 0xFFFFFFFF.toInt() }
        // Red play button rectangle in the center
        for (y in 7 until 17) {
            for (x in 5 until 19) {
                pixels[y * 24 + x] = 0xFFFF0033.toInt()
            }
        }
        val extracted = AppAccentColorPolicy.extractDominantColorFromPixels(pixels)
        val resolved = AppAccentColorPolicy.resolveColor(
            sourceNotificationColor = 0,
            extractedAppIconColor = extracted,
        )
        val r = (resolved shr 16) and 0xFF
        val g = (resolved shr 8) and 0xFF
        val b = resolved and 0xFF
        assertTrue("Expected red channel high, got $r", r >= 230)
        assertTrue("Expected green channel low, got $g", g <= 20)
        assertTrue("Expected blue channel low, got $b", b <= 65)
        assertNotEquals(AppAccentColorPolicy.DEFAULT_ACCENT_COLOR_ARGB, resolved)
    }

    @Test
    fun ignoresNeutralDarkGraySourceColorInFavorOfVibrantAppIcon() {
        val resolved = AppAccentColorPolicy.resolveColor(
            sourceNotificationColor = 0xFF282828.toInt(),
            extractedAppIconColor = 0xFF1DB954.toInt(),
        )
        assertEquals(0xFF1DB954.toInt(), resolved)
    }

    @Test
    fun fallsBackToDefaultBlueWhenBothAreEmpty() {
        val resolved = AppAccentColorPolicy.resolveColor(
            sourceNotificationColor = 0,
            extractedAppIconColor = null,
        )
        assertEquals(AppAccentColorPolicy.DEFAULT_ACCENT_COLOR_ARGB, resolved)
    }
}
