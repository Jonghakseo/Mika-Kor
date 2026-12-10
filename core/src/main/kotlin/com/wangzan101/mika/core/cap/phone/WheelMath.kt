// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.phone

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Algorithms for wheel pickers (time, date, region and the like that turn one slot at a time), independent of how they are turned: recognizing values, computing direction and slot count, estimating slot height.
 * The port uses them to turn to the target within a single tool call, without the model watching slot by slot.
 *
 * "Forward" means the value on the wheel moves on (the item below turns to the center; numbers usually grow); whether they grow is corrected by the values read back.
 */
object WheelMath {
    private val ONLY_NUMBER = Regex("""^-?\d{1,6}$""")
    private val LEADING_NUMBER = Regex("""^\D{0,3}?(\d{1,6})(?!\d)""")
    private val DIGITS = Regex("""(?<!\d)\d{1,6}(?!\d)""")
    /** Punctuation in an item's text that separates the value from status words ("已选中" (selected), "selected" ...) and units. */
    private val SEPARATORS = Regex("""[,，、:：;；|/()（）\[\]【】<>《》·•]+""")

    /** For comparing text: strip whitespace, convert full-width digits to half-width, ignore case. */
    fun normalize(s: String): String = buildString {
        for (c in s.trim()) when {
            c.isWhitespace() -> Unit
            c in '０'..'９' -> append('0' + (c - '０'))
            else -> append(c.lowercaseChar())
        }
    }

    /**
     * The integer in the shown text: "09" → 9, "9时"/"9 点" → 9, "2026年" → 2026, "第3周" → 3;
     * accessibility names often carry status words before or after the value ("已选中，21", "Selected, 21", "21 (selected)"); when the whole text has only one number, that is it.
     * With several numbers, take the first one near the start (null if more than three characters precede it); null without digits.
     */
    fun number(s: String?): Int? {
        val t = s?.let(::normalize)?.ifEmpty { null } ?: return null
        if (ONLY_NUMBER.matches(t)) return t.toIntOrNull()
        DIGITS.findAll(t).toList().singleOrNull()?.let { return it.value.toIntOrNull() }
        return LEADING_NUMBER.find(t)?.groupValues?.get(1)?.toIntOrNull()
    }

    /** The segments split by punctuation (already processed by [normalize]): "已选中，21" → `[已选中, 21]`. */
    fun segments(s: String): List<String> = normalize(s).split(SEPARATORS).filter { it.isNotEmpty() }

