// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.memory

import android.content.Context
import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.chat.ui.LearningActions
import com.wangzan101.mika.core.learn.replay.restored
import com.wangzan101.mika.knowledge.FileRouteStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Buttons for memory and skill notes on result cards, acting on the same in-process memory and personal skills ([memory]); reads and writes are on a background thread. */
class AppLearningActions(private val context: Context, private val memory: MemoryRuntime) : LearningActions {
    private val store get() = memory.store()
    private val skills get() = memory.skills()

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    override suspend fun undo(token: String) = io { store.undo(token) }
    override suspend fun approve(pendingId: String) = io { store.approve(pendingId) }
    /** "No thanks" on the result card: undo while the undo token is still valid; after a restart the token is expired, the how-to approved before is kept, and only a brand-new item is deleted. */
    override suspend fun reject(memoryId: String, token: String?) = io { store.rejectPending(memoryId, token) }
    override fun viewSkill(draftId: String) = memory.requestOpen(MemoryOpen(draftId))
    // Clear old outcomes on restore, so that one hitch next time doesn't disable it again right away
    override suspend fun restoreSkill(name: String) {
        io { skills.update(name) {
            it.copy(status = it.restoredStatus(), outcomes = emptyList())
        } }
    }
    override suspend fun deleteSkill(name: String) = io { skills.remove(name) }
    // Re-enable a route: clear its miss counts (see [com.wangzan101.mika.core.learn.replay.restored]) so it can be followed again next time
    override suspend fun restoreRoute(id: String) = io { FileRouteStore.shared(context).update(id) { it.restored() } }
    override suspend fun deleteRoute(id: String) = io { FileRouteStore.shared(context).remove(id) }
    override suspend fun save(notes: RunNotes) {
        memory.publish(notes)
        io {
            runCatching {
                ConversationStore.shared(context).updateTurn(notes.conversationId, notes.runId) {
                    it.copy(memoryNotes = notes.memoryNotes, usedMemory = notes.usedMemory, skillNotes = notes.skillNotes)
                }
            }
        }
    }
}
