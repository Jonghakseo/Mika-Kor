// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.capsule




import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import android.graphics.Bitmap
import android.graphics.Rect
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wangzan101.mika.core.screen.user.CapturedScreen
import com.wangzan101.mika.chat.ui.FollowUpMode
import androidx.compose.ui.graphics.ImageBitmap
import com.wangzan101.mika.ui.theme.MikaMotion
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.voice.HoldToTalk
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withTimeoutOrNull

internal val CardShape = RoundedCornerShape(22.dp)
internal val ScreenShape = RoundedCornerShape(14.dp)
internal val BubbleShape = RoundedCornerShape(16.dp, 16.dp, 5.dp, 16.dp)
internal val ScreenWidth = 104.dp
internal val ZoomWidth = 300.dp
internal val Title = TextStyle(fontSize = 14.5.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold)
internal val Sub = TextStyle(fontSize = 12.sp, lineHeight = 16.sp)
internal val Body = TextStyle(fontSize = 13.5.sp, lineHeight = 20.sp)
internal val Strong = Body.copy(fontWeight = FontWeight.SemiBold)
internal val Step = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)

/** Fixed wording on the card (buttons, links, screen reader descriptions). */
object CardCopy {
    val STOP: String get() = tr(R.string.chat_stop)
    val TAKE_OVER: String get() = tr(R.string.action_take_over)
    val RESUME: String get() = tr(R.string.chat_continue)
    val APPROVE_ONCE_ONLY: String get() = tr(R.string.card_approve_once)
    val APPROVE_FOR_TASK: String get() = tr(R.string.confirm_allow_task)
    val DECLINE: String get() = tr(R.string.action_decline)
    val SEE_PROCESS: String get() = tr(R.string.card_see_process)
    val BACK_TO_MIKA: String get() = tr(R.string.card_back_to_mika)
    val SEND: String get() = tr(R.string.chat_send)
    val NEW_CHAT: String get() = tr(R.string.chat_new)
    val CONTINUE_LAST: String get() = tr(R.string.card_continue_last)
    val COLLAPSE: String get() = tr(R.string.collapse)
    val SCREEN: String get() = tr(R.string.card_screen)
    val SCREEN_LABEL: String get() = tr(R.string.card_screen_label)
    val ZOOMED: String get() = tr(R.string.card_zoomed)
    val ZOOM_HINT: String get() = tr(R.string.card_zoom_hint)
    val HIDE_CAPSULE: String get() = tr(R.string.capsule_hide)

    /** Hint shown after the capsule is turned off: where to turn it back on ("Settings › Floating capsule", the same names as in Settings). */
    /** Hint shown after the capsule is turned off: where to turn it back on; with [tile] ("Available in Quick Settings" is on) it also says the Quick Settings tile can be tapped. */
    fun hiddenHint(tile: Boolean = false): String =
        if (tile) tr(R.string.capsule_hidden_hint_tile, tr(R.string.settings_title), tr(R.string.capsule_settings_title), tr(R.string.capsule_tile_label))
        else tr(R.string.capsule_hidden_hint, tr(R.string.settings_title), tr(R.string.capsule_settings_title))
}

