// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.a11y

import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.core.cap.phone.WheelDrags
import com.wangzan101.mika.core.cap.phone.WheelMath
import com.wangzan101.mika.core.cap.phone.WheelSteps
import com.wangzan101.mika.core.screen.uistate.VisibleTextLine
import com.wangzan101.mika.core.screen.uistate.WheelOutcome
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Turn a wheel to a value, done in a single call. Try in order by what the control supports (do it if possible, otherwise move to the next):
 * 1. The wheel has an input field (the stock number wheel does): write the value into it directly, make it lose focus to confirm, read it back;
 * 2. The wheel supports accessibility "scroll forward/backward" (one item per step on the stock number wheel): read the current value, use [WheelSteps] to pick direction and count, scroll batch by batch, reading back after each batch;
 * 3. Neither works (a wheel the app draws itself): read the visible items of this column (recognize text on the screen when accessibility can't read them) to estimate the item height and current value, drag slowly on this column
 *    (no fling, so it doesn't overshoot), read back and correct; if the value doesn't move after a drag, drag farther and a bit faster and try again; if it still doesn't move, report not_moving and hand back to the model.
 *
 * The given ref can be the wheel or one of the items it shows (often the selected one): the wheel is then the column horizontally aligned with that item,
 * and other wheels side by side in the same block (the minutes next to the hours) are not read or dragged.
 * Reading values, dragging and waiting for the UI to go quiet are injected by [AndroidScreen]; this class only handles the steps.
 */
internal class WheelDriver(
    private val width: Int,
    private val height: Int,
    /** Wait until the UI has been quiet for quietMs in a row, at most capMs. */
    private val quiet: suspend (quietMs: Long, capMs: Long) -> Unit,
    /** Drag one finger along these points (pixels): when [slow] is true, drag slowly and stop before lifting, without a fling; when false, a quick swipe like a person's. */
    private val drag: suspend (points: List<Pair<Int, Int>>, slow: Boolean) -> Boolean,
    /** Recognize text on the screen (coordinates in 0–999); null when none. */
    private val ocr: suspend () -> List<VisibleTextLine>?,
    /** An input method is showing on this screen. */
    private val imeShown: () -> Boolean,
    /** Press back once (hides the input method). */
    private val back: () -> Boolean,
) {
    private var attempts = 0

    /** One reading: the selected item [current] (null when it can't be read) and the visible items of this column (top to bottom); [selected] is the index of the selected item. */
    private class Reading(val current: String?, val items: List<WheelMath.Item>, val selected: Int) {
        val texts get() = items.map { it.text }
    }

    /**
     * The column to turn: read down from [root], only accepting items that fall horizontally within [left]..[right]; [mid] is the center line of the selected slot;
     * [rowHeight] is the fallback when the item height can't be estimated (when an item was given, it is that item's own height).
     */
    private class Column(val root: AccessibilityNodeInfo, val box: Rect, val left: Int, val right: Int, val mid: Int, val rowHeight: Int)

    suspend fun set(start: AccessibilityNodeInfo, value: String): WheelOutcome {
        val startBox = Rect().also(start::getBoundsInScreen)
        if (startBox.isEmpty) return outcome(false, null, null, "none", "not_a_wheel")
        val wheel = scrollableWheel(start, startBox)
        val col = columnOf(start, startBox, wheel)
        var now = read(col)
        val from = now.current
        if (from == null && now.items.size < 2) {
            val scrollable = wheel != null || start.isScrollable
            return outcome(false, null, null, "none", if (scrollable) "unknown_value" else "not_a_wheel")
        }
        if (WheelMath.matches(from, value)) return outcome(true, from, from, "none")

        // 1. Type directly
        editableOf(wheel ?: start)?.let { field ->
            if (typeInto(field, value)) {
                now = settled(col)
                if (WheelMath.matches(now.current, value)) return outcome(true, now.current, from, "text")
            }
        }

        // 2. Accessibility scrolling
        if (wheel != null && canStep(wheel)) {
            val steps = WheelSteps(value, cap = MAX_STEPS)
            var stopped: String? = null
            var rechecks = 0
            loop@ while (true) {
                when (val s = steps.next(now.current, now.texts)) {
                    WheelSteps.Step.Done -> {
                        // When the target is read, the wheel may still be moving: check again once it has settled, and keep scrolling if it is wrong
                        now = settled(col)
                        if (WheelMath.matches(now.current, value)) return outcome(true, now.current, from, "actions")
                        if (++rechecks > MAX_RECHECKS) { stopped = "not_reached"; break@loop }
                    }
                    is WheelSteps.Step.Stop -> { stopped = s.reason; break@loop }
                    is WheelSteps.Step.Act -> {
                        val action = if (s.forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                        var done = 0
                        repeat(s.count) { if (wheel.performAction(action)) done++ }
                        attempts += s.count
                        quiet(STEP_QUIET_MS, STEP_CAP_MS)
                        wheel.refresh()
                        now = settled(col)
                        // Not a single step scrolled: this side has reached its end (or this side doesn't allow scrolling)
                        if (done == 0 && !WheelMath.matches(now.current, value)) { stopped = "at_end"; break@loop }
                    }
                }
            }
            if (stopped == "at_end" || stopped == "unknown_value") return outcome(false, now.current, from, "actions", stopped)
        }

        // 3. Drag
        return dragTo(col, value, from, now)
    }

    private suspend fun dragTo(col: Column, value: String, from: String?, first: Reading): WheelOutcome {
        var now = first
        val plan = WheelDrags(value, rowHeight = col.rowHeight)
        var dragged = 0
        var rechecks = 0
        while (true) {
            when (val s = plan.next(now.texts, now.selected, now.items.map { it.centerY }, dragged)) {
                WheelDrags.Step.Done -> {
                    // Check again once settled (after release the wheel still snaps to the nearest item)
                    now = settled(col)
                    if (WheelMath.matches(now.current, value)) return outcome(true, now.current, from, "drag")
                    if (++rechecks > MAX_RECHECKS) return outcome(false, now.current, from, "drag", "not_reached")
                }
                is WheelDrags.Step.Stop -> return outcome(false, now.current, from, "drag", s.reason)
                is WheelDrags.Step.Drag -> {
                    dragged = dragSteps(col, now, s.steps, plan.itemHeight, s.boost, s.slow)
                        ?: return outcome(false, now.current, from, "drag", "not_reached")
                    now = settled(col)
                }
            }
        }
    }

    /**
     * Drag across [steps] items on this column (positive means finger moves up = forward), each [itemHeight], multiplied by [boost]; returns the pixels the finger actually moved (up is positive),
     * null when the drag can't be made. The finger lands at the horizontal center of this column; dragging up starts low in the column, dragging down starts high; it may go beyond the column (the finger is not lifted,
     * so the wheel still follows), clamped only to the screen.
     */
    private suspend fun dragSteps(col: Column, r: Reading, steps: Int, itemHeight: Int, boost: Double, slow: Boolean): Int? {
        val h = itemHeight.coerceAtLeast(1)
        val x = r.items.map { it.centerX }.sorted().getOrNull(r.items.size / 2) ?: (col.left + col.right) / 2
        val top = r.items.minOfOrNull { it.centerY - h / 2 } ?: (col.mid - h / 2)
        val bottom = r.items.maxOfOrNull { it.centerY + h / 2 } ?: (col.mid + h / 2)
        val maxDrag = maxOf(bottom - top - h, h * MIN_DRAG_ROWS)
        var dragged = 0
        for (piece in WheelMath.drags(steps, h, maxDrag)) {
            val len = maxOf((abs(piece) * boost).roundToInt(), MIN_DRAG_PX)
            val up = piece > 0
            val y0 = (if (up) bottom - h / 2 else top + h / 2).coerceIn(maxOf(top + 1, 1), minOf(bottom - 1, height - 2).coerceAtLeast(maxOf(top + 1, 1)))
            val y1 = (if (up) y0 - len else y0 + len).coerceIn(1, height - 2)
            if (!drag(listOf(x.coerceIn(0, width - 1) to y0, x.coerceIn(0, width - 1) to y1), slow)) return null
            attempts++
            dragged += y0 - y1
            quiet(DRAG_QUIET_MS, DRAG_CAP_MS)
        }
        return dragged
    }

    /** Write the value into the wheel's input field and confirm (the stock wheel settles on the written value when it loses focus); hide the input method that pops up as a result. */
    private suspend fun typeInto(field: AccessibilityNodeInfo, value: String): Boolean {
        val imeBefore = imeShown()
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
        val set = field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        attempts++
        field.performAction(AccessibilityNodeInfo.ACTION_CLEAR_FOCUS)
        quiet(STEP_QUIET_MS, STEP_CAP_MS)
        if (!imeBefore && imeShown()) {
            back()
            quiet(STEP_QUIET_MS, STEP_CAP_MS)
        }
        return set
    }

    // ---------- Reading ----------

    /**
     * Reading after settling: after scrolling or dragging, the wheel keeps turning a little and snaps to the nearest item (one item of animation on the stock number wheel takes about 0.3 s),
     * and it does not necessarily send accessibility events. It counts as settled only when two reads [SETTLE_MS] apart give the same value, reading at most [MAX_SETTLE_READS] times.
     */
    private suspend fun settled(col: Column): Reading {
        var last = read(col)
        repeat(MAX_SETTLE_READS - 1) {
            delay(SETTLE_MS)
            val again = read(col)
            if (again.current == last.current) return again
            last = again
        }
        return last
    }

    private suspend fun read(col: Column): Reading {
        col.root.refresh()
        col.root.getBoundsInScreen(col.box)
        val found = treeItems(col)
        if (found.isNotEmpty()) {
            val h = WheelMath.itemHeight(found.map { it.centerY })
            val anchor = WheelMath.selectedIndex(found, col.mid, h)
            val items = if (anchor >= 0) WheelMath.column(found, anchor) else found
            val i = WheelMath.selectedIndex(items, col.mid, WheelMath.itemHeight(items.map { it.centerY }) ?: h)
            if (i >= 0) return Reading(items[i].text, items, i)
            // No item covers the center line: the middle slot may not have been reported (only the ones above and below), so infer the middle slot from the two adjacent items above and below;
            // when that can't be inferred, fall back to the item closest to the center line
            val below = items.indexOfFirst { it.centerY > col.mid }
            val mid = (if (below > 0) WheelMath.between(items[below - 1].text, items[below].text) else null) ?: run {
                val j = WheelMath.selected(items.map { it.centerY }, col.mid, WheelMath.itemHeight(items.map { it.centerY }) ?: h)
                return Reading(items.getOrNull(j)?.text, items, j)
            }
            val withMid = items.toMutableList().apply {
                add(below, WheelMath.Item(mid, (items[below - 1].centerX + items[below].centerX) / 2, col.mid, selected = true))
            }
            return Reading(mid, withMid, below)
        }
        // Self-drawn wheel: recognize the text in this column
        val lines = ocr().orEmpty().mapNotNull { l ->
            val cx = px((l.bounds[0] + l.bounds[2]) / 2, width)
            val cy = px((l.bounds[1] + l.bounds[3]) / 2, height)
            if (!col.box.contains(cx, cy) || cx !in col.left..col.right || l.text.isBlank() || l.text.trim().length > MAX_ITEM_CHARS) null
            else WheelMath.Item(l.text.trim(), cx, cy)
        }.sortedBy { it.centerY }
        val i = WheelMath.selected(lines.map { it.centerY }, col.mid, WheelMath.itemHeight(lines.map { it.centerY }))
        return Reading(lines.getOrNull(i)?.text, lines, i)
    }

    /** Visible items with text in this column (searching a few levels down), top to bottom; no item repeated. */
    private fun treeItems(col: Column): List<WheelMath.Item> {
        val out = mutableListOf<WheelMath.Item>()
        val r = Rect()
        fun add(n: AccessibilityNodeInfo): Boolean {
            val label = itemLabel(n) ?: return false
            n.getBoundsInScreen(r)
            if (r.isEmpty || !col.box.contains(r.centerX(), r.centerY()) || r.centerX() !in col.left..col.right) return false
            if (out.none { it.text == label && abs(it.centerY - r.centerY()) < 4 }) out += WheelMath.Item(label, r.centerX(), r.centerY(), n.isSelected, r.height())
            return true
        }
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                if (!c.isVisibleToUser) continue
                if (!add(c) && depth < MAX_DOWN) walk(c, depth + 1)
            }
        }
        if (col.root.childCount == 0) add(col.root) else walk(col.root, 0)
        return out.sortedBy { it.centerY }
    }

    /** The name of an item; if the state the system reports separately (stateDescription, e.g. "已选中" (Selected)) was concatenated into the name, remove it first. Overly long ones don't count as an item. */
    private fun itemLabel(n: AccessibilityNodeInfo): String? {
        var label = ScreenReader.ownLabel(n) ?: return null
        // stateDescription exists only from Android 11; older systems don't report the state separately.
        val state = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) n.stateDescription?.toString()?.trim() else null
        if (!state.isNullOrEmpty() && label != state && label.contains(state)) {
            label = label.replace(state, "").trim { it.isWhitespace() || !it.isLetterOrDigit() }.ifEmpty { label }
        }
        return label.takeIf { it.length <= MAX_ITEM_CHARS }
    }

    // ---------- Finding the wheel ----------

    /**
     * A wheel that accessibility can scroll: the given node itself, a scrollable one a few levels up (when the given node is an item in the wheel), or one found further down;
     * one found upward must horizontally cover the center of the given item (a page-wide scroll area covers several wheels side by side and can't be used to scroll). null when none.
     */
    private fun scrollableWheel(start: AccessibilityNodeInfo, startBox: Rect): AccessibilityNodeInfo? {
        if (scrollable(start)) return start
        start.ancestors(MAX_UP).firstOrNull(::scrollable)?.let { p ->
            val r = Rect().also(p::getBoundsInScreen)
            return p.takeIf { r.centerX() in startBox.left..startBox.right }
        }
        return start.breadthFirst(MAX_WHEEL_SEARCH).firstOrNull(::scrollable)
    }

    /**
     * The column to read. When the given node is the wheel (scrollable) or contains items: it is the column. When it is an item (common with self-drawn wheels):
     * search upward for the nearest level containing at least three items horizontally aligned with it, accepting only items aligned with it, so neighboring wheels are not included.
     */
    private fun columnOf(start: AccessibilityNodeInfo, startBox: Rect, wheel: AccessibilityNodeInfo?): Column {
        val ownHeight = startBox.height().coerceAtLeast(1)
        if (wheel != null && wheel != start && Rect().also(wheel::getBoundsInScreen).let { it.width() <= startBox.width() * 2 }) {
            // The given node is an item in a wheel and the wheel is just this column wide: read the whole wheel
            val box = Rect().also(wheel::getBoundsInScreen)
            return Column(wheel, box, box.left, box.right, startBox.centerY(), ownHeight)
        }
        if (start.childCount > 0) {
            val own = Column(start, Rect(startBox), startBox.left, startBox.right, startBox.centerY(), startBox.height() / ASSUMED_ROWS)
            if (treeItems(own).size >= 2) return own
        }
        var best: Column? = null
        for (p in start.ancestors(MAX_UP)) {
            val box = Rect().also(p::getBoundsInScreen)
            val c = Column(p, box, startBox.left, startBox.right, startBox.centerY(), ownHeight)
            val n = treeItems(c).size
            if (n >= 3) return c
            if (n >= 2 && best == null) best = c
        }
        return best ?: Column(start, Rect(startBox), startBox.left, startBox.right, startBox.centerY(), ownHeight)
    }

    private fun scrollable(n: AccessibilityNodeInfo): Boolean = n.isScrollable || canStep(n)

    private fun canStep(n: AccessibilityNodeInfo): Boolean = n.actionList.any {
        it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD || it.id == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
    }

    /** The input field that is the wheel itself or one level inside it (the middle slot of the stock number wheel is one). */
    private fun editableOf(wheel: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (wheel.isEditable) return wheel
        for (i in 0 until wheel.childCount) {
            val c = wheel.getChild(i) ?: continue
            if (c.isEditable && c.isVisibleToUser) return c
        }
        return null
    }

    private fun px(n: Int, size: Int) = (n * (size - 1) / 999.0).roundToInt()

    private fun outcome(reached: Boolean, value: String?, from: String?, method: String, error: String? = null) =
        WheelOutcome(reached, WheelMath.clean(value), WheelMath.clean(from), attempts, method, if (reached) null else error ?: "not_reached")

    private companion object {
        const val MAX_STEPS = 80
        const val MAX_UP = 5
        /** Look at most at this many nodes when searching down for a scrollable wheel. */
        const val MAX_WHEEL_SEARCH = 60
        const val MAX_DOWN = 4
        /** An item's name often includes a state word ("已选中，21", "Selected, 21"), so allow some extra length. */
        const val MAX_ITEM_CHARS = 24
        /** When the item height can't be estimated, assume five rows per screen. */
        const val ASSUMED_ROWS = 5
        /** One drag covers at least this many items (so it still moves when the list only shows one or two items) and at least this many pixels (a drag that is too short is taken as a tap). */
        const val MIN_DRAG_ROWS = 3
        const val MIN_DRAG_PX = 48
        /** Settling: two reads this far apart give the same value; at most this many reads; when it settles after reaching the target but is wrong, keep turning at most this many more times. */
        const val SETTLE_MS = 350L
        const val MAX_SETTLE_READS = 5
        const val MAX_RECHECKS = 2
        const val STEP_QUIET_MS = 150L
        const val STEP_CAP_MS = 700L
        const val DRAG_QUIET_MS = 300L
        const val DRAG_CAP_MS = 1_500L
    }
}
