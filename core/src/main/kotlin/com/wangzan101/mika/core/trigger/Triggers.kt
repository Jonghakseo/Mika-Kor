// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.trigger

import com.wangzan101.mika.core.run.PauseFlag
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Who created the plan: the user manually, the model (schedule_task), or an external script (broadcast); only affects display, so it can be traced when something goes wrong. */
@Serializable
enum class TriggerSource { User, Model, External }

@Serializable
data class TriggerDefinition(
    val id: String,
    val threadId: String,
    val goal: String,
    val nextAtMs: Long,
    /** null means one-time; interval triggers merge backlogged windows and run late only once. */
    val intervalMs: Long? = null,
    /** Check in the sandbox/web first; run [goal] only when the check holds. */
    val conditionGoal: String? = null,
    val enabled: Boolean = true,
    /** When due, run only when there is no foreground task; when busy, the watchdog checks again later. */
    val idleOnly: Boolean = false,
    /** Whether the last valid check found the condition met (the one skipped during the cooldown doesn't count); used to run the action only when the state changes. */
    val lastConditionMet: Boolean? = null,
    /** Fixed reminder text; when non-null it is delivered directly when due, without starting the model. */
    val reminderText: String? = null,
    /** Repeats at local times of day in the given time zone; empty means a fixed millisecond interval or running only once. */
    val calendarTime: String? = null,
    val calendarZone: String? = null,
    val calendarDays: List<Int> = emptyList(),
    /** With a condition: run only when the condition has just become met (default), or every time a check finds it met. */
    val notifyWhen: ConditionNotify = ConditionNotify.BecomesMet,
    /** Minimum time between two fired actions; a condition met during the cooldown is postponed and evaluated after the cooldown ends. */
    val cooldownMs: Long? = null,
    /** Key value recorded by the most recent valid check. */
    val lastValue: String? = null,
    /** Comparison baseline: the value when the action was last fired; if it has never fired, the value seen by the first check. */
    val baselineValue: String? = null,
    val baselineAtMs: Long? = null,
    /** Scheduled time of the check that last fired the action because the condition was met; the cooldown counts from here. */
    val lastFiredAtMs: Long? = null,
    /** Plan with several times of day; a single time still uses only calendarTime, the main file stays compatible with old versions, and the host stores the full list in extended state. */
    val calendarTimes: List<String> = emptyList(),
    /** Who created the plan: the user manually / the model / an external script; only affects display and tracing. */
    val source: TriggerSource = TriggerSource.Model,
    /**
     * The single number the user approved in advance in the plan editor for this plan to dial (normalized form, see [normalizedCallNumber]); dialing it while this plan runs needs no confirmation each time,
     * dialing any other number still needs confirmation as usual. Only the user can set it in the edit screen; it is cleared when the model changes the plan's goal or condition (see ScheduleTask).
     */
    val preauthorizedCallNumber: String? = null,
    /** Local windows in which model tasks may run; empty means any time. Fixed reminders and a manual run now are not limited by this. */
    val executionWindowZone: String? = null,
    val executionWindows: List<ExecutionWindow> = emptyList(),
    /** Plan scheduled by a mini app data source (design doc §9.1): ID of the mini app it belongs to; null for regular plans. */
    val miniappId: String? = null,
    /** Same as above: ID of that data source. */
    val miniappFeed: String? = null,
    /** Plan created in a messaging channel: the channel and the owner that created it; results and reminders of each due run are sent back here. Null when created on the phone. */
    val channelPeer: com.wangzan101.mika.core.run.ChannelPeer? = null,
) {
    init {
        require(id.isNotBlank() && threadId.isNotBlank() && goal.isNotBlank())
        require(nextAtMs >= 0 && (intervalMs == null || intervalMs > 0))
        require(calendarTime == null || (intervalMs == null && calendarZone != null && calendarDays.all { it in 1..7 }))
        require(cooldownMs == null || cooldownMs > 0)
        require(calendarTimes.isEmpty() || (calendarTime == calendarTimes.first() &&
            calendarTimes == normalizedCalendarTimes(calendarTimes)))
        require(executionWindows.isEmpty() || (executionWindowZone != null &&
            runCatching { ZoneId.of(executionWindowZone) }.isSuccess && executionWindows.all(::isValidExecutionWindow)))
        require(executionWindows.isNotEmpty() || executionWindowZone == null)
    }

    fun calendarClocks(): List<String> = calendarTimes.ifEmpty { listOfNotNull(calendarTime) }

    /** The actual time it can run after it is due; reminders don't use the model and are not postponed by low-price windows. */
    fun executionAtOrAfter(atMs: Long): Long =
        if (executionWindows.isEmpty() || reminderText != null) atMs
        else nextExecutionWindowAt(executionWindows, executionWindowZone!!, atMs)
}