/** Buttons on the card; each maps to an existing action of the task service (see [CapsuleController]). [runKey] is the ID of the item shown when the button was pressed. */
interface CardActions {
    fun collapse()
    fun stop(runKey: String)
    fun takeOver(runKey: String)
    fun resume(runKey: String)
    fun answer(runKey: String, text: String)
    fun approve(runKey: String, requestKey: Int)
    /** Approve, and do not ask again for the same kind of step within this task; defaults to [approve]. */
    fun approveForTask(runKey: String, requestKey: Int) = approve(runKey, requestKey)
    fun decline(runKey: String, requestKey: Int)
    fun openMika(conversationId: String)
    fun zoom(on: Boolean)
    /** The composer at the bottom was tapped: only now does the overlay switch to accepting the keyboard. */
    fun openInput()
    fun draft(text: String)
    /** Send what is in the composer (who receives it: see [CapsuleCards.input]). */
    fun send()
    /** Idle card: [fresh] true starts a new chat, false continues the most recent conversation. */
    fun freshChat(fresh: Boolean)
    /** The conversation card scrolled to the top: load a few more earlier turns. */
    fun loadEarlier()
    /** Screenshot button left of the composer: the card hides first, captures the user's current screen and attaches it above the composer. */
    fun captureScreen()
    /** Long press on the screenshot button: freeze the current frame, then select a region. A tap still goes to [captureScreen]; a long press does not also fire a tap. */
    fun captureRegion() {}
    /** The × on the attachment strip: drop this screenshot. */
    fun dropScreen()
    /** "Close page" on the card of the page that was kept running in the background. */
    fun closeKeptPage() {}
    /** "Turn off capsule" at the very bottom of the card: switches the setting off, and the capsule and card go away immediately (tasks keep running and posting notifications as usual). */
    fun hideCapsule() {}
    /** "Teach Mika" on the idle card. */
    fun teach() {}
    /** "Voice chat" on the idle card: opens Mika straight into the call screen. */
    fun voiceChat() {}
    /** Switches between "Steer" and "Queue" in the capsule card. */
    fun setFollowUpMode(mode: FollowUpMode) {}
    /** Power button in the title bar: replaces the card with the "Quit Mika completely" confirmation instead of quitting right away. */
    fun askQuit() {}
    /** "Cancel" in the quit confirmation: go back to the card shown before. */
    fun cancelQuit() {}
    /** "Quit" in the quit confirmation: really quit Mika completely. */
    fun quit() {}
}

/** A captured screen attached above the composer, waiting to be sent: [thumb] is its thumbnail (absent for pages that block screenshots). */
data class PendingScreen(val shot: CapturedScreen, val thumb: ImageBitmap?)

/**
 * Current state of the composer at the bottom of the card: when [open] it is a field you can type in (the overlay accepts the keyboard), otherwise a one-line hint that opens it when tapped;
 * [screen] is the captured screen attached above it (sent with the next message, or on its own).
 */
data class CardInputUi(val open: Boolean = false, val draft: String = "", val screen: PendingScreen? = null,
    /** Who receives this message while a task is running; goes back to steer when the card collapses or after sending. */
    val followUpMode: FollowUpMode = FollowUpMode.Steer) {
    /** Text written or a screen attached: can send. */
    val canSend: Boolean get() = draft.isNotBlank() || screen != null

    /** When the card collapses or the capsule hides: the composer closes, the captured screen is dropped, unsent text is kept to edit on the next expand. */
    fun collapsed(): CardInputUi = CardInputUi(draft = draft)

    /** Spoken text is appended to the unsent text (joined the same way as in the chat screen's composer). */
    fun withSpoken(text: String): CardInputUi = copy(draft = HoldToTalk.join(draft, text))
}

/**
 * The card that opens from the capsule, stateless, showing one item only (which one: see [CapsuleCards.of]).
 * The task card ([CardView.Detail]) has the virtual display small view [preview] on the left (only when that item has a frame), and on the right the steps, what you need to do and the buttons for its state;
 * the conversation card ([CardView.Chat]) shows that conversation's back-and-forth [thread] (null while still loading, the middle stays empty meanwhile).
 * The conversation card has a fixed [height] (the visible card, without the shadow edge; when not given, [CardDocking.SHARE] of the screen height) and does not follow its content; the task card
 * is as tall as its content, at most [height], with no empty space below. The middle part of the task card takes the taller of the small view (by the frame's aspect ratio) and the text on the right. Steps while working are at most as tall as
 * the small view (before a frame exists, computed from the main screen's aspect ratio, so the card does not jump when the frame arrives); more steps never make the card taller: the newest step is at the bottom, older ones scroll up; other content that does not fit scrolls inside,
 * and the buttons you need to tap and the composer stay fixed at the bottom. When the height changes (another card, changed content) it jumps to place: the overlay window follows the content size and changes once, not per frame; the top edge does not move (see [CardDocking]).
 * The expand and collapse animation is wrapped outside ([OverlayMotion]).
 * [onHandle] reports the title bar's position in the window (pixels): dragging it moves the card.
 * When [zoomed] the whole card is replaced by the enlarged frame; a tap goes back. [elapsed] turns the start time into elapsed time (updated every second).
 */
