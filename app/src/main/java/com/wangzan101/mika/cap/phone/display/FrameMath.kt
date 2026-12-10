// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.display

import kotlin.math.abs

/**
 * Rough frame checks, using only a pixel read function and no Android classes (testable on the JVM).
 * [pixel] returns the ARGB color at (x, y).
 */
object FrameMath {
    const val GRID_W = 12
    const val GRID_H = 24
    private const val CELL_SAMPLES = 4
    private const val CELL_DELTA = 16
    private const val MIN_CELLS = 3
    private const val PAGE_SHARE = 0.25
    private const val BLACK_SAMPLES = 24
    private const val BLACK_LEVEL = 8

    /** Sample 5×5 points in the small patch at the click; it counts as changed only if at least 2 points clearly changed. */
    const val SPOT_SAMPLES = 5
    const val SPOT_MIN_POINTS = 2

    /** Cut the frame into [GRID_W]×[GRID_H] cells, each the average luminance of 4×4 points. */
    fun lumaGrid(width: Int, height: Int, pixel: (Int, Int) -> Int): IntArray {
        val out = IntArray(GRID_W * GRID_H)
        val cw = width / GRID_W
        val ch = height / GRID_H
        if (cw == 0 || ch == 0) return out
        for (gy in 0 until GRID_H) for (gx in 0 until GRID_W) {
            var sum = 0L
            for (sy in 0 until CELL_SAMPLES) for (sx in 0 until CELL_SAMPLES) {
                sum += luma(pixel(gx * cw + sx * cw / CELL_SAMPLES, gy * ch + sy * ch / CELL_SAMPLES))
            }
            out[gy * GRID_W + gx] = (sum / (CELL_SAMPLES * CELL_SAMPLES)).toInt()
        }
        return out
    }

    /** The frame counts as changed only when enough cells clearly got brighter or darker; small changes such as a blinking cursor don't count. */
    fun differs(a: IntArray?, b: IntArray?): Boolean {
        if (a == null || b == null || a.size != b.size) return false
        return a.indices.count { abs(a[it] - b[it]) > CELL_DELTA } >= MIN_CELLS
    }

    /** At least [PAGE_SHARE] of the cells changed: a whole new page (or the whole screen is moving), not a local change such as an animated avatar, a cursor or a progress spinner. */
    fun pageChanged(a: IntArray?, b: IntArray?): Boolean {
        if (a == null || b == null || a.size != b.size) return false
        return a.indices.count { abs(a[it] - b[it]) > CELL_DELTA } >= a.size * PAGE_SHARE
    }

    /** Counts as all black only when at least 99.5% of evenly sampled points have every channel ≤ [BLACK_LEVEL]. */
    fun isBlack(width: Int, height: Int, pixel: (Int, Int) -> Int): Boolean {
        if (width <= 1 || height <= 1) return false
        var dark = 0
        val total = BLACK_SAMPLES * BLACK_SAMPLES
        for (gy in 0 until BLACK_SAMPLES) for (gx in 0 until BLACK_SAMPLES) {
            val p = pixel(gx * (width - 1) / (BLACK_SAMPLES - 1), gy * (height - 1) / (BLACK_SAMPLES - 1))
            if ((p shr 16 and 0xff) <= BLACK_LEVEL && (p shr 8 and 0xff) <= BLACK_LEVEL && (p and 0xff) <= BLACK_LEVEL) dark++
        }
        return dark * 1000 >= total * 995
    }

    /** Luminance of 5×5 points in a small patch centered on (x, y), with a side 1/20 of the frame's short side. */
    fun spot(width: Int, height: Int, pixel: (Int, Int) -> Int, x: Int, y: Int): IntArray {
        val half = maxOf(2, minOf(width, height) / 20 / 2)
        val out = IntArray(SPOT_SAMPLES * SPOT_SAMPLES)
        for (sy in 0 until SPOT_SAMPLES) for (sx in 0 until SPOT_SAMPLES) {
            val px = (x - half + sx * half * 2 / (SPOT_SAMPLES - 1)).coerceIn(0, width - 1)
            val py = (y - half + sy * half * 2 / (SPOT_SAMPLES - 1)).coerceIn(0, height - 1)
            out[sy * SPOT_SAMPLES + sx] = luma(pixel(px, py))
        }
        return out
    }

    /** The patch counts as changed only when the luminance of at least [SPOT_MIN_POINTS] points clearly changed. */
    fun spotDiffers(a: IntArray?, b: IntArray?): Boolean {
        if (a == null || b == null || a.size != b.size) return false
        return a.indices.count { abs(a[it] - b[it]) > CELL_DELTA } >= SPOT_MIN_POINTS
    }

    /** Both samples after the action differ from the one before, and the two are the same as each other: the change stayed, it is not a blinking cursor. */
    fun spotSettled(before: IntArray?, first: IntArray?, second: IntArray?): Boolean =
        spotDiffers(before, first) && spotDiffers(before, second) && !spotDiffers(first, second)

    private fun luma(p: Int) = ((p shr 16 and 0xff) * 3 + (p shr 8 and 0xff) * 6 + (p and 0xff)) / 10
}