@Serializable
enum class TriggerWindowState { Claimed, Dispatched, ActionDispatched, Delivered, Skipped, Failed, Unknown }

@Serializable
data class TriggerWindow(
    val triggerId: String,
    val dueAtMs: Long,
    val claimedAtMs: Long,
    val missedIntervals: Long = 0,
    val state: TriggerWindowState = TriggerWindowState.Claimed,
    val reason: String? = null,
) {
    val key get() = "$triggerId:$dueAtMs"
}

/**
 * How many times in a row this plan failed before the run [currentKey]: count failures backward from the run just before, stopping at one that was delivered or uncertain;
 * runs skipped because the condition was not met and runs without a result yet don't count and don't break the streak. 0 when [currentKey] is not recognized.
 */
fun failureStreakBefore(windows: List<TriggerWindow>, currentKey: String): Int {
    val current = windows.firstOrNull { it.key == currentKey } ?: return 0
    var streak = 0
    for (w in windows.filter { it.triggerId == current.triggerId && it.dueAtMs < current.dueAtMs }.sortedByDescending { it.dueAtMs }) {
        when (w.state) {
            TriggerWindowState.Failed -> streak++
            TriggerWindowState.Delivered, TriggerWindowState.Unknown -> return streak
            else -> Unit
        }
    }
    return streak
}

/** claimDue must write the next time together with the pending ledger; dispatch may only happen after it returns. */
interface TriggerStore {
    fun upsert(trigger: TriggerDefinition)
    fun get(id: String): TriggerDefinition?
    fun all(): List<TriggerDefinition>
    fun windows(): List<TriggerWindow>
    fun claimDue(nowMs: Long, eligible: (TriggerDefinition) -> Boolean = { true }): List<TriggerWindow>
    /** Runs once manually, without changing the original next scheduled time. */
    fun claimNow(id: String, nowMs: Long): TriggerWindow?
    fun mark(key: String, state: TriggerWindowState, reason: String? = null): Boolean
    /** One-time tasks are deleted only after the result is confirmed delivered. */
    fun retireDeliveredOneShots()
    fun remove(id: String)
}

@Serializable
data class TriggerSnapshot(val triggers: List<TriggerDefinition>, val windows: List<TriggerWindow>) {
    fun recentWindows(triggerId: String, limit: Int): List<TriggerWindow> = windows.asSequence()
        .filter { it.triggerId == triggerId }
        .sortedWith(compareByDescending<TriggerWindow> { it.claimedAtMs }.thenByDescending { it.dueAtMs })
        .take(limit)
        .toList()
}

/** Pure in-memory implementation; the file implementation uses the same state transitions. */
class MemoryTriggerStore(initial: TriggerSnapshot = TriggerSnapshot(emptyList(), emptyList())) : TriggerStore {
    private val triggers = linkedMapOf<String, TriggerDefinition>()
    private val ledger = linkedMapOf<String, TriggerWindow>()

    init {
        initial.triggers.forEach { triggers[it.id] = it }
        initial.windows.forEach { ledger[it.key] = it }
    }

    @Synchronized fun snapshot() = TriggerSnapshot(triggers.values.toList(), ledger.values.toList())

