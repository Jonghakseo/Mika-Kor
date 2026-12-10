// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.calls

import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.frontdesk.DeskBackground
import com.wangzan101.mika.core.frontdesk.DeskPrompt
import com.wangzan101.mika.core.frontdesk.DeskTaskPhase
import com.wangzan101.mika.core.frontdesk.DeskTools
import com.wangzan101.mika.core.frontdesk.deskPhaseOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Where the question was delivered: a notification popped up (also in the conversation), only in the conversation (the notification could not be posted), or nowhere. */
enum class OwnerReach { Notified, InConversation, Unreachable }

/** Channel for asking the owner during a call: written into the conversation this call belongs to, and a notification that can be replied to directly is posted at the same time. */
interface OwnerAsk {
    /** Sends [question] to the owner; when the owner replies (in the conversation or the notification), [onReply] is called with the text; the first one counts. */
    fun ask(question: String, onReply: (String) -> Unit): OwnerReach

    /** Withdraws the unanswered question and its notification; late replies no longer call back after this. */
    fun cancel()
}

/**
 * The front desk inside AI calls: the other end of the call is a third party, so it has only one tool, [DeskTools.ASK_OWNER] (ask the owner),
 * with no dispatch, supplement or cancel, and no query tools; the user's front desk tool names are always unsupported here, and the user front desk's executor is never used.
 *
 * The owner's replies and the owning task's state are only given to the model to relay, never read verbatim to the other party:
 * - Replies use [cue] (a hint that the model reads and continues from); if not said (interrupted), resend once; if not said either time, keep it, and the model gets it as the result of its next ask.
 * - When the protocol can't take hints ([canCue] false): replies are always kept, and both the ask result and the prompt state plainly that replies won't arrive by themselves and another ask is needed to fetch them;
 *   if still unanswered when asking again it is still_waiting (not busy). Replies not yet fetched at hang-up are handed to [unrelayed] and recorded in the call record.
 * - State: standard calls get it as a trailing note each turn ([Companion.background]); realtime calls write it into the prompt at the start, and push changes as background via [context] afterwards,
 *   and when that can't be pushed it is only carried in ask results.
 */
