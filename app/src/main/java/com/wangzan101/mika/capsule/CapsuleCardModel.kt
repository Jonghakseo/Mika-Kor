// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.capsule

import com.wangzan101.mika.R
import com.wangzan101.mika.cap.web.KeptPage
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.i18n.trPlural
import com.wangzan101.mika.task.ConfirmationCopy
import com.wangzan101.mika.task.ConfirmationNotifier
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.chat.ui.Exchange
import com.wangzan101.mika.chat.ui.ExchangeStatus
import com.wangzan101.mika.settings.ui.StatusCopy

/**
 * One item in the card: [kind]/[line] match how the capsule describes that item; [startedAt] is set while running or waiting for a condition (to show elapsed time);
 * [ahead]/[behind] are how many items are queued before and after it for takeover (the main screen hands over one app at a time).
 */
data class CardRun(
    val run: CapsuleRun,
    val kind: CapsuleKind,
    val line: String,
    val startedAt: Long? = null,
    val ahead: Int = 0,
    val behind: Int = 0,
)

/**
 * What the card shows right now: the card shows one item, not a list (how it is picked: see [CapsuleCards.of]). If that item is currently operating an app or web page it is the task card ([Detail]),
 * otherwise the conversation card of its conversation ([Chat]); with no task (the setting is "Always") it is also a conversation card, without a task.
 */
sealed interface CardView {
    /** Task card: small view, steps, what you need to do and buttons. */
    data class Detail(val run: CardRun, val content: CardContent) : CardView

    /**
     * Conversation card: the back-and-forth of conversation [conversationId] (see [ChatThread]). With a [run] it is the conversation that item belongs to, and [content] is its current state
     * (when you need to answer or approve, the buttons are fixed below the conversation). Without a task it is the idle card: it continues the conversation the user is in right now ([current]), or, with no record of that, the most recent
     * one ([title] is its title); with [fresh] it is a new chat; with no conversation at all [conversationId] is null and only a new chat can be started.
     */
    data class Chat(
        val conversationId: String?,
        val run: CardRun? = null,
        val content: CardContent? = null,
        val title: String? = null,
        val fresh: Boolean = false,
        /**
         * The user is in this conversation in the app right now (see [CapsuleIdle]): a finished item still lingering in another conversation does not take the card over.
         * The catch-all "continue the most recent conversation" card has false.
         */
        val current: Boolean = false,
    ) : CardView {
        /** Which conversation the card lists and which conversation sent messages go to: null for a new chat on the idle card (the caller opens a new one). */
        val target: String? get() = if (fresh) null else conversationId
    }

    /** The page kept running in the background: live view, how long until it closes automatically, which conversation it came from, "Open chat" and "Close page". No composer. */
    data class Kept(val page: KeptPage) : CardView
}

/** Who receives the text in the composer at the bottom of the card: steer the running task, answer Mika's question, continue in the same conversation, start talking when idle. */
enum class CardInputKind { Steer, Answer, Continue, Start }

data class CardInput(val hint: String, val kind: CardInputKind)

/** Content placed in the details by state; every button maps to an existing action of the task service. */
sealed interface CardContent {
    /** Working: the steps done so far (at most [CapsuleCards.STEPS]), the last one is what is being done now; stop sits right of the composer. */
    data class Working(val steps: List<String>) : CardContent

    /**
     * Needs you to take over: [need] is the "Needs you: ..." line, [body] is why (the model's words, plus item, amount and address for a payment);
     * when queued behind another takeover [canTakeOver] is false and [queueLine] states the order.
     */
    data class Takeover(val need: String, val body: String, val queueLine: String?, val canTakeOver: Boolean) : CardContent

    /** Needs your approval for an action that spends money (can only be approved this once): same wording and ID [key] as the confirmation card in the chat screen. */
    /** With [taskWide] it also offers "allow the same kind for this task". */
    data class Confirm(val title: String, val body: String, val key: Int, val taskWide: Boolean = false) : CardContent

    /** Mika asks you: given [options] they are listed as buttons; an answer without options is typed in Mika (input in the card comes in a later step). */
    data class Question(val prompt: String, val options: List<String>) : CardContent

    /** Waiting for a condition: why it stopped; with [resumable] it offers "Continue". */
    data class Held(val why: String, val resumable: Boolean) : CardContent

