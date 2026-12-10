// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.model.takeWhole
import com.wangzan101.mika.core.model.TokenEstimate
import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import com.wangzan101.mika.core.tool.ToolIndex
import com.wangzan101.mika.core.tool.Verb

/** [estimate]: rough token estimate of [messages] (uncalibrated), compared with real usage after sending. [rewritten]: whether this time rewrote the request prefix. */
data class Compressed(
    val messages: List<Message>,
    val foldedSteps: Int,
    val estimate: Int = TokenEstimate.of(messages),
    val rewritten: Boolean = false,
)

/**
 * The request is split into cache zones: zone 0 system prompt and tools (unchanged within a task) → zone 1 opening context (written once) → zone 2 history (append-only) → zone 3 tail
 * (this step's result, frame, runtime state). Providers cache by prefix, so messages already sent are normally always resent as is.
 *
 * Compacts once only when the size of the whole request ([UsageMeter]: the latest real usage + the estimate since) crosses the trigger point ([ContextLimits.trigger]):
 * first old results and old images before the most recent [keepRecent] tool round trips are shortened
 * ([HistoryPruner.prune]); if still over, those round trips are folded into one deterministic "earlier steps" summary (no model call); the task's original words, steers, reference material,
 * and hand-back and ask-the-user round trips are not folded. Compaction aims below [ContextLimits.target] (if it cannot get there, the smallest level it can reach is used);
 * after that, request = the result of this compaction + messages appended later, append-only, until the trigger point is crossed again (after compaction it must grow by at least one [ContextLimits.margin]).
 * Round trips are removed whole, so call/result pairs always stay complete.
 * Only copies are returned; the caller's full history is unchanged. One instance per task; state is kept separately per context size.
 *
 * Each folded step becomes one line "action → outcome" in the summary, followed by what the model said in that step and the key points it read (text excerpts from tool results);
 * together the points stay within a total budget set by the context size ([noteBudget]), so long tasks such as collecting page by page or comparing prices still show what was read after folding.
 * [diffScreens]: action results carry a diff screen (inlineScreen).
 */
