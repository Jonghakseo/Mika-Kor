// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.capsule

import com.wangzan101.mika.cap.phone.a11y.OverlayArea
import kotlin.math.roundToInt

enum class DockSide { Left, Right }

/** Where the capsule is docked: [side] is the edge it sticks to, [fraction] is the height as a ratio within the placeable range (0 top, 1 bottom); stored as a ratio so it goes back to the same spot after rotation. */
data class CapsuleDock(val side: DockSide = DockSide.Right, val fraction: Float = 0f)

/**
 * Range where the capsule window can be placed, all in window coordinates (pixels; the window includes the shadow edge on all sides): when docked the window's left edge is at [left], or its right edge at [right];
 * vertically between [top]..[bottom] (avoiding the status bar, the notch and the bottom gesture bar). While dragging it can go horizontally all the way to [edgeLeft]..[edgeRight]
 * (the visible capsule touching the screen edge).
 */
data class DockArea(
    val width: Int, val left: Int, val top: Int, val right: Int, val bottom: Int,
    val edgeLeft: Int, val edgeRight: Int,
) {
    /**
     * When the IME is up (top edge at [imeTop], screen coordinates) the placeable range shrinks to above it, with the visible part [gap] away from it; [room] is the shadow edge.
     * Unchanged when it is not up ([imeTop] is null).
     */
    fun above(imeTop: Int?, gap: Int, room: Int): DockArea =
        if (imeTop == null) this else copy(bottom = minOf(bottom, imeTop - gap + room).coerceAtLeast(top))

    companion object {
        /**
         * Computed from the screen and system bars: when docked, the visible capsule is [margin] from the left and right screen edges and [gap] from the status bar and the bottom gesture bar;
         * [room] is the edge left in the window for the shadow.
         */
        fun of(area: OverlayArea, margin: Int, gap: Int, room: Int) = DockArea(
            width = area.width,
            left = area.insetLeft + margin - room,
            top = area.insetTop + gap - room,
            right = area.width - area.insetRight - margin + room,
            bottom = area.height - area.insetBottom - gap + room,
            edgeLeft = area.insetLeft - room,
            edgeRight = area.width - area.insetRight + room,
        )
    }
}

/** Algorithms for dragging, edge snapping and placing by height ratio (pure functions, pixels). */
object CapsuleDocking {
    /** Top edge of a window of height [h] placed at [fraction]. */
    fun y(fraction: Float, area: DockArea, h: Int): Int = area.top + (fraction.coerceIn(0f, 1f) * range(area, h)).roundToInt()

    /**
     * Top edge used to place the card while the IME is up this time: the smaller the top edge, the taller the keyboard (an extra pinyin candidate row or toolbar).
     * Taller is followed immediately, so the card's bottom edge is not covered by the IME; shorter is followed only when it drops by more than [jump] at once (switching to an emoji panel and the like);
     * a candidate row more or less is not followed, so the card does not keep growing and shrinking. Cleared when the IME closes ([top] is null), recorded again next time.
     */
    fun tallestImeTop(seen: Int?, top: Int?, jump: Int): Int? = when {
        top == null -> null
        seen == null -> top
        top <= seen -> top
        top - seen > jump -> top
        else -> seen
    }

    /** Height ratio when the top edge is at [y]. */
    fun fraction(y: Int, area: DockArea, h: Int): Float {
        val r = range(area, h)
        return if (r == 0) 0f else ((y - area.top).toFloat() / r).coerceIn(0f, 1f)
    }

    /** A window of height [h] (the card is taller than the capsule) that does not fit going down from [y] is moved up, without crossing the status bar or the bottom. */
    fun fitY(y: Int, area: DockArea, h: Int): Int = y.coerceIn(area.top, maxOf(area.top, area.bottom - h))

    /** Left edge of the window while dragging: at most lets the visible capsule touch the screen edge. */
    fun dragX(x: Int, area: DockArea, w: Int): Int = x.coerceIn(area.edgeLeft, maxOf(area.edgeLeft, area.edgeRight - w))

    /** Left edge of the window when docked at [side]. */
    fun dockedX(side: DockSide, area: DockArea, w: Int): Int = if (side == DockSide.Left) area.left else area.right - w

