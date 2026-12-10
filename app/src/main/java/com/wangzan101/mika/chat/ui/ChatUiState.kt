// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.i18n.uiLocale
import com.wangzan101.mika.chat.SharedDraft
import com.wangzan101.mika.chat.SharedFile
import com.wangzan101.mika.cap.sandbox.AttachmentFailure
import com.wangzan101.mika.core.agent.QuoteMessage
import com.wangzan101.mika.core.agent.GoalChecklist
import com.wangzan101.mika.core.agent.NoticeTurn
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.learn.memory.MemoryNote
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.learn.skills.SkillNote
import com.wangzan101.mika.settings.Problem
import com.wangzan101.mika.takeover.Takeover
import com.wangzan101.mika.task.SteerNote
import com.wangzan101.mika.task.SteerState
import com.wangzan101.mika.task.QueuedFollowUp
import com.wangzan101.mika.core.agent.AttachedPage
import com.wangzan101.mika.core.screen.user.UserScreenMessage

enum class StepState { Ok, Run, Wait, Dim }

/**
 * One action within a step: what was done ([label], the tool's UI wording, not the tool name), to what, and with what result (effect in the run record).
 * Listed item by item when the step is opened: the row title is a summary; to see what exactly it tapped or typed, look here.
 */
data class StepAction(val label: String, val target: String?, val effect: String?, val failed: Boolean)

/**
 * A row in the execution process, from what was actually done (activities in run events): [title] is what was done (reads merged into "Viewed the chat list in WeChat"),
 * [reason] is the intent the model wrote for that step (empty if none), [subtitle] is the explanation when it failed, normally empty.
 */
data class StepRow(val step: Int, val title: String, val subtitle: String, val state: StepState, val reason: String = "") {
    /** How this step is worded in the UI: the model's own words, or the tool's wording when there are none. */
    val text: String get() = if (shouldHideRawReason(reason)) title else reason.ifEmpty { title }

    companion object {
        /**
         * When the UI language is not Chinese (e.g. the current language is English) and the model ignored the instructions and wrote an intent containing Chinese characters,
         * avoid showing jarring, stiff Chinese in the UI and fall back to the localized action title (e.g. Tap · WeChat).
         * "Looks Chinese" requires Han characters and no kana: written Japanese almost always mixes in kana (particles/inflections), and only kana can separate Japanese from Han characters;
         * otherwise, in a Japanese UI, the Japanese intent the model wrote per the language instruction would be hidden entirely.
         */
        internal fun shouldHideRawReason(reason: String, isChineseLocale: Boolean = uiLocale().language == "zh"): Boolean {
            if (reason.isEmpty()) return false
            if (isChineseLocale) return false
            return reason.any { it in '\u4e00'..'\u9fa5' } && reason.none { it in '\u3040'..'\u30ff' }
        }
    }
}