class ContextCompressor(
    /** Looks up the action a call does by its tool name. */
    private val tools: ToolIndex,
    private val keepRecent: Int = 12,
    private val diffScreens: Boolean = false,
    private val triggerOverride: Int? = null,
    /** Trigger by turn count: when live tool round trips exceed [keepRecent] + [foldEvery], the earliest are folded into the summary (null = not by turn count, only by size, i.e. the current behaviour). */
    private val foldEvery: Int? = null,
    /** The reply limit stated in the model profile ([Capabilities.maxOutputTokens]); the context's reserve for output is based on it, see [ContextLimits.of]. */
    private val maxOutput: Int? = null,
) {
    /** "Real / rough estimate" ratio: smoothly updated each time usage comes back ([TokenEstimate.calibrated]); it only decides when to compact and to which level, never changes what was sent. */
    private var observed: Double? = null
    /**
     * The ratio estimates are multiplied by. Real usage only raises this conservative floor, it never lowers the estimate of later growth:
     * low usage on an ordinary prompt does not mean the punctuation-dense JSON appended later has the same characters/token ratio.
     */
    internal val scale: Double get() = observed?.coerceAtLeast(UNCALIBRATED_SCALE) ?: UNCALIBRATED_SCALE

    /** The last compaction: the start of the full history it covers [covered], what it was compacted into [base] (rough estimate [estimate]); [aggressive]: compacted at the level for a model-reported overflow. */
    private class View(val covered: List<Message>, val base: List<Message>, val folded: Int, val aggressive: Boolean) {
        val estimate = TokenEstimate.of(base)
    }
    private val views = HashMap<Int, View>()

    /** After a request is sent: [estimated] is the rough estimate of this request (including fixed overhead), [actual] is the input tokens the provider reported. */
    fun calibrate(estimated: Int, actual: Int) {
        observed = TokenEstimate.calibrated(observed, estimated, actual)
    }

    /** New task: clear the compaction state (the calibration ratio stays, same model). */
    fun forget() = views.clear()

    private fun tokens(ms: List<Message>) = TokenEstimate.of(ms) * scale

    /** The messages that will actually be sent after the last compaction (the full history if never compacted); the caller computes the current context size from it. */
    fun current(history: List<Message>, contextTokens: Int): List<Message> =
        sent(valid(views[contextTokens], history), history)

    /**
     * [currentTokens]: size of the whole request (including fixed overhead, see [UsageMeter]); when null, fully estimated as [current] plus [fixedOverhead]. Compacts only past the trigger point.
     * [aggressive]: the model already reported a context overflow; ignore the estimate and compact once keeping only the most recent [AGGRESSIVE_KEEP] round trips (append-only afterwards as usual).
     * [fixedOverhead]: estimate (not multiplied by the ratio) of what is sent every time but is not in [history] (base prompt, tool definitions);
     * used only when estimating the whole request and working out how much room messages get; the trigger point itself does not subtract it.
     * [maxImages]: the most images the provider accepts in one request (images already sent are normally not replaced with placeholders; only beyond this are the earliest replaced).
     */
    fun compress(
        history: List<Message>,
        contextTokens: Int,
        currentTokens: Int? = null,
        aggressive: Boolean = false,
        fixedOverhead: Int = 0,
        maxImages: Int = Int.MAX_VALUE,
    ): Compressed {
        val limits = ContextLimits.of(contextTokens, triggerOverride, maxOutput)
        val last = views[contextTokens]
        val view = valid(last, history)
        val sent = sent(view, history)
        val size = currentTokens ?: UsageMeter.of(sent, fixedOverhead, scale)
        // Hysteresis: after compaction the request must grow by at least one margin before compacting again, so history that cannot be brought below the trigger point is not compacted every step either; but never beyond the usable window, past which every step would have to compact
        val trigger = view?.let {
            maxOf(limits.trigger, UsageMeter.estimate(it.estimate + fixedOverhead, scale) + limits.margin).coerceAtMost(limits.usable)
        } ?: limits.trigger
        val compact = (last != null && view == null) || (aggressive && view?.aggressive != true) || size > trigger
        // Turn-count trigger: only to bound the history length. When size is not over yet and the model has not reported an overflow, only the earliest excess round trips are folded into the summary (see [foldEvery]);
        // size/overflow still go down the ladder below as before. After compaction the history is back to keepRecent turns, then append-only until another foldEvery turns pile up before folding again (sawtooth, not compacting every step).
        val roundOver = foldEvery != null && toolRounds(sent) > keepRecent + foldEvery
        if (!compact && !roundOver) return Compressed(HistoryPruner.limitImages(sent, maxImages), view?.folded ?: 0)
        val next = if (compact) compact(history, limits, fixedOverhead, aggressive) else foldToRecent(history, limits)
        views[contextTokens] = next
        return Compressed(HistoryPruner.limitImages(next.base, maxImages), next.folded, rewritten = true)
    }

    /**
     * The model reported a context overflow: compact again from the full history at the harsh level (also recompact if the history has grown since the last harsh compaction).
     * Only if the result is smaller than what was just sent is it swapped in and true returned (the caller then resends once); same size means it cannot be compacted further, return false.
     */
    fun overflow(history: List<Message>, contextTokens: Int, fixedOverhead: Int = 0): Boolean {
        val current = sent(valid(views[contextTokens], history), history)
        val next = compact(history, ContextLimits.of(contextTokens, triggerOverride, maxOutput), fixedOverhead, aggressive = true)
        if (next.estimate >= TokenEstimate.of(current)) return false
        views[contextTokens] = next
        return true
    }

    /** Keep using it only if the history the compaction covers has not been changed; otherwise (does not happen in the normal flow) compact again. */
    private fun valid(v: View?, history: List<Message>) = v?.takeIf { it.covered.size <= history.size && history.subList(0, it.covered.size) == it.covered }

    /** Always a copy: the caller's history will be appended to later. */
    private fun sent(view: View?, history: List<Message>) =
        if (view == null) history.toList() else view.base + history.subList(view.covered.size, history.size)

    /**
     * One compaction, from light to heavy, taking the first level that brings the whole request below [ContextLimits.target] (if none does, take the heaviest):
     * only shorten old results before the most recent [keepRecent] round trips → then fold them into the summary → keep only the latest round trip as is, shorten the rest, then fold,
     * with the round trips kept as is being [keepRecent], [AGGRESSIVE_KEEP] and 1 in turn. After the model has reported an overflow, start from [AGGRESSIVE_KEEP].
     * When even the heaviest level leaves the whole request over [ContextLimits.usable] (the recent results themselves are too large), shorten large results starting from the newest until it fits.
     * What is compared is the estimate of the messages: the target and the usable window first have the fixed overhead subtracted (same ratio); the fixed overhead is counted only this once.
     */
    private fun compact(history: List<Message>, limits: ContextLimits, fixedOverhead: Int, aggressive: Boolean): View {
        val overhead = UsageMeter.estimate(fixedOverhead, scale)
        val target = limits.target - overhead
        val window = limits.usable - overhead
        val notes = noteBudget(limits)
        val ladder = sequence {
            if (!aggressive) {
                val pruned = HistoryPruner.prune(history, tools, HistoryPruner.Cut(keepRecent))
                yield(Compressed(pruned, 0))
                yield(fold(pruned, history, keepRecent, false, notes))
            }
            val last = HistoryPruner.prune(history, tools, HistoryPruner.LAST)
            for (keep in listOfNotNull(keepRecent.takeUnless { aggressive }, AGGRESSIVE_KEEP, 1).distinct()) yield(fold(last, history, keep, aggressive, notes))
        }
        var chosen = Compressed(history, 0)
        for (c in ladder) {
            chosen = c
            if (tokens(c.messages) <= target) break
        }
        if (tokens(chosen.messages) > window) chosen = chosen.copy(messages = HistoryPruner.shrinkOversized(chosen.messages) { tokens(it) <= window })
        // Copy: when nothing was cut, chosen may be the caller's own history, which will still be appended to
        return View(history.toList(), chosen.messages.toList(), chosen.foldedSteps, aggressive)
    }

    /** Only to bound the turn count: size not over and no model-reported overflow, so fold the earliest excess round trips into the summary and keep the most recent [keepRecent] as is (no whole-range shortening toward the target, no switch to a harsher level). */
    private fun foldToRecent(history: List<Message>, limits: ContextLimits): View {
        val pruned = HistoryPruner.prune(history, tools, HistoryPruner.Cut(keepRecent))
        val folded = fold(pruned, history, keepRecent, aggressive = false, noteBudget(limits))
        return View(history.toList(), folded.messages.toList(), folded.foldedSteps, aggressive = false)
    }

    /** Number of round trips in which the model made tool calls in a list of messages (the folded summary has no tool calls and is not counted). */
    private fun toolRounds(ms: List<Message>) = ms.count { it.role == Role.Assistant && it.parts.any { p -> p is Part.ToolCall } }

    /** Total character budget for the "points read" in the folded summary: follows the compaction target (only a small share of it, so compaction still gets below it), capped for large windows too. */
    private fun noteBudget(limits: ContextLimits) = (limits.target / NOTE_TARGET_SHARE).coerceIn(0, NOTE_BUDGET_MAX)

    /** [full]: the unshortened full history (matching [pruned] item by item), where the points are taken from; [notes]: the total character budget for the points. */
    private fun fold(pruned: List<Message>, full: List<Message>, keep: Int, aggressive: Boolean, notes: Int): Compressed {
        // One round trip = one assistant message and the messages after it up to the next assistant message; what comes before is the opening (the task's original words, criteria, etc.)
        val starts = pruned.indices.filter { pruned[it].role == Role.Assistant }
        if (starts.isEmpty()) return Compressed(pruned, 0)
        val toolStarts = starts.filter { i -> pruned[i].parts.any { it is Part.ToolCall } }
        if (toolStarts.size <= keep) return Compressed(pruned, 0)
        val cut = toolStarts[toolStarts.size - keep]
        // Actions carry their own screen: the most recent full screen read before the fold boundary is not folded, since the diffs kept mostly build on it (diff reads in between were already replaced with placeholders during shortening; in aggressive compaction it is folded anyway and the dispatcher then sends a full one);
        val rounds = starts.mapIndexed { k, start -> pruned.subList(start, starts.getOrElse(k + 1) { pruned.size }) }
        val screenRounds = rounds.map(::screenKind)
        val before = starts.count { it < cut }
        // when the screens in the kept round trips make sense on their own (see selfContained), the full screen before the boundary is not needed
        val anchor = if (aggressive || !diffScreens || selfContained(pruned.subList(cut, pruned.size))) -1
            else (0 until before).lastOrNull { screenRounds[it] == ScreenKind.FULL } ?: -1

        val out = ArrayList<Message>(pruned.subList(0, starts.first()))
        // The points budget is split evenly among the folded steps; when there are so many steps that each would get less than [NOTE_STEP_MIN], only the most recent steps get points
        val calls = (0 until before).count { rounds[it].first().parts.firstActionCall() != null }
        val perStep = if (calls == 0) 0 else (notes / calls).coerceIn(NOTE_STEP_MIN, NOTE_STEP_MAX)
        val noted = if (calls == 0) 0 else minOf(calls, notes / perStep)
        var ordinal = 0
        // Each run of consecutive folded round trips gets one summary, placed where that run was; kept round trips in between separate the runs
        var block: MutableList<String>? = null
        var blockAt = 0
        var folded = 0
        fun closeBlock() {
            block?.takeIf { it.isNotEmpty() }?.let { out.add(blockAt, summary(it)) }
            block = null
        }
        starts.takeWhile { it < cut }.forEachIndexed { k, start ->
            val end = starts.getOrElse(k + 1) { pruned.size }
            val round = pruned.subList(start, end)
            // One turn executes at most one action, but a task_progress mistakenly written as a call may come before it:
            // decide whether to keep it by the action actually executed, otherwise this turn would be folded away together with the user's answer.
            val call = round.first().parts.firstActionCall()
            val withNote = call != null && ordinal++ >= calls - noted
            if (tools.verb(call?.name) in PINNED_VERBS || (anchor >= 0 && k >= anchor && screenRounds[k] != ScreenKind.NONE)) {
                closeBlock()
                out += round
                return@forEachIndexed
            }
            val lines = block ?: mutableListOf<String>().also { block = it; blockAt = out.size }
            out += round.filter { isPinnedContext(it) || it.author == Author.User }.map(ContextBuilder::withoutRuntimeState)
            if (call != null) {
                lines += line(k + 1, call, round)
                if (withNote) lines += note(full.subList(start, end), perStep)
                folded++
            }
        }
        closeBlock()
        out += pruned.subList(cut, pruned.size)
        return Compressed(out, folded)
    }

    private enum class ScreenKind { NONE, FULL, DIFF }

    /** Whether this turn's results contain a screen: a full element list from observe/list_elements or screen.full being true counts as full, any other screen counts as a diff. */
    private fun screenKind(round: List<Message>): ScreenKind {
        val verbs = round.flatMap { it.parts }.filterIsInstance<Part.ToolCall>().associate { it.id to tools.verb(it.name) }
        var kind = ScreenKind.NONE
        for (r in round.flatMap { it.parts }.filterIsInstance<Part.ToolResult>()) {
            val obj = (if ("\"elements\":[" in r.content || "\"${ScreenElementTable.KEY}\":[" in r.content || "\"screen\":{" in r.content) parse(r.content) else null) ?: continue
            val screen = obj["screen"] as? JsonObject
            when {
                verbs[r.callId] in OBSERVATIONS && ScreenElementTable.hasRows(obj) -> return ScreenKind.FULL
                screen != null && screen["full"] == JsonPrimitive(true) -> return ScreenKind.FULL
                screen != null -> kind = ScreenKind.DIFF
            }
        }
        return kind
    }

    /**
     * The screens in [kept] make sense without earlier screen reads: at least one screen is unshortened, and the baseline (`base`) of every diff is among them too.
     * Matching by base gets the phone and web diff chains each right; screens shortened to placeholders do not count (the model cannot see their content).
     */
    private fun selfContained(kept: List<Message>): Boolean {
        val ids = HashSet<String>()
        val bases = HashSet<String>()
        for (r in kept.flatMap { it.parts }.filterIsInstance<Part.ToolResult>()) {
            val obj = (if ("\"snapshotId\"" in r.content) parse(r.content) else null) ?: continue
            val screens = listOfNotNull(obj.takeIf(ScreenElementTable::hasRows), obj["screen"] as? JsonObject)
            for (s in screens) {
                (s["snapshotId"] as? JsonPrimitive)?.contentOrNull?.let(ids::add)
                (s["base"] as? JsonPrimitive)?.contentOrNull?.let(bases::add)
            }
        }
        return ids.isNotEmpty() && ids.containsAll(bases)
    }

    private fun summary(lines: List<String>) = notice((listOf(HEADER, SUMMARY_REMINDER) + lines).joinToString("\n"))

    private fun notice(text: String) = Message(Role.User, listOf(Part.Text(ContextBuilder.envelope(ContextKind.Notice, SUMMARY_SOURCE, text))), Author.Mika)

    /** What the model said in this turn. */
    private fun said(round: List<Message>): String? =
        round.first().parts.filterIsInstance<Part.Text>().joinToString(" ") { it.text }.replace('\n', ' ').trim().takeIf { it.isNotEmpty() }

    /**
     * The points kept after folding a step (at most [budget] characters): what the model said in this step, and the text read in this step's successful tool results
     * (page body, text on the screen, command output ...; positioning fields such as refs and coordinates do not count). Empty when there is neither.
     */
    private fun note(round: List<Message>, budget: Int): List<String> {
        val out = ArrayList<String>(2)
        var left = budget
        said(round)?.let { s ->
            val t = cut(s, minOf(SAID_LIMIT, budget / 2))
            out += "  said: $t"
            left -= t.length
        }
        val read = LinkedHashSet<String>()
        for (r in round.flatMap { it.parts }.filterIsInstance<Part.ToolResult>()) {
            if (r.isError) continue
            val obj = parse(r.content)
            if (obj == null) r.content.replace('\n', ' ').trim().takeIf { it.isNotEmpty() }?.let(read::add)
            else if ((obj["ok"] as? JsonPrimitive)?.booleanOrNull != false) collectText(obj, null, read)
        }
        if (read.isNotEmpty() && left > 0) out += "  read: " + cut(read.joinToString(" | "), left)
        return out
    }

    private fun collectText(e: JsonElement, key: String?, out: MutableSet<String>) {
        if (key in NOTE_SKIP_KEYS) return
        when (e) {
            is JsonPrimitive -> if (e.isString) e.content.replace('\n', ' ').trim().takeIf { t -> t.length >= 2 && t.any(Char::isLetterOrDigit) }?.let(out::add)
            is JsonArray -> e.forEach { collectText(it, key, out) }
            is JsonObject -> {
                // The screen's element table ([ScreenElementTable]): fields recognized by column name
                val columns = (e["columns"] as? JsonArray)?.map { (it as? JsonPrimitive)?.contentOrNull }
                val rows = e["rows"] as? JsonArray
                if (columns != null && rows != null) rows.forEach { row -> (row as? JsonArray)?.forEachIndexed { i, v -> collectText(v, columns.getOrNull(i), out) } }
                else e.forEach { (k, v) -> collectText(v, k, out) }
            }
        }
    }

    private fun cut(s: String, limit: Int) = if (s.length <= limit) s else s.takeWhole(limit) + "…"

    /** Context kept along with its turn when folding (reference material, skills, etc., see [ContextKind.pinned]). */
    private fun isPinnedContext(m: Message) = ContextBuilder.kindOf(m)?.pinned == true


    private fun line(step: Int, call: Part.ToolCall, round: List<Message>): String {
        val target = target(parse(call.argsJson))?.let { "(${clip(it)})" }.orEmpty()
        val result = round.firstNotNullOfOrNull { m ->
            m.parts.firstNotNullOfOrNull { (it as? Part.ToolResult)?.takeIf { r -> r.callId == call.id } }
        }
        // A screen read leaves a screenshot ID, so after folding it can still be looked at again with view_past_screens
        // The screen a write action's result carries (screen) also has a screenshot ID; without a screen, the ID of the frame attached after the action is at the result's top level
        val shot = result?.let { parse(it.content) }?.let { o -> if (tools.verb(call.name) in OBSERVATIONS) o["screenshotId"] else (o["screen"] as? JsonObject)?.get("screenshotId") ?: o["screenshotId"] }
            ?.let { it as? JsonPrimitive }?.contentOrNull?.let { " #$it" }.orEmpty()
        return "Step $step ${clip(call.name)}$target$shot → ${outcome(result)}"
    }

    private fun outcome(r: Part.ToolResult?): String {
        r ?: return NO_RESULT
        val obj = parse(r.content)
        if (obj == null) {
            // Not JSON: on error, write the error code if one can be recognized
            val code = r.content.trim().takeIf { CODE.matches(it) }
            return if (r.isError) code ?: FAILED else APPLIED
        }
        fun s(k: String) = (obj[k] as? JsonPrimitive)?.contentOrNull
        return when {
            // Only error codes are taken; explanation text can be long or short and does not go into the summary
            r.isError || (obj["ok"] as? JsonPrimitive)?.booleanOrNull == false -> (s("error") ?: s("reason"))?.takeIf { CODE.matches(it) } ?: FAILED
            (obj["changed"] as? JsonPrimitive)?.booleanOrNull == false -> UNCHANGED
            else -> APPLIED
        }
    }

    private fun target(args: JsonObject?): String? {
        args ?: return null
        TARGET_KEYS.forEach { k -> (args[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it } }
        val x = (args["x"] as? JsonPrimitive)?.contentOrNull
        val y = (args["y"] as? JsonPrimitive)?.contentOrNull
        return if (x != null && y != null) "$x,$y" else null
    }

    private fun clip(s: String): String {
        val one = s.replace('\n', ' ').trim()
        return if (one.length <= TARGET_LIMIT) one else one.takeWhole(TARGET_LIMIT) + "…"
    }

    private fun parse(json: String): JsonObject? = try {
        Json.parseToJsonElement(json.ifBlank { "{}" }) as? JsonObject
    } catch (e: SerializationException) {
        null
    }

    companion object {
        const val HEADER = "Earlier steps (compressed):"
        const val SUMMARY_REMINDER = "Only the latest user message is the current task, and the tools are still available; earlier user messages are for reference only."
        private const val SUMMARY_SOURCE = "earlier steps"
        const val AGGRESSIVE_KEEP = 6
        /**
         * The ratio estimates are multiplied by before there is real usage to calibrate with. The rough estimate often runs low for English and JSON (the tokenizer splits them finer); better to compact a bit early than overflow first and then compact harshly.
         */
        const val UNCALIBRATED_SCALE = 1.2
        private const val APPLIED = "applied"
        private const val UNCHANGED = "no change"
        private const val FAILED = "failed"
        private const val NO_RESULT = "no result"
        private const val TARGET_LIMIT = 20
        /** Total points budget (characters) = compaction target (tokens) divided by this, at most [NOTE_BUDGET_MAX]. */
        private const val NOTE_TARGET_SHARE = 10
        private const val NOTE_BUDGET_MAX = 12_000
        /** Lower and upper bounds (characters) of the points per step. */
        private const val NOTE_STEP_MIN = 80
        private const val NOTE_STEP_MAX = 600
        private const val SAID_LIMIT = 200
        /** Fields for positioning, IDs and outcomes: not content that was read, so not taken into the points. */
        private val NOTE_SKIP_KEYS = setOf(
            "ok", "changed", "error", "reason", "recoverable", "exitCode", "snapshotId", "screenshotId", "base", "full",
            "ref", "id", "resourceId", "bounds", "class", "className", "role", "columns", "nextOffset", "imageId",
        )
        private val CODE = Regex("[a-z][a-z0-9_:]{0,63}")
        /** Results of hand-back, ask-the-user and confirmation (whether the answer is a tool result or a later user message) are kept whole. */
        private val OBSERVATIONS = setOf(Verb.Observe, Verb.ListElements)
        private val PINNED_VERBS = setOf(Verb.HandToUser, Verb.AskUser, Verb.RequestConfirmation)
        private val TARGET_KEYS = listOf("target", "text", "package", "query", "direction", "key", "name", "ref", "seconds")
    }
}
