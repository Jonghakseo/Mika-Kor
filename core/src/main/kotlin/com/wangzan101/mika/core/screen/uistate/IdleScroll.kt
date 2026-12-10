// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate

import kotlin.math.abs
import kotlin.random.Random

/**
 * Small incidental moves during a dwell (pure logic, doesn't touch the page): a person waiting to turn to the next page often scrolls this page down a bit, and now and then back up a bit.
 * Only done when a dwell is long enough ([Limits.minWaitMs]); 1–3 moves ([Limits.count]), each scrolling a small part of the viewport height ([Limits.stepFraction]),
 * mostly down, occasionally ([Limits.upChance]) back up a bit, but never back up more than was scrolled down before; the moves together total no more than [Limits.maxTotal] viewports,
 * and the net movement no more than [Limits.maxNet] viewports. The moments fall within the dwell, leaving a margin at the start and end ([Limits.leadMs], [Limits.tailMs]).
 * Only scrolls the page: no pointer moves, no hovering, no taps.
 */
class IdleScroll(private val random: Random, val limits: Limits = Limits()) {
    /** Durations in milliseconds, amounts in viewport heights. */
    data class Limits(
        val minWaitMs: Long = 3_000L,
        val count: IntRange = 1..3,
        val stepFraction: ClosedFloatingPointRange<Double> = 0.06..0.16,
        val upChance: Double = 0.25,
        val maxTotal: Double = 0.45,
        val maxNet: Double = 0.3,
        val leadMs: Long = 800L,
        val tailMs: Long = 1_200L,
        /** At least this long between two moves. */
        val gapMs: Long = 700L,
    )

    /** One move: at [atMs] after the dwell starts, scroll [fraction] viewports (positive is down). */
    data class Step(val atMs: Long, val fraction: Double)

    /** Which moves to make during a dwell of [waitMs]; empty if too short. */
    fun plan(waitMs: Long): List<Step> {
        val l = limits
        if (waitMs < l.minWaitMs) return emptyList()
        val room = waitMs - l.leadMs - l.tailMs
        if (room < 0) return emptyList()
        // How many moves fit in the dwell (at least gapMs between two moves)
        val fits = (room / l.gapMs + 1).toInt()
        val n = random.nextInt(l.count.first, l.count.last + 1).coerceAtMost(fits).coerceAtLeast(1)
        var total = 0.0
        var net = 0.0
        val fractions = mutableListOf<Double>()
        repeat(n) { i ->
            val size = random.nextDouble(l.stepFraction.start, l.stepFraction.endInclusive)
            val up = i > 0 && net > 0 && random.nextDouble() < l.upChance
            val f = if (up) -minOf(size, net) else minOf(size, l.maxNet - net)
            if (abs(f) < MIN_STEP || total + abs(f) > l.maxTotal) return@repeat
            fractions += f
            total += abs(f)
            net += f
        }
        // Moments: scattered evenly over the available span, then sorted, with no two moves closer than gapMs
        val times = MutableList(fractions.size) { l.leadMs + random.nextLong(0, room + 1) }.sorted().toMutableList()
        for (i in 1 until times.size) times[i] = maxOf(times[i], times[i - 1] + l.gapMs)
        return fractions.indices.mapNotNull { i -> times[i].takeIf { it <= waitMs - l.tailMs }?.let { Step(it, fractions[i]) } }
    }

    private companion object {
        /** A move smaller than this is skipped (the scroll wouldn't be noticeable). */
        const val MIN_STEP = 0.02
    }
}