    /**
     * The value reported to the model: when the name carries a status word, keep only the value segment ("已选中，21" → "21", "Selected, 21" → "21");
     * when no single segment with a digit can be split out, keep it as is (for text values, don't guess which segment is the status word).
     */
    fun clean(label: String?): String? {
        val t = label?.trim()?.ifEmpty { null } ?: return null
        val parts = t.split(SEPARATORS).map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size < 2) return t
        return parts.filter { p -> p.any { it.isDigit() || it in '０'..'９' } }.singleOrNull() ?: t
    }

    /** The target itself is a number ("9", "09", "２０２６"), not text containing digits. */
    fun numericTarget(target: String): Int? = normalize(target).takeIf(ONLY_NUMBER::matches)?.toIntOrNull()

    /**
     * Whether [shown], currently displayed on the wheel, is the wanted [target]: when the target is purely numeric, compare as numbers ("09" is "9", "40分" is "40",
     * "已选中，21" is "21"); otherwise the text is equal, or the shown text (or one of its punctuation-split segments) starts/ends with the target ("北京市" matches "北京").
     */
    fun matches(shown: String?, target: String): Boolean {
        val s = shown?.let(::normalize)?.ifEmpty { null } ?: return false
        val t = normalize(target).ifEmpty { return false }
        numericTarget(target)?.let { return number(s) == it }
        fun affix(x: String) = x == t || x.startsWith(t) || x.endsWith(t)
        return affix(s) || segments(s).any(::affix)
    }

    /**
     * Estimates the cycle length from the items visible top to bottom: when the numbers "drop going down" once (…58 59 00 01…), cycle length = max before the break − min after the break + 1;
     * null when no cycle can be seen (all increasing, not numbers, too few).
     */
    fun modulus(visible: List<String>): Int? {
        val n = visible.map { number(it) ?: return null }
        if (n.size < 2) return null
        val drops = (1 until n.size).filter { n[it] < n[it - 1] }
        if (drops.size != 1) return null
        val i = drops.single()
        return (n.subList(0, i).max() - n.subList(i, n.size).min() + 1).takeIf { it >= 2 }
    }

    /** How many slots to move from [current] to [target] towards larger numbers (negative towards smaller): when the cycle length [modulus] is known, take the nearer side. */
    fun distance(current: Int, target: Int, modulus: Int?): Int {
        val d = target - current
        if (modulus == null || modulus < 2) return d
        val m = ((d % modulus) + modulus) % modulus
        return if (m <= modulus / 2) m else m - modulus
    }

    /** How many slots the number moved going from [before] to [after] (with a known cycle length, 59→0 is +1, not −59); null if not numbers. */
    fun moved(before: String?, after: String?, modulus: Int?): Int? {
        val b = number(before) ?: return null
        val a = number(after) ?: return null
        return distance(b, a, modulus)
    }

    /** Slot height: the median of the spacing between centers of adjacent items; null with fewer than two items or when the spacing is too small. */
    fun itemHeight(centers: List<Int>): Int? {
        val sorted = centers.sorted()
        val gaps = (1 until sorted.size).map { sorted[it] - sorted[it - 1] }.filter { it > 2 }
        if (gaps.isEmpty()) return null
        return gaps.sorted()[gaps.size / 2]
    }

    /**
     * The selected item: if exactly one item is marked selected ([Item.selected], accessibility isSelected), it is that one; when every item carries its own height,
     * it is the item whose own top-bottom range covers the center line [centerY] (-1 if none covers it: the middle slot wasn't reported, and a neighbor above or below doesn't stand in for it);
     * otherwise find the one on the center line per [selected].
     */
    fun selectedIndex(items: List<Item>, centerY: Int, itemHeight: Int?): Int {
        items.indices.filter { items[it].selected }.singleOrNull()?.let { return it }
        if (items.isNotEmpty() && items.all { it.height > 0 }) {
            return items.indices.filter { abs(items[it].centerY - centerY) * 2 <= items[it].height }
                .minByOrNull { abs(items[it].centerY - centerY) } ?: -1
        }
        return selected(items.map { it.centerY }, centerY, itemHeight)
    }

    /**
     * When the slot on the center line wasn't reported (some wheels only report the two slots above and below) and the two adjacent items above and below are both numbers, the text of the middle slot:
     * if they differ by 2, it is the number between them; when they differ by more, only a wrap-around seam is accepted (between 59 and 1 is 0, between 22 and 0 is 23, between 12 and 2 is 1,
     * between 11 and 1 is 12, between 1 and 59 is 0). On a 1–12 hour wheel, when the 12 slot isn't reported the neighbors are 11 and 1, and "smaller side minus one" must not infer 0
     * (0 is not on this wheel); in reverse order (1 above, 11 below) it is also 12. Formatted like the item above (unit; zero-padded if the neighbors are padded); null if it can't be inferred.
     */
    fun between(above: String, below: String): String? {
        val a = number(above) ?: return null
        val b = number(below) ?: return null
        val mid = when {
            abs(b - a) == 2 -> (a + b) / 2
            // 1–12: between 11 and 1 is 12. Must come before "smaller side minus one", otherwise it would infer 0
            (a == 11 && b == 1) || (a == 1 && b == 11) -> 12
            b < a && b <= 2 -> if (b >= 1) b - 1 else a + 1
            a < b && a <= 2 -> if (a >= 1) a - 1 else b + 1
            else -> return null
        }
        if (mid < 0) return null
        val token = DIGITS.find(above.trim())?.value ?: return null
        val other = DIGITS.find(below.trim())?.value.orEmpty()
        // Zero-padded wheel (an item above or below starts with 0, e.g. 09, 01): pad to the same width just the same
        val padded = listOf(token, other).any { it.length > 1 && it.startsWith('0') }
        return above.trim().replaceFirst(token, if (padded) mid.toString().padStart(token.length, '0') else mid.toString())
    }

    /**
     * Of the items top to bottom, the run that forms a column with item [anchor] at about the same spacing: titles and buttons above and below the wheel in the same block are not counted.
     * Slot height is computed from its spacing to the adjacent items above and below (the smaller). With fewer than three items or when the slot height can't be estimated, returns the items unchanged.
     */
    fun column(items: List<Item>, anchor: Int): List<Item> {
        if (items.size < 3 || anchor !in items.indices) return items
        val near = listOfNotNull(
            items.getOrNull(anchor - 1)?.let { items[anchor].centerY - it.centerY },
            items.getOrNull(anchor + 1)?.let { it.centerY - items[anchor].centerY },
        ).filter { it > 2 }
        val h = near.minOrNull() ?: return items
        fun even(gap: Int) = gap > h * 0.4 && gap < h * 1.8
        var lo = anchor
        var hi = anchor
        while (lo > 0 && even(items[lo].centerY - items[lo - 1].centerY)) lo--
        while (hi < items.lastIndex && even(items[hi + 1].centerY - items[hi].centerY)) hi++
        return items.subList(lo, hi + 1)
    }

    /** Index of the item on the center line [centerY]: the one whose center is closest to it; -1 if it is off by more than most of a slot (none faces the center line). */
    fun selected(centers: List<Int>, centerY: Int, itemHeight: Int?): Int {
        val best = centers.indices.minByOrNull { abs(centers[it] - centerY) } ?: return -1
        if (itemHeight != null && abs(centers[best] - centerY) > itemHeight * 0.75) return -1
        return best
    }

    /**
     * How many slots to turn forward to reach the target (negative = backward): when the target is among the visible items, use the position difference (lower is forward); when the target and the selected item are both numbers, use the numeric difference
     * (take the nearer side if a cycle is seen; if none is seen right now, use the [knownModulus] seen earlier; when [increasingForward] is false, forward means smaller);
     * null if neither works (text list, target not in view).
     */
    fun stepsTo(visible: List<String>, selectedIndex: Int, target: String, increasingForward: Boolean = true, knownModulus: Int? = null): Int? {
        if (selectedIndex !in visible.indices) return null
        visible.indexOfFirst { matches(it, target) }.takeIf { it >= 0 }?.let { return it - selectedIndex }
        val t = numericTarget(target) ?: return null
        val cur = number(visible[selectedIndex]) ?: return null
        val d = distance(cur, t, modulus(visible) ?: knownModulus)
        return if (increasingForward) d else -d
    }

    /**
     * Drag distances to turn [steps] slots (pixels; positive = finger drags up = forward), one slot being [itemHeight]; a single drag is at most [maxDrag], beyond that it is split into several.
     * Returns the distance of each drag.
     */
    fun drags(steps: Int, itemHeight: Int, maxDrag: Int): List<Int> {
        if (steps == 0 || itemHeight <= 0) return emptyList()
        val perDrag = (maxDrag / itemHeight).coerceAtLeast(1)
        val sign = if (steps > 0) 1 else -1
        val out = mutableListOf<Int>()
        var left = abs(steps)
        while (left > 0) {
            val n = minOf(left, perDrag)
            out += sign * n * itemHeight
            left -= n
        }
        return out
    }

    /** One visible item in a wheel: text and center (pixels); [selected] marked selected by accessibility; [height] its own height (0 if unknown). */
    data class Item(val text: String, val centerX: Int, val centerY: Int, val selected: Boolean = false, val height: Int = 0)

    /**
     * Whether a vertically scrollable container looks like a wheel, preferring a miss over a false match: three to nine items, each a short value (at most [MAX_ITEM_CHARS] characters), all distinct,
     * all horizontally centered in the container (off by less than 15% of the width), evenly spaced top to bottom (largest spacing under 1.5 times the smallest).
     * Left-aligned short labels on a settings page and chat lists don't look like one.
     */
    fun looksLikeWheel(items: List<Item>, left: Int, right: Int): Boolean {
        if (items.size !in 3..9 || right <= left) return false
        val texts = items.map { normalize(it.text) }
        if (texts.any { it.isEmpty() || it.length > MAX_ITEM_CHARS } || texts.toSet().size != texts.size) return false
        val mid = (left + right) / 2.0
        if (items.any { abs(it.centerX - mid) > (right - left) * 0.15 }) return false
        val ys = items.map { it.centerY }
        if (ys.zipWithNext().any { (a, b) -> b <= a }) return false
        val gaps = ys.zipWithNext { a, b -> b - a }
        return gaps.max() < gaps.min() * 1.5
    }

    private const val MAX_ITEM_CHARS = 8

    /** Dragged [dragged] pixels and actually turned [moved] slots: the real slot height; null if it didn't turn. */
    fun calibrated(dragged: Int, moved: Int): Int? =
        if (moved == 0) null else abs((dragged.toDouble() / moved).roundToInt()).takeIf { it > 2 }
}