    @Synchronized override fun upsert(trigger: TriggerDefinition) { triggers[trigger.id] = trigger.storable() }

    /** Saves the edit and ends the old condition check's eligibility to fire; actions already started still wrap up. */
    @Synchronized fun edit(trigger: TriggerDefinition): Boolean {
        val previous = triggers[trigger.id] ?: return false
        if (previous.conditionGoal != null) {
            ledger.values.filter { it.triggerId == trigger.id &&
                (it.state == TriggerWindowState.Claimed || it.state == TriggerWindowState.Dispatched) }
                .forEach { mark(it.key, TriggerWindowState.Skipped, CONDITION_PLAN_EDITED) }
        }
        triggers[trigger.id] = trigger.storable().withConditionHistoryFrom(previous)
        return true
    }

    @Synchronized override fun remove(id: String) {
        triggers.remove(id)
        ledger.entries.removeAll { it.value.triggerId == id }
    }
    @Synchronized override fun get(id: String) = triggers[id]
    @Synchronized override fun all() = triggers.values.toList()
    @Synchronized override fun windows() = ledger.values.toList()

    @Synchronized override fun claimDue(nowMs: Long, eligible: (TriggerDefinition) -> Boolean): List<TriggerWindow> {
        val active = ledger.values.filter { it.state == TriggerWindowState.Claimed ||
            it.state == TriggerWindowState.Dispatched || it.state == TriggerWindowState.ActionDispatched }
            .map { it.triggerId }.toSet()
        val due = triggers.values.filter { it.enabled && it.id !in active && it.nextAtMs <= nowMs &&
            ledger["${it.id}:${it.nextAtMs}"] == null && eligible(it) } // Consistent with TriggerDefinition.slotTaken
        return due.map { t ->
            val interval = t.intervalMs
            val missed = if (interval == null) 0 else (nowMs - t.nextAtMs) / interval
            val window = TriggerWindow(t.id, t.nextAtMs, nowMs, missed)
            ledger[window.key] = window
            triggers[t.id] = when {
                t.calendarTime != null -> t.copy(nextAtMs = nextCalendarAt(t.calendarClocks(), t.calendarZone!!,
                    t.calendarDays, nowMs))
                interval != null -> t.copy(nextAtMs = t.nextAtMs + (missed + 1) * interval)
                else -> t.copy(enabled = false)
            }
            window
        }
    }

    @Synchronized override fun claimNow(id: String, nowMs: Long): TriggerWindow? {
        if (triggers[id] == null || ledger.values.any { it.triggerId == id && it.state in setOf(
                TriggerWindowState.Claimed, TriggerWindowState.Dispatched, TriggerWindowState.ActionDispatched) }) return null
        val at = generateSequence(nowMs) { it + 1 }.first { "$id:$it" !in ledger }
        return TriggerWindow(id, at, nowMs).also { ledger[it.key] = it }
    }

    @Synchronized override fun mark(key: String, state: TriggerWindowState, reason: String?): Boolean {
        val old = ledger[key] ?: return false
        if (old.state == TriggerWindowState.Delivered || old.state == TriggerWindowState.Skipped || old.state == TriggerWindowState.Failed) return false
        ledger[key] = old.copy(state = state, reason = reason)
        if (state == TriggerWindowState.Delivered || state == TriggerWindowState.Skipped ||
            state == TriggerWindowState.Failed || state == TriggerWindowState.Unknown)
            pruneCompleted(old.triggerId)
        return true
    }

    private fun pruneCompleted(id: String) {
        ledger.values.filter { it.triggerId == id && it.state in setOf(
            TriggerWindowState.Delivered, TriggerWindowState.Skipped, TriggerWindowState.Failed,
            TriggerWindowState.Unknown) }
            .sortedByDescending { it.dueAtMs }.drop(100).forEach { ledger.remove(it.key) }
    }

