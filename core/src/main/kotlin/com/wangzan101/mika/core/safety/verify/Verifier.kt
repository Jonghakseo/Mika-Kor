// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.safety.verify

import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.screen.observation.ObsKind
import com.wangzan101.mika.core.screen.observation.Observation
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelJson
import com.wangzan101.mika.core.model.ModelJson.field
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.prompt.Prompts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import com.wangzan101.mika.core.screen.vision.ImageOps
import com.wangzan101.mika.core.screen.vision.ModelImage

/**
 * The criteria the check compares against: [items] are facts that should be visible once it is done; [kind] is read / irreversible (did something that can't be taken back, such as sending, submitting, ordering, deleting or paying).
 * [fallback] means no separate criteria were listed and [items] is just the user's own words (always the case on the task path, which does not spend an extra model call to list them).
 */
data class Criteria(val items: List<String>, val kind: String, val fallback: Boolean) {
    companion object {
        /** Criteria used on the task path: the user's own words. */
        fun of(goal: String, irreversible: Boolean) = Criteria(listOf(goal), if (irreversible) "irreversible" else "read", fallback = true)
    }
}

enum class Verdict(val wire: String) { Pass("pass"), Fail("fail"), CannotVerify("cannot_verify") }

/** The check result of one criterion; [status] is met / unmet / unknown, [quote] is the on-screen text that supports it. */
data class CriterionCheck(val criterion: String, val status: String, val quote: String?)

/**
 * [groundedBy] is "image": the only things not found in the text evidence are on-screen states (quotes without numbers), and the checker that saw the screenshot judged pass;
 * this keeps it apart from a pass verified by text in the run record. [notFound] are answer facts that the catch-all found in no evidence source.
 */
data class Verification(
    val verdict: Verdict,
    val checks: List<CriterionCheck>,
    val reason: String,
    val groundedBy: String? = null,
    val notFound: List<String> = emptyList(),
) {
    /** Criteria not met; when the checker judged fail without naming which one, the reason it gave is used. */
    val unmet: List<String>
        get() = checks.filter { it.status == "unmet" }.map { it.criterion }.ifEmpty { if (verdict == Verdict.Fail) listOf(reason) else emptyList() }
}

/**
 * Evidence handed to the checker. [fresh] is a fresh look taken after the answer by the capability most recently in use ([com.wangzan101.mika.core.capability.Capability.freshLook]:
 * UI state, the start of the page body...), [freshImage] is the frame at the same moment (only when an image is to be attached);
 * [ledger] is every observation read in this task (the evidence ledger, see [EvidenceLedger]; the check picks the relevant entries based on the answer),
 * [actions] is a condensed action list ("第3步 tap(搜索) 生效", step 3 tap(search) took effect).
 * [protected] means the page at this moment is protected against screenshots. [appOpened] false means this task never opened an app successfully.
 */
class Evidence(
    val fresh: List<Observation>,
    val freshImage: ByteArray?,
    val ledger: EvidenceLedger,
    val actions: List<String>,
    val protected: Boolean,
    val appOpened: Boolean = true,
    /** The outcome of each takeover, which does not scroll out with the action list (skipped or timed out means the user did not handle it). */
    val takeovers: List<String> = emptyList(),
    /** Facts the user gave: memory search results and answers to questions asked in this task. */
    val userFacts: List<String> = emptyList(),
    /** Run clock: the time and time zone at the moment of the check. Dates in the answer body right next to "明天" (tomorrow) or "周日" (Sunday) are converted and checked against it (see [Grounding.check]). */
    val nowMs: Long = System.currentTimeMillis(),
    val zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
) {
    /** The date of the run clock. */
    val today: java.time.LocalDate get() = java.time.Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()

    /** Text read by the fresh look, one block per observation. */
    val freshText: String get() = fresh.joinToString("\n") { it.text }

    /** No app opened, and no screen, web page or command output read: the answer can only rest on the conversation or common knowledge, with no material to compare against. */
    val nothingRead: Boolean get() = !appOpened && !protected && freshText.isBlank() && ledger.isEmpty && userFacts.isEmpty()

    /** Original text of observations of certain kinds in the ledger, in the order they were read (to see what the ledger recorded). */
    fun read(vararg kinds: ObsKind): List<String> = ledger.all.filter { it.kind in kinds }.map { it.text }

    /** All text the answer can be compared against, one place read per entry: the fresh look, the entries [chosen] from the ledger (full text), and each fact the user gave. */
    fun sources(chosen: List<Observation>): List<String> =
        (listOf(freshText) + chosen.map { it.text } + userFacts).filter { it.isNotBlank() }
}

