package com.deangelis.bes.plugin.notifications

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Extracts a vibrant brand accent color from a synced app's icon bitmap so mirrored
 * notifications, Live Notifications, Now Bar pills, and Watch cards match the source app
 * (e.g. YouTube red, Spotify green, Reddit orange) instead of falling back to hardcoded blue.
 */
internal object AppAccentColorPolicy {
    const val DEFAULT_ACCENT_COLOR_ARGB: Int = 0xFF387AFF.toInt()

    fun resolveColor(
        sourceNotificationColor: Int,
        extractedAppIconColor: Int?,
        defaultColor: Int = DEFAULT_ACCENT_COLOR_ARGB,
    ): Int {
        val vibrantIcon = sanitizeVibrantColor(extractedAppIconColor)
        val vibrantSource = sanitizeVibrantColor(sourceNotificationColor)
        return vibrantIcon
            ?: vibrantSource
            ?: sanitizeSourceColor(sourceNotificationColor)
            ?: normalizeOpaqueColor(extractedAppIconColor)
            ?: defaultColor
    }

    fun extractFromBitmap(bitmap: Bitmap): Int? = runCatching {
        val sample = if (bitmap.width > 24 || bitmap.height > 24) {
            Bitmap.createScaledBitmap(bitmap, 24, 24, true)
        } else {
            bitmap
        }
        val pixels = IntArray(sample.width * sample.height)
        sample.getPixels(pixels, 0, sample.width, 0, 0, sample.width, sample.height)
        if (sample !== bitmap) sample.recycle()
        extractDominantColorFromPixels(pixels)
    }.getOrNull()

    private fun normalizeOpaqueColor(argb: Int?): Int? {
        argb ?: return null
        return argb or 0xFF000000.toInt()
    }

    private fun sanitizeVibrantColor(argb: Int?): Int? {
        val opaque = sanitizeSourceColor(argb ?: 0) ?: return null
        val r = ((opaque shr 16) and 0xFF) / 255.0
        val g = ((opaque shr 8) and 0xFF) / 255.0
        val b = (opaque and 0xFF) / 255.0
        val cMax = max(r, max(g, b))
        val cMin = min(r, min(g, b))
        val delta = cMax - cMin
        val sat = if (cMax <= 0.0001) 0.0 else delta / cMax
        // Skip near-black, near-white, or low-saturation neutral grays (e.g. #282828 YouTube dark gray).
        if (cMax < 0.18 || sat < 0.22 || delta < 0.08 || (cMax > 0.94 && sat < 0.15)) return null
        return opaque
    }

    private fun sanitizeSourceColor(sourceColor: Int): Int? {
        if (sourceColor == 0) return null
        val opaque = sourceColor or 0xFF000000.toInt()
        val rgb = opaque and 0x00FFFFFF
        if (rgb == 0xFFFFFF || rgb == 0x000000) return null
        return opaque
    }

    internal fun extractDominantColorFromPixels(pixels: IntArray): Int? {
        if (pixels.isEmpty()) return null
        val bucketCount = 24
        val weights = DoubleArray(bucketCount)
        val sumR = DoubleArray(bucketCount)
        val sumG = DoubleArray(bucketCount)
        val sumB = DoubleArray(bucketCount)

        var fallbackCount = 0L
        var fallbackR = 0L
        var fallbackG = 0L
        var fallbackB = 0L

        for (pixel in pixels) {
            val alpha = (pixel ushr 24) and 0xFF
            if (alpha < 128) continue
            val r = (pixel shr 16) and 0xFF
            val g = (pixel shr 8) and 0xFF
            val b = pixel and 0xFF

            val rf = r / 255.0
            val gf = g / 255.0
            val bf = b / 255.0
            val cMax = max(rf, max(gf, bf))
            val cMin = min(rf, min(gf, bf))
            val delta = cMax - cMin
            val sat = if (cMax <= 0.0001) 0.0 else delta / cMax

            // Skip near-white or near-black background pixels (e.g. YouTube white tray)
            if (cMax < 0.14 || (cMax > 0.92 && sat < 0.12)) continue

            fallbackCount++
            fallbackR += r
            fallbackG += g
            fallbackB += b

            if (sat < 0.18 || delta < 0.05) continue

            val hueDeg = when (cMax) {
                rf -> 60.0 * (((gf - bf) / delta) % 6.0)
                gf -> 60.0 * (((bf - rf) / delta) + 2.0)
                else -> 60.0 * (((rf - gf) / delta) + 4.0)
            }.let { if (it < 0.0) it + 360.0 else it }

            val bucket = ((hueDeg / 15.0).toInt()).coerceIn(0, bucketCount - 1)
            val weight = sat * sat * (0.4 + 0.6 * cMax)
            weights[bucket] += weight
            sumR[bucket] += r * weight
            sumG[bucket] += g * weight
            sumB[bucket] += b * weight
        }

        var bestBucket = -1
        var bestWeight = 0.0
        for (i in 0 until bucketCount) {
            if (weights[i] > bestWeight) {
                bestWeight = weights[i]
                bestBucket = i
            }
        }

        if (bestBucket >= 0 && bestWeight > 0.0) {
            val r = (sumR[bestBucket] / bestWeight).roundToInt().coerceIn(0, 255)
            val g = (sumG[bestBucket] / bestWeight).roundToInt().coerceIn(0, 255)
            val b = (sumB[bestBucket] / bestWeight).roundToInt().coerceIn(0, 255)
            return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        if (fallbackCount > 0L) {
            val r = (fallbackR / fallbackCount).toInt().coerceIn(0, 255)
            val g = (fallbackG / fallbackCount).toInt().coerceIn(0, 255)
            val b = (fallbackB / fallbackCount).toInt().coerceIn(0, 255)
            return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        return null
    }
}