@Composable
fun CapsuleCard(
    card: CardView,
    preview: Bitmap?,
    zoomed: Boolean,
    actions: CardActions,
    elapsed: @Composable (Long?) -> String?,
    modifier: Modifier = Modifier,
    input: CardInputUi = CardInputUi(),
    thread: ChatThread? = null,
    height: Dp = Dp.Unspecified,
    onHandle: (Rect) -> Unit = {},
    /** Number of items explicitly queued in this conversation that have not started; the card shows one line, tapping it opens the chat screen to manage them. */
    queuedCount: Int = 0,
    onQueued: (() -> Unit)? = null,
) {
    val field = CapsuleCards.input(card)
    // While the task is still in progress (working, Mika asking you, waiting for a condition), stop sits right of the composer as in the chat screen, without a separate button
    val stopKey = CapsuleCards.stopKey(card)
    val h = if (height == Dp.Unspecified) (LocalConfiguration.current.screenHeightDp * CardDocking.SHARE).dp else height
    val report by rememberUpdatedState(onHandle)
    val handle = Modifier.testTag("capsule-header").onGloballyPositioned { c ->
        val b = c.boundsInWindow()
        report(Rect(b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt()))
    }
    val inputRow: @Composable () -> Unit = {
        field?.let { InputRow(it, input, actions, stop = stopKey?.let { k -> { actions.stop(k) } }) }
    }
    Box(modifier.padding(CapsuleShadowRoom)) {
        when {
            zoomed && preview != null -> Zoomed(preview, actions)
            card is CardView.Detail -> Detail(card, preview, actions, elapsed, h, handle, inputRow, queuedCount, onQueued)
            card is CardView.Chat -> ChatCard(card, thread, actions, elapsed, h, handle, inputRow, queuedCount, onQueued)
            card is CardView.Kept -> KeptCard(card, preview, actions, h, handle)
        }
    }
}

/**
 * Animation for things appearing in and collapsing out of the overlay (the card expanding and collapsing, the ball returning to the edge after collapse): the overlay window is at its final size and position at once, and the content grows out of [origin] only through the layer's
 * scale and alpha (the direction is given from the current size, for example the card from the capsule's side); [onOpened] is called when it actually starts to appear;
 * when [open] becomes false it shrinks back that way and fades, then calls [onClosed].
 * Only the layer moves, the layout does not change, so the window is not changed per frame. With animations off it jumps to place, and collapsing calls [onClosed] right away.
 * Neither expand nor collapse waits for frames forever: when the overlay gets no next frame it times out and settles (see [runOverlayOpen], [runOverlayClose]), so the card is not left half open.
 */
