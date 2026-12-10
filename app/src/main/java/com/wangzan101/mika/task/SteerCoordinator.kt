// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.core.agent.AgentLoop
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.run.InputReceipt
import com.wangzan101.mika.core.run.RunInbox
import java.util.UUID

/**
 * Receiving, routing and withdrawing steer messages during one task. The steer logic of the old TaskRun moved here as a whole.
 * The transient TaskRun fields it needs to read ([loop]/[stopPressed]/[mcpExternalId]) are injected via lambdas, reading the current value.
 */
internal class SteerCoordinator(
    private val service: TaskService,
    private val conversationId: String,
    private val state: TaskRunState,
    private val inbox: RunInbox,
    private val loop: () -> AgentLoop?,
    private val stopPressed: () -> Boolean,
    private val mcpExternalId: () -> String?,
) {
    /** The part of the reply that a steer message withdrew; attached to the first message of this batch of steers when it is handed to the model. */
    private val steerJoin = SteerJoin()

    /**
     * New words from the user in the same conversation while a task is running, handed to the next model step; during preparation they are queued in the Inbox first.
     * [messageId] is the ID the UI gave this message; the UI uses it to show where it went (see [SteerNote]).
     */
    fun steer(text: String, messageId: String = UUID.randomUUID().toString()) {
        synchronized(service.taskState.shownLock) {
            state._steers.value = state._steers.value + SteerNote(messageId, text, SteerState.Pending)
            // Tell the user as soon as the inbox accepts it: the model's current request has been withdrawn, and the next step will think with this message (changed to joined when handed to the model)
            if (inbox.steer(messageId, text) == InputReceipt.Accepted) markSteers(setOf(messageId), SteerState.Received, from = SteerState.Pending)
            else {
                if (stopPressed()) markSteers(setOf(messageId), SteerState.Cancelled)
                else {
                    markSteers(setOf(messageId), SteerState.Next)
                    service.deferMessage(conversationId, text, messageId)
                }
            }
        }
    }

    /** A remote addition belongs only to the current task; it is mutually exclusive with state publishing, and the inbox again atomically checks whether it already ended/was cancelled. */
    fun steerRemote(text: String): String? = synchronized(state.publishLock) delivery@{
        if (state.ended || stopPressed() || mcpExternalId() == null || state._state.value !is TaskState.Running) return@delivery null
        if (loop()?.state?.value?.let { it !is TaskState.Running } == true) return@delivery null
        val id = UUID.randomUUID().toString()
        synchronized(service.taskState.shownLock) {
            // Record the message first, then wake the model; the consume event may follow right after, and Joined must not be changed back to Received.
            state._steers.value = state._steers.value + SteerNote(id, text, SteerState.Received, remote = true)
            if (inbox.steerCurrent(id, text) != InputReceipt.Accepted) {
                state._steers.value = state._steers.value.filterNot { it.id == id }
                return@delivery null
            }
            id
        }
    }

    /** Withdraws a message steered on the phone that the model has not taken yet; if already taken, already finished, or added by the computer (the inbox refuses), returns false and where it went is unchanged. */
    fun withdrawSteer(messageId: String): Boolean = synchronized(service.taskState.shownLock) {
        if (!inbox.withdrawSteer(messageId)) return@synchronized false
        markSteers(setOf(messageId), SteerState.Withdrawn)
        true
    }

    /** Phone steer messages can move to the next task; remote steer messages can only be used for the current task, and unconsumed ones are always voided, without changing their origin or permissions. */
    fun handoffUnconsumed(cancelled: Boolean = stopPressed()) {
        val left = inbox.handoffUnconsumed()
        val (discard, next) = left.partition { cancelled || it.currentTaskOnly }
        markSteers(discard.map { it.messageId }.toSet(), SteerState.Cancelled)
        markSteers(next.map { it.messageId }.toSet(), SteerState.Next)
        next.forEach { service.deferMessage(conversationId, it.text, it.messageId) }
    }

    fun joinedSteers(): List<String> = joined().map { it.text }

    /** One-to-one with [joinedSteers]: the part of the reply each steer message interrupted; an empty string where none was interrupted. */
    fun joinedInterrupted(): List<String> = joined().map { it.interrupted.orEmpty() }

    /** One-to-one with [joinedSteers]: the part of the reply already finished before each steer message was handed to the model; an empty string where there was none. */
    fun joinedFinished(): List<String> = joined().map { it.finished.orEmpty() }

    private fun joined() = state._steers.value.filter { it.state == SteerState.Joined }

    private fun joinSteer(id: String) {
        synchronized(service.taskState.shownLock) { state._steers.value = steerJoin.joined(state._steers.value, id) }
    }

    /** Changes the messages [ids] to [to]; when [from] is given, only those still in that state are changed (accepting and handing to the model may happen in either order; never change backwards). */
    private fun markSteers(ids: Set<String>, to: SteerState, from: SteerState? = null) {
        if (ids.isEmpty()) return
        synchronized(service.taskState.shownLock) {
            state._steers.value = state._steers.value.map { if (it.id in ids && (from == null || it.state == from)) it.copy(state = to) else it }
        }
    }

    // For TaskRun's liveEvents to delegate to (steer-related events)
    fun onInterrupted(detail: String) { steerJoin.interrupted(detail) }
    fun onFinished(detail: String) { steerJoin.finished(detail) }
    fun onSteerReceived(detail: String) { joinSteer(detail) }
}
