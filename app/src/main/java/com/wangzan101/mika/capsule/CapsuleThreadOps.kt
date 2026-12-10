// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.capsule

import android.view.Choreographer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.wangzan101.mika.chat.ConversationStore
import kotlinx.coroutines.withContext
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.task.ConfirmationNotifier
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.task.TaskService.Companion.isActive
import com.wangzan101.mika.chat.ui.ScreenCopy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import com.wangzan101.mika.capsule.CapsuleController.Companion.IME_SHRINK_JUMP_DP

// Capsule: loading the idle conversation, paging through history, and timed fading
/** The idle icon was tapped: first read which conversation the user is in right now ([loadIdle]), then expand (the thread is read by [updateThread]). */
internal fun CapsuleController.openIdle(): Job =
    scope.launch {
        idle = loadIdle()
        open()
        refresh()
    }

/**
 * The conversation the idle card continues: the one the user is in within the app; with no record, the most recent one (see [CapsuleIdle]); with none at all, a new conversation.
 * Do not guess from conversation file times: a newly opened conversation has no file yet, so the guess would be the previous one.
 */
internal suspend fun CapsuleController.loadIdle(): CardView.Chat = withContext(Dispatchers.IO) {
    runCatching {
        val store = ConversationStore.shared(context)
        val recent = store.list().firstOrNull()?.let { CardView.Chat(it.id, title = it.title?.let(ScreenCopy::plain)) }
        CapsuleIdle.chat(store.currentChat(), recent) { id ->
            // Same as the sidebar: the name the user gave it or its first message
            (store.title(id) ?: store.turns(id).firstOrNull()?.userText)?.let(ScreenCopy::plain)
        }
    }.getOrElse { CardView.Chat(null) }
}

/**
 * The thread the chat card needs: on switching conversation, read from scratch (the latest [CapsuleThreads.PAGE] turns first); when a task in this conversation appears, ends or is removed, reread the recorded turns
 * (a turn is only recorded into the conversation after the task ends); otherwise only rearrange by the current tasks (the answer text grows as it is written). Cleared when it is not a chat card.
 */
internal fun CapsuleController.updateThread(chat: CardView.Chat?, runs: List<CapsuleRun>) {
    val id = chat?.target
    if (id == null) {
        threadJob?.cancel()
        threadOf = null
        past = null
        threadMark = null
        shownTurns = CapsuleThreads.PAGE
        // New conversation of the idle card: the thread is empty
        thread = if (chat != null) ChatThread(emptyList()) else null
        return
    }
    val mark = runs.filter { it.conversationId == id }.map { it.key to it.state.isActive() }
    if (id != threadOf) {
        threadOf = id
        past = null
        shownTurns = CapsuleThreads.PAGE
        thread = null
    }
    if (mark != threadMark) {
        threadMark = mark
        loadPast(id)
    }
    rebuildThread()
}

/** Arrange the thread from the recorded turns and the card's current tasks; empty for now while the recorded ones have not been read. */
internal fun CapsuleController.rebuildThread() {
    val id = threadOf ?: return
    val p = past ?: return
    val live = CapsuleThreads.liveTail(model.cardRuns(), id, p.mapNotNull { it.turn.runId }.toSet())
    val built = CapsuleThreads.build(p, shownTurns, live, tasks.summarizing.value) { CapsuleThreads.places(it.run.exchange?.activities.orEmpty(), ::appLabel) }
    thread = pastTitle?.let { built.copy(title = it) } ?: built
}

/** Read the recorded turns of conversation [id] in the background, along with the apps and sites operated by the turns to be arranged (read from run records, cached once read), and rearrange once read. */
internal fun CapsuleController.loadPast(id: String) {
    threadJob?.cancel()
    val known = HashMap(placesOf)
    val n = shownTurns
    threadJob = scope.launch {
        val (turns, found) = withContext(Dispatchers.IO) {
            val turns = runCatching { ConversationStore.shared(context).turns(id) }.getOrDefault(emptyList())
            turns to turns.takeLast(n).mapNotNull { it.runId }.filter { it !in known }.associateWith(::placesIn)
        }
        val title = withContext(Dispatchers.IO) { ConversationStore.shared(context).title(id) }
        placesOf += found
        if (threadOf != id) return@launch
        pastTitle = title
        past = turns.map { PastTurn(it, it.runId?.let(placesOf::get).orEmpty()) }
        rebuildThread()
    }
}

/** Apps and sites that run operated; empty when the record has been cleared or cannot be read (treated as plain chat). Call on a background thread. */
internal fun CapsuleController.placesIn(runId: String): List<String> = runCatching {
    CapsuleThreads.places(runStore.events(runId).filterIsInstance<RunEvent.Activity>()) { ConfirmationNotifier.appLabel(context, it) }
}.getOrDefault(emptyList())

/** Scrolled to the top: arrange [CapsuleThreads.PAGE] more turns before (first reading which apps they operated). */
internal fun CapsuleController.loadEarlier() {
    val id = threadOf ?: return
    val p = past ?: return
    if (p.size <= shownTurns) return
    shownTurns += CapsuleThreads.PAGE
    loadPast(id)
}