sealed interface ExchangeStatus {
    data object Working : ExchangeStatus
    data object WaitingUnlock : ExchangeStatus
    /** For a payment takeover, [item]/[amount]/[address] are listed separately on the card. */
    data class NeedsTakeover(
        val reason: String, val message: String,
        val item: String? = null, val amount: String? = null, val address: String? = null,
    ) : ExchangeStatus
    data class NeedsInput(val prompt: String, val options: List<String>?) : ExchangeStatus
    /**
     * Waiting for the user to approve a money-spending operation once (only this one time can be approved); [title] "Needs your OK: <action>", [body] one field per line (app, target, full content, amount).
     * [key] is the ID of this request; the buttons carry it, so taps on an old card don't count.
     */
    /** With [taskWide], the card also offers "Allow for this task" for the same kind. */
    data class NeedsConfirmation(val title: String, val body: String, val key: Int, val taskWide: Boolean = false) : ExchangeStatus
    /** Stopped and waiting; with [resumable], tapping "Continue" goes on, otherwise it continues automatically once the condition is met (the card offers no "Continue"). */
    data class Paused(val why: String, val resumable: Boolean = true) : ExchangeStatus
    /** Not started yet, in the start queue; starts automatically when its turn comes, can only be cancelled. */
    data class Queued(val why: String) : ExchangeStatus
    /**
     * [verified] false means done but couldn't verify, [note] is the reason; no green check then. [unconfirmed] is the places in the answer whose source still wasn't found after checking,
     * listed one by one on the card. [reviewed] false means nothing was checked (chat, or the answer has no checkable value): no mark at all. [evidence] only exists for the "依据:" (Basis:) section the model wrote itself in old records; new answers take the source from the run record (see [evidenceSource]).
     */
    data class Done(
        val answer: String, val evidence: String?, val verified: Boolean = true, val note: String? = null,
        val unconfirmed: List<String> = emptyList(), val reviewed: Boolean = true,
    ) : ExchangeStatus {
        val unverifiedLine: String? get() = when {
            unconfirmed.isNotEmpty() -> tr(R.string.chat_unconfirmed, unconfirmed.joinToString(tr(R.string.list_sep)))
            verified || !reviewed -> null
            else -> note?.let { tr(R.string.chat_unverified_because, it) } ?: tr(R.string.chat_unverified)
        }
    }
    data class Failed(val reason: String) : ExchangeStatus
    /**
     * The user stopped it. [summary] is the wrap-up note added after stopping (what was done, what wasn't finished), used as this turn's answer; null when not written yet or nothing to report.
     * With [summarizing], the wrap-up note is still being written ("Wrapping up what was done…").
     */
    data class Cancelled(val summary: String? = null, val summarizing: Boolean = false) : ExchangeStatus
}

/**
 * A question and answer: the user's message, the execution process, the current state or result. [live] means a task run since the app was opened this time (with steps).
 * [runId] is the run record viewable after the task ends; null while running or when there is no record.
 */
data class Exchange(
    val goal: String,
    val steps: List<StepRow>,
    val status: ExchangeStatus,
    val live: Boolean,
    val runId: String? = null,
    /** While a model request is in flight, only show the status, without disguising the wait as an execution step. */
    val waitingForModel: Boolean = false,
    /** Visible text the model has produced so far for this request; before completion it may become a progress note or the reply. */
    val draft: String? = null,
    /** Memory notes under the result card (remembered / updated / forgot / should I always do it this way). */
    val memoryNotes: List<MemoryNote> = emptyList(),
    /** IDs of the memory items used this time (recorded by the code, not the model's own account). */
    val usedMemory: List<String> = emptyList(),
    /** Skill notes under the result card (learned / not working lately, paused). */
    val skillNotes: List<SkillNote> = emptyList(),
    /** Files this turn exported to "Download/Mika", shown as file cards. */
    val files: List<SharedFile> = emptyList(),
    /** Audio Mika generated this turn and left in the workspace, shown as audio cards. */
    val audios: List<com.wangzan101.mika.core.agent.GeneratedAudio> = emptyList(),
    /** Images Mika generated this turn and left in the workspace, shown as photo cells. */
    val photos: List<com.wangzan101.mika.core.agent.GeneratedPhoto> = emptyList(),
    /** Videos Mika generated this turn and left in the workspace, shown as video cards. */
    val videos: List<com.wangzan101.mika.core.agent.GeneratedVideo> = emptyList(),
    /** Mini apps Mika saved this turn and the batches written into mini apps, shown as mini app cards and the "Recorded in…" row. */
    val miniapps: List<com.wangzan101.mika.core.miniapp.MiniAppMark> = emptyList(),
    /** When following started after the app was opened this time (milliseconds); 0 when unknown. */
    val startedAt: Long = 0L,
    /** Elapsed time computed at the end; null when not ended or the start time is unknown. */
    val elapsedMs: Long? = null,
    /** What has actually been done so far (run events); [steps] is computed from it. */
    val activities: List<RunEvent.Activity> = emptyList(),
    /** What the model wrote for each step (progress note or call intent), by step number. */
    val notes: Map<Int, String> = emptyMap(),
    /** What it's doing right now: the model's words for this step, or progress when doing several steps in a row without the model; empty when there is none. */
    val line: String = "",
    /** The conversation holding the phone while waiting for the phone seat ([line] says it is waiting for it); tapping that row opens it. null when not waiting for the seat or it's unknown who it is. */
    val seatHolder: String? = null,
    /** Steers the user added here while the task was in progress, and where they went. */
    val steers: List<SteerNote> = emptyList(),
    /** Site of the page left running in the background after this turn ended (see [Turn.keptPage]); null if none was kept. */
    val keptPage: String? = null,
    /** The reason that page was later closed ([Turn.keptPageClosed]); null while still open or unknown. */
    val keptPageClosed: String? = null,
    val edited: Boolean = false,
    val editHistory: List<String> = emptyList(),
    /** Actions actually done in each step (by step number): the title is a summary; the details here are shown when a step is opened. */
    val stepActions: Map<Int, List<StepAction>> = emptyMap(),
    val goals: GoalChecklist? = null,
    /**
     * The front desk's reply this turn (when chat goes through the front desk): non-null means this row is a front desk question and answer, drawn as a front desk bubble, without a task card;
     * an empty string means still thinking (draws three dots). When done but the front desk said nothing (only dispatched), no empty bubble is drawn.
     */
    val deskReply: String? = null,
    /** IDs of the tasks the front desk dispatched this turn (or that the report refers to), in order; each gets a task card under this question and answer. */
    val deskTasks: List<String> = emptyList(),
    /** A small tag for when the front desk added to, replied to or cancelled an existing task this turn (shown only while open this time, not persisted to disk). */
    val deskTool: String? = null,
    /** Which voice call this turn was said in ([com.wangzan101.mika.core.agent.Turn.callId]); null for typed chat. */
    val callId: String? = null,
    /** When this turn was saved; null for unsaved (in progress) turns. Calls without speech are ordered into the conversation by it. */
    val atMs: Long? = null,
)

