package com.deangelis.bes.plugin.secondscreen

import android.content.Context
import android.hardware.display.DisplayManager
import android.util.DisplayMetrics
import android.view.Display
import kotlin.math.roundToInt

object ReceiverConfig {
    class Mode(
        val width: Int, val height: Int, val label: String,
        val cea: Int = -1, val vesa: Int = -1,
        val clockKHz: Int, val hBlank: Int, val hFront: Int, val hSync: Int, val vBlank: Int, val vFront: Int, val vSync: Int,
        val reducedBlanking: Boolean,
    ) {
        val r2 get() = vesa > 29
    }

    val modes = listOf(
        Mode(1920, 1080, "1920 × 1080", cea = 8, clockKHz = 148_500, hBlank = 280, hFront = 88, hSync = 44, vBlank = 45, vFront = 4, vSync = 5, reducedBlanking = false),
        Mode(1920, 1200, "1920 × 1200", vesa = 29, clockKHz = 154_000, hBlank = 160, hFront = 48, hSync = 32, vBlank = 35, vFront = 3, vSync = 6, reducedBlanking = true),
        Mode(2560, 1440, "2560 × 1440", vesa = 31, clockKHz = 241_500, hBlank = 160, hFront = 48, hSync = 32, vBlank = 41, vFront = 3, vSync = 5, reducedBlanking = true),
        Mode(2560, 1600, "2560 × 1600", vesa = 33, clockKHz = 268_500, hBlank = 160, hFront = 48, hSync = 32, vBlank = 46, vFront = 3, vSync = 6, reducedBlanking = true),
    )

    val scales = listOf(100, 125, 150, 175, 200)

    @Suppress("DEPRECATION")
    fun nativeSize(c: Context): Pair<Int, Int> {
        val m = DisplayMetrics()
        c.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(m)
        return maxOf(m.widthPixels, m.heightPixels) to minOf(m.widthPixels, m.heightPixels)
    }

    fun available(c: Context): List<Mode> {
        val (w, h) = nativeSize(c)
        return modes.filter { it.width <= w && it.height <= h }.ifEmpty { modes.take(1) }
    }

    fun native(c: Context): Mode = available(c).last()

    fun mode(c: Context): Mode = available(c).getOrNull(SecondScreenPrefs.receiverMode(c)) ?: native(c)

    fun videoFormats(m: Mode, windows: Boolean = false): String {
        val r1 = if (m.r2) modes[1] else m
        val native = if (windows && r1.vesa >= 0) (r1.vesa shl 3) or 1 else 8 shl 3
        val cea = 1L or (1L shl 6) or (1L shl 7) or (1L shl 8) or (if (r1.cea >= 0) 1L shl r1.cea else 0L)
        val vesa = if (r1.vesa >= 0) 1L shl r1.vesa else 0L
        fun codec(profile: Int) = "%02X 10 %08X %08X 00000000 00 0000 0000 00 none none".format(profile, cea, vesa)
        return "%02X 00 %s, %s".format(native, codec(2), codec(1))
    }

    fun video2Formats(m: Mode): String {
        val native = if (m.cea >= 0) m.cea shl 2 else (m.vesa shl 2) or 1
        val cea = 1L or (if (m.cea >= 0) 1L shl m.cea else 0L)
        val vesa = if (m.vesa >= 0) 1L shl m.vesa else 0L
        val level = if (m.width * m.height > 1920 * 1200) 0x80 else 0x10
        fun codec(profile: Int) = "01 %02X %04X %012X %012X 000000000000 00 0000 0000 00".format(profile, level, cea, vesa)
        return "%02X %s, %s 00".format(native, codec(2), codec(1))
    }

    fun edid(m: Mode, scale: Int): String {
        val widthMm = (m.width / (96.0 * scale / 100) * 25.4).roundToInt()
        val heightMm = (m.height / (96.0 * scale / 100) * 25.4).roundToInt()
        val e = ByteArray(128)
        var i = 0
        fun put(vararg b: Int) { for (x in b) e[i++] = x.toByte() }
        put(0x00, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0x00)
        put(0x08, 0xB3, 0x01, 0x00)
        val serial = 10_000 + modes.indexOf(m) * 1000 + scale
        put(serial and 0xFF, (serial shr 8) and 0xFF, 0, 0)
        put(1, 36, 1, 3)
        put(0x80, (widthMm + 5) / 10, (heightMm + 5) / 10, 0x78, 0x0A)
        put(0xEE, 0x91, 0xA3, 0x54, 0x4C, 0x99, 0x26, 0x0F, 0x50, 0x54)
        put(0x21, 0x08, 0x00)
        put(0xD1, 0xC0, 0xD1, 0x00, 0x81, 0xC0, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1)
        val clock = m.clockKHz / 10
        put(clock and 0xFF, clock shr 8)
        put(m.width and 0xFF, m.hBlank and 0xFF, ((m.width shr 8) shl 4) or (m.hBlank shr 8))
        put(m.height and 0xFF, m.vBlank and 0xFF, ((m.height shr 8) shl 4) or (m.vBlank shr 8))
        put(m.hFront and 0xFF, m.hSync and 0xFF, ((m.vFront and 0xF) shl 4) or (m.vSync and 0xF))
        put(((m.hFront shr 8) shl 6) or ((m.hSync shr 8) shl 4) or ((m.vFront shr 4) shl 2) or (m.vSync shr 4))
        put(widthMm and 0xFF, heightMm and 0xFF, ((widthMm shr 8) shl 4) or (heightMm shr 8))
        put(0, 0, if (m.reducedBlanking) 0x1A else 0x1E)
        put(0, 0, 0, 0xFC, 0)
        "Second screen".toByteArray().forEach { put(it.toInt()) }
        put(0, 0, 0, 0xFD, 0, 56, 76, 30, 110, 28, 0x00, 0x0A, 0x20, 0x20, 0x20, 0x20, 0x20, 0x20)
        put(0, 0, 0, 0x10, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
        put(0)
        e[127] = ((256 - e.take(127).sumOf { it.toInt() and 0xFF } % 256) % 256).toByte()
        return "0001 " + e.joinToString("") { "%02X".format(it.toInt() and 0xFF) }
    }
}