    @Synchronized override fun retireDeliveredOneShots() {
        val retired = triggers.values.filter { it.intervalMs == null && it.calendarTime == null && ledger.values.any { w ->
            w.triggerId == it.id && w.dueAtMs == it.nextAtMs && w.state == TriggerWindowState.Delivered } }
            .map { it.id }
        retired.forEach { id -> triggers.remove(id); ledger.entries.removeAll { it.value.triggerId == id } }
    }
}

/**
 * This plan's current window has already been recorded in the ledger (claimed, ran or is running): [TriggerStore.claimDue] won't claim it again; the conditions on both sides must match.
 * That is why a one-time plan's next time does not move forward after it is claimed; a repeating plan moves to the next window when it is claimed.
 */
fun TriggerDefinition.slotTaken(windows: List<TriggerWindow>): Boolean =
    windows.any { it.triggerId == id && it.dueAtMs == nextAtMs }

/**
 * Whether the switch on the plans page can be flipped: an enabled plan can always be paused; a disabled one depends on whether this window has run, consistent with [TriggerEngine.setEnabled].
 * A one-time plan whose window has run can't be turned on again (to run it again, change the time or run now); manual runs are recorded in other windows and don't take this one.
 */
fun TriggerDefinition.canToggle(windows: List<TriggerWindow>): Boolean = enabled || !slotTaken(windows)

/** Steps through the local calendar, keeping the same time of day across daylight saving changes; a time of day that doesn't exist uses the system's forward-adjustment rule. */
fun nextCalendarAt(time: String, zone: String, days: List<Int>, afterMs: Long): Long =
    nextCalendarAt(listOf(time), zone, days, afterMs)

/** Picks the next run across all the times of a day together; when a daylight saving jump makes two times land on the same instant, it fires only once. */
fun nextCalendarAt(times: List<String>, zone: String, days: List<Int>, afterMs: Long): Long {
    require(times.isNotEmpty())
    val localTimes = times.map(LocalTime::parse)
    val zoneId = ZoneId.of(zone)
    var date = Instant.ofEpochMilli(afterMs).atZone(zoneId).toLocalDate()
    repeat(9) {
        if (days.isEmpty() || date.dayOfWeek.value in days) {
            val candidate = localTimes.map { date.atTime(it).atZone(zoneId).toInstant().toEpochMilli() }
                .filter { it > afterMs }.minOrNull()
            if (candidate != null) return candidate
        }
        date = date.plusDays(1)
    }
    error("calendar schedule has no matching day")
}

private val CALENDAR_CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

/** Validation, deduplication and sorting of minute-precision times of day, shared by the UI and the model. */
fun normalizedCalendarTimes(times: List<String>): List<String> {
    require(times.isNotEmpty())
    return times.map { raw ->
        val time = LocalTime.parse(raw.trim())
        require(time.second == 0 && time.nano == 0)
        CALENDAR_CLOCK.format(time)
    }.distinct().sorted()
}

/**
 * When the next time is changed, a calendar plan replaces the time of day being moved (the one matching the current next time) with the new one and keeps the others;
 * if it matches no time of day, a single one is replaced, and with several they are all kept and the new one is added. Save and preview must share this conversion.
 * Switch: a plan the user paused stays paused after the change, and must be resumed separately to run again ([TriggerEngine.setEnabled]); a one-time plan turned off automatically when it was claimed after running
 * (its current window is already in the ledger, see [slotTaken]; the user cannot toggle such a plan, see [canToggle]) is changed in time precisely to run once more, so it is turned back on.
 * [windows] is the execution ledger, used to tell these two kinds of "off" apart.
 */
