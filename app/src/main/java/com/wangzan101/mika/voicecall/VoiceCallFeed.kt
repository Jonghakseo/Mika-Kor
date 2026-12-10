// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voicecall

import com.wangzan101.mika.core.frontdesk.DeskTaskPhase
import com.wangzan101.mika.core.frontdesk.DeskTaskView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * One item in the call page's message stream: a sentence (you/Mika; one cut off midway is partial), or a task steps card.
 * The call page only holds this call's items; the whole conversation is in the chat page, and earlier calls are in the call history.
 */
sealed interface VoiceCallFeedItem {
    val id: Long

    data class Said(
        override val id: Long,
        val speaker: Speaker,
        val text: String,
        val partial: Boolean,
    ) : VoiceCallFeedItem

    /** One task dispatched by the front desk: steps in order of appearance, the last one is the current step; [phase] is the phase the task is in right now. */
    data class Task(
        override val id: Long,
        val taskId: String,
        val title: String,
        val steps: List<String>,
        val phase: DeskTaskPhase,
    ) : VoiceCallFeedItem {
        /** Not wrapped up yet (working, queued, waiting for you). */
        val running: Boolean get() = phase == DeskTaskPhase.Running || phase == DeskTaskPhase.Queued || phase == DeskTaskPhase.NeedsYou
    }

    enum class Speaker { User, Mika }
}

/**
 * The call page's message stream: lines up the conversation's transcripts (including partial ones still being spoken) and the tasks dispatched by the front desk, so the page can draw bubbles directly.
 * Only handles display and does not write storage (writing back to the chat is [VoiceCallTranscript]'s job). Callbacks may come from different threads, so it locks internally.
 *
 * - What you say: partial segments replace the same item, final settles it.
 * - What Mika says: drafts replace the same item segment by segment, final (or non-final when interrupted) settles it.
 * - Tasks: one card for each task dispatched by the front desk, see [onTasks].
 */
class VoiceCallFeed(private val maxItems: Int = MAX_ITEMS) {
    private val _items = MutableStateFlow<List<VoiceCallFeedItem>>(emptyList())
    val items: StateFlow<List<VoiceCallFeedItem>> = _items

    private val lock = Any()
    private var nextId = 0L
    /** IDs of tasks already wrapped up when the task board was first received (dispatched before, no card); null when none has been received yet. */
    private var ignored: Set<String>? = null
    // recent holds only 3 items, so when the collector merges and drops intermediate snapshots it scrolls past middle steps; only the full steps carried by the snapshot are the complete record.
    private fun steps(view: DeskTaskView) =
        (view.steps.map { it.text } + view.recent + listOfNotNull(view.line)).distinct()

    fun onUser(text: String, isFinal: Boolean) = said(VoiceCallFeedItem.Speaker.User, text, partial = !isFinal)

    fun onAssistantDraft(text: String) = said(VoiceCallFeedItem.Speaker.Mika, text, partial = true)

    /** A piece of the assistant's speech settles; an interrupted one (isFinal=false) settles too, as far as it got. */
    @Suppress("UNUSED_PARAMETER")
    fun onAssistant(text: String, isFinal: Boolean) = said(VoiceCallFeedItem.Speaker.Mika, text, partial = false)

    /**
     * The front desk's task board for this conversation: one card per task (by task ID), placed at the end of the message stream when it first appears,
     * then each new line of progress adds a step and the phase follows. Tasks already wrapped up when first received are old tasks dispatched before, and get no card.
     */
    fun onTasks(views: List<DeskTaskView>) {
        synchronized(lock) {
            val baseline = ignored ?: views.filter { it.state in ENDED }.map { it.taskId }.toSet().also { ignored = it }
            var current = _items.value
            // Tasks that got a card in this call still follow changes; ones without a card that are already wrapped up are older, and get no card
            for (view in views.filter { it.taskId !in baseline || hasCard(current, it.taskId) }) current = withTask(current, view)
            if (current !== _items.value) publish(current)
        }
    }

    private fun hasCard(current: List<VoiceCallFeedItem>, taskId: String) =
        current.any { it is VoiceCallFeedItem.Task && it.taskId == taskId }

    private fun withTask(current: List<VoiceCallFeedItem>, view: DeskTaskView): List<VoiceCallFeedItem> {
        val seen = steps(view)
        val index = current.indexOfFirst { it is VoiceCallFeedItem.Task && it.taskId == view.taskId }
        if (index < 0) return current + VoiceCallFeedItem.Task(nextId++, view.taskId, view.title, seen, view.state)
        val card = current[index] as VoiceCallFeedItem.Task
        val steps = card.steps + seen.filter { it !in card.steps }
        if (steps == card.steps && view.state == card.phase) return current
        return current.toMutableList().also { it[index] = card.copy(steps = steps, phase = view.state) }
    }

    private fun said(speaker: VoiceCallFeedItem.Speaker, text: String, partial: Boolean) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        synchronized(lock) {
            val current = _items.value
            val index = current.indexOfLast { it is VoiceCallFeedItem.Said && it.speaker == speaker && it.partial }
            publish(
                if (index >= 0) {
                    val item = current[index] as VoiceCallFeedItem.Said
                    current.toMutableList().also { it[index] = item.copy(text = clean, partial = partial) }
                } else {
                    current + VoiceCallFeedItem.Said(nextId++, speaker, clean, partial)
                },
            )
        }
    }

    /** Beyond [maxItems] items only the latest are kept (everything is in the chat page). */
    private fun publish(items: List<VoiceCallFeedItem>) {
        _items.value = if (items.size > maxItems) items.takeLast(maxItems) else items
    }

    companion object {
        const val MAX_ITEMS = 80

        private val ENDED = setOf(DeskTaskPhase.Done, DeskTaskPhase.Failed, DeskTaskPhase.Cancelled)
    }
}
