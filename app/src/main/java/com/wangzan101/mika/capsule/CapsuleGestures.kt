// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.capsule

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.TransformOrigin
import com.wangzan101.mika.task.TaskRun
import com.wangzan101.mika.task.TaskService
import com.wangzan101.mika.ui.theme.animationsOff
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import com.wangzan101.mika.capsule.CapsuleController.Companion.TAG

// Capsule: taps, expand and collapse, and card actions
/**
 * Tap on the ball or capsule (a real touch and a screen reader tap are the same, no waiting for a double tap): when a line is flashing only that line is handled (open Mika if it says so, otherwise dismiss it);
 * if talking started from the arc's "Talk" and is still listening, send right away; if the arc is open, close it; if the arc can be shown, open it right away, and when something is urgent or an app has been handed to you, open the card directly as before.
 */
internal fun CapsuleController.tapCapsule() {
    val n = note
    clearNote()
    if (n != null) {
        if (n.opensMika) open(null)
        return
    }
    // Taking a screenshot; or an arc shortcut leading to the card was tapped and the card is not out yet (the capsule is out of the way, reachable only by paths such as a screen reader): this tap does not count
    if (capturing || launching) return
    val v = view ?: return
    // Talking without a finger held down (the arc's "Talk", the screen reader's "Talk"): tapping the capsule means "send", without waiting for listening to end by itself
    if (talk.active && !talk.byTouch && !talk.released) {
        toggleTalk()
        return
    }
    when {
        // Defensive: while the arc is open the ball's window is hidden and the arc window covers that area (see [ArcFrame.cover]), so a real touch cannot reach here;
        // if another path (screen reader) gets here it still closes the arc. While closing, the ball is already back, and tapping it opens the arc again
        arcOpen && !arcClosing -> closeArc()
        CapsuleLauncher.opensArc(v.kind) -> openArc()
        else -> expand()
    }
}

/**
 * Expand the card (the idle icon gives the idle card). Each expand reloads the idle card for the conversation the user is in right now, instead of reusing the last one.
 * When a disk read is needed before expanding (notice, idle), the [Job] for it is returned, and the card is expanded when it completes; when it expands right away, null is returned.
 */
internal fun CapsuleController.expand(): Job? {
    val v = view ?: return null
    // What expands is the item to look at right now (progress, result, urgent), not the card last specified by an arc shortcut
    pinned = null
    savedList = false
    savedFill = null
    // Worth a reminder: on tap, the picked notifications are written into today's reminder conversation (one message from Mika, no model call), and that conversation becomes the current one;
    // then the card expands as when idle and continues that conversation. If writing fails (an error), it still expands as usual. Send screen and hold-to-talk work as when idle
    if (v.kind == CapsuleKind.Notice) {
        return scope.launch {
            com.wangzan101.mika.proactive.NoticeHintList.openTalk(context)
            idle = loadIdle()
            open()
            refresh()
        }
    }
    if (v.kind == CapsuleKind.Idle) return openIdle()
    open()
    refresh()
    scope.launch {
        val fresh = loadIdle()
        if (fresh != idle) {
            idle = fresh
            refresh()
        }
    }
    return null
}

/**
 * Expand the card: first record the ball's current position, and the card grows out from there. The arc and the card are not open at the same time: if the arc is still there (including while closing), close it directly,
 * rather than leaving the arc window on top of the card for the 180ms of its close animation, swallowing a tap on the overlapping area.
 */
internal fun CapsuleController.open() {
    if (arcOpen) closeArc(instant = true)
    if (!expanded) anchorY = placedY + (window?.height ?: 0) / 2
    expanded = true
    closing = false
    syncWindowVisibility()
}

/** Go back to that conversation in Mika (same entry point as tapping the notification). */
internal fun CapsuleController.open(conversationId: String?) {
    runCatching { context.startActivity(TaskService.openAppIntent(context, conversationId)) }
        .onFailure { Log.w(TAG, "could not open Mika from capsule", it) }
}

/** Open "Teach Mika" in Mika; [hint] is the goal carried over (unsent text in the card's composer), omitted when absent. */
internal fun CapsuleController.openTeach(hint: String? = null) {
    val intent = TaskService.openAppIntent(context).putExtra(com.wangzan101.mika.ui.MainActivity.EXTRA_OPEN_TEACH, true)
    if (hint != null) intent.putExtra(com.wangzan101.mika.ui.MainActivity.EXTRA_TEACH_GOAL, hint)
    runCatching { context.startActivity(intent) }.onFailure { Log.w(TAG, "could not open teaching from capsule", it) }
}

/** Tap outside the window: first close the enlarged frame, then collapse the card; a normally shown ball tucks to the edge (same path as the idle timeout). */
internal fun CapsuleController.outside() {
    val v = view
    when {
        zoomed -> zoom(false)
        expanded -> collapse()
        v != null && CapsuleEdge.shouldTuckOnOutside(
            hideAtEdge = last?.hideAtEdge == true,
            edgeHidden = edgeHidden,
            kind = v.kind,
            pill = v.pill,
            needs = v.needCount,
            expanded = expanded,
            arcOpen = arcOpen,
            dragging = dragging,
            talking = talk.active,
            note = note != null,
        ) -> tuckAtEdge()
    }
}

/**
 * Tuck the normally shown ball at the edge: same path as the idle timeout, resetting the last activity time to zero and then starting the tuck animation via [fade];
 * when it finishes, [finishTuck] moves the window and [commitTuck] switches to the half circle; no separate animation is built.
 */
internal fun CapsuleController.tuckAtEdge() {
    lastActive = 0L
    fade()
}

internal fun CapsuleController.freshChat(fresh: Boolean) {
    idle = idle?.copy(fresh = fresh)
    // The card specified by an arc shortcut (continuing the user's current conversation) can also switch to a new chat and back
    pinned = pinned?.copy(fresh = fresh)
    refresh()
}

/** Collapse the card: the composer closes immediately (focus goes back to the app below), and the card is really collapsed only after it has shrunk back toward the ball ([closed]); with animations off it collapses directly. */
internal fun CapsuleController.collapse() {
    if (capturing || !expanded) return
    closeInput()
    if (closing) return
    if (animationsOff(context) || card == null) {
        resetCard()
        refresh()
        return
    }
    closing = true
    syncWindowVisibility()
}

internal fun CapsuleController.closed() {
    if (!closing) return
    resetCard()
    refresh()
}

/** Origin of the card's scaling: the side the ball is docked on, at the height of the ball's center on the card (clamped to the top or bottom edge when outside the card). */
internal fun CapsuleController.cardOrigin(size: Size): TransformOrigin {
    val y = if (size.height > 0f) ((anchorY - cardTop) / size.height).coerceIn(0f, 1f) else 0f
    return TransformOrigin(if (dock.side == DockSide.Right) 1f else 0f, y)
}

internal fun CapsuleController.runFor(key: String): TaskRun? = tasks.runs.value.firstOrNull { it.key == key }