    /** Done / Didn't get done / Stopped: the answer is in the conversation card's back-and-forth. */
    data class Result(val kind: CapsuleKind) : CardContent
}

/** Pure logic of the card content: which item to pick, task card or conversation card, what each state shows, which steps to take. */
object CapsuleCards {
    /** Maximum number of steps kept while working (only to bound memory): that part of the card is as tall as the small view, and older steps that do not fit scroll up. */
    const val STEPS = 50

    val QUEUED_AHEAD: String get() = tr(R.string.card_queued_ahead)

    /**
     * Which item to show when expanded (just one, no list, and no switching inside the card; if other things are happening at the same time, look at Mika's chat screen):
     * first the task of the conversation that a message was just sent to from the card ([follow]) (in-progress ones first), so the user sees the answer in the card;
     * otherwise the first in the order of [runs]: [CapsuleModel.cardRuns] already puts the ones that need you (takeover, approve, answer) first, then in-progress ones,
     * and last the ones that just finished and have not disappeared yet; if there are none and the page left behind after a task is still running in the background ([kept]), that is the card,
     * and if not that either, [idle] (null means collapse). Whether the picked item gets a task card or a conversation card: see [taskCard].
     *
     * When [idle] is the conversation the user is in right now ([CardView.Chat.current]), a finished, still lingering result in another conversation does not take the card over:
     * otherwise, after starting a new chat in the chat screen, opening the capsule would still show the previous conversation's result card. A finished item in the followed conversation ([follow]) is not covered by this and still shows its result as before.
     */
    fun of(runs: List<CardRun>, follow: String? = null, idle: CardView.Chat? = null, kept: KeptPage? = null): CardView? {
        val pick = follow?.let { f ->
            runs.firstOrNull { it.run.conversationId == f && it.kind.active } ?: runs.firstOrNull { it.run.conversationId == f }
        } ?: runs.firstOrNull()
        // Only pushes out "a finished item still lingering in another conversation" (except the followed conversation); with no item at all, the page left behind is still its card as before (see the kept path)
        val elsewhere = idle?.current == true && pick != null && !pick.kind.active && pick.run.conversationId != idle.conversationId &&
            pick.run.conversationId != follow
        if (elsewhere) return idle
        pick ?: return kept?.let(CardView::Kept) ?: idle
        return if (taskCard(pick)) CardView.Detail(pick, content(pick))
            else CardView.Chat(pick.run.conversationId, pick, content(pick))
    }

    /**
     * By the current state, not the history: an item not yet finished that is currently operating an app or web page ([CapsuleRun.onScreen]) gets a task card;
     * everything else (plain chat, finished ones, including those that operated an app and replied when done) gets a conversation card.
     */
    fun taskCard(r: CardRun): Boolean = r.kind.active && r.run.onScreen

    val HINT_STEER: String get() = tr(R.string.chat_placeholder_busy)
    val HINT_ANSWER: String get() = tr(R.string.card_hint_answer)
    val HINT_CONTINUE: String get() = tr(R.string.card_hint_continue)
    val HINT_START: String get() = tr(R.string.chat_empty_prompt)

    /** Whether the card has a composer at the bottom and who receives it: none when you need to take over or approve (deal with that first); on the idle card it starts talking. */
    fun input(card: CardView): CardInput? = when (card) {
        is CardView.Chat -> card.content?.let(::inputFor) ?: CardInput(HINT_START, CardInputKind.Start).takeIf { card.run == null }
        is CardView.Detail -> inputFor(card.content)
        is CardView.Kept -> null
    }

    private fun inputFor(content: CardContent): CardInput? = when (content) {
        is CardContent.Working, is CardContent.Held -> CardInput(HINT_STEER, CardInputKind.Steer)
        is CardContent.Question -> CardInput(HINT_ANSWER, CardInputKind.Answer)
        is CardContent.Result -> CardInput(HINT_CONTINUE, CardInputKind.Continue)
        is CardContent.Takeover, is CardContent.Confirm -> null
    }

    /**
     * Which conversation the text in the card's composer (with any captured screen) goes to: for a task card or a conversation card with a task, the conversation that item belongs to; for the idle card, the conversation it continues;
     * null when a new chat was chosen or there is no conversation yet (the caller opens a new one).
     */
    fun conversationOf(card: CardView): String? = when (card) {
        is CardView.Detail -> card.run.run.conversationId
        is CardView.Chat -> card.run?.run?.conversationId ?: card.target
        is CardView.Kept -> card.page.conversationId
    }

