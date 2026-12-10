// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.capsule

import com.wangzan101.mika.R
import com.wangzan101.mika.cap.web.KeptPage
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.i18n.trPlural
import com.wangzan101.mika.task.ConfirmationCopy
import com.wangzan101.mika.settings.ui.StatusCopy
import com.wangzan101.mika.core.agent.RunProgress
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.takeover.Takeover
import com.wangzan101.mika.task.SteerNote
import com.wangzan101.mika.chat.ui.Exchange
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The three-way "Floating capsule" setting; stored by name. When unrecognized (never set, old version) it is the default "Always" (the arc can be opened anytime to ask about this screen). */
enum class CapsuleMode {
    Off, DuringTasks, Always;

    companion object {
        val DEFAULT = Always
        fun parse(name: String?): CapsuleMode = entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}

/** Opacity of the ball after it sits idle; the slider only stops at these four levels, settings store the percentage. */
enum class CapsuleIdleOpacity(val percent: Int) {
    P20(20), P40(40), P70(70), P100(100);

    val alpha: Float get() = percent / 100f

    companion object {
        val DEFAULT = P40
        fun snap(percent: Int): CapsuleIdleOpacity = entries.minBy { kotlin.math.abs(it.percent - percent) }
        fun parse(percent: Int): CapsuleIdleOpacity = entries.firstOrNull { it.percent == percent } ?: DEFAULT
    }
}

/** Levels of overall scaling for the expanded capsule card; the slider only stops at these four levels, settings store the percentage (85 = 0.85×). Only the expanded card scales;
 * the collapsed ball, the capsule bar and the hold-to-talk panel do not. */
enum class CapsuleCardScale(val percent: Int) {
    Small(85), Normal(100), Large(115), XLarge(130);

    val factor: Float get() = percent / 100f

    /**
     * Card width before scaling (standard dp): the card content is rendered enlarged by [factor], so the limits are divided back by [factor];
     * at any level the rendered width is no more than "screen width − 24dp" and no less than 240dp, the same bounds as the standard level.
     */
    fun width(screenWidthDp: Int): Dp = minOf(CardWidth, ((screenWidthDp - 24) / factor).coerceAtLeast(240f / factor).dp)

    companion object {
        val DEFAULT = Normal
        fun parse(percent: Int): CapsuleCardScale = entries.firstOrNull { it.percent == percent } ?: DEFAULT
    }
}

/** Card width at the standard level; for larger and smaller levels see [CapsuleCardScale.width]. */
val CardWidth = 322.dp

/**
 * A task as it is right now: ID ([TaskRun.key]), conversation, state, how far takeover has got;
 * the card also needs its goal [goal] and the current state of this question-and-answer [exchange] (steps, what you need to do, result, derived the same way as the chat screen).
 * [queueAhead]/[queueBehind] are how many are ahead of and behind it in the takeover queue (the main screen is handed over one app at a time); when not in the queue or unknown, [queueAhead] is -1,
 * and the order is taken from when it started waiting for takeover. [runId] is its run record (the turn recorded in the conversation carries the same ID; null before a record is started).
 * [onScreen] means it is operating a screen right now: it has its own virtual display ([com.wangzan101.mika.task.TaskRun.displayId] is not -1),
 * or it is using the built-in browser ([com.wangzan101.mika.task.TaskRun.webOpen]); the card uses this to choose a task card or a chat card.
 * [steers] are the messages added while it runs and where they went ([com.wangzan101.mika.task.TaskRun.steers]); in the chat card's thread they follow the user's own words.
 */
data class CapsuleRun(
    val key: String,
    val conversationId: String,
    val state: TaskState,
    val stage: Takeover.Stage = Takeover.Stage.None,
    val goal: String = "",
    val exchange: Exchange? = null,
    val queueAhead: Int = -1,
    val queueBehind: Int = 0,
    val runId: String? = null,
    val onScreen: Boolean = false,
    val steers: List<SteerNote> = emptyList(),
)

/**
 * All inputs that decide what the capsule shows: each task ([runs], including those just ended with a terminal state), the setting, whether Mika's own UI is in the foreground,
 * whether the screen is on and unlocked, whether the accessibility service is running and overlays can be drawn, whether the card is expanded ([cardOpen]), and the page left running in the background after a task ended ([kept]).
 */
data class CapsuleInputs(
    val runs: List<CapsuleRun>,
    val mode: CapsuleMode,
    val mikaInForeground: Boolean,
    val screenInteractive: Boolean,
    val serviceAvailable: Boolean,
    val cardOpen: Boolean = false,
    val kept: KeptPage? = null,
    val fullscreen: Boolean = false,
    /** Number of notices that Proactive judged worth reminding about and the user has not yet seen in the reminder list (count only, none of the notification's text). */
    val notices: Int = 0,
    /** The conversation the user currently has open in Mika (see [com.wangzan101.mika.chat.CurrentChat]); it only counts as seen while [mikaInForeground]. */
    val viewing: String? = null,
)

/** Capsule states, ordered from highest to lowest priority (smaller [ordinal] shows first); [Idle] is the icon with no task under "Always". */
enum class CapsuleKind {
    HandedOver, NeedTakeover, NeedConfirm, NeedAnswer,
    /** You need to do something on the phone (e.g. pick an item in a system picker); the task continues automatically once you do. */
    NeedStep,
    Held, Running, Done, Failed, Cancelled,
    /** No task is running, and the page left after a task ended is running in the background ("Background page running", green dot). */
    KeptPage,
    /** Nothing else going on, and there are notifications judged worth reminding about that are unseen: a number on the corner of the idle icon; tapping opens the reminder list. Does not expand, shows no text. */
    Notice,
    Idle;