/**
 * Next step when turning a wheel with the accessibility "scroll forward/backward": after each batch, pass in the value read back; it says which way to scroll how many more times, or to stop.
 * One scroll doesn't necessarily move one slot (a list scrolls a page at a time), so it recomputes from the read-back value after each batch:
 * - Target is a number: direction and count from the numeric difference; on the first read-back, see whether "forward" grows or shrinks; if the value stops moving, this side has hit its end and the target is out of range, stop;
 *   overshooting the target back and forth several times (more than one slot per scroll, can't stop precisely) also stops, leaving calibration to dragging.
 * - Target is text: if in view, use the position difference; if not, scan forward one scroll at a time, reverse at the end, and stop when both ends are reached.
 */
class WheelSteps(private val target: String, private val cap: Int = 80, private val burst: Int = 5) {
    sealed interface Step {
        data object Done : Step
        /** Scroll [count] times in the [forward] direction. */
        data class Act(val forward: Boolean, val count: Int) : Step
        /**
         * Stop: [reason] is at_end (hit the end, the target isn't on this side), not_moving (a cyclic wheel doesn't move when scrolled), cap (scrolled too many times),
         * overshoot (can't stop precisely), unknown_value (can't read the value).
         */
        data class Stop(val reason: String) : Step
    }

    /** How many scrolls so far. */
    var actions: Int = 0
        private set
    private val numeric = WheelMath.numericTarget(target)
    private var increasingForward = true
    private var calibrated = false
    private var modulus: Int? = null
    private var last: String? = null
    private var lastAct: Step.Act? = null
    private var reversals = 0
    private var scanForward = true
    private var scanReversed = false

