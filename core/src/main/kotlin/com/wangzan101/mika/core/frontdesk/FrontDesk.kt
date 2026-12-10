// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.frontdesk

import com.wangzan101.mika.core.agent.TaskState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The phase a task is in, as the front desk sees it. */
enum class DeskTaskPhase { Running, Queued, NeedsYou, Done, Failed, Cancelled }

/** At most this many recent progress lines are kept for tasks in progress or needing you. */
const val DESK_RECENT_LINES = 3

/** At most this many steps are kept for a task's whole course (shown when the progress bar is expanded); older ones are dropped. */
const val DESK_STEPS_MAX = 60

/** One step a task went through: [text] has details stripped and is truncated, [atMs] is when this step was first seen. */
data class DeskStep(val text: String, val atMs: Long)

/**
 * What a task is waiting for the user to do right now: when [action] is null, it is asking a question ([prompt]; when [options] is not empty, these are the choices);
 * otherwise the user has to act (confirm, take over, satisfy a prerequisite), and [prompt] is the explanation the task gave (may be absent). [prompt] is the original text, not stripped or truncated.
 */
data class DeskNeed(val prompt: String?, val options: List<String>? = null, val action: ActionKind? = null)

/**
 * One task listed by the front desk: [line] is the current sentence (details stripped), [position] is the queue position when queued (starting from 1);
 * [recent] is the last few distinct progress lines while in progress or needing you (details stripped, newest last, at most [DESK_RECENT_LINES]).
 * [goal] is the words handed to the background; [startedAt] is when work started (null while queued); [steps] is every step taken so far
 * (at most [DESK_STEPS_MAX], newest last); [need] is what it is waiting for you to do when it needs you; [updatedAt] is when it last changed.
 */
data class DeskTaskView(
    val taskId: String,
    val title: String,
    val state: DeskTaskPhase,
    val line: String?,
    val position: Int?,
    val recent: List<String> = emptyList(),
    val goal: String? = null,
    val startedAt: Long? = null,
    val steps: List<DeskStep> = emptyList(),
    val need: DeskNeed? = null,
    val updatedAt: Long = 0L,
    /** While waiting for a phone seat, the conversation occupying the phone: tapping this line jumps there; null when not waiting for a seat. */
    val jumpTo: String? = null,
)

/**
 * The front desk that stays with one conversation: subscribes by task ID to each task it dispatched, queues the changes worth telling (see [DeskEvents], [ReportPolicy])
 * in the order they happened, and hands them one by one to the entry point currently attached, [DeskSurface]; when no entry point is online, to [DeskSink].
 * The front desk itself does not speak and holds no model: how to say it is up to each entry point.
 *
 * Delivery rules: only one at a time, and the next is sent only after the previous one is delivered (the entry point has finished speaking); when an entry point is interrupted midway, that report goes to the entry point that attaches next,
 * or to the sink if no new entry point comes; each report is delivered exactly once.
 */