fun TriggerDefinition.rescheduledTo(nextAtMs: Long, windows: List<TriggerWindow>): TriggerDefinition {
    val local = calendarZone?.let { zone ->
        CALENDAR_CLOCK.format(Instant.ofEpochMilli(nextAtMs).atZone(ZoneId.of(zone)))
    }
    val clocks = calendarClocks()
    // Compare instants on the local date of the next time's day, so a time of day pushed forward by a daylight saving jump is still recognized; times of day only go to minutes, so the next time is first truncated to the minute before comparing
    val minute = this.nextAtMs - Math.floorMod(this.nextAtMs, 60_000L)
    val moved = calendarZone?.let { zone ->
        val zoneId = ZoneId.of(zone)
        val day = Instant.ofEpochMilli(minute).atZone(zoneId).toLocalDate()
        clocks.firstOrNull { day.atTime(LocalTime.parse(it)).atZone(zoneId).toInstant().toEpochMilli() == minute }
    } ?: clocks.singleOrNull()
    val times = if (calendarTime == null) emptyList()
        else normalizedCalendarTimes(listOfNotNull(local) + (clocks - setOfNotNull(moved)))
    return copy(nextAtMs = nextAtMs, enabled = enabled || slotTaken(windows), calendarTime = times.firstOrNull(), calendarTimes = times)
}

/** Preview when editing/creating: the first trigger not earlier than [afterMs] is included, then it steps forward by the plan's own time zone and repeat rules. */
fun upcoming(def: TriggerDefinition, afterMs: Long, count: Int): List<Long> {
    if (count <= 0) return emptyList()
    val out = ArrayList<Long>(count)
    val constrained = def.executionWindows.isNotEmpty() && def.reminderText == null
    when {
        def.calendarTime != null -> {
            var at = if (!constrained && def.nextAtMs < afterMs)
                nextCalendarAt(def.calendarClocks(), def.calendarZone!!, def.calendarDays, afterMs)
            else def.nextAtMs
            repeat(count) {
                val earliest = if (out.isEmpty()) maxOf(at, afterMs) else at
                val runAt = def.executionAtOrAfter(earliest)
                out += runAt
                at = nextCalendarAt(def.calendarClocks(), def.calendarZone!!, def.calendarDays, runAt)
            }
        }
        def.intervalMs != null && def.intervalMs > 0 -> {
            val interval = def.intervalMs
            var scheduled = def.nextAtMs
            if (!constrained && scheduled < afterMs) scheduled += ((afterMs - scheduled - 1) / interval + 1) * interval
            repeat(count) {
                val earliest = if (out.isEmpty()) maxOf(scheduled, afterMs) else scheduled
                val runAt = def.executionAtOrAfter(earliest)
                out += runAt
                scheduled += ((runAt - scheduled) / interval + 1) * interval
            }
        }
        else -> out += def.executionAtOrAfter(if (constrained) maxOf(def.nextAtMs, afterMs) else def.nextAtMs)
    }
    return out
}

