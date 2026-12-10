// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.capsule

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.voice.ui.VoiceCopy
import com.wangzan101.mika.voice.HoldToTalk
import com.wangzan101.mika.voice.SpeechChoice
import com.wangzan101.mika.voice.SpeechFailure
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.wangzan101.mika.capsule.CapsuleController.Companion.NOTE_SENT_MS
import com.wangzan101.mika.capsule.CapsuleController.Companion.NOTE_SHORT_MS
import com.wangzan101.mika.capsule.CapsuleController.Companion.NOTE_LONG_MS

// Capsule: hold to talk, talk results, and the hint strip
/** Whether talking on the capsule is possible right now: there is a panel window, it is not the "Your turn" bar, and voice input is not set to off. */
internal fun CapsuleController.canTalk(): Boolean = panelWindow != null && !isBar() && !edgeHidden &&
    (context.applicationContext as MikaApp).speech.choice.value != SpeechChoice.Off

/** The arc's "Talk" is listening: no finger is holding, and the panel has a tappable "Cancel" ([cancelTalk]). */
internal fun CapsuleController.talkCancellable(): Boolean = talk.active && !talk.byTouch && !talk.released && talkInto != null

/** "Cancel" was tapped on the arc's "Talk" panel: drop this segment, do not send, and do not expand the card (the same as dragging to cancel and releasing with hold to talk). */
internal fun CapsuleController.cancelTalk() {
    if (!talkCancellable()) return
    talk.finish(CapsuleVoice.Drop.Cancel)
    talkIdle?.cancel()
    talkIdle = null
    talkInto = null
}

/** The screen reader's "Talk": start if not talking (there is no finger, so it can only send), send if talking. */
internal fun CapsuleController.toggleTalk() {
    if (talk.active && !talk.byTouch && !talk.released) talk.finish(CapsuleVoice.Drop.Send)
    else beginTalk(byTouch = false)
}

/**
 * Start talking. The target is the card [expand] would expand (on the idle icon, the most recent conversation is read first, and the line at the top of the panel changes once it is read);
 * when the arc's "Talk" passes [into], it is that chat card (a new conversation while a task is in progress), recorded in [talkInto] and sent to when done.
 * Without the record-audio permission (the capsule cannot show a permission dialog) or when voice input is unavailable, it does not record; the capsule shows a sentence, and tapping it opens Mika.
 */
internal fun CapsuleController.beginTalk(byTouch: Boolean, into: CardView.Chat? = null) {
    val v = view ?: return
    // While still converting after release, it can be pressed again: talk.begin drops the previous segment
    if (capturing || (talk.active && !talk.released) || !canTalk()) return
    wake()
    clearNote()
    val loading = if (into == null && (v.kind == CapsuleKind.Idle || v.kind == CapsuleKind.Notice)) scope.async { loadIdle() } else null
    when (val b = talk.begin(CapsuleVoice.title(into ?: CapsuleCards.of(model.cardRuns(), follow, idle)), byTouch)) {
        CapsuleTalk.Begin.Started -> {
            // Recorded fresh for each segment: hold to talk and the screen reader's "Talk" carry no [into], so they do not inherit the target of a previous arc "Talk"
            talkInto = into
            talkIdle?.cancel()
            talkIdle = loading
            loading?.let {
                scope.launch {
                    val chat = it.await()
                    if (talk.active && talkIdle === it) talk.title = CapsuleVoice.title(CapsuleCards.of(model.cardRuns(), follow, chat))
                }
            }
        }
        CapsuleTalk.Begin.NoPermission -> {
            loading?.cancel()
            showNote(tr(R.string.capsule_voice_need_mic), CapsuleKind.Failed, opensMika = true, NOTE_LONG_MS)
        }
        is CapsuleTalk.Begin.Unavailable -> {
            loading?.cancel()
            showNote(tr(R.string.capsule_voice_not_ready), CapsuleKind.Failed, opensMika = true, NOTE_LONG_MS)
        }
    }
}

/** Done talking: send or open the card according to where it was released; when not heard clearly or on error, the capsule shows a sentence (same wording as the input bar). */
internal fun CapsuleController.spoken(drop: CapsuleVoice.Drop, state: HoldToTalk.State) {
    val idleJob = talkIdle
    talkIdle = null
    val into = talkInto
    talkInto = null
    when (state) {
        is HoldToTalk.State.Done -> scope.launch {
            idleJob?.let { idle = it.await() }
            if (drop == CapsuleVoice.Drop.Edit) editSpoken(state.text, into) else sendSpoken(state.text, into)
        }
        is HoldToTalk.State.Problem -> {
            idleJob?.cancel()
            when (val why = state.why) {
                null -> showNote(VoiceCopy.NO_MATCH, CapsuleKind.Failed, opensMika = false, NOTE_SHORT_MS)
                SpeechFailure.NoPermission -> showNote(tr(R.string.capsule_voice_need_mic), CapsuleKind.Failed, opensMika = true, NOTE_LONG_MS)
                // The recognition service is the one lacking permission: the capsule cannot explain it, so take it to Mika (holding to talk there shows an explanation and a button to its settings page)
                is SpeechFailure.ServiceNoPermission ->
                    showNote(tr(R.string.capsule_voice_service_need_mic), CapsuleKind.Failed, opensMika = true, NOTE_LONG_MS)
                is SpeechFailure.Unavailable -> showNote(tr(R.string.capsule_voice_not_ready), CapsuleKind.Failed, opensMika = true, NOTE_LONG_MS)
                else -> showNote(VoiceCopy.failure(why), CapsuleKind.Failed, opensMika = false, NOTE_LONG_MS)
            }
        }
        else -> idleJob?.cancel()
    }
}

/**
 * Release sends directly: to the conversation in the card [expand] would expand (same targeting as sending the screen), and the capsule flashes "Told the task / Answered / Sent: …".
 * When that card has no composer (needs you to take over or approve) it does not send; it expands the card and puts the text in the composer first. When [into] is given (the arc's "Talk") it sends there without picking.
 */
internal fun CapsuleController.sendSpoken(text: String, into: CardView.Chat? = null) {
    val target = into ?: CapsuleCards.of(model.cardRuns(), follow, idle)
    val kind = target?.let(CapsuleCards::input)?.kind
    if (target == null || kind == null) {
        open()
        inputUi = inputUi.withSpoken(text)
        refresh()
        return
    }
    submit(target, kind, text, CapsuleCards.conversationOf(target), inputUi.followUpMode)
    showNote(CapsuleVoice.sent(kind, text), CapsuleKind.Done, opensMika = false, NOTE_SENT_MS)
    refresh()
}

/** Released on "Edit": expand the card (the one given by [into] if set), with the text in the composer and the keyboard up, for the user to edit and send. */
internal fun CapsuleController.editSpoken(text: String, into: CardView.Chat? = null) {
    if (into != null) pinned = into
    open()
    inputUi = inputUi.withSpoken(text)
    refresh()
    if (card?.let(CapsuleCards::input) != null) openInput()
}

internal fun CapsuleController.showNote(text: String, kind: CapsuleKind, opensMika: Boolean, ms: Long) {
    note = CapsuleNote(text, kind, opensMika, ++noteCount)
    wake()
    noteJob?.cancel()
    noteJob = scope.launch {
        delay(ms)
        note = null
        fade()
    }
}

internal fun CapsuleController.clearNote() {
    noteJob?.cancel()
    note = null
}