@Composable
fun OverlayMotion(
    open: Boolean, origin: (Size) -> TransformOrigin, onClosed: () -> Unit, onOpened: () -> Unit = {},
    /** Jump to place this time without animation: the capsule coming out of the half circle at the edge must follow the finger; waiting for it to fade in and scale up looks like it is stuck. */
    instant: Boolean = false,
    content: @Composable () -> Unit,
) {
    val still = MikaTheme.reduceMotion || instant
    val shown = remember { Animatable(if (still) 1f else 0f) }
    val closed by rememberUpdatedState(onClosed)
    val opened by rememberUpdatedState(onOpened)
    val from by rememberUpdatedState(origin)
    LaunchedEffect(open, still) {
        if (open) {
            if (still) {
                shown.snapTo(1f)
                opened()
            } else {
                var openedCalled = false
                var finished = false
                runOverlayOpen(still) {
                    // The first frame has to lay out and resize the window, so it is the slowest: wait until it is drawn before starting, so it does not eat the first frames of the animation
                    if (shown.value == 0f) repeat(SETTLE_FRAMES) { withFrameNanos { } }
                    openedCalled = true
                    opened()
                    shown.animateTo(1f, tween(CARD_IN_MS, easing = MikaMotion.Decelerate))
                    finished = true
                }
                // When frames stop (the overlay gets no next frame) the code above cannot finish: snap the value into place and make up the callback, so the card is not left at a half-open scale and the window state is not stuck at opening (#323)
                if (!finished) shown.snapTo(1f)
                if (!openedCalled) opened()
            }
        } else {
            runOverlayClose(still) {
                shown.animateTo(0f, tween(CARD_OUT_MS, easing = FastOutLinearInEasing))
                // Let the fully invisible frame be drawn first, then swap content and move the window, so no half-transparent card frame is left
                withFrameNanos { }
            }
            // Even if animation frames stop, an intermediate frame must not stay on screen forever; the finishing callback swaps the content and resets the window state.
            if (!still) shown.snapTo(0f)
            closed()
        }
    }
    Box(
        Modifier.graphicsLayer {
            val v = shown.value
            val scale = CARD_FROM_SCALE + (1f - CARD_FROM_SCALE) * v
            scaleX = scale
            scaleY = scale
            // Alpha moves faster than scale: clearly visible as soon as it appears, and fully faded only at the very end when collapsing
            alpha = (v * 2f).coerceAtMost(1f)
            transformOrigin = from(size)
        },
    ) { content() }
}

/**
 * Wait for the collapse animation and its last frame, but finish even when the overlay gets no further frames. The wait follows the system animation speed;
 * a huge slow-motion scale counts as at most ten times, so the window state never stays at closing indefinitely.
 */
internal suspend fun runOverlayClose(reduceMotion: Boolean, animate: suspend () -> Unit) {
    if (reduceMotion) return
    val scale = currentCoroutineContext()[MotionDurationScale]?.scaleFactor
        ?.takeIf { it.isFinite() && it > 0f }?.coerceAtMost(10f) ?: 1f
    withTimeoutOrNull((CARD_OUT_MS * scale).toLong() + CLOSE_GRACE_MS) { animate() }
}

/**
 * Wait for the expand animation to finish, but settle even when the overlay gets no further frames: same shape as collapse ([runOverlayClose]); after the frames stop and the timeout passes, the caller
 * snaps the value into place and makes up the opened callback. The wait follows the system animation speed; a huge slow-motion scale counts as at most ten times, so it never stays at an intermediate scale for an unbounded time.
 */
internal suspend fun runOverlayOpen(reduceMotion: Boolean, animate: suspend () -> Unit) {
    if (reduceMotion) return
    val scale = currentCoroutineContext()[MotionDurationScale]?.scaleFactor
        ?.takeIf { it.isFinite() && it > 0f }?.coerceAtMost(10f) ?: 1f
    withTimeoutOrNull((CARD_IN_MS * scale).toLong() + OPEN_GRACE_MS) { animate() }
}

private const val CARD_IN_MS = 240
private const val CARD_OUT_MS = 180
private const val CLOSE_GRACE_MS = 500L
private const val OPEN_GRACE_MS = 500L
private const val CARD_FROM_SCALE = 0.6f
private const val SETTLE_FRAMES = 2

/** The card's current scale level: provided by [CapsuleController] from the settings flow (the scaling itself is done by swapping [LocalDensity], see [Density.zoomed]). */
val LocalCapsuleCardScale = staticCompositionLocalOf { CapsuleCardScale.DEFAULT }

/** Card scaling: dp and sp scale by the same factor (which component takes effect is settled by what CapsuleCardScaleDensityTest measures). */
internal fun Density.zoomed(factor: Float): Density = Density(density * factor, fontScale * factor)

@Composable
internal fun cardWidth() = LocalCapsuleCardScale.current.width(LocalConfiguration.current.screenWidthDp)