/** Scheduling is implemented by the host; the core records in the ledger first and dispatches after, so an abnormal restart won't run an already claimed window again. */
class TriggerEngine(private val store: TriggerStore, private val scheduleAlarm: (Long?) -> Unit,
    private val isIdle: () -> Boolean = { true }, private val idleRetryMs: Long = 60_000L,
    /** The user paused Mika: due windows are still claimed and recorded as "skipped because paused", not fired; they are not run late after resuming. */
    private val paused: PauseFlag = PauseFlag.Never,
    private val dispatch: (TriggerDefinition, TriggerWindow) -> Unit) {
    fun rearm(nowMs: Long) {
        store.windows().filter { it.state == TriggerWindowState.Claimed }
            .forEach { store.mark(it.key, TriggerWindowState.Unknown, "process restarted before dispatch confirmation") }
        val idle = isIdle()
        val windows = store.windows()
        val active = windows.filter { it.state == TriggerWindowState.Claimed ||
            it.state == TriggerWindowState.Dispatched || it.state == TriggerWindowState.ActionDispatched }
            .map { it.triggerId }.toSet()
        // claimDue won't claim a plan whose window is already in the ledger, so no alarm is set for it: scheduling by the due time would mean "ring right away", then it can't be claimed, and it spins forever
        scheduleAlarm(store.all().filter { it.enabled && (it.id in active || !it.slotTaken(windows)) }.minOfOrNull {
            if (it.id in active) nowMs + idleRetryMs
            else {
                val earliest = maxOf(if (it.idleOnly && !idle) nowMs + idleRetryMs else nowMs, it.nextAtMs)
                it.executionAtOrAfter(earliest)
            }
        })
    }

    /**
     * Pauses or resumes [id]; when there is no such plan, or the plan to resume already has its current window in the ledger ([slotTaken], a claimed one-time plan), nothing changes and it returns false:
     * even resumed it would not run again; to run it again, change the time (which turns it back on, see [rescheduledTo]) or run now (the plans page doesn't offer the switch for such plans either).
     */
    fun setEnabled(id: String, enabled: Boolean, nowMs: Long): Boolean {
        val trigger = store.get(id) ?: return false
        if (enabled && trigger.slotTaken(store.windows())) return false
        // When a condition plan is paused, the run still checking or waiting for a result no longer fires the action (same as editing); actions already running wrap up as usual
        if (!enabled && trigger.conditionGoal != null) {
            store.windows().filter { it.triggerId == id &&
                (it.state == TriggerWindowState.Claimed || it.state == TriggerWindowState.Dispatched) }
                .forEach { store.mark(it.key, TriggerWindowState.Skipped, CONDITION_PLAN_DISABLED) }
        }
        store.upsert(trigger.copy(enabled = enabled))
        rearm(nowMs)
        return true
    }

    /** After the time zone changes, local times and custom windows that follow the device's old time zone are recomputed in the new zone; those explicitly pinned to another zone (such as a UTC price window) are left alone. */
    fun rezone(nowMs: Long, fromZone: String, toZone: ZoneId) {
        if (fromZone == toZone.id) return
        store.all().filter { (it.enabled && it.calendarTime != null && it.calendarZone == fromZone) ||
            it.executionWindowZone == fromZone }
            .forEach { t ->
                val moveCalendar = t.enabled && t.calendarTime != null && t.calendarZone == fromZone
                // 한국향 포크: 원본은 여기서 UTC에 고정된 「할인 시간대」 창을 옮기지 않게 예외로 뒀다. 그 선택을 빼서 예외도 없다
                val moveExecution = t.executionWindowZone == fromZone
                store.upsert(
                    t.copy(
                        calendarZone = if (moveCalendar) toZone.id else t.calendarZone,
                        nextAtMs = if (moveCalendar) nextCalendarAt(t.calendarClocks(), toZone.id, t.calendarDays, nowMs) else t.nextAtMs,
                        executionWindowZone = if (moveExecution) toZone.id else t.executionWindowZone,
                    )
                )
            }
        rearm(nowMs)
    }

    fun fire(nowMs: Long) {
        if (paused.paused()) {
            // While paused, don't wait for idle: windows left waiting until after resuming would become a hidden queue that runs late automatically on resume
            store.claimDue(nowMs) { it.executionAtOrAfter(nowMs) == nowMs }
                .forEach { store.mark(it.key, TriggerWindowState.Skipped, PauseFlag.REASON) }
            rearm(nowMs)
            return
        }
        val idle = isIdle()
        store.claimDue(nowMs) { (!it.idleOnly || idle) && it.executionAtOrAfter(nowMs) == nowMs }.forEach { window ->
            val trigger = store.get(window.triggerId) ?: return@forEach
            try {
                dispatch(trigger, window)
                store.mark(window.key, TriggerWindowState.Dispatched)
            } catch (e: Exception) {
                store.mark(window.key, TriggerWindowState.Unknown, e::class.simpleName)
            }
        }
        rearm(nowMs)
    }
}

/** A plan stays around and is used every time it is due: for the channel side, only who it is is kept, not the reply position of the message that created the plan (see [com.wangzan101.mika.core.run.ChannelPeer.replyReference]). */
private fun TriggerDefinition.storable(): TriggerDefinition =
    if (channelPeer?.replyReference == null) this else copy(channelPeer = channelPeer.withoutReplyReference())