    /** Needs you (the capsule turns orange). The app already handed to you ([HandedOver]) is the bar at the top and is not included. */
    val needsYou: Boolean get() = this == NeedTakeover || this == NeedConfirm || this == NeedAnswer || this == NeedStep

    /** Not ended yet (running, waiting for you, waiting on a condition); [KeptPage], [Notice] and [Idle] do not count. */
    val active: Boolean get() = this != Done && this != Failed && this != Cancelled && this != KeptPage && this != Notice && this != Idle
}

sealed interface CapsuleView {
    data object Hidden : CapsuleView

    /**
     * Show the capsule (or the "You're on it" bar): [text] is that line (with "N in total" already appended); [detail] is only set for [CapsuleKind.HandedOver],
     * the small text under the bar. [count] is the number of tasks in progress (for [CapsuleKind.Notice], the number of unseen notices); [needCount] is how many of them need you.
     * [runKey]/[conversationId] identify the item the capsule is about. Normally it is a Mika icon ball (state drawn on the ring and badge);
     * with [pill] it expands into a capsule carrying this line (when something needs you, or just finished). While [widthEpoch] is unchanged the capsule only grows wider, never narrower;
     * when it changes (state changed or another item) the width is recomputed.
     */
    data class Shown(
        val kind: CapsuleKind,
        val text: String,
        val detail: String? = null,
        val count: Int = 0,
        val needCount: Int = 0,
        val runKey: String? = null,
        val conversationId: String? = null,
        val pill: Boolean = false,
        val widthEpoch: Int = 0,
    ) : CapsuleView
}

/**
 * Pure logic of the capsule: whenever inputs change (or at [nextChangeAt]) call [update] to get what should be shown now. Rules:
 * - Not shown: setting off, accessibility service unavailable, Mika's own UI in the foreground, screen off or locked;
 * - Only the most pressing item is shown at a time, priority see [CapsuleKind]; with several items "N in total" is appended, and it turns orange when something needs you: "1 need you · 2 in total";
 * - Normally it is an icon ball: while running or waiting on a condition it only changes on the ring and badge, and does not expand on a new step;
 * - When something needs you and the user has not seen it in the card yet, it expands into the capsule and stays until the card is opened or the item no longer needs you;
 *   those seen when the card was opened (same item, same wait) are recorded as seen, it goes back to a ball (orange) after collapsing, and only expands again for something new;
 * - Done / didn't work out / stopped first expands for [PILL_MS], then shrinks back to a ball with a result badge, and disappears after [LINGER_MS] in total (back to the icon under "Always");
 *   after it disappears, the arc's "See result" shortcut stays until the user has seen that item (see [unseen]);
 *   if seen in the card it goes straight to a ball; while the card is expanded this time is paused: a result the user is looking at is not taken away, and after the card collapses the remaining time runs on;
 *   one that disappeared after its time never comes back (even if the caller still lists it later); when the conversation is deleted ([forget]) its ended tasks disappear at once;
 * - With no task and results timed out, while the page left after a task ended still runs in the background, it expands into "Background page running" and stays (when the setting is "Off" it is still not shown,
 *   only the notification);
 * - With nothing else and the setting on "Always", unseen notifications judged worth a look put a number on the icon corner ([CapsuleKind.Notice]), without expanding or timing;
 * - Within the same item and same state, each sentence stays at least [MIN_SENTENCE_MS] when it changes, and only the last sentence arriving in that time is kept; a different state or item switches at once.
 * For the order the card picks an item in, see [cardRuns].
 * [reasonLabel] turns a takeover reason (login, etc.) into a human-readable name, null when unrecognized. Time is given by the caller; tests use a fake clock.
 */
class CapsuleModel(private val reasonLabel: (String) -> String? = { null }) {
    private class Ended(val run: CapsuleRun, val at: Long)