/**
 * Independent check before the final answer is handed over (requested only when something irreversible or outward was done, or the literal check found a mismatch, see AnswerReview): a new model call, with no tools and none of the working model's history, looking only at the goal, criteria, answer and evidence.
 * With a screenshot and a vision model configured, it uses [visionModel] and attaches the image; otherwise [textModel].
 * Division of work: the code catch-all ([Grounding]) only checks the literal text: the model judged pass but concrete facts in the answer (quotes, numbers with units, IDs, dates) cannot be found in the evidence text
 * → cannot_verify; with a screenshot attached and only on-screen states not found → pass, recorded as verified by image. Whether a value belongs to the thing the answer talks about
 * (which page, which product, which row) is judged by the check model: the ledger entries handed to it are excerpts ([EvidenceLedger.excerpt]) with their origin.
 * Error, or a reply that can't be parsed → cannot_verify; the timeout is relaxed by the amount of evidence ([timeoutMs]); after a timeout it asks once more with trimmed evidence, and only a second timeout gives cannot_verify.
 * A task that read nothing ([Evidence.nothingRead]) has no material to compare against, so this catch-all is skipped; the checker is only told that no material was read and judges whether the answer is on topic.
 */
class Verifier(
    private val textModel: ChatModel,
    private val visionModel: ChatModel?,
    /** Screenshots are sent with the uniform encoding of [ModelImage]; when it is null, they are sent as is. */
    private val ops: ImageOps? = null,
) {
    /** Attaching a frame is only worthwhile with a vision model. */
    val wantsImage: Boolean get() = visionModel != null

    /**
     * [earlierGoals] is what the user said in earlier turns of this conversation (only the user's own words, nothing from the working model), used to resolve references in follow-up questions.
     * Goal, answer, screen reads and action list are all untrusted material, packed into one JSON object, so newlines inside cannot forge new sections.
     */
    suspend fun verify(goal: String, criteria: Criteria, answer: String, evidence: Evidence, earlierGoals: List<String> = emptyList()): Verification {
        val chosen = evidence.ledger.forAnswer(goal, answer)
        val reads = evidence.sources(chosen)
        if (evidence.protected && reads.isEmpty()) return cannot(VerifyTexts.text(VerifyText.Protected))
        val image = evidence.freshImage?.takeIf { visionModel != null && !evidence.protected }
        val model = if (image != null) visionModel!! else textModel
        val v = when (val first = ask(model, goal, criteria, answer, evidence, chosen, EvidenceLedger.EXCERPT_CHARS, earlierGoals, image)) {
            is Asked.Done -> first.v
            is Asked.Failed -> return cannot(first.reason)
            // Long tasks with a lot of evidence time out easily: trim and ask once more
            Asked.TimedOut -> when (val second = ask(model, goal, criteria, answer, trimmed(evidence), chosen, TRIM_EXCERPT_CHARS, earlierGoals, image)) {
                is Asked.Done -> second.v
                is Asked.Failed -> return cannot(second.reason)
                Asked.TimedOut -> return cannot(VerifyTexts.text(VerifyText.TimedOut))
            }
        }
        return when (v.verdict) {
            Verdict.Pass -> when {
                // A pass that did not check every criterion one by one does not count
                v.checks.size < criteria.items.size -> v.copy(verdict = Verdict.CannotVerify, reason = VerifyTexts.text(VerifyText.NotEveryCriterion))
                evidence.nothingRead -> v
                else -> backstop(v, goal, answer, reads, imageSent = image != null, evidence.today)
            }
            // A follow-up continuing the earlier context listed no criteria and can only be compared against one context-less sentence of the user's own words; a fail judgment is unreliable
            Verdict.Fail -> if (criteria.fallback && earlierGoals.isNotEmpty()) v.copy(verdict = Verdict.CannotVerify, reason = VerifyTexts.text(VerifyText.FollowUpUnclear))
                else if (v.reason.isBlank()) v.copy(reason = VerifyTexts.text(VerifyText.FailWithoutReason)) else v
            Verdict.CannotVerify -> v
        }
    }

    private fun cannot(reason: String) = Verification(Verdict.CannotVerify, emptyList(), reason)

    private sealed interface Asked {
        class Done(val v: Verification) : Asked
        class Failed(val reason: String) : Asked
        data object TimedOut : Asked
    }

    private suspend fun ask(
        model: ChatModel, goal: String, criteria: Criteria, answer: String, evidence: Evidence, chosen: List<Observation>, budget: Int,
        earlierGoals: List<String>, image: ByteArray?,
    ): Asked {
        val body = request(goal, criteria, answer, evidence, excerpts(goal, answer, chosen, budget, evidence.today), earlierGoals)
        val parts = listOfNotNull(Part.Text(body), image?.let { ModelImage.part(it, ops) })
        var unparsed = false
        return try {
            withTimeoutOrNull(timeoutMs(body.length, if (image != null) 1 else 0)) {
                // The reply is parsed leniently; when it can't be read, ask once more for JSON only; only if that fails too does it count as unparseable
                ModelJson.completeParsed(model, PROMPT, listOf(Message(Role.User, parts, Author.Mika)), ::parse).also { unparsed = it == null }
            }?.let { Asked.Done(it) } ?: if (unparsed) Asked.Failed(VerifyTexts.text(VerifyText.Unparsed)) else Asked.TimedOut
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Asked.Failed(VerifyTexts.text(VerifyText.Error(e)))
        }
    }

    /** Trimmed evidence for the retry after a timeout: the current screen and the screenshot are kept, only the latest actions remain, each section is cut short; ledger entry excerpts use a separate, smaller character limit ([TRIM_EXCERPT_CHARS]). */
    private fun trimmed(e: Evidence) = Evidence(
        trimmedFresh(e.fresh), e.freshImage, e.ledger,
        e.actions.takeLast(TRIM_ACTIONS), e.protected, e.appOpened, e.takeovers,
        e.userFacts.map { it.take(TRIM_CHARS) }, e.nowMs, e.zone,
    )

    /** The fresh look is at most [TRIM_FRESH_CHARS] characters in total (cut in order). */
    private fun trimmedFresh(fresh: List<Observation>): List<Observation> {
        var room = TRIM_FRESH_CHARS
        return fresh.mapNotNull { o ->
            if (room <= 0) null else o.copy(text = o.text.take(room)).also { room -= it.text.length + 1 }
        }
    }

    private fun request(goal: String, c: Criteria, answer: String, e: Evidence, shown: List<Observation>, earlierGoals: List<String>): String {
        val material = buildJsonObject {
            put("goal", goal)
            if (earlierGoals.isNotEmpty()) put("earlierGoals", JsonArray(earlierGoals.map(::JsonPrimitive)))
            put("criteria", JsonArray(c.items.map(::JsonPrimitive)))
            if (c.fallback) put("criteriaNote", "没有另列标准,criteria 只是用户原话本身,请对照用户的目标核对")
            put("kind", c.kind)
            put("answer", answer)
            put("freshLook", if (e.nothingRead) NOTHING_READ else freshShown(goal, answer, e).ifBlank { if (e.protected) "(页面受防截屏保护,读不到)" else "(没读到文字)" })
            put("ledger", JsonArray(shown.map { r ->
                buildJsonObject {
                    if (r.step > 0) put("step", r.step)
                    put("kind", r.kind.wire)
                    r.source?.let { put("source", it) }
                    r.where?.let { put("where", it) }
                    r.title?.let { put("title", it) }
                    put("text", r.text)
                }
            }))
            put("actions", JsonArray(e.actions.map(::JsonPrimitive)))
            if (e.takeovers.isNotEmpty()) put("takeovers", JsonArray(e.takeovers.map(::JsonPrimitive)))
            if (e.userFacts.isNotEmpty()) put("userFacts", JsonArray(e.userFacts.map(::JsonPrimitive)))
        }
        return "下面是待核对的材料(JSON,字段说明见系统提示):\n$material"
    }

    companion object {
        /** The check should not hold the task up: the base wait time; relaxed by [timeoutMs] when there is a lot of evidence, up to [MAX_TIMEOUT_MS]. */
        const val TIMEOUT_MS = 60_000L
        const val MAX_TIMEOUT_MS = 150_000L
        private const val PER_IMAGE_MS = 20_000L
        private const val PER_KB_MS = 1_000L
        private const val TRIM_FRESH_CHARS = 6_000
        private const val TRIM_CHARS = 3_000
        private const val TRIM_ACTIONS = 10
        private const val TRIM_EXCERPT_CHARS = EvidenceLedger.EXCERPT_CHARS / 2
        /** When the fresh look is longer than this many characters, only an excerpt is given (the start and the lines matching answer facts). */
        private const val FRESH_CHARS = 4_000
        const val IMAGE = "image"

        /** How long to wait is proportional to what there is to read: a base of 60 seconds, plus extra per image and per KB of text, capped at 150 seconds. */
        fun timeoutMs(textChars: Int, images: Int): Long =
            minOf(MAX_TIMEOUT_MS, TIMEOUT_MS + images * PER_IMAGE_MS + textChars / 1024 * PER_KB_MS)
        const val NOT_IN_READS = "回答的依据在读到的界面、网页或命令输出里都找不到"
        const val NOT_EVERY_CRITERION = "核查器没有逐条核对每一条标准"
        const val FAIL_WITHOUT_REASON = "核查器认为没有做成,但没有指出哪条标准没满足"
        const val FOLLOW_UP_UNCLEAR = "这是接着上文的追问,没能列出具体标准,核查判不准"
        const val NOTHING_READ = "本次任务没有打开 App,也没有读到任何材料"
        const val TRUNCATED = "回答依据的是屏上被截断的文字(以…结尾),只看到了一部分,没能完整核实"
        private val STATUSES = setOf("met", "unmet", "unknown")

        val PROMPT: String by lazy { Prompts.role("verifier") }

        /**
         * Ledger entries handed to the check model: each becomes an excerpt ([EvidenceLedger.excerpt]); lines matching answer facts are always kept, and no entry is dropped.
         * First take [EvidenceLedger.EXCERPT_CONTEXT] lines before and after; if the total exceeds [budget], reduce the lines before and after, and if it still exceeds, cut each entry to an even share (at least [EvidenceLedger.MIN_EXCERPT] characters).
         */
        internal fun excerpts(goal: String, answer: String, chosen: List<Observation>, budget: Int, today: java.time.LocalDate? = null): List<Observation> {
            val hits = chosen.map { Grounding.hitLines(goal, answer, it.text, today) }
            for (ctx in EvidenceLedger.EXCERPT_CONTEXT downTo 0) {
                val ex = chosen.mapIndexed { i, r -> EvidenceLedger.excerpt(r.text, hits[i], ctx) }
                if (ex.sumOf { it.length } <= budget) return chosen.mapIndexed { i, r -> r.copy(text = ex[i]) }
            }
            val cap = maxOf(EvidenceLedger.MIN_EXCERPT, budget / chosen.size.coerceAtLeast(1))
            return chosen.mapIndexed { i, r -> r.copy(text = EvidenceLedger.excerpt(r.text, hits[i], 0, cap)) }
        }

        /** The fresh look handed to the check model: as is when not long; when long, the start and the lines matching answer facts. */
        private fun freshShown(goal: String, answer: String, e: Evidence): String {
            val t = e.freshText
            if (t.length <= FRESH_CHARS) return t
            return EvidenceLedger.excerpt(t, Grounding.hitLines(goal, answer, t, e.today), 1, FRESH_CHARS, withHead = true)
        }

        /**
         * Catch-all after the model judged pass (rules in [Grounding.check]): it only checks the literal text and does not judge which thing a value belongs to. When the text doesn't match: if a screenshot was attached and only on-screen states failed to match (quotes without numbers;
         * a quote also requires that the answer already matched in text elsewhere), the pass from the model that saw the image counts, recorded as verified by image; numbers and dates can be written as text, so a mismatch vetoes.
         * [today] is the date of the run clock (relative dates are converted by it, see [Grounding.check]). Offline recomputation of recorded runs uses it too.
         */
        internal fun backstop(v: Verification, goal: String, answer: String, screens: List<String>, imageSent: Boolean, today: java.time.LocalDate? = null): Verification {
            val g = Grounding.check(goal, answer, screens, today)
            val ok = when (g.found) {
                true -> true
                false -> false
                // Nothing checkable in the answer, or only numbers matched with no quote to locate them: at least one met quote must really be on screen
                null -> v.checks.any { it.status == "met" && it.quote != null && Grounding.quoteInReads(it.quote, screens) }
            }
            val missing = g.unmatched.map { it.text }
            val result = when {
                ok -> v
                imageSent && g.unmatched.all { it.visualOnly } && (g.anchored || g.unmatched.none { it.kind == Grounding.Kind.Quote }) ->
                    v.copy(groundedBy = IMAGE, notFound = missing)
                else -> v.copy(verdict = Verdict.CannotVerify, reason = VerifyTexts.text(VerifyText.NotInReads), notFound = missing)
            }
            // The basis is text cut off on screen (ending in …): only part of it was seen, the whole can't be verified
            return if (result.verdict == Verdict.Pass && Grounding.builtOnTruncated(answer, screens)) result.copy(verdict = Verdict.CannotVerify, reason = VerifyTexts.text(VerifyText.Truncated)) else result
        }

        /**
         * The first readable JSON object in the reply (see [ModelJson]: tolerates code blocks, text before and after, key spellings); returns null when the verdict is missing or unknown.
         * When the individual verdicts contradict the overall verdict, the individual ones win.
         */
        internal fun parse(text: String): Verification? {
            val obj = ModelJson.firstObject(text) ?: return null
            val verdict = when ((obj.field("verdict", "result", "conclusion") as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_')) {
                "pass", "passed" -> Verdict.Pass
                "fail", "failed" -> Verdict.Fail
                "cannot_verify", "cannotverify", "unknown" -> Verdict.CannotVerify
                else -> return null
            }
            val checks = (obj.field("checks", "criteria_checks", "results") as? JsonArray).orEmpty().mapNotNull { c ->
                val o = c as? JsonObject ?: return@mapNotNull null
                val criterion = (o.field("criterion", "criteria", "item") as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
                val status = (o.field("status", "state") as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()?.takeIf { it in STATUSES } ?: "unknown"
                val quote = (o.field("quote", "evidence") as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(String::isNotBlank)
                CriterionCheck(criterion, status, quote)
            }
            val reason = (obj.field("reason", "explanation") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val effective = when {
                checks.any { it.status == "unmet" } -> Verdict.Fail
                verdict == Verdict.Pass && checks.any { it.status == "unknown" } -> Verdict.CannotVerify
                else -> verdict
            }
            return Verification(effective, checks, reason)
        }
    }
}