class PhoneDesk(
    private val ownerTask: () -> StateFlow<TaskState>?,
    private val ask: OwnerAsk,
    private val cue: (text: String, ended: (spoken: Boolean) -> Unit) -> Boolean = { _, _ -> false },
    private val context: (text: String) -> Boolean = { false },
    /** Whether this call's protocol can take hints ([cue]); when it can't, replies won't arrive by themselves, so the model asks again to fetch them. See [canCue]. */
    private val canCue: Boolean = true,
    private val languageTag: String? = null,
    private val unrelayed: (reply: String) -> Unit = {},
) {
    private val lock = Any()
    private var pending = false
    private var closed = false
    /** The owner's reply that has not yet been handed to the model. */
    private var held: String? = null
    private val ended = CompletableDeferred<Unit>()

    suspend fun execute(name: String, args: JsonObject): JsonObject {
        if (name != DeskTools.ASK_OWNER) return status("unsupported")
        val question = (args["question"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            ?.take(MAX_QUESTION_CHARS)
        if (question.isNullOrEmpty()) return status("invalid_arguments")
        synchronized(lock) {
            if (closed) return unavailable()
            held?.let { reply ->
                held = null
                return result("owner_replied", "The owner has answered. Relay it to the caller in your own words; never read it out verbatim.") {
                    put("reply", reply)
                }
            }
            if (pending) {
                // When hints can't be taken, asking again is to fetch the reply: not answered yet, which does not count as busy
                return if (canCue) result("busy", "Still waiting for the owner. Ask the caller to hold on a moment, or offer to get back to them.")
                else result("still_waiting", "No answer from the owner yet. Ask the caller to hold on a moment, or offer to get back to them; " +
                    "call ask_owner again a little later to collect the answer.")
            }
            pending = true
        }
        // Only accept the reply to this one question: once it has replied, take nothing more
        var answered = false
        val reach = ask.ask(question) { reply ->
            val relay = synchronized(lock) {
                if (closed || answered) return@synchronized false
                answered = true
                pending = false
                true
            }
            if (relay && reply.isNotBlank()) relay(reply.trim(), attemptsLeft = 2)
        }
        return when (reach) {
            OwnerReach.Unreachable -> {
                synchronized(lock) { pending = false }
                unavailable()
            }
            OwnerReach.Notified -> result("asked", "Tell the caller you are checking and will reply shortly. " + collectHint())
            OwnerReach.InConversation -> result("asked", "The owner may not see this right away. Tell the caller you have " +
                "passed the question on; if no answer comes during this call, say the owner will get back to them. " + collectHint())
        }
    }

    /** How the reply arrives: if the call can take hints, it arrives as a hint; if not, the model has to ask again to fetch it. */
    private fun collectHint() = if (canCue) "The owner's answer will reach you as a note; relay it in your own words."
    else "The owner's answer will NOT arrive by itself: call ask_owner again to collect it when the caller is waiting " +
        "or after a short while, then relay it in your own words."

    /** The current state of the task this call belongs to, in one sentence; null when there is no owning task. */
    fun ownerTaskLine(): String? = renderOwnerTask(ownerTask()?.value, languageTag)

    /**
     * Realtime call: the opening state is already in the prompt; after that, when the state changes (a change at the level of working → done, not every step), push one sentence as background, without making the model speak because of it.
     * Does not return until [close].
     */
    suspend fun pushOwnerTaskChanges() {
        val flow = ownerTask() ?: return
        val cueMark = cueMarkFor(languageTag)
        coroutineScope {
            val watcher = launch {
                flow.map { renderOwnerTask(it, languageTag) }.distinctUntilChanged().drop(1).collect { line ->
                    if (line != null && !isClosed()) context(cueMark + line)
                }
            }
            ended.await()
            watcher.cancel()
        }
    }

    /** Call ended: withdraw the pending question and notification, stop forwarding late replies; replies not yet handed to the model are written to the call record. */
    fun close() {
        val left = synchronized(lock) {
            if (closed) return
            closed = true
            pending = false
            held.also { held = null }
        }
        ask.cancel()
        ended.complete(Unit)
        left?.let(unrelayed)
    }

    private fun isClosed() = synchronized(lock) { closed }

    private fun relay(reply: String, attemptsLeft: Int) {
        if (attemptsLeft <= 0) return hold(reply)
        if (isClosed()) return unrelayed(reply)
        if (!canCue) return hold(reply)
        val accepted = cue(replyCue(reply, languageTag)) { spoken -> if (!spoken) relay(reply, attemptsLeft - 1) }
        // The protocol has no hint input: resending is useless, keep it for the next ask
        if (!accepted) hold(reply)
    }

    private fun hold(reply: String) {
        val stored = synchronized(lock) {
            if (closed) false else { held = reply; true }
        }
        if (!stored) unrelayed(reply)
    }

    private fun status(value: String) = buildJsonObject { put("status", value) }

    private fun result(status: String, next: String, extra: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        put("status", status)
        extra()
        put("next", next)
        ownerTaskLine()?.let { put("owner_task", it) }
    }

    private fun unavailable() = result("unavailable",
        "The owner can't be reached right now. Don't commit to anything; offer to get back to the caller later.")

    companion object {
        /** Start of the hint: tells the model this is not what the other party said, and not to read it out verbatim. */
        const val CUE_MARK = "[Mika 给你的提示，不是对方说的话，不要照念] "
        const val CUE_MARK_EN = "[Mika hint for you, not spoken by the other party; do not read verbatim] "
        const val OWNER_TASK_PREFIX = "这通电话所属的任务："
        const val OWNER_TASK_PREFIX_EN = "Call task status: "
        const val MAX_QUESTION_CHARS = 300

        private fun isChinese(languageTag: String?): Boolean =
            languageTag == null || CallPolicy.isChineseLanguage(languageTag)

        fun cueMarkFor(languageTag: String? = null): String =
            if (isChinese(languageTag)) CUE_MARK else CUE_MARK_EN

        /** The hint that hands the owner's reply to the model. */
        fun replyCue(reply: String, languageTag: String? = null): String =
            if (isChinese(languageTag)) CUE_MARK + "主人回复了你刚才的请示：「" + reply + "」。用你自己的话简短转告对方。"
            else CUE_MARK_EN + "The owner replied to your question: \"" + reply + "\". Relay this briefly in your own words."

        /** Trailing note for standard calls: reads the current state of [owner] once before each model call; kept out of the system prompt (to keep the cached prefix). */
        fun background(owner: StateFlow<TaskState>, languageTag: String? = null): DeskBackground =
            DeskBackground { renderOwnerTask(owner.value, languageTag) }

        fun renderOwnerTask(state: TaskState?, languageTag: String? = null): String? = state?.let {
            if (isChinese(languageTag)) {
                OWNER_TASK_PREFIX + when (deskPhaseOf(it)) {
                    DeskTaskPhase.Running -> "进行中"
                    DeskTaskPhase.Queued -> "排队中"
                    DeskTaskPhase.NeedsYou -> "等主人处理"
                    DeskTaskPhase.Done -> "已完成"
                    DeskTaskPhase.Failed -> "没做成"
                    DeskTaskPhase.Cancelled -> "已取消"
                }
            } else {
                OWNER_TASK_PREFIX_EN + when (deskPhaseOf(it)) {
                    DeskTaskPhase.Running -> "Running"
                    DeskTaskPhase.Queued -> "Queued"
                    DeskTaskPhase.NeedsYou -> "Waiting for owner"
                    DeskTaskPhase.Done -> "Completed"
                    DeskTaskPhase.Failed -> "Failed"
                    DeskTaskPhase.Cancelled -> "Cancelled"
                }
            }
        }

        /**
         * System prompt for phone calls: the existing phone prompt ([phonePrompt], with the call rules and this call's task) first, then the front desk instructions.
         * [openingOwnerTask] is given only for realtime calls (task state at the opening); standard calls get the state through the trailing note, so the prompt stays byte-identical.
         */
        fun systemPrompt(
            phonePrompt: String,
            task: CallTaskBrief?,
            openingOwnerTask: String?,
            canCue: Boolean = true,
            languageTag: String? = null,
        ): String {
            val chinese = isChinese(languageTag)
            val brief = buildString {
                if (chinese) {
                    append(task?.let { "目标：" + it.goal } ?: "本通电话没有交代具体目标。")
                    task?.questions?.takeIf { it.isNotEmpty() }?.let { append("\n必问事项：").append(it.joinToString("；")) }
                    openingOwnerTask?.let { append('\n').append(it) }
                    append('\n').append(if (canCue) RELAY_BY_CUE else RELAY_BY_ASKING)
                } else {
                    append(task?.let { "Goal: " + it.goal } ?: "No specific goal was provided for this call.")
                    task?.questions?.takeIf { it.isNotEmpty() }?.let { append("\nQuestions to ask: ").append(it.joinToString("; ")) }
                    openingOwnerTask?.let { append('\n').append(it) }
                    append('\n').append(if (canCue) RELAY_BY_CUE_EN else RELAY_BY_ASKING_EN)
                }
            }
            return phonePrompt + "\n\n" + DeskPrompt.phone(brief, if (chinese) POLICY else POLICY_EN)
        }

        private const val POLICY = "以上文的通话规则和授权边界为准；与上文冲突时从严。"
        private const val POLICY_EN = "Follow the call rules and authorization boundaries above; if anything conflicts, apply the stricter rule."

        /**
         * Whether this call can hand a hint to the model and have it carry on speaking: standard calls (recorded as a turn in the model history) and realtime protocols that can add a system text item (add one, then ask it to respond) can;
         * the duplex dialogue protocol can only hand the model speech_text_buffer, which is read out verbatim, so it cannot. Keep in line with each session's sendCue.
         */
        fun canCue(standard: Boolean, protocol: CallVoiceProtocol): Boolean = standard || protocol == CallVoiceProtocol.OPENAI_REALTIME

        /** Calls that can take hints: the reply arrives by itself. */
        const val RELAY_BY_CUE = "主人的回复会以「[Mika 给你的提示…]」开头的提示送到你这里：用你自己的话转告对方，不要照念提示。"
        const val RELAY_BY_CUE_EN = "The owner's reply will arrive as a hint starting with \"[Mika hint for you...]\"; relay it in your own words without reading the hint verbatim."

        /** Calls that cannot take hints: the reply does not arrive by itself; ask again to fetch it. */
        const val RELAY_BY_ASKING = "主人的回复不会自己送到你这里：请示之后，对方在等或过一会儿，再调用一次请示主人去取；" +
            "结果是 owner_replied 就用你自己的话转告对方，是 still_waiting 就请对方稍等或说回头答复。"
        const val RELAY_BY_ASKING_EN = "The owner's reply will not arrive automatically: after asking, if the other party is waiting or after a brief pause, call ask_owner again to collect it; if the status is owner_replied, relay it in your own words, and if it is still_waiting, ask them to hold or offer to follow up later."
    }
}
