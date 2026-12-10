// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.capsule

import android.view.Gravity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.miniapp.MiniAppActivity
import com.wangzan101.mika.miniapp.MiniApps
import com.wangzan101.mika.chat.ui.ChatCopy
import com.wangzan101.mika.settings.RecommendedTask
import com.wangzan101.mika.cap.phone.a11y.OverlayPlacement
import com.wangzan101.mika.capsule.CapsuleController.Companion.BALL_DP
import com.wangzan101.mika.capsule.CapsuleController.Companion.EDGE_MARGIN_DP
import com.wangzan101.mika.capsule.CapsuleController.Companion.NOTE_SENT_MS
import com.wangzan101.mika.ui.theme.animationsOff
import kotlin.math.ceil
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Capsule: opening, closing and placing the window of the arc shortcuts

/**
 * Where the buttons go in the arc's window (pixels): [spots] are the button centers, x is the distance from the window's **outer** side (the edge the capsule is docked to; the right side of the window when docked right),
 * y is the distance from the window's top; [from] is the capsule center (measured the same way), where the open animation grows from. [reach] is the most the window can be wide:
 * labels extend toward the screen and are truncated when they do not fit, never leaving the screen. [cover] is the least the window must be wide and tall (measured the same way): the spot left by the capsule moving aside is inside the window,
 * so another tap on the capsule spot is caught by the arc and collapses it, not leaking to the app below. The window itself is placed by [placement]: the outer edge is fixed, and the window grows inward as wide as the labels measure.
 */
internal data class ArcFrame(
    val side: DockSide,
    val spots: List<ArcSpot>,
    val from: ArcSpot,
    val reach: Int,
    val cover: ArcSpot,
    val placement: OverlayPlacement,
) {
    companion object {
        /**
         * Convert the screen coordinates [screen] from [ArcLayout.spots] into window coordinates: the window's outer side and top leave [pad] (shadow margin) beyond the outermost and topmost button or the capsule area [keep].
         * The capsule center is at ([cx], [cy]), [keep] is where its window was before moving aside (screen coordinates); [half] is the button radius;
         * labels extend at most to the screen x coordinate [inner] (the left line when docked right, the right line when docked left); [screenWidth] is the screen width (when docked right the window is placed by distance from the right edge).
         */
        fun of(
            screen: List<ArcSpot>, side: DockSide, cx: Int, cy: Int, screenWidth: Int, inner: Int, half: Int, pad: Int, keep: IntRect,
        ): ArcFrame? {
            if (screen.isEmpty()) return null
            val top = minOf(screen.minOf { it.y } - half, keep.top) - pad
            val bottom = keep.bottom - top
            return if (side == DockSide.Right) {
                val outer = maxOf(screen.maxOf { it.x } + half, keep.right) + pad
                ArcFrame(
                    side, screen.map { ArcSpot(outer - it.x, it.y - top) }, ArcSpot(outer - cx, cy - top),
                    reach = outer - inner, cover = ArcSpot(outer - keep.left, bottom),
                    placement = OverlayPlacement(Gravity.TOP or Gravity.RIGHT, screenWidth - outer, top),
                )
            } else {
                val outer = minOf(screen.minOf { it.x } - half, keep.left) - pad
                ArcFrame(
                    side, screen.map { ArcSpot(it.x - outer, it.y - top) }, ArcSpot(cx - outer, cy - top),
                    reach = inner - outer, cover = ArcSpot(keep.right - outer, bottom),
                    placement = OverlayPlacement(Gravity.TOP or Gravity.LEFT, outer, top),
                )
            }
        }
    }
}

/**
 * Tap the capsule to open the arc: build the buttons from how the capsule looks at this moment (a status shortcut uses the title of what the capsule is showing now), place the arc's window along the capsule's docked edge and then show it;
 * the capsule moves aside at the same time, and the area it occupied is recorded ([arcFoot]) so the arc window covers it too. If it cannot be placed (not laid out yet, service just disconnected) the card opens as before, so the tap is not lost.
 * If opened again before the collapse animation has finished ([arcClosing]): no rebuild, the buttons grow back from their current size.
 * The arc and the card are never open together: while the card is open the arc does not open (a real touch cannot reach here, and a screen reader reaching here does not count); tapping the capsule while the card is shrinking back collapses the card immediately and then opens the arc.
 */
