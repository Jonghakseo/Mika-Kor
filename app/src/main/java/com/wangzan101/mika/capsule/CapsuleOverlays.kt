// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.capsule

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.TransformOrigin
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.task.ConfirmationNotifier
import com.wangzan101.mika.task.TaskService
import com.wangzan101.mika.chat.ui.ChatCopy
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.animationsOff
import kotlinx.coroutines.delay

// Capsule: UI of the card, the voice panel and the capsule itself
/** In the card window: the card when expanded; when collapsing, the window is first explicitly hidden and its content cleared afterwards. After the title bar's power button is tapped it becomes the quit confirmation; after "Saved tasks" is tapped in the arc it is that small list; after tapping one that needs filling in first, it is the fill-in form.
 * At a non-standard level the whole card renders with the density of [Density.zoomed]: width, text and spacing scale proportionally; the height limit is still converted from the real screen height (toDp in the Provider). */
@Composable
internal fun CapsuleController.CardOverlay() {
    val c = card ?: return
    MikaTheme(reduceMotion = animationsOff(context)) {
        val scale = last?.cardScale ?: CapsuleCardScale.DEFAULT
        CompositionLocalProvider(
            LocalDensity provides LocalDensity.current.zoomed(scale.factor),
            LocalCapsuleCardScale provides scale,
        ) {
            val height = if (cardHeight > 0) with(LocalDensity.current) { cardHeight.toDp() } else Dp.Unspecified
            OverlayMotion(open = !closing, origin = ::cardOrigin, onClosed = ::closed, onOpened = {
                cardOut = true
                // Came from an arc shortcut: the card is out, so the capsule no longer needs to step aside specially (it already does while the card is open)
                launching = false
                syncWindowVisibility()
            }) {
                val fill = savedFill
                if (quitConfirm) QuitCard(actions, height)
                else if (fill != null) {
                    FillCard(
                        fill, focusable = inputUi.open, onValue = { i, text -> savedFill = savedFill?.with(i, text) },
                        onFocus = ::openInput, onSend = ::sendFill, onClose = ::collapse, height = height,
                    )
                } else if (savedList) {
                    val tasks by (context.applicationContext as MikaApp).recommendedTasks.tasks.collectAsState()
                    SavedCard(
                        tasks, onPick = { task -> pinned?.let { pickSaved(task, it) } },
                        onManage = {
                            open(null)
                            collapse()
                        },
                        onClose = ::collapse, height = height,
                    )
                } else CapsuleCard(
                    c, preview, zoomed, actions, { elapsed(it) }, input = inputUi, thread = thread, height = height, onHandle = ::onHandle,
                    queuedCount = CapsuleCards.conversationOf(c)?.let { id ->
                        followUps.count { it.conversationId == id && !it.claimed && it.source == com.wangzan101.mika.task.QueuedSource.Explicit }
                    } ?: 0,
                    onQueued = { CapsuleCards.conversationOf(c)?.let(::open) },
                )
            }
        }
    }
}

/** In the panel window: the full-screen layer while holding to talk, attached to the ball's current position; nothing otherwise. */
@Composable
internal fun CapsuleController.VoicePanelOverlay() {
    if (!talk.active) return
    val a = windowOn?.overlays()?.area()
    val top = placedY + room()
    val bottom = placedY + (window?.height ?: 0) - room()
    MikaTheme(reduceMotion = animationsOff(context)) {
        CapsuleVoicePanel(
            talk, top, bottom.coerceAtLeast(top), a?.insetTop ?: 0, a?.insetBottom ?: 0, tapSends = talkInto != null,
            onCancel = if (talkInto != null) ::cancelTalk else null,
        )
    }
}

/** In the window at the edge: the ball, the capsule or the bar; empty once the card is out and while the arc is open (before it starts collapsing); as the card shrinks back, the ball pops out from the edge at the same time. When a sentence is flashing on the capsule, that sentence is shown. */
@Composable
internal fun CapsuleController.CapsuleOverlay() {
    val shown = view ?: return
    if (card != null && cardOut && !closing) return
    // Arc open: the ball steps aside (the window is also explicitly hidden); as soon as the arc starts collapsing it pops out from the edge and the buttons shrink back into it
    if (arcOpen && !arcClosing) return
    // An arc shortcut leading to the card was tapped and the card is not out yet: keep stepping aside (the window is also explicitly hidden) instead of coming back first and then being pushed away by the card
    if (launching) return
    val n = note
    val v = if (n == null || shown.kind == CapsuleKind.HandedOver) shown
        else shown.copy(kind = n.kind, text = n.text, detail = null, count = 0, needCount = 0, pill = true, widthEpoch = -n.id)
    if (edgeHidden) {
        MikaTheme(reduceMotion = animationsOff(context)) {
            // The window is the same size as the ball; when tucked away, the whole thing moves off screen, leaving only the 20dp half circle against the real edge:
            // the window size does not change between states, so the system does not run a window resize transition (which would make the capsule stick to the edge first and only follow the finger after a while)
            Box(
                Modifier.size(CapsuleController.BALL_DP.dp),
                contentAlignment = if (dock.side == DockSide.Right) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                CapsuleEdgeContent(dock.side, alpha) {
                    wake()
                    place()
                }
            }
        }
        return
    }
    val talking = talk.active && !talk.released
    MikaTheme(reduceMotion = animationsOff(context)) {
        // When tucking, play the tuck animation and only switch to the edge half circle after it finishes ([finishTuck]); during the [tuckPending] frame, do not let the ball out again either.
        // Dragging out from the half circle goes straight into place (instant)
        OverlayMotion(open = !tucking && !tuckPending, origin = { TransformOrigin(if (dock.side == DockSide.Right) 1f else 0f, 0.5f) },
            onClosed = { finishTuck() }, instant = revealInstant) {
            CapsuleContent(
                v,
                onTap = ::tapCapsule,
                onSendScreen = ::previewScreen,
                flash = flash,
                onStop = { v.runKey?.let { TaskService.cancel(context, it) } },
                onHandBack = { v.runKey?.let { TaskService.handBack(context, runKey = it) } },
                side = dock.side,
                tapLabel = CapsuleLauncher.tapLabel(v.kind, noteOpensMika = n?.opensMika == true),
                onSwapSide = if (v.kind == CapsuleKind.HandedOver) null else ::swapSide,
                alpha = alpha,
                holding = talking && talk.byTouch,
                onTalk = if (canTalk()) ::toggleTalk else null,
                talkLabel = tr(if (talking && !talk.byTouch) R.string.capsule_voice_send else R.string.capsule_voice_talk),
            )
        }
    }
}

/** Elapsed time, updated every second; null when elapsed time is not shown. */
@Composable
internal fun CapsuleController.elapsed(startedAt: Long?): String? {
    if (startedAt == null) return null
    val now by produceState(System.currentTimeMillis(), startedAt) {
        while (true) {
            value = System.currentTimeMillis()
            delay(1_000L - value % 1_000L)
        }
    }
    return ChatCopy.clock(now - startedAt)
}

internal fun CapsuleController.appLabel(pkg: String): String = appLabels.getOrPut(pkg) { ConfirmationNotifier.appLabel(context, pkg) }

internal fun CapsuleController.reasonLabel(reason: String): String? = when (reason) {
    "captcha" -> R.string.takeover_reason_captcha
    "login" -> R.string.takeover_reason_login
    "access_blocked" -> R.string.takeover_reason_access_blocked
    "payment" -> R.string.takeover_reason_payment
    // "Your call" after "Needs you:" would repeat itself, so use the model's text
    else -> null
}?.let(context::getString)
