// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.capsule

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.chat.UserScreenSend
import java.util.UUID
import kotlinx.coroutines.withContext
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.cap.phone.a11y.MainScreenCapture
import com.wangzan101.mika.cap.phone.a11y.awaitOverlaysGone
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.task.ConfirmationNotifier
import com.wangzan101.mika.core.screen.user.CapturedScreen
import com.wangzan101.mika.core.screen.user.UserScreenMessage
import com.wangzan101.mika.task.TaskService
import com.wangzan101.mika.chat.ui.FollowUpMode
import com.wangzan101.mika.chat.ui.ScreenCopy
import com.wangzan101.mika.chat.ui.screenThumbnail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import com.wangzan101.mika.capsule.CapsuleController.Companion.IME_GONE_MS
import com.wangzan101.mika.capsule.CapsuleController.Companion.IME_POLL_MS

// Capsule: composer, sending and screenshot attachments
/** The composer was tapped: only now does the overlay accept the keyboard, and the IME pops up for it. */
internal fun CapsuleController.openInput() {
    if (inputUi.open) return
    cardWindow?.setFocusable(true)
    inputUi = inputUi.copy(open = true)
}

/** Close the composer and give focus back to the app below right away. */
internal fun CapsuleController.closeInput() {
    if (!inputUi.open) return
    inputUi = inputUi.copy(open = false)
    cardWindow?.setFocusable(false)
}

/** Back key: first close the composer, then close the zoomed screen image, finally collapse the card. While filling in a saved task's blanks ([FillCard]) it collapses the card directly, the same as tapping outside. */
internal fun CapsuleController.back() {
    when {
        savedFill != null && expanded -> collapse()
        inputUi.open -> closeInput()
        zoomed -> zoom(false)
        expanded -> collapse()
    }
}

/** Zoom the screen image in or out; while zoomed the card cannot be dragged (there is no title bar). */
internal fun CapsuleController.zoom(on: Boolean) {
    zoomed = on
    applyDrag()
}

/**
 * Send the text in the composer, the same path as sending in the chat screen (both are recorded in that conversation): while running or waiting on a condition it steers the task,
 * when Mika asks you it is the answer, after the task is done it continues in the same conversation, and when idle it continues the most recent conversation or starts a new one; after the last two, the card follows that conversation's task to show the answer.
 */
internal fun CapsuleController.send() {
    // Mika is paused: the text in the composer is kept as is, not cleared and not sent, so it can still be sent after resuming
    if (sendBlocked()) return
    val text = inputUi.draft.trim()
    val shot = inputUi.screen?.shot
    val c = card ?: return
    val kind = CapsuleCards.input(c)?.kind ?: return
    if (text.isEmpty() && shot == null) return
    val mode = inputUi.followUpMode
    inputUi = CardInputUi()
    cardWindow?.setFocusable(false)
    if (shot != null) deliver(c, kind, shot, text, mode) else submit(c, kind, text, CapsuleCards.conversationOf(c), mode)
    refresh()
}

/** Do not send while Mika is paused or while teaching Mika: show a short hint and return true. */
internal fun CapsuleController.sendBlocked(): Boolean {
    val app = context.applicationContext as? com.wangzan101.mika.MikaApp
    if (com.wangzan101.mika.settings.MikaPause.get(context).paused()) {
        android.widget.Toast.makeText(context, com.wangzan101.mika.i18n.tr(com.wangzan101.mika.R.string.pause_blocked_task), android.widget.Toast.LENGTH_LONG).show()
        return true
    }
    if (app != null && app.teachReady && app.teach.blocksTasks()) {
        android.widget.Toast.makeText(context, com.wangzan101.mika.i18n.tr(com.wangzan101.mika.R.string.teach_blocked_task), android.widget.Toast.LENGTH_LONG).show()
        return true
    }
    return false
}