internal fun CapsuleController.openArc() {
    if (view == null) return
    if (expanded) {
        if (!closing) return
        resetCard()
        refresh()
        if (view == null) return
    }
    if (arcOpen && arcClosing) {
        arcClosing = false
        syncWindowVisibility()
        wake()
        return
    }
    arcFoot = window?.let { IntSize(it.width, it.height) }?.takeIf { it.width > 0 && it.height > 0 }
    if (!layoutArc()) {
        expand()
        return
    }
    arcOpen = true
    arcClosing = false
    wake()
    syncWindowVisibility()
    // Pinned mini apps may have been renamed or deleted: reread once in the background, and if the arc is still open afterwards rebuild it from the new data
    refreshMiniApps()
}

/**
 * Collapse the arc (tap outside, tap empty space, tap the capsule again, pick a shortcut): the capsule comes back right away, the buttons shrink into it, and only when that finishes ([arcClosed]) is the window explicitly hidden and cleared.
 * With [instant] or animations off it collapses at once: used when something urgent comes up (the capsule must show up as urgent right away) and on rotation (the layout from the old position is no longer right). Does nothing when not open.
 */
internal fun CapsuleController.closeArc(instant: Boolean = false) {
    if (!arcOpen) return
    if (instant || animationsOff(context)) {
        arcClosing = true
        arcClosed()
        return
    }
    if (arcClosing) return
    arcClosing = true
    syncWindowVisibility()
    wake()
}

/** The arc's collapse animation finished (or it collapsed instantly): hide the window, clear it, bring the capsule back. Does nothing when not collapsing (reopened halfway). */
internal fun CapsuleController.arcClosed() {
    if (!arcOpen || !arcClosing) return
    arcOpen = false
    arcClosing = false
    arcFoot = null
    syncWindowVisibility()
    wake()
}

/**
 * Rebuild the arc buttons and reposition the window based on the capsule at this moment (on open, and when state changes while open, see [render]): the capsule center is computed from where it is docked (the same scheme [place] uses for a ball),
 * top and bottom by the visible edges of the capsule's placeable range (clear of the status bar, the bottom gesture bar and the keyboard). The area the capsule occupied before moving aside ([arcFoot], one ball's size if not recorded) is also covered by the window.
 * Returns false when it cannot be placed.
 */
internal fun CapsuleController.layoutArc(): Boolean {
    val v = view ?: return false
    val w = arcWindow ?: return false
    val screen = windowOn?.overlays()?.area() ?: return false
    val a = area() ?: return false
    val items = CapsuleLauncher.items(
        v, statusTitle(v), flags.capsuleSlots(), savedTasks(), canTalk = canTalk(), miniApps = miniAppNames, unseen = model.unseen(),
    )
    val room = room()
    val density = context.resources.displayMetrics.density
    val side = dock.side
    // A ball's window including the shadow margin is [BALL_DP] square, with the visible ball in the middle; when it expands into a capsule the icon still hugs the docked edge and the center stays the same
    val ball = dp(BALL_DP) / 2
    val cx = if (side == DockSide.Right) a.right - ball else a.left + ball
    val cy = placedY + ball
    // The capsule window's outer side touches a.right (a.left when docked left), its top at placedY
    val foot = arcFoot ?: IntSize(dp(BALL_DP), dp(BALL_DP))
    val keep = if (side == DockSide.Right) IntRect(a.right - foot.width, placedY, a.right, placedY + foot.height)
        else IntRect(a.left, placedY, a.left + foot.width, placedY + foot.height)
    // Also stay clear of the system gesture area at the bottom: the bottom Hide button must not sit in the swipe-up-to-home strip (tapping it could easily become going home)
    val bottom = minOf(a.bottom - room, screen.height - screen.gestureBottom)
    val spots = ArcLayout.spots(items.size, side, cx, cy, top = a.top + room, bottom = bottom, density = density)
    val margin = dp(EDGE_MARGIN_DP)
    val inner = if (side == DockSide.Right) screen.insetLeft + margin else screen.width - screen.insetRight - margin
    val half = ceil(ArcLayout.BUTTON_DP * density / 2).toInt()
    val frame = ArcFrame.of(spots, side, cx, cy, screen.width, inner, half, room, keep) ?: return false
    arcItems = items
    arcFrame = frame
    w.place(frame.placement)
    return true
}

