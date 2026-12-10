// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow

/**
 * Gesture physics of the picture-in-picture small view, in pixels and seconds, independent of the UI so it can be tested.
 * On release the landing point is projected from the velocity (like a list's fling decelerating to a stop), then the nearest corner is chosen;
 * settling uses a critically damped spring (damping ratio 1, response 0.4 s): no bounce, it continues from the current velocity and can be interrupted at any time.
 */
object PipPhysics {
    enum class Corner { TopStart, TopEnd, BottomStart, BottomEnd }

    /**
     * Area where the small view can rest: [width]×[height] is the whole view, [pipWidth]×[pipHeight] is the small view's current size;
     * [top]/[bottom] are the heights of the top bar and composer to keep clear of, [margin] is the distance from the edges.
     */
    data class Bounds(
        val width: Float,
        val height: Float,
        val pipWidth: Float,
        val pipHeight: Float,
        val margin: Float,
        val top: Float,
        val bottom: Float,
    ) {
        /** When there is not enough room (window too narrow or too short, e.g. the keyboard is up), prefer the top left over slipping under the top bar. */
        fun position(c: Corner): Pair<Float, Float> {
            val left = margin
            val right = maxOf(left, width - pipWidth - margin)
            val upper = top + margin
            val lower = maxOf(upper, height - pipHeight - bottom - margin)
            return when (c) {
                Corner.TopStart -> left to upper
                Corner.TopEnd -> right to upper
                Corner.BottomStart -> left to lower
                Corner.BottomEnd -> right to lower
            }
        }
    }

    private const val DECELERATION = 0.998f

    /**
     * How far the small view stays from the top and bottom screen edges. [collapsedShare] 1 is the collapsed small view: keep clear of the top bar and input bar ([collapsedTop]/[collapsedBottom]);
     * 0 is the expanded large view: keep clear of the system bars only ([safeTop]/[safeBottom]). The whole background is dimmed then, and the top bar and input bar cannot be tapped anyway,
     * so the view can use the whole screen instead of moving only within a small middle area. In between it interpolates proportionally, so it moves gradually while expanding or collapsing.
     */
    fun restingInsets(
        collapsedTop: Float, collapsedBottom: Float,
        safeTop: Float, safeBottom: Float, collapsedShare: Float,
    ): Pair<Float, Float> {
        val s = collapsedShare.coerceIn(0f, 1f)
        fun at(safe: Float, collapsed: Float) = safe + (collapsed - safe) * s
        return at(safeTop, collapsedTop) to at(safeBottom, collapsedBottom)
    }

    /** How much further it still slides after being flung at [velocity] (pixels/s), with the velocity decaying to 0.998 times its value every millisecond. */
    fun project(velocity: Float): Float = (velocity / 1000f) * DECELERATION / (1f - DECELERATION)

    /** The corner to snap to after release at ([x],[y]) with velocity ([vx],[vy]). */
    fun snapCorner(x: Float, y: Float, vx: Float, vy: Float, bounds: Bounds): Corner {
        val px = x + project(vx)
        val py = y + project(vy)
        return Corner.entries.minBy { c ->
            val (cx, cy) = bounds.position(c)
            hypot(cx - px, cy - py)
        }
    }

    /** State of a one-dimensional spring: position and velocity. */
    data class Motion(val position: Float, val velocity: Float)

    class Spring(response: Float = 0.4f, dampingRatio: Float = 1f) {
        private val stiffness = (2 * PI / response).pow(2).toFloat()
        private val damping = (4 * PI * dampingRatio / response).toFloat()

        /** Advance [dt] seconds (semi-implicit Euler; one frame counts as at most 32 ms, so dropped frames do not make it diverge). */
        fun step(m: Motion, target: Float, dt: Float): Motion {
            val t = dt.coerceIn(0f, MAX_DT)
            val v = m.velocity + (-stiffness * (m.position - target) - damping * m.velocity) * t
            return Motion(m.position + v * t, v)
        }

        fun settled(m: Motion, target: Float) = abs(m.position - target) < REST_DISTANCE && abs(m.velocity) < REST_VELOCITY
    }

    private const val MAX_DT = 0.032f
    private const val REST_DISTANCE = 0.5f
    private const val REST_VELOCITY = 5f
}