/**
 * The run that has a run record to view. A notification reminder turn ([NoticeTurn]) is written into the conversation directly by Mika and never ran a task; its ID only identifies it:
 * "See how it went", the source and start again in the UI are all based on this, so that turn has none of them (otherwise tapping in would only say "This record has expired").
 * Identifying turns and matching the saved copy ([Exchange.runId] in [ChatViewModel]) still use the original ID.
 */
val Exchange.recordedRun: String? get() = runId?.takeUnless { it.startsWith(NoticeTurn.RUN_PREFIX) || it.startsWith(DeskChatOps.RUN_PREFIX) }

/**
 * Tasks newly dispatched this turn. In a front desk report row (no user words) the first is the one being reported ([deskRef]), not a new dispatch;
 * ones the front desk also dispatched in the report turn come after and count as new. "Tasks in this chat" lists by this.
 */
val Exchange.deskCards: List<String> get() = if (goal.isEmpty()) deskTasks.drop(1) else deskTasks

/** Which task the front desk report row reports on; null when it is not a report. */
val Exchange.deskRef: String? get() = if (goal.isEmpty()) deskTasks.firstOrNull() else null

/** Whether the front desk row draws text: drawn while still thinking (three dots), when it said something, or when the reply failed; when done but it said nothing (only dispatched), no empty bubble. */
internal fun deskReplyShown(ex: Exchange): Boolean =
    ex.deskReply != null && (ex.status == ExchangeStatus.Working || ex.deskReply.isNotBlank() || ex.status is ExchangeStatus.Failed)

/** One line of progress while running: when waiting for you, say what for; while a model request is in flight, only a neutral status; otherwise this step's words, or if none, the most recent thing done. */
fun liveLine(ex: Exchange): String? {
    when (ex.status) {
        is ExchangeStatus.NeedsTakeover -> return tr(R.string.takeover_title)
        is ExchangeStatus.NeedsInput -> return tr(R.string.chat_wait_answer)
        is ExchangeStatus.NeedsConfirmation -> return tr(R.string.chat_wait_approval)
        is ExchangeStatus.Queued -> return tr(R.string.chat_queued)
        else -> Unit
    }
    if (ex.waitingForModel) return tr(R.string.chat_working)
    return ex.line.ifEmpty { null } ?: ex.steps.lastOrNull()?.text
}

