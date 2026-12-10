// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.capsule

import android.animation.ValueAnimator
import android.view.Gravity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.graphics.Rect
import com.wangzan101.mika.cap.phone.a11y.OverlayPlacement
import com.wangzan101.mika.ui.theme.animationsOff
import com.wangzan101.mika.capsule.CapsuleController.Companion.EDGE_MARGIN_DP
import com.wangzan101.mika.capsule.CapsuleController.Companion.TOP_GAP_DP
import com.wangzan101.mika.capsule.CapsuleController.Companion.PILL_DP
import com.wangzan101.mika.capsule.CapsuleController.Companion.BALL_DP
import com.wangzan101.mika.capsule.CapsuleController.Companion.SLIVER_DP
import com.wangzan101.mika.capsule.CapsuleController.Companion.BAR_DP
import com.wangzan101.mika.capsule.CapsuleController.Companion.SNAP_MS

// Capsule: position calculation, dragging and edge snapping
/** The area things can be placed in; when [ime] is true it keeps clear of the IME ([at], defaults to the current top of the IME). */
internal fun CapsuleController.area(ime: Boolean = true, at: Int? = imeTop): DockArea? = windowOn?.overlays()?.area()?.let {
    val room = room()
    DockArea.of(it, margin = dp(EDGE_MARGIN_DP), gap = dp(TOP_GAP_DP), room = room)
        .let { a -> if (ime) a.above(at, dp(TOP_GAP_DP), room) else a }
}

/** The area for the card: keeps clear of the tallest IME seen this round, so the card does not change height or move up and down as the pinyin candidate row appears and goes away. */
internal fun CapsuleController.cardArea(): DockArea? = area(at = cardImeTop)

internal fun CapsuleController.room() = dp(CapsuleShadowRoom.value.toInt())

internal fun CapsuleController.isBar() = view?.kind == CapsuleKind.HandedOver

/**
 * Place the windows by the remembered position: the capsule sticks to the remembered side, the "Your turn" bar is centered at the top, the card is centered horizontally with its top at the remembered ratio;
 * when it does not fit or the IME covers it, it moves up (and the card's max height shrinks too). When the card changes height (card switched, content changed) the window follows and is placed again, with its top unchanged.
 */
internal fun CapsuleController.place() {
    val w = window ?: return
    if (dragging || snap?.isRunning == true) return
    val a = area() ?: return
    placeCard()
    val h = w.height.coerceAtLeast(dp(PILL_DP))
    if (isBar()) {
        placedY = CapsuleDocking.fitY(CapsuleDocking.y(barFraction, a, dp(BAR_DP)), a, h)
        w.place(OverlayPlacement(Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, placedY))
        return
    }
    // While the card is expanded this window is empty but still stays at the edge: when collapsing, the ball appears right where it was
    val d = dock
    // The IME covers the original position: the capsule and card both move above it and go back after it closes
    val base = area(ime = false) ?: a
    val natural = CapsuleDocking.fitY(CapsuleDocking.y(d.fraction, base, dp(PILL_DP)), base, h)
    placedY = CapsuleDocking.fitY(natural, a, h)
    val side = if (d.side == DockSide.Left) Gravity.LEFT else Gravity.RIGHT
    // When tucked away, the window is still the size of the ball and the whole thing moves off screen leaving only a half circle (see [CapsuleEdge.tuckedOffset]): the window size does not change between states.
    // [tuckPending]: the tuck animation just finished and the content is still the faded-out ball; the window has already moved, and the half circle appears on the next frame
    val offset = if (edgeHidden || tuckPending) CapsuleEdge.tuckedOffset(d.side, a, room(), dp(BALL_DP - SLIVER_DP))
        else CapsuleDocking.edgeOffset(d.side, a)
    w.place(OverlayPlacement(Gravity.TOP or side, offset, placedY))
}

/**
 * Place the card window: centered horizontally, top at the remembered ratio. The card's max height depends on the screen and IME; when it changes the content relayouts, and when the window size changes it is placed again.
 * The IME is taken at its tallest this round ([cardArea]): while typing, the pinyin candidate row appearing and going away does not make the card change height or move up and down.
 * Right after expanding, while the window is still empty, it is placed for the height the card will have (chat cards have a fixed height; task cards size to content, taken at the shortest first), so nothing moves when the content appears.
 */
internal fun CapsuleController.placeCard() {
    val w = cardWindow ?: return
    val c = card ?: return
    val a = cardArea() ?: return
    windowOn?.overlays()?.area()?.let { cardHeight = CardDocking.maxHeight(it.height, a, room()) }
    val base = area(ime = false) ?: a
    val expected = if (c is CardView.Chat) cardHeight + 2 * room() else dp(PILL_DP)
    cardY = CardDocking.y(cardFraction, base, a, cardFull(base), maxOf(w.height, expected))
    cardTop = cardY
    w.place(OverlayPlacement(Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, cardY))
}

/** Window height (including shadow margin) of the tallest card (the chat card) in the area [base] that does not keep clear of the IME: the card's top ratio is computed from it. */
internal fun CapsuleController.cardFull(base: DockArea): Int =
    CardDocking.maxHeight(windowOn?.overlays()?.area()?.height ?: 0, base, room()) + 2 * room()

/**
 * What can be dragged: the capsule and the bar can be dragged anywhere; the card only by holding its title bar (vertical swipes in the middle scroll), and not while the screen image is zoomed.
 * The ball and the capsule can also be held to talk (not the bar; nor when voice input is set to off, where holding is a tap as before).
 * When "Hold capsule to talk" is off, holding does nothing: the hold is still intercepted (not treated as a tap that opens the arc) and handed to [ignoreHold] to swallow.
 */
internal fun CapsuleController.applyDrag() {
    window?.draggable(drag)
    val talkable = canTalk()
    // Talking becomes impossible mid-way (e.g. the app is handed to you now and the capsule turns into the bar): drop this segment, do not send. The user had no chance to release and choose a drop target
    if (!talkable && talk.active) talk.abort()
    val hold = when (CapsuleLauncher.longPress(talkable, flags.capsuleHoldToTalk())) {
        CapsuleLongPress.Talk -> talkHold
        CapsuleLongPress.Ignore -> ignoreHold
        CapsuleLongPress.Tap -> null
    }
    window?.holdable(hold, CapsuleTalk.HOLD_MS)
    cardWindow?.draggable(cardDrag, cardHandle.takeIf { !zoomed } ?: Rect())
}

/** The card reports the position of its title bar. */
internal fun CapsuleController.onHandle(r: Rect) {
    if (r == cardHandle) return
    cardHandle = r
    applyDrag()
}

/** After release, slide to the edge; with animations off, move there directly. */
internal fun CapsuleController.snapTo(fromX: Int, y: Int, toX: Int) {
    val w = window ?: return
    placedY = y
    if (animationsOff(context) || fromX == toX) {
        place()
        return
    }
    snap = ValueAnimator.ofInt(fromX, toX).setDuration(SNAP_MS).apply {
        addUpdateListener { w.place(OverlayPlacement(Gravity.TOP or Gravity.LEFT, it.animatedValue as Int, y)) }
        addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) {
                snap = null
                place()
            }
        })
        start()
    }
}

/** Replaces dragging for the screen reader: switch to the other side. */
internal fun CapsuleController.swapSide() {
    dock = dock.copy(side = if (dock.side == DockSide.Left) DockSide.Right else DockSide.Left)
    flags.setCapsuleDock(dock)
    place()
}