class FrontDesk(
    private val conversationId: String,
    private val scope: CoroutineScope,
    private val tasks: DeskTaskPort,
    private val ledger: DeskLedger,
    private val policy: ReportPolicy,
    private val sink: DeskSink,
    /** The clock used to time each step; replaced with a fake one in tests. */
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val reports = Channel<DeskReport>(Channel.UNLIMITED)
    private val tracked = HashSet<String>()
    private val views = MutableStateFlow<List<DeskTaskView>>(emptyList())

    private val current = MutableStateFlow<DeskSurface?>(null)
    private val surface: DeskSurface? get() = current.value

    /** The entry point currently attached; null after it disconnects. Other entry points can use this to attach when it is free, without grabbing one in use (such as a call). */
    val attached: StateFlow<DeskSurface?> = current.asStateFlow()

    /** Tasks the front desk has dispatched in this conversation and the phase of each, in dispatch order; finished ones stay in the list, marked with their terminal state. */
    val active: StateFlow<List<DeskTaskView>> = views.asStateFlow()

    init {
        scope.launch { for (report in reports) deliver(report) }
    }

    /** Attach an entry point (replacing the one attached before); closing the returned handle detaches it, and later reports go to the sink. */
    fun attach(surface: DeskSurface): AutoCloseable {
        current.value = surface
        return AutoCloseable { current.compareAndSet(surface, null) }
    }

    /** Start following a task that was just dispatched (the dispatcher already recorded it in the ledger at dispatch time); each task is followed only once, unknown IDs are ignored. */
    fun track(taskId: String, title: String) {
        follow(taskId, title, report = true)
    }

    /** Whether this task is among the ones this front desk follows (handed to it after dispatch, or picked back up when the conversation was reopened). */
    fun tracks(taskId: String): Boolean = synchronized(tracked) { taskId in tracked }

    /**
     * The user answers the question this task is asking directly in the UI (tapped an option on the question card); tasks this front desk does not follow are not accepted.
     * Returns whether the task accepted it.
     */
    fun answer(taskId: String, words: String): Boolean = tracks(taskId) && tasks.answer(taskId, words)

    /** The user tapped stop for this task in the UI; tasks this front desk does not follow are not accepted. Returns whether it stopped. */
    fun cancel(taskId: String): Boolean = tracks(taskId) && tasks.cancel(taskId)

    /**
     * When the conversation is reopened, pick back up the tasks dispatched before: restore the ledger, resubscribe to those still running and report only later changes;
     * those already finished are only marked with their terminal state and not reported again.
     */
    fun restore(entries: List<DeskTaskEntry>) {
        for (entry in entries) {
            if (ledger.get(entry.taskId) == null) ledger.add(entry)
            follow(entry.taskId, entry.title, report = false)
        }
    }

    /** When [report] is false, the current state is only used to mark the phase, not reported as a change (when picking back up, these were said long ago). */
    private fun follow(taskId: String, title: String, report: Boolean) {
        val states = tasks.state(taskId) ?: return
        synchronized(tracked) { if (!tracked.add(taskId)) return }
        val current = states.value
        updateView(taskId, title, current)
        // When picking back up, finished ones only get their terminal state marked; one that finished right after dispatch (failed quickly) reports this one as usual.
        if (!report && current is TaskState.Terminal) return
        scope.launch {
            var previous: TaskState? = if (report) null else current
            // Only say "started" if it was queued: for one that started right at dispatch, the dispatch result already told the user it is being worked on, saying it again is a repeat.
            var queued = phaseOf(taskId, current) == DeskTaskPhase.Queued
            // Stop subscribing once the terminal state arrives; later changes in the state flow are ignored.
            states.transformWhile { emit(it); it !is TaskState.Terminal }.collect { next ->
                val event = DeskEvents.classify(taskId, previous, next)
                previous = next
                updateView(taskId, title, next)
                val wasQueued = queued
                if (phaseOf(taskId, next) == DeskTaskPhase.Queued) queued = true
                // A "started" that is not said still goes through the report rules, so the progress quiet period counts from the start and a progress line does not follow right after the start.
                val say = event != null && policy.shouldReport(event) && (event !is DeskEvent.Started || wasQueued)
                if (say) reports.trySend(DeskReport(event!!, title))
            }
        }
    }

    /** Just dispatched and not yet picked up by the task service (Idle): if it is not in the start queue it is starting, not queued (otherwise the card first flashes "Queued" and the front desk also says it is still queued). */
    private fun phaseOf(taskId: String, state: TaskState): DeskTaskPhase =
        if (state == TaskState.Idle && tasks.queuePosition(taskId) == null) DeskTaskPhase.Running else deskPhaseOf(state)

    private fun updateView(taskId: String, title: String, state: TaskState) {
        val now = clock()
        views.update { list ->
            val phase = phaseOf(taskId, state)
            val line = lineOf(state)
            val old = list.firstOrNull { it.taskId == taskId }
            val before = old?.recent.orEmpty()
            val moving = phase == DeskTaskPhase.Running || phase == DeskTaskPhase.NeedsYou
            val recent = if (line != null && moving) {
                // A line that appears again moves to the end, it is not recorded twice.
                (before - line + line).takeLast(DESK_RECENT_LINES)
            } else {
                before
            }
            // Whole run: only counts as a new step when it differs from what the previous step said
            val steps = old?.steps.orEmpty().let { s ->
                if (line != null && moving && s.lastOrNull()?.text != line) (s + DeskStep(line, now)).takeLast(DESK_STEPS_MAX) else s
            }
            val startedAt = old?.startedAt ?: now.takeIf { phase != DeskTaskPhase.Queued }
            val changed = old == null || old.state != phase || old.line != line
            val view = DeskTaskView(
                taskId, title, phase, line, null, recent,
                goal = old?.goal ?: ledger.get(taskId)?.words?.ifBlank { null },
                startedAt = startedAt, steps = steps, need = needOf(state),
                updatedAt = if (changed) now else old!!.updatedAt,
                jumpTo = (state as? TaskState.Held)?.reason?.takeIf { it.waitingSeat }?.ref,
            )
            val replaced = if (old != null) list.map { if (it.taskId == taskId) view else it } else list + view
            // One task starting moves the queued ones behind it forward, so queue positions are re-read as a whole every time.
            replaced.map { it.copy(position = if (it.state == DeskTaskPhase.Queued) tasks.queuePosition(it.taskId) else null) }
        }
    }

    /** What it is waiting for you to do when it needs you; null when it is not waiting for you. The description is the original text (the question card must show it in full, options and names in quotes are kept). */
    private fun needOf(state: TaskState): DeskNeed? = when (state) {
        is TaskState.WaitingInput -> DeskNeed(state.prompt.trim().ifBlank { null }, state.options?.takeIf { it.isNotEmpty() })
        is TaskState.WaitingConfirmation -> DeskNeed(null, action = ActionKind.Confirm)
        is TaskState.WaitingTakeover -> DeskNeed(state.message.trim().ifBlank { null }, action = ActionKind.Takeover)
        is TaskState.Held -> if (state.reason.needsYou) DeskNeed(state.reason.why.trim().ifBlank { null }, action = ActionKind.Prerequisite) else null
        else -> null
    }

    private suspend fun deliver(report: DeskReport) {
        var interrupted: DeskSurface? = null
        while (true) {
            val target = surface?.takeIf { it !== interrupted }
            if (target == null) {
                record(report)
                return
            }
            try {
                if (!target.deliver(report)) record(report)
                return
            } catch (e: CancellationException) {
                // When the front desk itself is torn down, exit as usual; otherwise the entry point was interrupted by the user, and this one is sent somewhere else.
                currentCoroutineContext().ensureActive()
                interrupted = target
            } catch (e: Exception) {
                record(report)
                return
            }
        }
    }

    private suspend fun record(report: DeskReport) {
        try {
            sink.record(conversationId, report)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // If the catch-all write fails, only this one is lost; it must not stop the delivery coroutine and lose all later reports.
        }
    }

    private fun lineOf(state: TaskState): String? = when (state) {
        is TaskState.Running -> deskLine(state.narration)
        // The waiting-for-a-seat line must keep the "conversation title": it says which conversation to go to, stripping it leaves only "wait until the phone is free"
        is TaskState.Held -> when {
            state.reason.queued -> null
            state.reason.waitingSeat -> state.reason.why.take(DESK_LINE_MAX_CHARS).ifBlank { null }
            else -> deskLine(state.reason.why)
        }
        is TaskState.WaitingInput -> deskLine(state.prompt)
        is TaskState.WaitingTakeover -> deskLine(state.message)
        is TaskState.Succeeded -> deskLine(state.answer)
        is TaskState.Failed -> deskLine(state.reason)
        else -> null
    }
}

/** Which kind the task is at this moment in the front desk's eyes (working, queued, needs you, done, not done, cancelled); shared by the task board and the call front desk. */
fun deskPhaseOf(state: TaskState): DeskTaskPhase = when (state) {
    TaskState.Idle -> DeskTaskPhase.Queued
    is TaskState.Running -> DeskTaskPhase.Running
    is TaskState.Held -> when {
        state.reason.queued -> DeskTaskPhase.Queued
        state.reason.needsYou -> DeskTaskPhase.NeedsYou
        else -> DeskTaskPhase.Running
    }
    is TaskState.WaitingInput, is TaskState.WaitingConfirmation, is TaskState.WaitingTakeover -> DeskTaskPhase.NeedsYou
    is TaskState.Succeeded -> DeskTaskPhase.Done
    is TaskState.Failed -> DeskTaskPhase.Failed
    TaskState.Cancelled -> DeskTaskPhase.Cancelled
}