/** The small line under a steer message; not written while it has no destination yet. With [paused] the task is waiting for the user, so it says the message takes effect only after the task continues. */
fun steerLabel(state: SteerState, paused: Boolean = false): String? = when (state) {
    SteerState.Pending, SteerState.Withdrawn -> null
    SteerState.Received -> tr(if (paused) R.string.steer_received_paused else R.string.steer_received)
    SteerState.Joined -> tr(R.string.steer_joined)
    SteerState.Next -> tr(R.string.steer_next)
    SteerState.Cancelled -> tr(R.string.steer_cancelled)
}

/**
 * Whether a steer message can be taken back for editing. One sent from the floating capsule carries the screen, and one sent after selecting text on a browser page carries a page note; when taken back, the composer starts with
 * the `[[screen:…]]` line or the lines of page note text. Deleting them loses the screen or page, and editing them breaks page recognition, so these two kinds cannot be edited.
 */
internal fun editableSteer(text: String): Boolean = !UserScreenMessage.has(text) && AttachedPage.parse(text).page == null

/**
 * An attachment that is picked and waits to go out with the next message: content address ([uri]), name and size; it is copied into the conversation workspace only when sent.
 * [photo] ones show as thumbnails above the composer, the rest as small file cards.
 */
data class PendingAttachment(
    val uri: String,
    val name: String,
    val size: Long,
    val photo: Boolean = AttachmentMessage.isPhoto(name),
    val workspaceConversationId: String? = null,
    val workspacePath: String? = null,
)

enum class PipMode { Running, NeedsYou, Done }

/**
 * The picture-in-picture view shows only the frame: state comes only from the border glow (green while working, pulsing orange when it needs you); what you need to do is in the chat card.
 * [closed]: the user closed the small view of this task, leaving only a small button in the bottom right corner (tap it to reopen; it turns orange when it needs you).
 * Closing applies only to this one task; the next task shows the small view as usual.
 */
data class PipUi(
    val visible: Boolean = false,
    val mode: PipMode = PipMode.Running,
    val expanded: Boolean = false,
    val closed: Boolean = false,
)

enum class ComposerMode {
    /** No task; what is sent starts a new task. */
    Idle,
    /** A task started directly in this conversation is running (started with attachments, or from an old conversation): with nothing typed there is a stop button; typed text still goes to the front desk. */
    Busy,
    /** The agent is waiting for an answer; what is sent is the answer. */
    Answer,
}

/** While a task is running and a follow-up is sent from the floating capsule, who gets it: the current task (taken along in its next step), or the next task in this conversation (the chat screen goes through the front desk and no longer uses this). */
enum class FollowUpMode { Steer, Queue }

