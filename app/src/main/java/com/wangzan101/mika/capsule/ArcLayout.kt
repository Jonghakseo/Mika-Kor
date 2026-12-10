// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.capsule

import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** The center of one button in the arc (pixels, screen coordinates). */
data class ArcSpot(val x: Int, val y: Int)

/**
 * Where the arc buttons go after tapping the capsule (pure functions): an arc around the capsule center, opening into the screen along the edge the capsule is docked to,
 * ordered top to bottom; docked left and docked right mirror each other.
 */
object ArcLayout {
    /** Button diameter (dp). */
    const val BUTTON_DP = 46

    /** Arc radius (dp): larger with 6 buttons, so neighbors are not crowded. */
    fun radiusDp(n: Int): Int = if (n >= 6) 165 else 124

    /** Angle the arc spans (degrees). */
    fun spanDeg(n: Int): Int = if (n >= 6) 160 else 150

    /**
     * Centers of [n] buttons, top to bottom. The capsule center is at ([cx], [cy]), docked to [side]; button i is at angle
     * θ = -span/2 + i·span/(n-1), center x = cx ∓ cos θ·R (minus when docked right, plus when docked left), y = cy + sin θ·R.
     * R is normally [radiusDp]; when the whole arc (top edge of the top button to bottom edge of the bottom button) is taller than [bottom] - [top] (landscape, keyboard up),
     * the span stays and R shrinks just enough to fit, but not so far that neighboring buttons overlap; only if it still does not fit at the minimum is it allowed off the edge.
     * Then the whole thing shifts vertically: the bottom edge of the bottom button does not go past [bottom], the top edge of the top button not above [top] ([top] wins when it still does not fit).
     * [top]/[bottom] are the top and bottom edges of [DockArea] after making room for the system bars.
     */
    fun spots(n: Int, side: DockSide, cx: Int, cy: Int, top: Int, bottom: Int, density: Float): List<ArcSpot> {
        if (n <= 0) return emptyList()
        val span = spanDeg(n).toDouble()
        val half = ceil(BUTTON_DP * density / 2).toInt()
        val r = fitRadius(n, span, radiusDp(n) * density.toDouble(), BUTTON_DP * density.toDouble(), bottom - top - 2 * half)
        val dir = if (side == DockSide.Right) -1 else 1
        // Round the offset first, then add or subtract, so the left and right sides mirror exactly
        val raw = List(n) { i ->
            val theta = Math.toRadians(if (n == 1) 0.0 else -span / 2 + i * span / (n - 1))
            ArcSpot(cx + dir * (cos(theta) * r).roundToInt(), cy + (sin(theta) * r).roundToInt())
        }
        val upper = raw.first().y - half
        val lower = raw.last().y + half
        // First move up until the bottom edge stays within bottom, then down until the top edge stays within top; the second step wins
        var shift = minOf(0, bottom - lower)
        if (upper + shift < top) shift = top - upper
        return raw.map { it.copy(y = it.y + shift) }
    }

    /**
     * The radius actually used (pixels): button centers can take [room] of height; if it fits use the original radius [nominal], otherwise shrink just enough to fit,
     * but not below the radius at which neighboring button centers are exactly one button diameter [button] apart. Rounding is off by about 1px, so leave 1px at each end.
     */
    private fun fitRadius(n: Int, span: Double, nominal: Double, button: Double, room: Int): Double {
        if (n < 2) return nominal
        val reach = sin(Math.toRadians(span / 2))
        if (2 * reach * nominal <= room) return nominal
        val floor = button / (2 * sin(Math.toRadians(span / (n - 1) / 2))) + 1
        return maxOf((room - 1) / (2 * reach), floor).coerceAtMost(nominal)
    }
}