/** Send [text] to whoever the composer currently hands to ([kind]); when starting to talk, it goes into [conversationId] (a new one is opened when null). */
internal fun CapsuleController.submit(c: CardView, kind: CardInputKind, text: String, conversationId: String?, mode: FollowUpMode = FollowUpMode.Steer) {
    val run = when (c) {
        is CardView.Detail -> c.run.run
        is CardView.Chat -> c.run?.run
        is CardView.Kept -> null
    }
    when (kind) {
        CardInputKind.Steer -> run?.let {
            if (mode == FollowUpMode.Queue) {
                TaskService.enqueueFollowUp(context, it.conversationId, UUID.randomUUID().toString(), text)
            } else {
                TaskService.start(context, text, it.conversationId, messageId = UUID.randomUUID().toString())
            }
        }
        CardInputKind.Answer -> run?.let { TaskService.answer(context, text, it.key) }
        CardInputKind.Continue -> run?.let { startIn(it.conversationId, text) }
        CardInputKind.Start -> {
            startIn(conversationId ?: ConversationStore.shared(context).newConversation(), text)
            // The card pinned by the arc shortcut is used up: the card follows [follow] to show the answer
            pinned = null
        }
    }
}

/**
 * Send the captured screen together with the note [words]: first save it into the conversation this message goes to (a new conversation gets its ID at this point),
 * then write it as a message with a screen ([UserScreenMessage]) and send as usual; if it cannot be saved, nothing is sent.
 */
internal fun CapsuleController.deliver(c: CardView, kind: CardInputKind, shot: CapturedScreen, words: String, mode: FollowUpMode = FollowUpMode.Steer) =
    UserScreenSend.send(
        context, scope, shot, words,
        conversationId = { CapsuleCards.conversationOf(c) ?: ConversationStore.shared(context).newConversation() },
        onExpired = { inputUi = inputUi.copy(screen = null) },
    ) { text, conversationId ->
        submit(c, kind, text, conversationId, mode)
        refresh()
    }

/**
 * The screen reader's "Send your current screen to Mika" action: open the card that [expand] would open and attach the current screen to the preview of the existing composer.
 * This only captures the screen and fills [PendingScreen]; it does not save into the conversation or submit. Only after the user checks the preview and presses the existing send key does [send] call [deliver].
 * When that card has no composer (needs you to take over or approve) there is nowhere to preview, so it only expands, the same as [expand].
 * The arc's "Ask about this screen" passes [into]: that chat card (a new conversation while a task is in progress, see [launchTarget]), instead of picking by [CapsuleCards.of].
 */
internal fun CapsuleController.previewScreen(into: CardView.Chat? = null) {
    val v = view ?: return
    if (capturing) return
    scope.launch {
        if (into == null && (v.kind == CapsuleKind.Idle || v.kind == CapsuleKind.Notice)) idle = loadIdle()
        val target = into ?: CapsuleCards.of(model.cardRuns(), follow, idle)
        val kind = target?.let(CapsuleCards::input)?.kind
        if (target == null || kind == null) {
            expand()
            return@launch
        }
        if (into != null) pinned = into else CapsuleCards.conversationOf(target)?.let { follow = it }
        open()
        refresh()
        val shot = captureScreen() ?: return@launch
        val thumb = withContext(Dispatchers.Default) { shot.jpeg?.let(::screenThumbnail) }
        if (expanded) inputUi = inputUi.copy(screen = PendingScreen(shot, thumb))
    }
}

/** Screenshot button in the card: capture and attach it above the composer; adding a sentence is optional. */
internal fun CapsuleController.captureForCard() {
    if (capturing) return
    scope.launch {
        val shot = captureScreen() ?: return@launch
        val thumb = withContext(Dispatchers.Default) { shot.jpeg?.let(::screenThumbnail) }
        if (expanded) inputUi = inputUi.copy(screen = PendingScreen(shot, thumb))
    }
}

/**
 * Hide all of Mika's own overlays, then capture the main screen. A normal screenshot puts the overlays back right after capturing;
 * region capture needs this frame for selecting, so with [keepHidden] the returned [FreshShot.conceal] is responsible for restoring them.
 * Null when Mika itself is in the foreground, permission is missing, or the capture fails; the overlays are already restored then.
 */