    /** After the last batch: the currently selected value [current] and the visible items [visible] (top to bottom). On the first call nothing has been scrolled yet. */
    fun next(current: String?, visible: List<String> = emptyList()): Step {
        if (WheelMath.matches(current, target)) return Step.Done
        if (current == null) return Step.Stop("unknown_value")
        WheelMath.modulus(visible)?.let { modulus = it }
        val prev = lastAct
        val unchanged = prev != null && current == last
        if (actions >= cap) return Step.Stop("cap")
        if (numeric != null && WheelMath.number(current) != null) {
            if (prev != null) {
                // Value doesn't move: a wheel with a visible cycle has no end, so this scroll had no effect; it's not the end
                if (unchanged) return Step.Stop(if (modulus != null) "not_moving" else "at_end")
                val moved = WheelMath.moved(last, current, modulus)
                if (!calibrated && moved != null && moved != 0) {
                    calibrated = true
                    if ((moved > 0) != prev.forward) increasingForward = false
                }
            }
            val d = WheelMath.distance(WheelMath.number(current)!!, numeric, modulus).let { if (increasingForward) it else -it }
            val forward = d > 0
            val turned = prev != null && forward != prev.forward
            if (turned && ++reversals > 3) return Step.Stop("overshoot")
            // Just overshot the target and going back: one at a time
            val n = if (turned) 1 else minOf(abs(d), burst)
            return act(forward, n.coerceAtMost(cap - actions), current)
        }
        val sel = visible.indexOfFirst { it == current }
        val at = visible.indexOfFirst { WheelMath.matches(it, target) }
        if (sel >= 0 && at >= 0) return act(at > sel, minOf(abs(at - sel), burst, cap - actions), current)
        if (unchanged) {
            if (scanReversed) return Step.Stop("at_end")
            scanReversed = true
            scanForward = !scanForward
        }
        return act(scanForward, 1, current)
    }

    private fun act(forward: Boolean, count: Int, current: String?): Step {
        val a = Step.Act(forward, count.coerceAtLeast(1))
        last = current
        lastAct = a
        actions += a.count
        return a
    }
}