data class ChatUi(
    val conversationId: String? = null,
    val exchanges: List<Exchange> = emptyList(),
    /** ID of the project group it belongs to; before a new conversation sends its first message it is kept only in the draft/UI state, and written to the side file when the first message is sent. */
    val projectId: String? = null,
    /** The main model for the next task in this conversation; before the first message is sent, the choice stays only in the UI process. */
    val mainModel: MainModelUi = MainModelUi(),
    /** The conditions that were missing when the last send was blocked; empty means it was not blocked. */
    val blocked: List<Problem>? = null,
    val pip: PipUi = PipUi(),
    val composer: ComposerMode = ComposerMode.Idle,
    /** The next tasks explicitly queued in this conversation that have not started yet (in order); removed from here once started or cancelled. */
    val queued: List<QueuedFollowUp> = emptyList(),
    /** Tasks the front desk of this conversation has dispatched and the stage of each (in dispatch order); the ones in progress show in the "On it" bar above the composer, each matching one card in the conversation. */
    val deskTasks: List<com.wangzan101.mika.core.frontdesk.DeskTaskView> = emptyList(),
    val takeoverStage: Takeover.Stage = Takeover.Stage.None,
    /** The attachment button next to the composer appears only when the sandbox is ready. */
    val attachEnabled: Boolean = false,
    val input: String = "",
    val attachments: List<PendingAttachment> = emptyList(),
    /** Attachments are being copied into the workspace (when sending). */
    val importing: Boolean = false,
    /** Attachments that were not accepted (too large or unreadable); no notice when empty. */
    val rejectedAttachments: List<AttachmentFailure> = emptyList(),
    /** How many were not added because they went over the number allowed at once ([AttachTray.LIMIT]); no notice when 0. */
    val overLimit: Int = 0,
    /** Content a system share just prefilled into a new conversation; only shown in the composer, never starts a task. */
    val sharedDraft: SharedDraft? = null,
    /** When the current conversation already has a draft, a system share received in the background waits here until the user confirms replacing it or cancels. */
    val pendingSharedDraft: SharedDraft? = null,
    /** The quote above the composer that goes out with the next message (long-press a message and pick "Quote"); null when there is none. Kept with the conversation draft. */
    val quote: QuoteMessage.Quote? = null,
    /** Active in-place edit session for a previously sent user message (`u<turn>`). */
    val editing: EditingMessage? = null,
) {
    /** The task is operating on the background virtual display right now (the hint line above the composer): the display was opened, it is working, and it is not waiting for you or for an unlock. */
    val operatingPhone: Boolean
        get() = pip.visible && pip.mode == PipMode.Running && exchanges.lastOrNull()?.status == ExchangeStatus.Working
}

data class ComposerDraft(
    val input: String = "",
    val attachments: List<PendingAttachment> = emptyList(),
    val quote: QuoteMessage.Quote? = null,
    val sharedDraft: SharedDraft? = null,
    val importing: Boolean = false,
    val rejected: List<AttachmentFailure> = emptyList(),
    val overLimit: Int = 0,
    val projectId: String? = null,
) {
    val hasContent: Boolean get() = input.isNotEmpty() || attachments.isNotEmpty() || quote != null || importing || rejected.isNotEmpty()
    fun applyTo(ui: ChatUi) = ui.copy(input = input, attachments = attachments, quote = quote,
        sharedDraft = sharedDraft, importing = importing,
        rejectedAttachments = rejected, overLimit = overLimit, projectId = projectId ?: ui.projectId)
}

internal fun ChatUi.draft() = ComposerDraft(input, attachments, quote, sharedDraft,
    importing, rejectedAttachments, overLimit, projectId)

data class EditingMessage(
    val turnIndex: Int,
    val originalGoal: String,
    val previewText: String,
    val hasLaterTurns: Boolean,
    val hasReply: Boolean,
    val hasNonTextPayload: Boolean,
    val stashedDraft: ComposerDraft,
)

/**
 * Rebuild the UI in one place when switching conversations: the task and the input belong to each conversation, while the attachment button capability belongs to the device and is not lost on rebuild.
 * Every switch path goes through here, then restores the target conversation's own draft. A system share can explicitly fill in its own text and attachments.
 * An in-place edit also belongs to the original conversation: switching ends the edit, and the draft from before the edit is already kept in the original conversation by [ChatSession.keepDraft].
 */
internal fun ChatUi.rebuildForConversation(
    conversationId: String?,
    exchanges: List<Exchange> = emptyList(),
    takeoverStage: Takeover.Stage = Takeover.Stage.None,
    input: String = "",
    sharedDraft: SharedDraft? = null,
    attachments: List<PendingAttachment> = emptyList(),
    projectId: String? = null,
) = copy(
    conversationId = conversationId,
    exchanges = exchanges,
    projectId = projectId,
    blocked = null,
    pip = PipUi(),
    composer = ComposerMode.Idle,
    input = input,
    queued = emptyList(),
    deskTasks = emptyList(),
    takeoverStage = takeoverStage,
    attachments = attachments,
    importing = false,
    rejectedAttachments = emptyList(),
    overLimit = 0,
    sharedDraft = sharedDraft,
    pendingSharedDraft = null,
    quote = null,
    editing = null,
)
