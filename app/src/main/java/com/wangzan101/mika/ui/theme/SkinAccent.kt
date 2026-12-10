// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.ui.theme

import androidx.compose.ui.graphics.Color
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Takes the accent color from the background image: first find the hue of the most dominant vivid color in the image ([hue]),
 * then, for light or dark mode, tune a color that is legible both with white text on it and on the page ([tone]). Pure computation, no Android.
 */
object SkinAccent {
    /** Vivid pixels must make up at least this share for the image to count as having a main color; below that it is treated as a grey image and the color does not follow the image. */
    private const val MIN_SHARE = 0.05
    private const val BUCKETS = 36

    /** [pixels] are ARGB. null when the image is basically grey (or fully transparent). */
    fun hue(pixels: IntArray): Float? {
        val weight = DoubleArray(BUCKETS)
        val count = IntArray(BUCKETS)
        var total = 0
        for (p in pixels) {
            if ((p ushr 24 and 0xFF) < 128) continue
            total++
            val r = (p shr 16 and 0xFF) / 255f
            val g = (p shr 8 and 0xFF) / 255f
            val b = (p and 0xFF) / 255f
            val hi = max(r, max(g, b))
            val lo = min(r, min(g, b))
            val s = if (hi == 0f) 0f else (hi - lo) / hi
            if (s < 0.25f || hi < 0.2f) continue
            val bucket = (hueOf(r, g, b, hi, lo) / (360f / BUCKETS)).toInt().coerceIn(0, BUCKETS - 1)
            weight[bucket] += (s * hi).toDouble()
            count[bucket]++
        }
        if (total == 0) return null
        // Compare three adjacent buckets together, so a color that falls right on the border between two buckets is not split up
        fun at(i: Int) = (i + BUCKETS) % BUCKETS
        val best = (0 until BUCKETS).maxBy { weight[at(it - 1)] + weight[it] + weight[at(it + 1)] }
        val share = (count[at(best - 1)] + count[best] + count[at(best + 1)]).toDouble() / total
        if (share < MIN_SHARE) return null
        // Weighted average of the three buckets, taking the middle bucket as the reference to handle the 0/360 seam
        var sum = 0.0
        var w = 0.0
        for (d in -1..1) {
            val i = at(best + d)
            sum += (best + d + 0.5) * (360.0 / BUCKETS) * weight[i]
            w += weight[i]
        }
        return (((sum / w) % 360 + 360) % 360).toFloat()
    }

    /**
     * Use hue [hue] as the accent color; returns (accent color, text color on it).
     * White text on it has contrast no lower than with the default blue, and the contrast against the page background is at least 3:1; if no such color can be found, the default blue is used.
     */
    fun tone(hue: Float, dark: Boolean): Pair<Color, Color> {
        val base = if (dark) DarkColors else LightColors
        val floor = contrast(base.accent, base.onAccent)
        // Search from light to dark for the first one where white text is clear enough; in dark mode also require it to be sufficiently lighter than the page background
        var l = if (dark) 0.70f else 0.60f
        while (l >= 0.15f) {
            val c = Color.hsl(hue, 0.7f, l)
            if (contrast(c, Color.White) >= floor && contrast(c, base.bg) >= 3.0) return c to Color.White
            l -= 0.01f
        }
        return base.accent to base.onAccent
    }

    private fun hueOf(r: Float, g: Float, b: Float, hi: Float, lo: Float): Float {
        val d = hi - lo
        if (d == 0f) return 0f
        val h = when (hi) {
            r -> 60f * (((g - b) / d) % 6f)
            g -> 60f * ((b - r) / d + 2f)
            else -> 60f * ((r - g) / d + 4f)
        }
        return (h + 360f) % 360f
    }
}

/** WCAG 2 contrast ratio. */
internal fun contrast(a: Color, b: Color): Double {
    val la = luminance(a)
    val lb = luminance(b)
    return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
}

/** WCAG 2 relative luminance (sRGB). */
internal fun luminance(c: Color): Double {
    fun channel(v: Float): Double = if (v <= 0.03928f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    return 0.2126 * channel(c.red) + 0.7152 * channel(c.green) + 0.0722 * channel(c.blue)
}