/**
 * Next step when turning a wheel by dragging (App-drawn, not scrollable via accessibility): after each drag, pass in the column read back; it says how many more slots to drag and how, or to stop.
 * - Slot count from [WheelMath.stepsTo] (numbers by numeric difference, the nearer side if a cycle is seen; a cycle length seen earlier is remembered); on the first turn, see whether "drag up"
 *   grows or shrinks, and calibrate slot height from the slots actually turned.
 * - A drag with no value change doesn't mean the end: only when no cycle is seen and there are no items left in the wanted direction is it the end (at_end); otherwise this drag had no effect,
 *   so next time change speed (for one slot away, drag a bit farther too), and after [maxStill] still drags in a row report not_moving.
 * - Text list with the target not in view: page past the visible items in one direction at a time, reverse at the end, and stop when both ends are reached.
 */
class WheelDrags(private val target: String, rowHeight: Int, private val maxMoves: Int = 5, private val maxStill: Int = 3) {
    sealed interface Step {
        data object Done : Step
        /** Drag past [steps] slots (positive = finger up = forward), distance further multiplied by [boost]; [slow] drags slowly without a fling, otherwise a quick swipe. */
        data class Drag(val steps: Int, val boost: Double, val slow: Boolean) : Step
        /** Stop: [reason] is at_end, not_moving, not_reached (several rounds without reaching it, or numerically reached but the value isn't there), unknown_value. */
        data class Stop(val reason: String) : Step
    }

    /** Slot height (pixels): first estimated from the visible items, then calibrated from the slots actually turned. */
    var itemHeight: Int = rowHeight.coerceAtLeast(1)
        private set
    private val numeric = WheelMath.numericTarget(target)
    private var started = false
    private var increasingForward = true
    private var directionKnown = false
    private var modulus: Int? = null
    private var last: String? = null
    private var lastDrag: Step.Drag? = null
    private var lastScanning = false
    private var scanForward = true
    private var scanReversed = false
    private var moves = 0
    private var still = 0

    /**
     * After the last drag: the items [items] of this column top to bottom, the vertical coordinate of each center [centers], the selected index [selected] (-1 if not found),
     * and the pixels the finger actually travelled [dragged] (positive upward; on the first call nothing has been dragged yet, pass 0).
     */
    fun next(items: List<String>, selected: Int, centers: List<Int> = emptyList(), dragged: Int = 0): Step {
        val current = items.getOrNull(selected)
        if (WheelMath.matches(current, target)) return Step.Done
        if (items.isEmpty()) return Step.Stop("unknown_value")
        if (!started) {
            started = true
            WheelMath.itemHeight(centers)?.let { itemHeight = it }
        }
        WheelMath.modulus(items)?.let { modulus = it }
        val prev = lastDrag
        if (prev != null) {
            if (current != last) {
                still = 0
                moves++
                val moved = WheelMath.moved(last, current, modulus)
                if (moved != null && moved != 0) {
                    if (!directionKnown && numeric != null) {
                        directionKnown = true
                        if ((moved > 0) != (dragged > 0)) increasingForward = false
                    }
                    WheelMath.calibrated(dragged, moved)?.let { itemHeight = it }
                }
            } else if (atEnd(items, selected, forward = prev.steps > 0)) {
                if (!lastScanning || scanReversed) return Step.Stop("at_end")
                scanReversed = true
                scanForward = !scanForward
            } else {
                still++
            }
        }
        if (still >= maxStill) return Step.Stop("not_moving")
        if (moves >= maxMoves) return Step.Stop("not_reached")
        val planned = WheelMath.stepsTo(items, selected, target, increasingForward, modulus)
        // Numerically reached but no match: this value isn't on the wheel (e.g. looking for 75 in 0–59)
        if (planned == 0) return Step.Stop("not_reached")
        lastScanning = planned == null
        val steps = planned ?: ((items.size - 1).coerceAtLeast(1) * if (scanForward) 1 else -1)
        last = current
        // The last drag had no effect: try again at another speed; a one-slot drag is short, so drag a bit farther (no boost for longer drags, so that once one takes effect it doesn't overshoot and skew the calibration)
        val boost = if (abs(steps) <= 1) 1.0 + BOOST * still else 1.0
        return Step.Drag(steps, boost, slow = still % 2 == 0).also { lastDrag = it }
    }

    /** No cycle is seen and there are no items left in the wanted direction (forward is downward). */
    private fun atEnd(items: List<String>, selected: Int, forward: Boolean): Boolean {
        if (modulus != null || items.size < 2 || selected !in items.indices) return false
        return if (forward) selected == items.lastIndex else selected == 0
    }

    private companion object {
        const val BOOST = 0.6
    }
}
