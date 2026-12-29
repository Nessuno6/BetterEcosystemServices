package com.deangelis.bes.plugin.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AppIconCropPolicyTest {

    @Test
    fun cropsWhiteTrayAroundSolidSquircleIcon() {
        val size = 100
        val pixels = IntArray(size * size) { 0xFFFFFFFF.toInt() }
        for (y in 20 until 80) {
            for (x in 20 until 80) {
                pixels[y * size + x] = 0xFF1A73E8.toInt()
            }
        }
        val crop = AppIconCropPolicy.computeIconPackCrop(pixels, size, size)
        assertNotNull(crop)
        assertEquals(20, crop!!.left)
        assertEquals(20, crop.top)
        assertEquals(80, crop.right)
        assertEquals(80, crop.bottom)
    }

    @Test
    fun keepsWideGlyphOnWhiteBackgroundIntact() {
        val size = 100
        val pixels = IntArray(size * size) { 0xFFFFFFFF.toInt() }
        // Wide YouTube-like play rectangle on white background
        for (y in 32 until 68) {
            for (x in 15 until 85) {
                pixels[y * size + x] = 0xFFFF0000.toInt()
            }
        }
        val crop = AppIconCropPolicy.computeIconPackCrop(pixels, size, size)
        assertNull(crop)
    }

    @Test
    fun trimsTransparentPaddingSquare() {
        val size = 100
        val pixels = IntArray(size * size) { 0x00000000 }
        for (y in 15 until 85) {
            for (x in 15 until 85) {
                pixels[y * size + x] = 0xFF22AA55.toInt()
            }
        }
        val crop = AppIconCropPolicy.computeIconPackCrop(pixels, size, size)
        assertNotNull(crop)
        assertEquals(70, crop!!.width)
        assertEquals(70, crop.height)
    }
}