/** Title of the status shortcut: the goal of what the capsule is showing now (matched by [CapsuleView.Shown.runKey]), squeezed to one line; null when there is no such thing. */
internal fun CapsuleController.statusTitle(v: CapsuleView.Shown): String? {
    val goal = statusRun(v)?.run?.goal ?: return null
    return CapsuleLauncher.oneLineTitle(goal)
}

/** What the status shortcut is about: what the capsule is showing now (matched by [CapsuleView.Shown.runKey]); null when there is none. */
private fun CapsuleController.statusRun(v: CapsuleView.Shown): CardRun? {
    val key = v.runKey ?: return null
    return model.cardRuns().firstOrNull { it.run.key == key }
}

/**
 * Saved tasks (the same set as the chat screen): read once if not read yet, and if the file does not exist yet, initialized with the built-in examples just like the chat screen. So right after the process is started, before Mika has been opened,
 * the saved task placed in the four fixed slots and the saved task list are still available. Once read, returned directly.
 */
internal fun CapsuleController.savedTasks(): List<RecommendedTask> {
    val app = context.applicationContext as MikaApp
    val store = app.recommendedTasks
    store.ensureLoaded(seed = { ChatCopy.recommendationSeeds() }, retired = { ChatCopy.retiredRecommendationSeeds(app) })
    return store.tasks.value
}

/**
 * Which conversation the four fixed slots send to ([CapsuleLauncher.target]): with a task in progress, a new chat, without waiting for a disk read, so it opens right on tap;
 * otherwise first reread the idle card by which conversation the user is in at this moment. If during that disk read the capsule disappeared or something urgent came up ([CapsuleLauncher.keepsLaunch]), the tap no longer counts and this is null.
 */
internal suspend fun CapsuleController.launchTarget(): CardView.Chat? {
    CapsuleLauncher.busyTarget(model.cardRuns())?.let { return it }
    val chat = loadIdle()
    idle = chat
    if (!CapsuleLauncher.keepsLaunch(view?.kind)) return null
    return CapsuleLauncher.target(model.cardRuns(), chat)
}

/**
 * A shortcut in the arc was tapped: collapse the arc first (taps during the collapse animation do not count), then go where that shortcut goes. The four fixed slots send to the conversation [launchTarget] picks:
 * with a task in progress, a new chat is opened, not inserting into or interrupting that task, which is only reached through the status shortcut.
 * Shortcuts that go to the card (status shortcut, Ask about this screen, Type, New chat, Saved tasks, the one to fill in first) collapse instantly without animation: during that 180ms collapse the arc window still sits over the card
 * and would swallow a tap where they overlap; Ask about this screen also needs the arc off screen before the screenshot. For these, the capsule stays aside from the tap until the card appears ([launchCard]).
 * Shortcuts that go elsewhere (Talk, the one sent directly, Voice call, Teach Mika, Open Mika, Hide) play the collapse animation as usual.
 */
