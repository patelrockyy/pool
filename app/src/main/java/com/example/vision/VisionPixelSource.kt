package com.example.vision

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin pixel frame abstraction avoiding android.graphics.Color so CV code
 * runs directly in fast JVM unit tests with zero Robolectric mocking issues.
 */
class PixelFrame(
    val width: Int,
    val height: Int,
    val pixels: IntArray
) {
    fun pixelAt(x: Int, y: Int): Int {
        val cx = x.coerceIn(0, width - 1)
        val cy = y.coerceIn(0, height - 1)
        return pixels[cy * width + cx]
    }
}

object ColorMath {
    fun packArgb(a: Int, r: Int, g: Int, b: Int): Int =
        ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    fun red(argb: Int): Int = (argb ushr 16) and 0xFF
    fun green(argb: Int): Int = (argb ushr 8) and 0xFF
    fun blue(argb: Int): Int = argb and 0xFF

    /**
     * Converts packed ARGB pixel into (hueDeg [0..360), sat [0..1], val [0..1]).
     */
    fun toHsv(argb: Int, out: FloatArray) {
        val r = red(argb) / 255f
        val g = green(argb) / 255f
        val b = blue(argb) / 255f
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val delta = mx - mn

        val h = when {
            delta < 1e-5f -> 0f
            mx == r -> 60f * (((g - b) / delta) % 6f)
            mx == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }.let { if (it < 0f) it + 360f else it }

        val s = if (mx < 1e-5f) 0f else delta / mx
        out[0] = h
        out[1] = s
        out[2] = mx
    }

    fun isPoolFeltColor(argb: Int, hsv: FloatArray): Boolean {
        toHsv(argb, hsv)
        val h = hsv[0]
        val s = hsv[1]
        val v = hsv[2]
        return h in 105f..215f && s >= 0.28f && v in 0.16f..0.78f
    }

    fun isWhitePixel(hsv: FloatArray): Boolean = hsv[1] < 0.24f && hsv[2] > 0.72f
    fun isDarkPixel(hsv: FloatArray): Boolean = hsv[2] < 0.24f
    fun isChromaticPixel(hsv: FloatArray): Boolean = hsv[1] >= 0.30f && hsv[2] >= 0.22f
}