    /** What an item is waiting on right now: same item, same state, same takeover stage count as the same one. */
    private data class Mark(val key: String, val state: TaskState, val stage: Takeover.Stage)

    /** When each task first appeared: used to order equally pressing ones and to show elapsed time on the card. */
    private val firstSeen = HashMap<String, Long>()
    private val ended = HashMap<String, Ended>()
    /** Ended tasks removed after timing out or because their conversation was deleted: not recorded into [ended] again while the caller still lists them; forgotten once the caller stops listing them. */
    private val dropped = HashSet<String>()
    /** Tasks waiting for takeover or already taken over, in the order they started waiting: the main screen is handed over one at a time, and the earlier ones are handled first. */
    private val takeoverSince = LinkedHashMap<String, Long>()
    /** Needs-you items and results the user has seen in the card: they no longer expand into the capsule. */
    private val seen = HashSet<Mark>()
    /**
     * Finished results the user has not seen yet, most recently ended first, at most [UNSEEN_KEEP]: after the capsule times out and returns to another look, the arc still has a "See result" shortcut for it.
     * Removed when the conversation is viewed in the card, that conversation is open in Mika ([viewed]), the conversation is deleted ([forget]), or the capsule is turned off.
     */
    private val unseenRuns = ArrayList<CapsuleRun>()
    /** When the card was expanded; while expanded, ended tasks do not count down. */
    private var frozenSince: Long? = null
    private var lastRuns: List<CapsuleRun> = emptyList()

    private var shownIdentity: Triple<CapsuleKind, String?, Boolean>? = null
    private var shownText: String? = null
    private var shownAt = 0L
    private var epoch = 0

    /** With unchanged inputs, the next time the output will change (a pending sentence switch, shrinking back to a ball after finishing, and disappearing); null if none. */
    var nextChangeAt: Long? = null
        private set

    fun update(inputs: CapsuleInputs, now: Long): CapsuleView {
        nextChangeAt = null
        lastRuns = inputs.runs
        val keys = inputs.runs.map { it.key }.toSet()
        inputs.runs.forEach { firstSeen.getOrPut(it.key) { now } }
        if (inputs.cardOpen) {
            if (frozenSince == null) frozenSince = now
        } else frozenSince?.let { since ->
            // The card collapsed: the time it was expanded does not count, and ended tasks continue with their remaining time
            val paused = now - since
            ended.replaceAll { _, e -> Ended(e.run, e.at + paused) }
            frozenSince = null
        }
        dropped.retainAll(keys)
        inputs.runs.filter { it.state.ended() && it.key !in dropped && it.key !in ended }.forEach {
            ended[it.key] = Ended(it, frozenSince ?: now)
            // The newly finished one goes first, pushing out old ones that no longer fit
            unseenRuns.removeAll { u -> u.key == it.key }
            unseenRuns.add(0, it)
            while (unseenRuns.size > UNSEEN_KEEP) unseenRuns.removeAt(unseenRuns.lastIndex)
        }
        // Capsule turned off: the kept result shortcuts are cleared too; having that conversation open in Mika counts as seen
        if (inputs.mode == CapsuleMode.Off) unseenRuns.clear()
        if (inputs.mikaInForeground) inputs.viewing?.let(::viewed)
        if (frozenSince == null) drop(ended.filterValues { now - it.at >= LINGER_MS }.keys)
        firstSeen.keys.retainAll(keys + ended.keys)
        val waiting = inputs.runs.filter { it.state is TaskState.WaitingTakeover && it.stage != Takeover.Stage.None }.map { it.key }
        takeoverSince.keys.retainAll(waiting.toSet())
        waiting.forEach { takeoverSince.getOrPut(it) { now } }
        // Keep only seen marks that still exist; while the card is expanded, the current needs-you items and results all count as seen
        val marks = needMarks(inputs.runs) + ended.values.map { it.run.mark() }
        seen.retainAll(marks)
        if (inputs.cardOpen) seen += marks

        if (inputs.mode == CapsuleMode.Off || !inputs.serviceAvailable || inputs.fullscreen || inputs.mikaInForeground || !inputs.screenInteractive) {
            // When it reappears, show the latest sentence directly instead of continuing the previous throttling
            shownIdentity = null
            shownText = null
            return CapsuleView.Hidden
        }
        val candidate = activeView(inputs.runs) ?: endedView(now) ?: keptView(inputs.kept) ?: noticeView(inputs) ?: idleView(inputs.mode) ?: run {
            shownIdentity = null
            shownText = null
            return CapsuleView.Hidden
        }
        return throttle(candidate, now)
    }

