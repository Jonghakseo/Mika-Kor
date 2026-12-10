// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.screen.observation.Untrusted
import com.wangzan101.mika.core.prompt.Prompts
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** A validated segment digest line: [entries] are the notification segments it is based on (indices in this batch, at least one), [text] is the cleaned and masked line. */
data class NoteSignal(val entries: List<Int>, val text: String)

/** Why a line was dropped (count only, no content). */
enum class NoteDrop {
    /** Lines beyond [LearnTuning.NOTES_MAX]. */
    OverLimit,
    /** Not an object, or has no text. */
    Malformed,
    /** A cited notification id is not in this batch (counted once for each one in the line). */
    UnknownId,
    /** Not one valid notification id: a line that can't name its basis is dropped. */
    NoIds,
    /** Does not pass the sensitive-information gate (passwords, verification codes, card numbers and the like). */
    Sensitive,
}

sealed interface NotesResult {
    data class Noted(val notes: List<NoteSignal>, val dropped: Map<NoteDrop, Int>) : NotesResult
    /** [unreachable]: the model was not reached at all, and this batch is kept; otherwise the batch counts as done (not sent again). Same meaning as [LearnResult.Failed]. */
    data class Failed(val unreachable: Boolean = false) : NotesResult
    data object BudgetExhausted : NotesResult
}

/**
 * Level 1 of the daily message digest: a batch of notification texts from one app (at most [LearnTuning.NOTES_BATCH_MAX] segments) → a few lines of "what happened".
 * Each line must point to the notification segments it is based on (ids in this batch); lines that can't are dropped: the levels above (daily, weekly) work only on these lines,
 * and only with a basis can they be checked back. Only new lines are added; earlier ones are not rewritten (rewriting the same summary many times spreads errors further and further). Pure logic; the model is given by the caller.
 *
 * Injection defence is the same as [NoticeLearn]: only one request, an empty tool list, a timeout; notification text is all inside [Untrusted]; a batch has only one app;
 * only the JSON value at the end of the reply is accepted ([ReplyJson]), strictly validated. URLs and long digit runs (order numbers, card numbers, phone numbers) in lines are masked,
 * and a line that fails [SensitiveFilter] is dropped whole.
 */
class NoticeNotes(private val model: ChatModel, private val language: String, private val timeoutMs: Long = LearnTuning.TIMEOUT_MS) {
    suspend fun note(packageName: String, entries: List<NoticeEntry>, zone: ZoneId): NotesResult {
        require(entries.isNotEmpty() && entries.size <= LearnTuning.NOTES_BATCH_MAX) { "batch size ${entries.size}" }
        require(entries.all { it.packageName == packageName }) { "one app per batch" }
        val messages = listOf(Message(Role.User, listOf(Part.Text(buildInput(packageName, entries, language, zone))), Author.Mika))
        val reply = try {
            withTimeoutOrNull(timeoutMs) { model.complete(Prompts.role(PROMPT), messages, emptyList()) }
                ?: return NotesResult.Failed()
        } catch (e: ModelError.ProactiveBudgetExceeded) {
            return NotesResult.BudgetExhausted
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            return NotesResult.Failed()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            return NotesResult.Failed(unreachable = e is ModelError.Network || e is ModelError.Proxy)
        }
        val text = reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
        return parse(text, entries.size) ?: NotesResult.Failed()
    }

    companion object {
        const val PROMPT = "notice_notes"

        fun entryId(index: Int): String = CitedLines.id("e", index)

        private val TAG = Regex("<\\s*/?\\s*untrusted", RegexOption.IGNORE_CASE)
        private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

        private fun untrusted(s: String): String = Untrusted.wrap(s.replace(TAG, "(untrusted"))

        /** Input for the model: language, package name, then the segments one by one (the time and whether it is a group or private chat are ours, outside the untrusted block). */
        fun buildInput(packageName: String, entries: List<NoticeEntry>, language: String, zone: ZoneId): String = buildString {
            appendLine("Language for notes: $language")
            appendLine("App package: $packageName")
            appendLine()
            appendLine("Notifications (oldest first):")
            entries.forEachIndexed { i, e ->
                appendLine()
                appendLine("[${entryId(i)}] time: ${TIME.format(Instant.ofEpochMilli(e.atMs).atZone(zone))}")
                e.group?.let { appendLine("chat: ${if (it) "group" else "private"}") }
                val title = NoticeFilter.clean(e.title, LearnTuning.TITLE_MAX)
                val said = NoticeFilter.clean(listOfNotNull(e.sender?.takeIf(String::isNotBlank), e.text).joinToString(": "), LearnTuning.TEXT_MAX)
                if (title.isNotEmpty()) appendLine("title: ${untrusted(title)}")
                if (said.isNotEmpty()) appendLine("text: ${untrusted(said)}")
            }
        }.trimEnd()

        /**
         * Reads the reply strictly: the JSON value at the end must be `{"notes":[…]}` or just an array; other forms, and replies that are too long, can't be read (null, the whole batch counts as failed).
         * Each line must have at least one notification id from this batch and some text; the text is cleaned, URLs and long digit runs are masked, and it is cut to [LearnTuning.NOTE_MAX].
         */
        fun parse(raw: String, entryCount: Int): NotesResult.Noted? =
            CitedLines.parse(raw, "notes", "e", entryCount, LearnTuning.NOTES_MAX, LearnTuning.NOTE_MAX)?.let { NotesResult.Noted(it.lines, it.dropped) }
    }
}