    /**
     * Where a ball dragged out of the half circle at the edge starts: the visible ball sits against the physical edge where the half circle was, and all the extra width grows toward the inside of the screen,
     * so there is no jump when dragging starts. [w] is the ball's window width (including the shadow edge on all sides).
     */
    fun tuckedX(side: DockSide, area: DockArea, w: Int): Int = if (side == DockSide.Left) area.edgeLeft else area.edgeRight - w

    /** Distance from that edge when docked at [side] (the x when the window is aligned by its left or right edge). */
    fun edgeOffset(side: DockSide, area: DockArea): Int = if (side == DockSide.Left) area.left else area.width - area.right

    /**
     * Release: [x] is the window's left edge, [y] its top edge. If the center line is in the left half of the screen it docks left, otherwise right.
     * The height ratio is always recorded against [fractionArea], which does not make room for the IME; [area] is the range actually draggable right now (possibly shrunk to above the IME).
     * This way, when a later place also restores against the full area, it first gets exactly this release height and then clamps it to the current IME range, without shifting it twice.
     */
    fun release(x: Int, y: Int, w: Int, h: Int, area: DockArea, fractionArea: DockArea = area): CapsuleDock {
        val side = if (x + w / 2 < area.width / 2) DockSide.Left else DockSide.Right
        return CapsuleDock(side, fraction(fitY(y, area, h), fractionArea, h))
    }

    private fun range(area: DockArea, h: Int) = maxOf(0, area.bottom - area.top - h)
}

/**
 * Where the expanded card goes and how tall it is (pure functions, pixels): the card is wide, centered horizontally and dragged only vertically. The conversation card is fixed at [maxHeight]; the task card is as tall as its content,
 * at most [maxHeight] too, with overflow scrolling inside. The position is recorded by the card's top edge: the ratio of the top edge within the placeable range ([release]), stored separately from the capsule;
 * the range of the top edge is computed for the tallest card (window height [full], i.e. [maxHeight] plus the top and bottom shadow edges), so cards of different heights align their top edge at the same ratio,
 * and on a card change the top edge stays and the card grows or shrinks downward; when it does not fit below (bottom gesture bar, IME) it moves up just enough to fit. After rotation it is placed back by ratio.
 */
object CardDocking {
    /** Maximum share of the screen height the card may take. */
    const val SHARE = 0.58f
    /** Top edge ratio of the card when none was recorded: the tallest card sits in the middle of the placeable range. */
    const val DEFAULT_FRACTION = 0.5f

    /**
     * Maximum height of the visible card (the conversation card is exactly this tall): [SHARE] of the screen height [screenHeight], but no more than what fits in [area]
     * (leaving the shadow edge [room] above and below); when the IME is up [area] has already shrunk to above it, so the card gets shorter, its middle part shrinks, and the composer stays visible.
     */
    fun maxHeight(screenHeight: Int, area: DockArea, room: Int): Int =
        minOf((screenHeight * SHARE).roundToInt(), area.bottom - area.top - 2 * room).coerceAtLeast(0)

    /**
     * Top edge of a card window of height [h] placed at ratio [fraction]: first set the top edge for the tallest card (window height [full]) within the range [base], which does not make room for the IME,
     * then move it into the current range [area] (moving up if it does not fit below).
     */
    fun y(fraction: Float, base: DockArea, area: DockArea, full: Int, h: Int): Int =
        CapsuleDocking.fitY(base.top + (fraction.coerceIn(0f, 1f) * topRange(base, full)).roundToInt(), area, h)

    /** Top edge of the window while dragging by the title bar: the finger moved [dy]; the top edge stays within the placeable range in [base], and the whole card stays within [area]. */
    fun dragY(startY: Int, dy: Float, base: DockArea, area: DockArea, full: Int, h: Int): Int =
        CapsuleDocking.fitY(minOf(startY + dy.roundToInt(), base.top + topRange(base, full)), area, h)

    /** Top edge ratio recorded on release (computed against the range [base], which does not make room for the IME, so it stays in place after the IME closes). */
    fun release(y: Int, base: DockArea, full: Int): Float {
        val r = topRange(base, full)
        return if (r == 0) 0f else ((y - base.top).toFloat() / r).coerceIn(0f, 1f)
    }

    /** How far the top edge can move: the tallest card from top to bottom. */
    private fun topRange(base: DockArea, full: Int) = maxOf(0, base.bottom - base.top - full)
}
