// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.frontdesk

import com.wangzan101.mika.core.net.scalar
import com.wangzan101.mika.core.agent.QuoteMessage
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.model.wholeEnd
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Dispatching the same words again within this time is treated as a duplicate and returns the first task. */
const val DISPATCH_DEDUPE_MS = 30_000L

/**
 * Executes the front desk's tool calls. All four tools carry the user's own words (words), which first go through [words] (code checks that this span is really something the user said); if it doesn't match, the call is rejected;
 * what is handed to the background and recorded in the ledger is the whole sentence containing the span, not the fragment the front desk picked. Cancelling only accepts the user's own words from this turn.
 * Task IDs are only accepted if dispatched in this conversation per [ledger]. Dispatched tasks are placed under [conversationId] and passed to [onDispatched] once started or queued. [DeskTools.ASK_OWNER] is handled by the phone call adapter itself, not here;
 * any other unknown tool name (including removed query tools) always gets unsupported.
 *
 * The task results the front desk sees are truncated ([clipForDesk]): [DeskTools.READ_RESULT] reads the full text piece by piece by offset; when dispatch or steer carries
 * [DeskTools.RESULT_OF], that task's full result is handed over as a quoted "your earlier answer" in front of the user's words, without being retyped by the front desk.
 */
class DeskToolExecutor(
    private val tasks: DeskTaskPort,
    private val ledger: DeskLedger,
    private val words: DeskWords,
    private val clock: () -> Long,
    private val conversationId: String,
    private val onDispatched: (DeskTaskEntry) -> Unit = {},
) {
    /** The dedupe check and registration must happen together; otherwise the same words dispatched twice concurrently would both go out. */
    private val dispatching = Mutex()

    suspend fun execute(name: String, args: JsonObject): JsonObject = when (name) {
        DeskTools.DISPATCH -> dispatch(args)
        DeskTools.ADD -> withVerifiedTask(args) { id, words ->
            val passed = withResult(words, args)
            withResultStatus(accepted(tasks.steer(id, passed.first)), passed.second)
        }
        DeskTools.ANSWER -> withVerifiedTask(args) { id, words -> accepted(tasks.answer(id, words)) }
        DeskTools.CANCEL -> cancel(args)
        DeskTools.READ_RESULT -> readResult(args)
        else -> status("unsupported")
    }

    /**
     * A piece of a finished task's result starting at offset: together with the JSON wrapping, no more than [DESK_RESULT_MAX_CHARS] (realtime calls limit the total length of tool results),
     * with next_offset when not fully read. The offset matches the one written in the truncation marker (both computed on the full text with leading and trailing whitespace removed).
     */
    private fun readResult(args: JsonObject): JsonObject {
        val id = knownTask(args) ?: return status("unknown_task")
        val full = result(id) ?: return status("no_result")
        val offset = args.scalar("offset")?.trim()?.toIntOrNull()?.coerceIn(0, full.length) ?: 0
        var end = full.wholeEnd(offset, DESK_RESULT_MAX_CHARS)
        while (true) {
            val part = buildJsonObject {
                put("status", "ok")
                put("total_chars", full.length)
                put("offset", offset)
                put("text", full.substring(offset, end))
                if (end < full.length) put("next_offset", end)
            }
            val over = part.toString().length - DESK_RESULT_MAX_CHARS
            if (over <= 0 || end <= offset + 1) return part
            end = full.wholeEnd(offset, (end - offset - over).coerceAtLeast(1))
        }
    }

    /** The full result of task [id] dispatched in this conversation once finished (leading and trailing whitespace removed, the same as the line written back to the conversation); null if not finished or without a result. */
    private fun result(id: String): String? =
        (tasks.state(id)?.value as? TaskState.Succeeded)?.answer?.trim()?.ifEmpty { null }

    /**
     * When [DeskTools.RESULT_OF] is given, quotes that task's full result in front of the user's words; the second item is how this argument was handled (null if not given,
     * not_found if given but unknown or without a result; then only the words are handed over, as usual).
     */
    private fun withResult(words: String, args: JsonObject): Pair<String, String?> {
        val ref = args.scalar(DeskTools.RESULT_OF)?.trim()?.ifEmpty { null } ?: return words to null
        val full = ref.takeIf { ledger.get(it) != null }?.let(::result) ?: return words to "not_found"
        return QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Mika, full), words, max = Int.MAX_VALUE) to "attached"
    }

    private fun withResultStatus(result: JsonObject, passed: String?): JsonObject =
        if (passed == null) result else JsonObject(result + (DeskTools.RESULT_OF to JsonPrimitive(passed)))

    private suspend fun dispatch(args: JsonObject): JsonObject {
        val fragment = args.scalar("words").orEmpty()
        val words = verifiedWords(args) ?: return wordsRejected()
        val note = args.scalar("note").orEmpty()
        val title = args.scalar("title")?.ifBlank { null } ?: fragment.take(DESK_LINE_MAX_CHARS)
        // The dedupe check looks at which task the front desk asked for (the picked span, note, title): one message can dispatch several tasks, each carrying the same whole sentence
        val asked = listOf(fragment.trim(), note.trim(), title.trim()).joinToString("\n")
        return dispatching.withLock {
            val now = clock()
            // If the previous identical task has already ended (or the port no longer knows it), it is not a duplicate and is dispatched as a new task.
            ledger.find(asked, since = now - DISPATCH_DEDUPE_MS)?.takeIf { isUnfinished(it.taskId) }?.let {
                return@withLock buildJsonObject { put("status", "already_dispatched"); put("task_id", it.taskId) }
            }
            val passed = withResult(words, args)
            val outcome = try {
                tasks.dispatch(passed.first, note, conversationId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DispatchOutcome.Failed(e.message ?: e::class.simpleName ?: "dispatch_error")
            }
            when (outcome) {
                is DispatchOutcome.Started -> {
                    record(DeskTaskEntry(outcome.taskId, title, words, now), asked)
                    withResultStatus(buildJsonObject { put("status", "started"); put("task_id", outcome.taskId) }, passed.second)
                }
                is DispatchOutcome.Queued -> {
                    record(DeskTaskEntry(outcome.taskId, title, words, now), asked)
                    withResultStatus(buildJsonObject { put("status", "queued"); put("task_id", outcome.taskId); put("position", outcome.position) }, passed.second)
                }
                is DispatchOutcome.Failed -> buildJsonObject { put("status", "failed"); put("reason", outcome.reason) }
            }
        }
    }

    /**
     * A message the user sent from the composer with files: dispatched directly as a new task without going through the front desk model (the front desk's tools don't accept files). [typed] is the whole sentence the user typed,
     * which still has to pass the check when not empty (with only files and no words, the background gets only the file lines written by code); for [prepare] see [DeskTaskPort.dispatchWithFiles].
     * The result has the same shape as dispatch_task. No dedupe: each time carries different files. The dispatch lock is not held while placing files, so the front desk can still dispatch other tasks.
     */
    suspend fun dispatchWithFiles(typed: String, title: String, prepare: suspend (child: String) -> String?): JsonObject {
        val words = if (typed.isBlank()) typed else this.words.said(typed) ?: return wordsRejected()
        val outcome = try {
            tasks.dispatchWithFiles(conversationId, prepare)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DispatchOutcome.Failed(e.message ?: e::class.simpleName ?: "dispatch_error")
        }
        val name = title.trim().ifBlank { words }.take(DESK_LINE_MAX_CHARS)
        return when (outcome) {
            is DispatchOutcome.Started -> {
                record(DeskTaskEntry(outcome.taskId, name, words, clock()))
                buildJsonObject { put("status", "started"); put("task_id", outcome.taskId) }
            }
            is DispatchOutcome.Queued -> {
                record(DeskTaskEntry(outcome.taskId, name, words, clock()))
                buildJsonObject { put("status", "queued"); put("task_id", outcome.taskId); put("position", outcome.position) }
            }
            is DispatchOutcome.Failed -> buildJsonObject { put("status", "failed"); put("reason", outcome.reason) }
        }
    }

    private fun record(entry: DeskTaskEntry, asked: String = entry.words) {
        ledger.add(entry, asked)
        onDispatched(entry)
    }

    private fun isUnfinished(taskId: String): Boolean = tasks.state(taskId)?.value?.let { it !is TaskState.Terminal } ?: false

    private inline fun withVerifiedTask(args: JsonObject, action: (String, String) -> JsonObject): JsonObject {
        val id = knownTask(args) ?: return status("unknown_task")
        val words = verifiedWords(args) ?: return wordsRejected()
        return action(id, words)
    }

    /** Stops a task: the ID must have been dispatched, and the words must be what the user said this turn (words from reports or the task board can't stop it). */
    private fun cancel(args: JsonObject): JsonObject {
        val id = knownTask(args) ?: return status("unknown_task")
        args.scalar("words")?.takeIf { it.isNotBlank() }?.let(words::saidNow) ?: return wordsRejected()
        return accepted(tasks.cancel(id))
    }

    private fun knownTask(args: JsonObject): String? = args.scalar("task_id")?.takeIf { ledger.get(it) != null }

    /** The checked whole sentence: whichever sentence the user said contains the span the front desk gave, that sentence is handed over. */
    private fun verifiedWords(args: JsonObject): String? = args.scalar("words")?.takeIf { it.isNotBlank() }?.let(words::said)

    private fun accepted(ok: Boolean) = status(if (ok) "ok" else "not_accepted")

    private fun wordsRejected() = buildJsonObject { put("status", "rejected"); put("reason", "words_not_verified") }

    private fun status(value: String) = buildJsonObject { put("status", value) }
}