    /** Which item the stop key right of the composer stops while the task is still in progress (working, Mika asking you, waiting for a condition); null otherwise. */
    fun stopKey(card: CardView): String? {
        val (run, content) = when (card) {
            is CardView.Detail -> card.run to card.content
            is CardView.Chat -> (card.run ?: return null) to (card.content ?: return null)
            is CardView.Kept -> return null
        }
        val live = content is CardContent.Working || content is CardContent.Question || content is CardContent.Held
        return run.run.key.takeIf { live }
    }

    fun content(r: CardRun): CardContent {
        val ex = r.run.exchange
        return when (val s = r.run.state) {
            is TaskState.WaitingTakeover -> CardContent.Takeover(
                need = r.line,
                body = listOfNotNull(s.message.trim().ifEmpty { null }, StatusCopy.paymentLines(s.item, s.amount, s.address)).joinToString("\n"),
                queueLine = when {
                    r.ahead > 0 -> QUEUED_AHEAD
                    r.behind > 0 -> trPlural(R.plurals.capsule_behind, r.behind)
                    else -> null
                },
                canTakeOver = r.ahead == 0 && r.kind == CapsuleKind.NeedTakeover,
            )
            is TaskState.WaitingConfirmation -> (ex?.status as? ExchangeStatus.NeedsConfirmation)
                ?.let { CardContent.Confirm(it.title, it.body, it.key, it.taskWide) }
                // Before this question and answer has been worked out (following has just started), use the package name instead of the app name
                ?: CardContent.Confirm(
                    ConfirmationCopy.title(s.request), ConfirmationCopy.detail(s.request, s.request.app),
                    ConfirmationNotifier.requestKey(s), s.taskWide,
                )
            is TaskState.WaitingInput -> CardContent.Question(s.prompt.trim(), s.options.orEmpty().filter(String::isNotBlank))
            is TaskState.Held -> CardContent.Held(s.reason.why.trim().ifEmpty { tr(R.string.capsule_hold) }, s.reason.resumable)
            is TaskState.Succeeded -> CardContent.Result(CapsuleKind.Done)
            is TaskState.Failed -> CardContent.Result(CapsuleKind.Failed)
            TaskState.Cancelled -> CardContent.Result(CapsuleKind.Cancelled)
            else -> CardContent.Working(steps(ex, r.line))
        }
    }

    /** The latest [STEPS] steps (oldest first): what was actually done (same wording as the steps in the chat screen), with the current activity line appended when it differs from the last step. */
    fun steps(ex: Exchange?, line: String): List<String> {
        val done = ex?.steps.orEmpty().map { it.text }
        val all = if (line.isNotBlank() && done.lastOrNull() != line) done + line else done
        return all.takeLast(STEPS)
    }

    /** Small text at the top of the card saying what state this item is in. */
    fun status(kind: CapsuleKind): String = when (kind) {
        CapsuleKind.HandedOver -> tr(R.string.capsule_handed_over)
        CapsuleKind.NeedTakeover -> tr(R.string.takeover_title)
        CapsuleKind.NeedConfirm -> tr(R.string.chat_wait_approval)
        CapsuleKind.NeedAnswer -> tr(R.string.chat_wait_answer)
        CapsuleKind.NeedStep -> tr(R.string.takeover_title)
        CapsuleKind.Held -> tr(R.string.capsule_hold)
        CapsuleKind.Running -> tr(R.string.capsule_running)
        CapsuleKind.Done -> tr(R.string.capsule_done)
        CapsuleKind.Failed -> tr(R.string.capsule_failed)
        CapsuleKind.Cancelled -> tr(R.string.capsule_stopped)
        CapsuleKind.KeptPage -> tr(R.string.kept_capsule)
        CapsuleKind.Notice -> tr(R.string.notice_hint_title)
        CapsuleKind.Idle -> "Mika"
    }

    /** Whether this content gets the virtual display small view beside it (the item also needs to actually have a frame): yes while working, needing you to take over, or waiting for a condition. */
    fun showsScreen(content: CardContent): Boolean =
        content is CardContent.Working || content is CardContent.Takeover || content is CardContent.Held
}