internal suspend fun CapsuleController.takeFreshShot(keepHidden: Boolean): FreshShot? {
    val service = windowOn ?: return null
    if (window == null || cardWindow == null) return null
    if (inputUi.open) {
        closeInput()
        withTimeoutOrNull(IME_GONE_MS) { while (imeTop != null) delay(IME_POLL_MS) }
    }
    val store = (context.applicationContext as MikaApp).appAccess
    val sources = MainScreenCapture.sourcePackages(service) ?: return null
    if (context.packageName in sources || !store.current().available) return null
    for (pkg in sources) {
        if (!store.current().canShare(pkg) && !com.wangzan101.mika.cap.phone.a11y.requestScreenShare(service, store, pkg, appLabel(pkg))) return null
    }
    val conceal = service.overlays().conceal()
    var keep = false
    try {
        // The arc may still be on screen right after it collapses; after conceal hides the windows still shown, wait until they are really gone before capturing
        awaitOverlaysGone(listOf(arcWindow, window, cardWindow, panelWindow))
        service.overlays().awaitFrames()
        if (MainScreenCapture.sourcePackages(service) != sources || sources.any { !store.current().canShare(it) }) return null
        val (shot, read) = MainScreenCapture.shoot(service)
        if (MainScreenCapture.sourcePackages(service) != sources || sources.any { !store.current().canShare(it) }) {
            (shot as? ScreenAccessibility.MainShot.Ok)?.bitmap?.recycle()
            return null
        }
        val result = FreshShot(sources, service.overlays().area(), shot, read, if (keepHidden) conceal else null)
        keep = keepHidden
        return result
    } finally {
        if (!keep) conceal.restore()
    }
}

/**
 * Capture the user's current screen: if the composer is open, close it first (wait for the IME to go down); hide the overlays and capture only once they are really off the screen, come back right after, and flash once on the ball;
 * then tidy up the on-screen text in the background. Null when Mika itself is in the foreground or the capture fails.
 */
internal suspend fun CapsuleController.captureScreen(): CapturedScreen? {
    val service = windowOn ?: return null
    capturing = true
    try {
        val fresh = takeFreshShot(keepHidden = false) ?: return null
        flash++
        wake()
        val area = fresh.area
        val r = MainScreenCapture.build(service, fresh.shot, fresh.read, area.insetTop, area.insetBottom) { ConfirmationNotifier.appLabel(context, it) }
        val store = (context.applicationContext as MikaApp).appAccess
        if (fresh.sources.any { !store.current().canShare(it) } || MainScreenCapture.sourcePackages(service) != fresh.sources) return null
        val captured = (r as? MainScreenCapture.Result.Captured)?.shot ?: return null
        return CapturedScreen(captured.jpeg, captured.screen, fresh.sources)
    } finally {
        capturing = false
        syncWindowVisibility()
        syncPanelWindow()
    }
}

/** One silent screenshot. When [conceal] is non-null the overlays are still hidden and must be restored after use. */
internal class FreshShot(
    val sources: Set<String>,
    val area: com.wangzan101.mika.cap.phone.a11y.OverlayArea,
    val shot: ScreenAccessibility.MainShot,
    val read: com.wangzan101.mika.cap.phone.a11y.ScreenRead?,
    val conceal: com.wangzan101.mika.cap.phone.a11y.OverlayConceal?,
)

/**
 * Start saying [text] in conversation [conversationId]; when another task is running it is queued, not lost. The card keeps following this conversation;
 * the idle card also switches to continuing this conversation (a newly opened conversation's title is this message), and it is recorded as the current conversation, so it is still the one when the idle card is reread on the next expand.
 */
internal fun CapsuleController.startIn(conversationId: String, text: String) {
    TaskService.start(context, text, conversationId)
    follow = conversationId
    CapsuleIdle.started(ConversationStore.shared(context), conversationId)
    idle = idle?.let { CardView.Chat(conversationId, title = if (it.target == conversationId) it.title else ScreenCopy.plain(text)) }
}
