// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.safety.guard

/**
 * Judgment rules of the operation guards. Every rule looks at the same kind of facts: what action was done, on which target (the two combined into the action signature [actionSignature]),
 * the actual effect of the action (effect), and which UI state it led to; [OperationGuards] keeps counts from these facts, and this only turns counts into the level to give. Pure functions.
 *
 * At a dead end it first nudges: says clearly where it is stuck, and gives three ways out (take a clearly different route, ask the user, hand over what it has and say what is missing).
 * Only the last level of each ladder stops; it is just the last safety net, with a threshold far beyond the nudges; the ones about slowly going in circles are set by this task's step limit (see [lateStop]):
 *
 * | Signal | Nudge | Stop (safety net) |
 * |---|---|---|
 * | Same action + same target repeated (within the last [LOOP_WINDOW]) | 3, 6 | 12 |
 * | Same, for diagnostic tools that look at the UI (counted per tool) | 6, 9 | 15 |
 * | Action had no effect (effect is no_effect, or the UI is unchanged after acting), consecutive | 3, 6, 9 | 12 |
 * | Read again while the page hasn't changed, nothing new read | 5, 8 | 12 |
 * | Consecutive failures (ways out attached from the 4th) | 2, 4 | 8 |
 * | Unrecoverable failures | 1 | 3 |
 * | Back to the same state (not repeated while circling; the circling rule speaks then) | 3, 6 | 1/4 of the step limit (at least 10) |
 * | Circling between two or three states (full rounds) | 3, 4 | 1/5 of the step limit (at least 6) |
 * | N consecutive actions without reaching any new state | 8, 16 | 1/2 of the step limit (at least 24) |
 *
 * When the step limit is unknown, [DEFAULT_BUDGET] is used.
 */
internal object GuardRules {
    /** Which level of the ladder a count has reached: [threshold] is this level's threshold. */
    data class Rung(val threshold: Int, val severity: Severity)

    /** How many recent actions repeated actions are looked for in. */
    const val LOOP_WINDOW = 16

    /** The number of steps assumed when the task's step limit is unknown. */
    const val DEFAULT_BUDGET = 60

    /** The repeated-action ladder: nudge, nudge again, stop. Diagnostic tools that look at the UI repeat often by nature, so their thresholds are higher. */
    fun repeatLadder(diagnostic: Boolean): List<Int> = if (diagnostic) listOf(6, 9, 15) else listOf(3, 6, 12)

    /** The ladder for actions with no effect. */
    val NO_EFFECT_LADDER = listOf(3, 6, 9, 12)

    /** The ladder for rereading while the page hasn't changed. */
    val REREAD_LADDER = listOf(5, 8, 12)

    /** The consecutive-failure ladder; unrecoverable failures use [UNRECOVERABLE_LADDER] instead. */
    val FAILURE_LADDER = listOf(2, 4, 8)
    val UNRECOVERABLE_LADDER = listOf(1, 3)

    /** From this consecutive failure on, the nudge includes the ways out. */
    const val FAILURE_WAYS_OUT = 4

    /** The most states per round that circling looks at. */
    const val MAX_CYCLE = 3

    /** The ladder for returning to the same state ([budget] is the task's step limit). */
    fun sameStateLadder(budget: Int?) = listOf(3, 6, lateStop(budget, 4, 10))

    /** The circling ladder (full rounds). */
    fun cycleLadder(budget: Int?) = listOf(3, 4, lateStop(budget, 5, 6))

    /** The ladder for the number of consecutive actions that reached no new state. */
    fun noNewStateLadder(budget: Int?) = listOf(8, 16, lateStop(budget, 2, 24))

    /** The safety-net threshold: 1/[divisor] of the step limit, at least [floor] (it must be far beyond the nudges). */
    fun lateStop(budget: Int?, divisor: Int, floor: Int): Int = maxOf(floor, (budget ?: DEFAULT_BUDGET) / divisor)

    /**
     * Which level of the ladder [ladder] (ascending, the last level stops) the count [count] has reached. Null if it hasn't reached the first level, or this level ([warnedAt] is the threshold already nudged at) was already nudged;
     * at the top level with [canStop] it stops, otherwise it nudges.
     */
    fun climb(count: Int, ladder: List<Int>, warnedAt: Int, canStop: Boolean): Rung? {
        val threshold = ladder.lastOrNull { count >= it } ?: return null
        if (threshold <= warnedAt) return null
        return Rung(threshold, if (threshold == ladder.last() && canStop) Severity.Stop else Severity.Warn)
    }

    /** The tail circles between [period] different states: [length] is the length of the tail that fits the circle, [rounds] is how many full rounds were made. */
    data class Cycle(val period: Int, val length: Int) {
        val rounds: Int get() = length / period
    }

    /**
     * Whether the tail of the states visited in order (adjacent ones differ) circles between 2–[MAX_CYCLE] states: A B A B is 2 rounds of a 2-state circle,
     * A B C A B C is 2 rounds of a 3-state circle. Null if not at least one step repeats; when several circle lengths fit, the one that went the longest is taken.
     */
    fun cycle(trail: List<Long>): Cycle? {
        var best: Cycle? = null
        for (p in 2..MAX_CYCLE) {
            if (trail.size < p + 1) continue
            if (trail.takeLast(p).toSet().size != p) continue
            var len = p
            var i = trail.size - 1
            while (i - p >= 0 && trail[i] == trail[i - p]) { len++; i-- }
            if (len > p && (best == null || len > best.length)) best = Cycle(p, len)
        }
        return best
    }

    /** The level to give for [consecutive] consecutive failures, [unrecoverable] of them unrecoverable; null if below the thresholds. */
    fun failures(consecutive: Int, unrecoverable: Int): Severity? = when {
        consecutive >= FAILURE_LADDER.last() || unrecoverable >= UNRECOVERABLE_LADDER.last() -> Severity.Stop
        consecutive >= FAILURE_LADDER.first() || unrecoverable >= UNRECOVERABLE_LADDER.first() -> Severity.Warn
        else -> null
    }
}
