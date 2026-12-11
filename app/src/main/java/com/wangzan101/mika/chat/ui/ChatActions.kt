// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui

import com.wangzan101.mika.memory.RunNotes

/** What the UI can do with the task service; on a real device implemented by TaskService, in tests replaced by one that records calls. */
interface TaskActions {
    fun start(goal: String, conversationId: String)
    /** A steer message added to its conversation while a task is in progress; [messageId] is used to track where this message goes. */
    fun steer(conversationId: String, messageId: String, text: String) = start(text, conversationId)
    /** Queues the next one in this conversation while a task is in progress; persisted first, returns false on failure. When [startIfIdle] is false it is only written to disk and does not start ahead of the original message's task. */
    fun enqueueFollowUp(conversationId: String, messageId: String, text: String, startIfIdle: Boolean = true): Boolean {
        start(text, conversationId)
        return true
    }
    /** Cancels a queued item that hasn't started; returns false if it has already started. */
    fun cancelFollowUp(conversationId: String, messageId: String): Boolean = false
    /** When this conversation is opened, take out the next one queued under it, when no task is running, and start it. */
    fun drainFollowUps(conversationId: String) {}
    fun withdrawSteer(conversationId: String, messageId: String): Boolean = false
    fun cancel()
    fun resume()
    fun takeOver()
    fun handBack()
    fun finishedMyself()
    fun skip()
    fun answer(text: String)
    /** [key] is the declaration the card belongs to. */
    fun approve(key: Int)
    fun decline(key: Int)
    /** Approve, and do not ask again for the same kind of step within this task; defaults to [approve]. */
    fun approveForTask(key: Int) = approve(key)
    /** With parallel tasks, makes the service show this conversation's task (display only: the outward state flow follows it). */
    fun show(conversationId: String) {}

    // With parallel tasks, in-app buttons carry the conversation on screen and act only on that conversation's task; void if it no longer has a task. Defaults to the version without a conversation.
    fun cancelIn(conversationId: String) = cancel()
    fun resumeIn(conversationId: String) = resume()
    fun takeOverIn(conversationId: String) = takeOver()
    fun handBackIn(conversationId: String) = handBack()
    fun finishedMyselfIn(conversationId: String) = finishedMyself()
    fun skipIn(conversationId: String) = skip()
    fun answerIn(conversationId: String, text: String) = answer(text)
    fun approveIn(conversationId: String, key: Int) = approve(key)
    fun approveForTaskIn(conversationId: String, key: Int) = approveForTask(key)
    fun declineIn(conversationId: String, key: Int) = decline(key)
    /** Toggles the sound of the current app of this conversation's task (turn back on / mute again); does nothing when there is no task. */
    fun togglePipSoundIn(conversationId: String) {}
}

/** Buttons for memory and skill notes on the result card; on a real device implemented by the memory store and personal skills (reads and writes on a background thread), in tests replaced by one that records calls. */
interface LearningActions {
    suspend fun undo(token: String): Boolean
    suspend fun approve(pendingId: String): Boolean
    /**
     * "No thanks" on a how-to pending approval on the result card: if it edits an existing item, the original is restored and stays in effect; only a brand-new item is deleted.
     * [token] is the undo token of that add or edit: while still valid (no restart since), it is undone; once expired, it is handled by whether the item now has old content.
     */
    suspend fun reject(memoryId: String, token: String?): Boolean
    fun viewSkill(draftId: String)
    suspend fun restoreSkill(name: String)
    suspend fun deleteSkill(name: String)
    /** Re-enables a disabled operation route ([id] is the route ID); does nothing by default, tests replace it with a call recorder as needed. */
    suspend fun restoreRoute(id: String) {}
    suspend fun deleteRoute(id: String) {}
    /** Notes changed (that line removed after undo or approval): store into the conversation and notify the UI. */
    suspend fun save(notes: RunNotes)
}