    /** Conversation [conversationId] was deleted: its ended tasks are removed from the capsule and card at once (so are kept result shortcuts); those in progress are unaffected. */
    fun forget(conversationId: String) {
        drop(ended.filterValues { it.run.conversationId == conversationId }.keys)
        viewed(conversationId)
    }

    /** The user has seen conversation [conversationId] (expanded in the card, or open in Mika): its finished results no longer keep a shortcut. */
    fun viewed(conversationId: String) {
        unseenRuns.removeAll { it.conversationId == conversationId }
    }

    /** Finished results not yet seen (most recently ended first, see [unseenRuns]): each gets a "See result" shortcut in the arc, still there after the capsule returns to idle. */
    fun unseen(): List<CardRun> = unseenRuns.map { r ->
        val (kind, text) = endedLine(r.state)
        CardRun(r, kind, text)
    }

    private fun drop(keys: Set<String>) {
        ended.keys.removeAll(keys)
        dropped += keys
    }

    private fun needMarks(runs: List<CapsuleRun>): Set<Mark> =
        runs.filter { it.state != TaskState.Idle && !it.state.ended() && describe(it).kind.needsYou }.map { it.mark() }.toSet()

    private fun CapsuleRun.mark() = Mark(key, state, stage)

    private fun activeView(runs: List<CapsuleRun>): CapsuleView.Shown? {
        val active = runs.filter { it.state != TaskState.Idle && !it.state.ended() }
        if (active.isEmpty()) return null
        val described = active.map { it to describe(it) }
        // Among equally pressing items, first the one earlier in the takeover queue, then the one that started first
        val (top, line) = described.minWith(order)
        val count = active.size
        val needCount = described.count { it.second.kind.needsYou }
        var detail: String? = null
        val text = when {
            line.kind == CapsuleKind.HandedOver -> {
                val behind = spot(top)?.second ?: described.count { it.first !== top && it.second.kind == CapsuleKind.NeedTakeover }
                detail = if (behind > 0) trPlural(R.plurals.capsule_behind, behind)
                    else listOfNotNull(line.reason, tr(R.string.capsule_then_tap_right)).joinToString(" · ")
                line.text
            }
            count >= 2 && needCount > 0 -> tr(R.string.capsule_need_of_total, needCount, count)
            count >= 2 -> tr(R.string.capsule_of_total, line.text, count)
            else -> line.text
        }
        // There is a needs-you item not yet seen in the card: expand into the capsule and stay
        val pill = line.kind.needsYou && described.any { (r, l) -> l.kind.needsYou && r.mark() !in seen }
        return CapsuleView.Shown(line.kind, text, detail, count, needCount, top.key, top.conversationId, pill = pill)
    }

    /** The most recently ended one: first expand into the capsule, then shrink back to a ball with a result badge; if seen in the card, go straight to a ball; paused while the card is expanded. */
    private fun endedView(now: Long): CapsuleView.Shown? {
        val last = ended.values.maxByOrNull { it.at } ?: return null
        val age = (frozenSince ?: now) - last.at
        val pill = age < PILL_MS && last.run.mark() !in seen
        if (frozenSince == null) later(last.at + if (pill) PILL_MS else LINGER_MS)
        val (kind, text) = endedLine(last.run.state)
        return CapsuleView.Shown(kind, text, runKey = last.run.key, conversationId = last.run.conversationId, pill = pill)
    }

    private fun endedLine(s: TaskState): Pair<CapsuleKind, String> = when (s) {
        is TaskState.Succeeded -> CapsuleKind.Done to tr(R.string.capsule_done_tap)
        is TaskState.Failed -> CapsuleKind.Failed to tr(R.string.capsule_failed_tap)
        else -> CapsuleKind.Cancelled to tr(R.string.capsule_stopped)
    }