/** Follow the IME on the user's screen: re-place when it pops up, closes or grows. The card is placed only by the tallest it got this round, so it does not keep changing with the candidate row while typing (see [cardImeTop]). */
internal fun CapsuleController.watchIme(service: ScreenAccessibility) {
    imeJob?.cancel()
    imeJob = scope.launch {
        service.overlays().imeTop().collect {
            imeTop = it
            cardImeTop = CapsuleDocking.tallestImeTop(cardImeTop, it, dp(IME_SHRINK_JUMP_DP))
            place()
        }
    }
}

/** Recompute at the time the model said (sentence change, shrinking after finishing, disappearing). */
internal fun CapsuleController.schedule(at: Long?) {
    tick?.cancel()
    tick = at?.let { t ->
        scope.launch {
            delay((t - System.currentTimeMillis()).coerceAtLeast(0L))
            ticks.value++
        }
    }
}

/** Touched: restore at once and restart the timer from now. */
internal fun CapsuleController.wake() {
    lastActive = System.currentTimeMillis()
    fade()
}

internal fun CapsuleController.fade() {
    fadeJob?.cancel()
    val v = view ?: return
    val idleFor = if (lastActive == 0L) CapsuleFade.IDLE_MS else (System.currentTimeMillis() - lastActive).coerceAtLeast(0L)
    val wantHidden = CapsuleEdge.hidden(last?.hideAtEdge == true, v.kind, v.pill, v.needCount,
        expanded || arcOpen || capturing, dragging, talk.active, note != null, idleFor)
    // Tucking: first let the ball play the tuck animation once (open=false of [OverlayMotion]); after it finishes, [finishTuck] moves the window and the half circle appears on the next frame;
    // if it wakes up during tucking (tapped, dragged, a new item arrives) the animation is played back
    if (tucking && !wantHidden) tucking = false
    if (tuckPending && !wantHidden) {
        // Woke up on the very frame before switching to the half circle: move the window back to the docked position and do not switch to the half circle
        tuckJob?.cancel()
        tuckPending = false
        place()
    }
    val before = edgeHidden
    if (!wantHidden && edgeHidden) edgeHidden = false
    if (wantHidden && !edgeHidden && !tucking && !tuckPending) tucking = true
    alpha = if (expanded || dragging) 1f else CapsuleFade.alpha(v.kind, v.needCount, v.pill, idleFor, last?.opacity?.alpha ?: CapsuleIdleOpacity.DEFAULT.alpha)
    if (before != edgeHidden) {
        applyDrag()
        place()
    }
    if (!expanded && idleFor < CapsuleFade.IDLE_MS) fadeJob = scope.launch {
        delay(CapsuleFade.IDLE_MS - idleFor)
        fade()
    }
}

/**
 * Tuck animation finished: the ball has faded out of sight. First move the window off screen (nothing is drawn this frame),
 * and only on the **next frame** switch to the half circle ([commitTuck]): the half circle appears right at the real edge and does not flash at the docked position first.
 * The window size stays the same (the half circle and the ball share one window, see [CapsuleEdge.tuckedOffset]).
 */
internal fun CapsuleController.finishTuck() {
    if (!tucking) return
    tucking = false
    tuckPending = true
    place()
    tuckJob?.cancel()
    // Switch even when the overlay never gets a next frame: it must not stay stuck at "the ball has faded out but the half circle has not appeared"
    tuckJob = scope.launch {
        delay(CapsuleController.TUCK_COMMIT_MS)
        commitTuck()
    }
    Choreographer.getInstance().postFrameCallback { commitTuck() }
}

/** The frame after [finishTuck]: the window is already off screen, switch to the edge half circle. */
internal fun CapsuleController.commitTuck() {
    if (!tuckPending) return
    tuckJob?.cancel()
    if (dragging || view == null) {
        tuckPending = false
        place()
        return
    }
    tuckPending = false
    edgeHidden = true
    applyDrag()
    place()
}

/** Collect screen images only for the expanded item; stop when switching to another or collapsing. */
internal fun CapsuleController.watchPreview(key: String?) {
    if (key == previewKey) return
    previewKey = key
    previewJob?.cancel()
    previewJob = null
    preview = null
    zoomed = false
    val run = key?.let(::runFor) ?: return
    previewJob = scope.launch {
        launch { run.frames.collect { if (it == null) preview = null } }
        run.frames.filterNotNull().previewFrames(same = ::sameFrame).flowOn(Dispatchers.Default).collect {
            preview = it.takeIf { run.frames.value != null }
        }
    }
}

/** Card for the page left running in the background: collect the screen image that page shows (same throttling as the task card's small view). */
internal fun CapsuleController.watchKept(id: Long) {
    val key = "kept:$id"
    if (key == previewKey) return
    previewKey = key
    previewJob?.cancel()
    preview = null
    zoomed = false
    previewJob = scope.launch {
        keeper.frames().filterNotNull().previewFrames(same = ::sameFrame).flowOn(Dispatchers.Default).collect { preview = it }
    }
}
