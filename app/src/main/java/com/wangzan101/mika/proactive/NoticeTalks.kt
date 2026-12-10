// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.proactive

import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.chat.CurrentChat
import com.wangzan101.mika.core.agent.NoticeTurn
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.proactive.NoticeHint
import com.wangzan101.mika.core.proactive.NoticeHints
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Notice conversations: when the user opens a notice, Mika writes the selected notifications as one message of its own and puts it there (how the message is written: see
 * [com.wangzan101.mika.core.proactive.NoticeTalk]; how that turn is recognized and treated: see [NoticeTurn]).
 *
 * - One per day: opening again on the same day keeps writing in the same conversation; once a day has passed, or if the user deleted that conversation, a new one is started.
 *   "Which one is today's" is stored in [ProactivePrefs.hintTalk] (only the conversation ID and the day).
 * - After writing, it is set as "the conversation the user is in right now": the overlay card continues it, and when the user replies in the card the task runs in this conversation;
 *   back in Mika the user sees the same conversation and can keep talking.
 * - The notification titles and bodies are only persisted to disk at this moment (in the conversation file, unencrypted like other conversations): notices that were not opened are not written.
 */
class NoticeTalks(
    private val store: ConversationStore,
    private val prefs: ProactivePrefs,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /**
     * The message to write, and the title used when a new conversation is started. [shown] is the number of entries actually listed in the message (the first few of those handed to it):
     * only these are marked as seen. Those that don't fit in one message must not be counted as seen along with them: the user never saw them, yet the notice count would be cleared, and they could never be seen again.
     */
    class Draft(val message: String, val title: String, val shown: Int)

    private val lock = Mutex()

    /**
     * The user opened the notice: hand the unseen entries in [board] (newest first) to [draft] to write as one message, put it into today's notice conversation, and mark these entries as seen.
     * Returns that conversation's ID. If [draft] gives null (nothing to write): write nothing and return today's existing notice conversation (null if none).
     *
     * One at a time: on a double tap, or two entry points tapped at once, the second waits until the first has written and marked as seen, so the same entries are never written twice.
     * Only the entries listed in the message are marked as seen ([Draft.shown]; ones that arrived while writing, or that didn't fit in one message, don't count: tap again to list them next).
     * The conversation file is written on [io]; if it can't be written, it throws as usual and those entries do not count as seen.
     */
    suspend fun open(board: NoticeHints, nowMs: Long, draft: (List<NoticeHint>) -> Draft?): String? = lock.withLock {
        val fresh = board.state.value.list.filter { !it.seen }
        var shown = 0
        withContext(io) {
            val d = draft(fresh) ?: return@withContext today(nowMs)
            post(d.message, d.title, nowMs).also { shown = d.shown.coerceIn(0, fresh.size) }
        }.also { board.markSeen(fresh.take(shown)) }
    }

    /** Today's notice conversation; null if never opened, if it is from yesterday, or if it was deleted. */
    @Synchronized fun today(nowMs: Long): String? =
        prefs.hintTalk?.takeIf { (id, day) -> day == dayOf(nowMs) && store.turns(id).isNotEmpty() }?.first

    /**
     * Writes [message] as a Mika turn in the notice conversation (without user words) and sets that conversation as the current one; [title] is used only when a new conversation is started.
     * Returns the conversation ID. If it can't be written it throws as usual, and the caller decides (those notices then do not count as seen).
     */
    @Synchronized fun post(message: String, title: String, nowMs: Long): String {
        val existing = today(nowMs)
        val id = existing ?: store.newConversation()
        store.append(id, Turn("", message, "succeeded", runId = NoticeTurn.RUN_PREFIX + newId()))
        if (existing == null) {
            // The first turn has no user words, so no title can be derived (automatic naming also only looks at conversations that have no turns yet): write one ourselves
            store.setTitle(id, title)
            prefs.hintTalk = id to dayOf(nowMs)
        }
        store.setCurrent(CurrentChat.Open(id))
        return id
    }

    private fun dayOf(ms: Long): Long = Instant.ofEpochMilli(ms).atZone(zone()).toLocalDate().toEpochDay()
}