internal fun CapsuleController.onArcItem(item: ArcItem) {
    if (!arcOpen || arcClosing) return
    val slot = (item as? ArcItem.Slot)?.slot
    // The saved task placed in the four fixed slots; if it was deleted after the buttons were built, a tap only collapses
    val saved = slot?.takeIf { it.entry == LaunchEntry.Saved }?.let { s -> savedTasks().firstOrNull { it.id == s.taskId } }
    val toCard = when (slot?.entry) {
        null -> item is ArcItem.Status || item is ArcItem.Result
        LaunchEntry.AskScreen, LaunchEntry.Type, LaunchEntry.NewChat, LaunchEntry.Favorites -> true
        LaunchEntry.Saved -> saved != null && CapsuleLauncher.savedAction(saved) == SavedAction.Fill
        LaunchEntry.Talk, LaunchEntry.VoiceCall, LaunchEntry.Teach, LaunchEntry.OpenMika, LaunchEntry.MiniApp -> false
    }
    // Set launching first: the capsule comes back as soon as the arc collapses, and for this tap it must keep staying aside
    if (toCard) launching = true
    closeArc(instant = toCard)
    when (item) {
        // Status shortcut: exactly the card tapping the capsule would open now (progress, result, background page, reminder), opened on the conversation of the thing named on the label:
        // if another task was sent from the arc in between (the card now follows the new chat), it still shows the one on the label
        is ArcItem.Status -> launchCard {
            view?.let(::statusRun)?.run?.conversationId?.let { follow = it }
            expand()?.join()
        }
        // An unseen result: the capsule no longer shows it, so open the card of that task's conversation directly (the answer is already recorded in the conversation)
        is ArcItem.Result -> launchCard { showResult(item.conversationId) }
        ArcItem.Hide -> actions.hideCapsule()
        is ArcItem.Slot -> when (item.slot.entry) {
            // Put a screenshot in the card preview and wait for you to say what to ask (the overlays are hidden before the screenshot as usual)
            LaunchEntry.AskScreen -> launchCard { launchTarget()?.let { previewScreen(into = it) } }
            // One tap starts listening; it sends automatically when you finish speaking
            LaunchEntry.Talk -> scope.launch { launchTarget()?.let { beginTalk(byTouch = false, into = it) } }
            LaunchEntry.Type -> launchCard { launchTarget()?.let(::typeInto) }
            LaunchEntry.NewChat -> launchCard { typeInto(CardView.Chat(null, fresh = true)) }
            LaunchEntry.Favorites -> launchCard { launchTarget()?.let(::showSaved) }
            LaunchEntry.Saved -> saved?.let { task ->
                if (toCard) launchCard { launchTarget()?.let { pickSaved(task, it) } }
                else scope.launch { launchTarget()?.let { pickSaved(task, it) } }
            }
            LaunchEntry.VoiceCall -> actions.voiceChat()
            LaunchEntry.Teach -> openTeach()
            LaunchEntry.OpenMika -> open(null)
            LaunchEntry.MiniApp -> openMiniApp(item.slot.taskId)
        }
    }
}

/**
 * Long press on "Ask about this screen" in the arc: collapse the arc immediately and keep the capsule aside, then use the same region selection as the camera long press.
 * Only on completion is the [launchTarget] card opened with the selection attached, without sending automatically; cancelling opens no card and does not reopen the arc.
 * Set [capturing] first, so [launchCard] does not bring the capsule back before region selection starts.
 */
internal fun CapsuleController.onArcItemLong(item: ArcItem) {
    if (!item.isAskScreen()) return
    startAskScreenRegionCapture()
}

internal fun CapsuleController.startAskScreenRegionCapture() {
    if (!arcOpen || arcClosing || capturing) return
    // Move aside before collapsing the arc: syncing window visibility during the collapse then does not bring the capsule back; then set capturing, so capsule taps do not count during region selection
    launching = true
    closeArc(instant = true)
    capturing = true
    launchCard {
        try {
            val target = launchTarget() ?: return@launchCard
            runRegionCapture(inputUi, into = target)
        } finally {
            // When launchTarget fails or is cancelled midway, do not leave capturing at true, which would make the capsule untappable
            if (capturing) {
                capturing = false
                syncWindowVisibility()
                syncPanelWindow()
            }
        }
    }
}

/**
 * A mini app pinned in the four slots: open its UI (as a separate task, apart from Mika's main UI).
 * If the mini app has been deleted, its UI itself says it is no longer available and closes.
 */
private fun CapsuleController.openMiniApp(id: String?) {
    if (id == null) return
    MiniAppActivity.open(context, id)
}

/**
 * Reread the names of the mini apps pinned in the four slots in the background ([CapsuleController.miniAppNames]); no disk read when the four slots hold no mini app.
 * If what was read differs from before and the arc is still open (not collapsing), rebuild it. If it cannot be read, keep the old names.
 */
internal fun CapsuleController.refreshMiniApps() {
    if (flags.capsuleSlots().none { it.entry == LaunchEntry.MiniApp }) return
    scope.launch {
        val names = withContext(Dispatchers.IO) {
            runCatching { MiniApps.get(context).store.list().associate { it.id to it.name } }.getOrNull()
        } ?: return@launch
        if (names == miniAppNames) return@launch
        miniAppNames = names
        if (arcOpen && !arcClosing) layoutArc()
    }
}