    /**
     * The items the card picks one from (inputs of the last [update], see [CapsuleCards.of]): those in progress ordered by urgency (equally urgent: started first comes first),
     * followed by ended ones that have not disappeared yet (most recently ended first). Running or waiting on a condition carries the start time; waiting for takeover carries the counts ahead and behind it.
     */
    fun cardRuns(): List<CardRun> {
        val active = lastRuns.filter { it.state != TaskState.Idle && !it.state.ended() }
            .map { it to describe(it) }
            .sortedWith(order)
        val activeKeys = active.map { it.first.key }.toSet()
        return active.map { (r, line) ->
            val (ahead, behind) = spot(r) ?: (0 to 0)
            val timed = line.kind == CapsuleKind.Running || line.kind == CapsuleKind.Held
            CardRun(r, line.kind, line.text, startedAt = if (timed) firstSeen[r.key] else null, ahead = ahead, behind = behind)
        } + ended.values.filter { it.run.key !in activeKeys }.sortedByDescending { it.at }.map { e ->
            val (kind, text) = endedLine(e.run.state)
            CardRun(e.run, kind, text)
        }
    }

    /**
     * How a single item looks in the card (without [update], no ordering): used where only one item is followed (the conversation panel on a browser page).
     * Ended ones use the ended wording; waiting for takeover uses its own queue position.
     */
    fun cardRunOf(r: CapsuleRun): CardRun {
        if (r.state.ended()) {
            val (kind, text) = endedLine(r.state)
            return CardRun(r, kind, text)
        }
        val line = describe(r)
        return CardRun(r, line.kind, line.text, ahead = r.queueAhead.coerceAtLeast(0), behind = r.queueBehind)
    }

    /** More pressing first; among equally pressing ones, earlier in the takeover queue first, then by start order. */
    private val order = compareBy<Pair<CapsuleRun, Line>>(
        { it.second.kind.ordinal }, { spot(it.first)?.first ?: Int.MAX_VALUE }, { firstSeen[it.first.key] ?: 0L },
    )

    /** How many are ahead and behind in the takeover queue: the real queue position when available, otherwise by when it started waiting for takeover; null when not waiting for takeover. */
    private fun spot(r: CapsuleRun): Pair<Int, Int>? {
        if (r.queueAhead >= 0) return r.queueAhead to r.queueBehind
        val queue = takeoverSince.keys.toList()
        val i = queue.indexOf(r.key)
        return if (i < 0) null else i to queue.size - 1 - i
    }

    /** The page left running in the background: expands into the capsule, about the conversation it came from. */
    private fun keptView(kept: KeptPage?): CapsuleView.Shown? =
        kept?.let { CapsuleView.Shown(CapsuleKind.KeptPage, KEPT, conversationId = it.conversationId, pill = true) }

    /**
     * Count of notices worth reminding about: like the idle icon, only under "Always" ("During tasks" is only about tasks; then the reminder list is reached from the Proactive page).
     * Just a number on the corner of the icon ball, no expanding and no text: notification text (anyone can send it) never goes on the capsule.
     */
    private fun noticeView(inputs: CapsuleInputs): CapsuleView.Shown? =
        if (inputs.mode == CapsuleMode.Always && inputs.notices > 0) CapsuleView.Shown(CapsuleKind.Notice, "", count = inputs.notices) else null

    private fun idleView(mode: CapsuleMode): CapsuleView.Shown? =
        if (mode == CapsuleMode.Always) CapsuleView.Shown(CapsuleKind.Idle, "") else null

    /**
     * Changing sentences within the same item and state: if less than [MIN_SENTENCE_MS] since the last one, keep the last one for now and switch to the latest at that point when the time is up.
     * Expanding and shrinking back also count as a new segment, and the capsule width is recomputed.
     */
    private fun throttle(v: CapsuleView.Shown, now: Long): CapsuleView.Shown {
        val identity = Triple(v.kind, v.runKey, v.pill)
        if (identity != shownIdentity) {
            shownIdentity = identity
            shownText = v.text
            shownAt = now
            epoch++
            return v.copy(widthEpoch = epoch)
        }
        if (v.text != shownText) {
            if (now - shownAt >= MIN_SENTENCE_MS) {
                shownText = v.text
                shownAt = now
            } else {
                later(shownAt + MIN_SENTENCE_MS)
            }
        }
        return v.copy(text = shownText ?: v.text, widthEpoch = epoch)
    }

    private fun later(at: Long) {
        nextChangeAt = nextChangeAt?.coerceAtMost(at) ?: at
    }

    private class Line(val kind: CapsuleKind, val text: String, val reason: String? = null)

