// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.calls.persona

import com.wangzan101.mika.voice.cascade.PlannedTurn
import com.wangzan101.mika.voice.cascade.TurnPlanner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** One prepared line: [whenText] tells the decision service "when the other side says what" to use it. */
data class PlanLine(val id: String, val whenText: String, val say: String)

/**
 * Prepared lines and line picking for outgoing persona calls with a task.
 *
 * - While dialing, [prep] has the thinking model write two JSON documents in parallel: the purpose plus the other side's likely replies after hearing it, and details that may be asked at any point of the call (standing Q&A);
 *   once written they are handed to the session to synthesize ahead (see [bind]). Until they are written, or when they cannot be written, every turn goes to the model to come up with live.
 * - After the other side finishes a line ([turn]): the decision service picks one of the prepared replies, the standing Q&A, the card's common lines, "just a backchannel", "unrelated to this matter" (when focus is on)
 *   and "needs another response"; when the probability is high enough ([threshold]) the prepared line is played directly, otherwise a filler is said first (the "thinking" one when the other side asked something) and the model comes up with the reply live.
 *   The decision service is limited to [decideTimeoutMs]; when time is up it counts as no pick.
 * - After each thing we say, the other side's likely replies are predicted again in the background from the transcript ([next]).
 *
 * Only decides what to say, never touches the audio; what the model writes is used as is, and speaking requirements are all in the prompts (see [PersonaPrompt]).
 */