/**
 * Shortcuts that go to the card: from the tap until the card appears (cardOut in [CardOverlay]), the capsule stays aside ([launching], see [capsuleWindowVisibility]),
 * instead of coming back with its appear animation only to be pushed off by the card; taps on the capsule do not count meanwhile ([tapCapsule]). If [block] finishes (waiting for any disk read) without the card opening
 * (the tap was dropped, nowhere to open), the capsule comes back right away. When another shortcut is tapped, the previous one is abandoned.
 */
private fun CapsuleController.launchCard(block: suspend () -> Unit) {
    launchJob?.cancel()
    launching = true
    syncWindowVisibility()
    val job = scope.launch(start = CoroutineStart.LAZY) {
        try {
            block()
        } finally {
            // One replaced by a later one leaves launching alone; the later one wraps up
            if (launchJob === coroutineContext[Job]) {
                launchJob = null
                if (!expanded) endLaunch()
            }
        }
    }
    launchJob = job
    job.start()
}

/** This go-to-card tap is over (the card appeared, the tap was dropped, or the card collapsed): the capsule shows as usual. */
internal fun CapsuleController.endLaunch() {
    if (!launching) return
    launching = false
    syncWindowVisibility()
}

/** "Type" and "New chat": open the chat card for [chat] (never the background page card), and the composer gets focus right away. */
internal fun CapsuleController.typeInto(chat: CardView.Chat) {
    if (view == null) return
    pinned = chat
    open()
    refresh()
    // Something urgent came up and the card switched to it (no composer): do not grab the keyboard from the app below
    if (card?.let(CapsuleCards::input) != null) openInput()
}

/** An unseen result in the arc: open the card of conversation [conversationId] to see the reply it gave when done; while open it counts as seen (see [render]). */
internal fun CapsuleController.showResult(conversationId: String) {
    if (view == null) return
    pinned = CardView.Chat(conversationId)
    open()
    refresh()
}

/** "Saved tasks": open the card with a small list of saved tasks ([SavedCard]); tapping a row sends it to [chat] or fills it in first in the [chat] card. */
internal fun CapsuleController.showSaved(chat: CardView.Chat) {
    if (view == null) return
    savedTasks()
    pinned = chat
    savedList = true
    open()
    refresh()
}

/**
 * A saved task was tapped (a row in the list, or the one placed in the four fixed slots): with nothing to fill in, send it to [chat] directly, flash "Sent: …" on the capsule, and collapse the list if open;
 * with fields to fill in, the card switches to [FillCard]: one input field per field, the first gets focus and the keyboard comes up, and it can only be sent once every field is filled ([sendFill]).
 * While Mika is paused or being taught, it is not sent and a short notice is shown.
 */
internal fun CapsuleController.pickSaved(task: RecommendedTask, chat: CardView.Chat) {
    if (view == null) return
    when (CapsuleLauncher.savedAction(task)) {
        SavedAction.Send -> sendSaved(chat, task.prompt, task.title)
        SavedAction.Fill -> {
            savedList = false
            pinned = chat
            savedFill = SavedFill(task)
            open()
            refresh()
            // Only when the card window can take focus can text be typed into the field (as when the card composer is open); if something urgent came up and the fill form moved aside, do not grab the keyboard from the app below
            if (expanded && savedFill != null) openInput()
        }
    }
}

/** The send key of [FillCard]: sends only when every field is filled ([SavedFill.text] not null), sending the filled-in prompt. */
internal fun CapsuleController.sendFill() {
    val fill = savedFill ?: return
    val chat = pinned ?: return
    val text = fill.text ?: return
    sendSaved(chat, text, fill.task.title)
}

/** Send a saved task ([text] is the prompt to send) to [chat] as a new item; collapse the card if open, and it is still the list or the fill form when collapsing, not switched to the item just sent. */
private fun CapsuleController.sendSaved(chat: CardView.Chat, text: String, title: String) {
    if (sendBlocked()) return
    collapse()
    submit(chat, CardInputKind.Start, text, chat.target)
    showNote(CapsuleVoice.sent(CardInputKind.Start, title), CapsuleKind.Done, opensMika = false, NOTE_SENT_MS)
    refresh()
}