    private fun describe(r: CapsuleRun): Line = when (val s = r.state) {
        is TaskState.WaitingTakeover -> when (r.stage) {
            Takeover.Stage.HandedOver -> Line(CapsuleKind.HandedOver, HANDED_OVER, reasonLabel(s.reason))
            Takeover.Stage.Waiting -> Line(
                CapsuleKind.NeedTakeover,
                tr(R.string.capsule_needs_you, reasonLabel(s.reason) ?: oneLine(s.message).ifEmpty { tr(R.string.capsule_handle_it) }),
            )
            // The short stretch after handing back, before the loop has moved on
            Takeover.Stage.None -> Line(CapsuleKind.Running, CONTINUING)
        }
        is TaskState.WaitingConfirmation -> Line(CapsuleKind.NeedConfirm, tr(R.string.capsule_needs_ok, ConfirmationCopy.actionLabel(s.request.action)))
        is TaskState.WaitingInput -> Line(CapsuleKind.NeedAnswer, tr(R.string.capsule_asks, oneLine(s.prompt)))
        is TaskState.Held -> if (s.reason.needsYou) Line(CapsuleKind.NeedStep, tr(R.string.capsule_needs_you, oneLine(s.reason.why).ifEmpty { tr(R.string.capsule_handle_it) }))
        else Line(CapsuleKind.Held, oneLine(s.reason.why).let { if (it.isEmpty()) tr(R.string.capsule_hold) else tr(R.string.capsule_hold_why, it) })
        is TaskState.Running -> Line(CapsuleKind.Running, runningText(s))
        else -> Line(CapsuleKind.Running, THINKING)
    }

    companion object {
        const val MIN_SENTENCE_MS = 1_500L
        /** How long it stays expanded into the capsule after finishing. */
        const val PILL_MS = 4_000L
        /** How long it stays in total after finishing (the expanded part plus the part shrunk back to a ball with a badge). */
        const val LINGER_MS = 10_000L
        /** How many shortcuts for unseen finished results the arc keeps at most. */
        const val UNSEEN_KEEP = 1
        val HANDED_OVER: String get() = tr(R.string.capsule_you_handle)
        val THINKING: String get() = tr(R.string.capsule_thinking)
        val PREPARING: String get() = tr(R.string.runtime_preparing)
        val CONTINUING: String get() = tr(R.string.capsule_continuing)
        val KEPT: String get() = tr(R.string.kept_capsule)

        /** What it is doing right now: when calling MCP, first say which connector; replay and batch execution write their progress; otherwise use the text the model wrote with the call first, then the intent in the call, and a fixed wording when neither exists. */
        fun runningText(s: TaskState.Running): String {
            s.mcpConnector?.let { return StatusCopy.callingMcp(it) }
            s.progress?.let { return progressText(it) }
            val said = listOfNotNull(s.narration, s.reason).map(::oneLine).firstOrNull { it.isNotEmpty() }
            return said ?: if (s.step == 0) PREPARING else THINKING
        }

        fun progressText(p: RunProgress): String = when (p) {
            is RunProgress.Replay -> tr(R.string.capsule_replay, p.step, p.total)
            is RunProgress.Batch -> trPlural(R.plurals.capsule_batch, p.steps)
            is RunProgress.Task -> StatusCopy.progress(p)
            is RunProgress.WaitingForApp -> tr(R.string.progress_waiting_app, p.app)
        }

        /** Squash the model's text into one line. */
        private fun oneLine(s: String) = s.replace(Regex("\\s+"), " ").trim()

        private fun TaskState.ended() = this is TaskState.Succeeded || this is TaskState.Failed || this == TaskState.Cancelled
    }
}

/**
 * Capsule opacity: the icon ball fades to [BALL] after [IDLE_MS] untouched (ring and badge stay solid, handled by the UI);
 * touching it or a state change restores it at once (the caller restarts the timer from that moment). It does not fade when expanded into the capsule, when something needs you, or as the "Your turn" bar.
 */
object CapsuleFade {
    const val IDLE_MS = 3_000L
    const val BALL = 0.4f

    /** [idleFor] is how long since it was last touched or its state changed. */
    fun alpha(kind: CapsuleKind, needCount: Int, pill: Boolean, idleFor: Long, idleAlpha: Float = BALL): Float = when {
        pill || kind.needsYou || needCount > 0 || kind == CapsuleKind.HandedOver -> 1f
        idleFor < IDLE_MS -> 1f
        else -> idleAlpha
    }
}