class CallPlanner(
    private val cfg: CallPersonaConfig,
    /** Task text given to the model (goal, required questions, background, limits). */
    private val task: String,
    /** What the other side often asks on this kind of call (from the call category), null when there is none. */
    private val commonAsks: String?,
    private val chat: suspend (system: String, user: String) -> String?,
    private val decide: suspend (state: Map<String, String>, instructions: String, options: Map<String, String>) -> Pair<String, Double>?,
    private val threshold: Double,
    private val log: (String) -> Unit = {},
    private val decideTimeoutMs: Long = DECIDE_TIMEOUT_MS,
    private val prepTimeoutMs: Long = PREP_TIMEOUT_MS,
    dispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
) : TurnPlanner {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val card = cfg.card
    private val thinking = PersonaPrompt.spoken(card.thinking, cfg).orEmpty()
    private val okay = PersonaPrompt.spoken(card.okay, cfg).orEmpty()
    /** The card's common lines: id -> (when to use, what to say); empty ones or ones that cannot be said aloud are left out. */
    private val kit: Map<String, PlanLine> = listOfNotNull(
        PersonaPrompt.spoken(card.hear, cfg)?.let { PlanLine(KIT_HEAR, PersonaPrompt.HEAR, it) },
        PersonaPrompt.spoken(card.wait, cfg)?.let { PlanLine(KIT_WAIT, PersonaPrompt.WAIT, it) },
        PersonaPrompt.spoken(card.whoami, cfg)?.let { PlanLine(KIT_WHO, PersonaPrompt.WHOAMI, it) },
    ).associateBy { it.id }

    @Volatile private var purpose: String? = null
    @Volatile private var replies: List<PlanLine> = emptyList()
    @Volatile private var faq: List<PlanLine> = emptyList()
    @Volatile private var opening = true
    @Volatile private var prepare: ((String) -> Unit)? = null
    private val transcript = java.util.Collections.synchronizedList(mutableListOf<Pair<Boolean, String>>())
    private var nextJob: Job? = null // guarded by this

    /** Starts preparing lines in the background while dialing; [close] stops it when the call ends. */
    fun start() {
        scope.launch {
            try {
                prep()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("prep failed: ${e::class.simpleName}")
            }
        }
    }

    /** Writes the purpose, replies and standing Q&A. Returns false when nothing at all was written; the call then comes up with replies live as usual. */
    suspend fun prep(): Boolean = coroutineScope {
        val user = buildString {
            append(PersonaPrompt.LABEL_TASK).append(":\n").append(task)
            if (commonAsks != null) append("\n\n").append(commonAsks)
            append("\n\n").append(PersonaPrompt.owner(cfg)).append("의 정보:\n").append(PersonaPrompt.profile(cfg))
        }
        val t0 = System.currentTimeMillis()
        val faqJob = async { ask(PersonaPrompt.FAQ, user) }
        val plan = ask(PersonaPrompt.PLAN, user)
        val faqJson = faqJob.await()
        purpose = (plan?.get("purpose") as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        replies = lines(plan?.get("replies"), REPLY_PREFIX)
        faq = lines(faqJson?.get("faq"), FAQ_PREFIX)
        log("prep purpose=${purpose != null} replies=${replies.size} faq=${faq.size} +${System.currentTimeMillis() - t0}ms")
        offer(listOfNotNull(purpose) + replies.map { it.say } + faq.map { it.say })
        purpose != null || replies.isNotEmpty() || faq.isNotEmpty()
    }

    override fun bind(prepare: (String) -> Unit) {
        this.prepare = prepare
        offer(listOf(thinking, okay) + kit.values.map { it.say } + listOfNotNull(purpose) + replies.map { it.say } + faq.map { it.say })
    }

    private fun offer(texts: List<String>) {
        val p = prepare ?: return
        texts.filter { it.isNotBlank() }.distinct().forEach(p)
    }

    override fun said(text: String) {
        if (text.isBlank()) return
        transcript += true to text
        // Replies after the greeting and the purpose were already prepared while dialing
        if (opening || text == purpose) return
        synchronized(this) {
            nextJob?.cancel()
            nextJob = scope.launch { next() }
        }
    }

    override suspend fun turn(heard: String): PlannedTurn {
        transcript += false to heard
        val recent = recent()
        if (opening) {
            opening = false
            val p = purpose ?: return PlannedTurn.Live(okay)
            val r = timed { decide(mapOf(PersonaPrompt.LABEL_RECENT to recent, PersonaPrompt.LABEL_HEARD to heard), PersonaPrompt.OPENING_INTRO, PersonaPrompt.OPENING_OPTIONS) }
            log("opening choice=${r?.first} p=${r?.second}")
            return if (r != null && r.first == "go" && r.second >= threshold) PlannedTurn.Say(p) else PlannedTurn.Live(okay)
        }
        val lines = LinkedHashMap<String, PlanLine>()
        (replies + faq + kit.values).forEach { if (it.whenText.isNotBlank() && it.say.isNotBlank()) lines.putIfAbsent(it.id, it) }
        val options = LinkedHashMap<String, String>()
        if (cfg.focus) options[NOISE] = PersonaPrompt.NOISE
        options[BACKCHANNEL] = PersonaPrompt.BACKCHANNEL
        lines.values.forEach { options[it.id] = it.whenText }
        if (lastLine() != null) options[REPEAT] = PersonaPrompt.REPEAT
        options[ASK] = PersonaPrompt.ASK
        options[OTHER] = PersonaPrompt.OTHER
        val r = timed { decide(mapOf(PersonaPrompt.LABEL_TASK to task, PersonaPrompt.LABEL_RECENT to recent, PersonaPrompt.LABEL_HEARD to heard), PersonaPrompt.TURN_INTRO, options) }
        log("turn choice=${r?.first} p=${r?.second}")
        if (r == null || r.second < threshold) return PlannedTurn.Live(okay)
        return when (val id = r.first) {
            NOISE, BACKCHANNEL -> PlannedTurn.Quiet
            REPEAT -> lastLine()?.let { PlannedTurn.Say(it) } ?: PlannedTurn.Live(okay)
            ASK -> PlannedTurn.Live(thinking)
            else -> lines[id]?.let { PlannedTurn.Say(it.say) } ?: PlannedTurn.Live(okay)
        }
    }

    /** Predicts in the background what the other side will say next and replaces the previous replies; new lines are handed to the session to synthesize ahead. */
    private suspend fun next() {
        val known = faq.joinToString("\n") { "- " + it.whenText }
        val user = buildString {
            append(PersonaPrompt.LABEL_TASK).append(":\n").append(task)
            if (known.isNotEmpty()) append("\n\n").append(PersonaPrompt.LABEL_KNOWN).append(":\n").append(known)
            append("\n\n").append(PersonaPrompt.LABEL_TRANSCRIPT).append(":\n").append(recent(limit = 20))
        }
        val got = lines(ask(PersonaPrompt.NEXT, user)?.get("replies"), REPLY_PREFIX)
        if (got.isEmpty()) return
        replies = got
        offer(got.map { it.say })
    }

    /** The last real line we said (fillers do not count). */
    private fun lastLine(): String? = synchronized(transcript) {
        transcript.lastOrNull { (us, text) -> us && text != thinking && text != okay }?.second
    }

    private fun recent(limit: Int = 6): String = synchronized(transcript) {
        transcript.takeLast(limit).joinToString("\n") { (us, text) -> (if (us) PersonaPrompt.SPEAKER_US else PersonaPrompt.SPEAKER_THEM) + text }
    }

    private suspend fun ask(head: String, user: String): JsonObject? {
        val text = try {
            withTimeoutOrNull(prepTimeoutMs) { chat(PersonaPrompt.planSystem(head, cfg), user) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("plan request failed: ${e::class.simpleName}")
            null
        }
        return parseJson(text)
    }

    /** Calls the decision service once with a time limit; null on timeout or error. Its network request may not respond to cancellation, so it runs in its own coroutine and is abandoned when time is up. */
    private suspend fun timed(call: suspend () -> Pair<String, Double>?): Pair<String, Double>? {
        val job = scope.async { runCatching { call() }.getOrNull() }
        val r = try {
            withTimeoutOrNull(decideTimeoutMs) { job.await() }
        } catch (e: CancellationException) {
            // The planner was closed (the call ended): counts as no pick; if the caller itself was cancelled, rethrow as usual
            if (job.isCancelled && currentCoroutineContext().isActive) null else throw e
        }
        if (!job.isCompleted) job.cancel()
        return r
    }

    override fun close() {
        scope.cancel()
    }

    companion object {
        /** How long each set of prepared lines may take at most; if not written when the other side answers the greeting, replies are made live. */
        const val PREP_TIMEOUT_MS = 30_000L
        /** How long picking a line may take at most; when time is up a filler is said and the model comes up with the reply live. */
        const val DECIDE_TIMEOUT_MS = 2_000L

        private const val REPLY_PREFIX = "r_"
        private const val FAQ_PREFIX = "f_"
        private const val KIT_HEAR = "k_hear"
        private const val KIT_WAIT = "k_wait"
        private const val KIT_WHO = "k_who"
        private const val NOISE = "noise"
        private const val BACKCHANNEL = "ack"
        private const val REPEAT = "repeat"
        private const val ASK = "ask"
        private const val OTHER = "other"

        internal fun parseJson(text: String?): JsonObject? {
            if (text.isNullOrBlank()) return null
            val m = Regex("\\{.*\\}", RegexOption.DOT_MATCHES_ALL).find(text) ?: return null
            return runCatching { Json.parseToJsonElement(m.value) as? JsonObject }.getOrNull()
        }

        /** A set of lines written by the model; ids get a prefix, keep only letters, digits and underscores, and are deduplicated, so they never clash with the fixed options. */
        internal fun lines(e: kotlinx.serialization.json.JsonElement?, prefix: String): List<PlanLine> {
            val seen = HashSet<String>()
            return (e as? JsonArray).orEmpty().mapNotNull { x ->
                val o = x as? JsonObject ?: return@mapNotNull null
                fun str(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val say = str("say")
                val whenText = str("when")
                if (say.isEmpty() || whenText.isEmpty()) return@mapNotNull null
                var id = prefix + str("id").replace(Regex("[^A-Za-z0-9_]"), "_").take(40).ifEmpty { "x" }
                while (!seen.add(id)) id += "_"
                PlanLine(id, whenText, say)
            }
        }
    }
}
