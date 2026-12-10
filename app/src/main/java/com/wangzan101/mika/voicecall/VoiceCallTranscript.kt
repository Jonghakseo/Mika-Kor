// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voicecall

import com.wangzan101.mika.chat.ConversationCall
import com.wangzan101.mika.core.agent.DeskTurn
import com.wangzan101.mika.core.agent.Turn as ChatTurn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Text aggregation of one voice call: each complete user utterance opens a turn ([onUser]); everything the assistant says between two user utterances
 * is merged into that turn's answer ([onAssistant]). It is written back to the originating conversation through the same storage entry point as chat.
 * When [writeScope] is given it saves as the call goes: once the user starts the next sentence the previous turn is over and is written to the conversation right then, so if the app is killed mid-call only the turn being spoken is lost;
 * at the end of the session ([close]) whatever is not written yet is written. Without it, everything is written in one go at the end.
 *
 * Assembly: the session orchestration's user/assistant transcript callbacks (final only) feed in; [conversationId] is the conversation that started this call
 * (null when opened straight from the capsule with no originating conversation, then nothing is written back); [appendTurn] connects to the conversation store's per-turn write.
 *
 * Call record: on connect ([onConnected]) a [ConversationCall] is recorded for the conversation; at the end ([close]) the hang-up time, the reason and whether anything was said are filled in;
 * every turn written to the conversation carries [callId], which the chat screen uses to draw the call's start and end lines. Calls that never connected are not recorded.
 */
class VoiceCallTranscript(
    private val conversationId: () -> String?,
    private val appendTurn: suspend (conversationId: String, turn: ChatTurn) -> Unit,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    /** Scope for saving as the call goes (must outlive the call; the assembler passes the app-level one); when null, writes happen only in [close]. */
    private val writeScope: CoroutineScope? = null,
    /** ID of this call, recorded in the call record and on every turn. */
    val callId: String = java.util.UUID.randomUUID().toString(),
    /** Writes one call record (one with the same ID replaces the old one). */
    private val recordCall: suspend (conversationId: String, call: ConversationCall) -> Unit = { _, _ -> },
) {
    /** One question-and-answer turn: what the user asked, what the assistant answered (several parts joined by lines), when it was asked (ms), and the IDs of tasks the front desk dispatched in this turn. */
    data class Turn(val question: String, val answer: String, val at: Long, val tasks: List<String> = emptyList())

    private val lock = Any()
    private val done = mutableListOf<Turn>()
    private var open: Turn? = null
    private var closed = false

    /** Finished turns handed to the writer coroutine (their index in [done]); the writer coroutine writes them one by one in order. */
    private val queue = Channel<Pair<String, Int>>(Channel.UNLIMITED)
    private var writer: Job? = null

    /** This many leading entries in [done] are already written (or not worth writing and skipped); both the writer coroutine and [close] only move it forward. */
    @Volatile private var written = 0

    /** When the call connected; null if it never connected. */
    private var connectedAt: Long? = null
    private var startWrite: Job? = null

    /** Connected: note the connect time (a reconnect does not change it) and record a not-yet-ended call for the conversation. */
    fun onConnected(at: Long) {
        val record = synchronized(lock) {
            if (closed || connectedAt != null) return
            connectedAt = at
            ConversationCall(callId, at)
        }
        val id = conversationId() ?: return
        val scope = writeScope ?: return
        startWrite = scope.launch { withContext(NonCancellable) { recordCall(id, record) } }
    }

    /** The user said one complete utterance: close the previous turn and open a new one. Blank text is ignored. */
    fun onUser(text: String) {
        if (text.isBlank()) return
        synchronized(lock) {
            if (closed) return
            open?.let {
                done += it
                handOver(done.lastIndex)
            }
            open = Turn(text.trim(), "", nowMillis())
        }
    }

    /** The assistant said something: merge it into the current turn's answer; if the user has not spoken yet (e.g. a greeting), it gathers into a turn with an empty question. Blank text is ignored. */
    fun onAssistant(text: String) {
        if (text.isBlank()) return
        synchronized(lock) {
            if (closed) return
            val current = open
            open = if (current == null) Turn("", text.trim(), nowMillis())
            else current.copy(answer = if (current.answer.isEmpty()) text.trim() else current.answer + "\n" + text.trim())
        }
    }

    /** The front desk dispatched a task in this turn: record it on the current turn so that when the conversation is reopened after write-back it can pick it up again. Ignored when there is no current turn. */
    fun onTask(taskId: String) {
        synchronized(lock) {
            if (closed) return
            val current = open ?: return
            if (taskId !in current.tasks) open = current.copy(tasks = current.tasks + taskId)
        }
    }

    /** Hand a finished turn to the writer coroutine (called under the lock); without a write scope or an originating conversation it is left for [close]. */
    private fun handOver(index: Int) {
        val scope = writeScope ?: return
        val id = conversationId() ?: return
        if (writer == null) {
            writer = scope.launch {
                for ((conversation, i) in queue) {
                    val turn = synchronized(lock) { done[i] }
                    if (worthWriting(turn)) withContext(NonCancellable) { appendTurn(conversation, chatTurn(turn)) }
                    written = i + 1
                }
            }
        }
        queue.trySend(id to index)
    }

    /** All turns up to this moment, including the one still waiting for an answer. */
    fun turns(): List<Turn> = synchronized(lock) { done + listOfNotNull(open) }

    /**
     * Write-back at the end of the session: write each turn that has both a question and an answer into the originating conversation, only once -
     * a repeated end does not write again; the wrap-up still finishes writing when the call coroutine scope is cancelled (NonCancellable),
     * so the assembler can call it directly in the call's finally block. Turns with an empty question (only the assistant spoke, e.g. just a greeting) are not written;
     * turns with a question but no answer and no dispatched task (hung up before the answer came) are not written either - a chat bubble with an empty outcome means nothing;
     * turns that dispatched a task are written anyway, with the task ID.
     */
    suspend fun close(endReason: String = ConversationCall.END_HANGUP) {
        val (writing, id) = synchronized(lock) {
            if (closed) return
            closed = true
            queue.close()
            writer to conversationId()
        }
        val endedAt = nowMillis()
        withContext(NonCancellable) {
            // First wait for the writer coroutine to finish what it was handed (it being cancelled does not matter: whatever is unwritten is written below), then write the rest
            writing?.join()
            if (id == null) return@withContext
            turns().drop(written).filter(::worthWriting).forEach { appendTurn(id, chatTurn(it)) }
            // Only calls that connected are recorded: first wait for the connect record to be written, then add the end
            val start = connectedAt ?: return@withContext
            startWrite?.join()
            recordCall(id, ConversationCall(callId, start, endedAt, endReason, spoke = turns().any(::worthWriting)))
        }
    }

    private fun worthWriting(turn: Turn) = turn.question.isNotBlank() && (turn.answer.isNotBlank() || turn.tasks.isNotEmpty())

    private fun chatTurn(turn: Turn) =
        ChatTurn(userText = turn.question, outcome = turn.answer, status = DeskTurn.STATUS, atMs = turn.at, deskTasks = turn.tasks, callId = callId)
}
