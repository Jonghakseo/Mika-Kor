// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.device

/** A biometric-first lock screen page (no password field and no number pad) needs one "Unlock with password" fallback tap. */
internal object KeyguardReveal {
    data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width get() = right - left
        val height get() = bottom - top
        val area get() = width.toLong() * height.toLong()
    }

    data class Candidate(val bounds: Bounds, val clickable: Boolean, val digit: Boolean)

    /**
     * From the SystemUI window's candidates, pick the large tap target most likely to be "switch to credential input":
     * exclude digit keys and non-clickable nodes, keep only large targets covering more than [minAreaFraction] of the window, and take the largest of them.
     * Large buttons like "Use password" can be picked, while small text links like "Cancel" and "Emergency call" are excluded.
     * Return null when no target qualifies: better to do nothing than to tap at random.
     */
    fun fallbackTarget(candidates: List<Candidate>, window: Bounds, minAreaFraction: Float): Bounds? =
        fallbackIndex(candidates, window, minAreaFraction)?.let { candidates[it].bounds }

    /** Same as [fallbackTarget], returning the index of the chosen candidate so the caller can use an accessibility click on the same node instead. */
    fun fallbackIndex(candidates: List<Candidate>, window: Bounds, minAreaFraction: Float): Int? {
        if (!valid(window)) return null
        val minArea = window.area * minAreaFraction
        return candidates.indices
            .filter { candidates[it].let { c -> c.clickable && !c.digit && valid(c.bounds) && inside(c.bounds, window) } }
            .filter { candidates[it].bounds.area >= minArea }
            .maxByOrNull { candidates[it].bounds.area }
    }

    fun center(bounds: Bounds): Pair<Int, Int> = (bounds.left + bounds.right) / 2 to (bounds.top + bounds.bottom) / 2

    private fun valid(b: Bounds): Boolean = b.right > b.left && b.bottom > b.top

    private fun inside(b: Bounds, w: Bounds): Boolean = b.left >= w.left && b.top >= w.top &&
        b.right <= w.right && b.bottom <= w.bottom
}
