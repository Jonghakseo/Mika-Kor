// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

/**
 * Confidence levels of a source (app), set by the user per app:
 * - [Low]: triage and reminders only; nothing is digested from it.
 * - [Mid]: digested into topics, contacts and the daily digest (default); taken into tasks only at the boldest level.
 * - [High]: what is digested from it is taken into tasks once it reaches the thresholds, at the Balanced and Bold levels (see [LearnLevel.intoTasks]).
 */
enum class SourceTier(val wire: String) {
    Low("low"), Mid("mid"), High("high");

    companion object {
        fun ofWire(s: String?): SourceTier? = entries.firstOrNull { it.wire == s }
    }
}

/**
 * How far Mika goes: one master switch that sets a group of thresholds at once. [Conservative] takes nothing into tasks.
 * At any level, Mika never speaks up on its own before the user taps, and never replies on the user's behalf.
 *
 * - [topicDays]: on how many different days a topic must have appeared to count as established.
 * - [surfaceCap]: at most how many different conversations are surfaced per app per day.
 * - [intoTasks]: which source levels' digested results (established topics, contacts, lines in the daily digest) are taken into tasks; empty means none.
 */
enum class LearnLevel(val wire: String, val topicDays: Int, val surfaceCap: Int, val intoTasks: Set<SourceTier>) {
    Conservative("conservative", topicDays = 2, surfaceCap = 10, intoTasks = emptySet()),
    Balanced("balanced", topicDays = 2, surfaceCap = 20, intoTasks = setOf(SourceTier.High)),
    Aggressive("aggressive", topicDays = 1, surfaceCap = Int.MAX_VALUE, intoTasks = setOf(SourceTier.Mid, SourceTier.High));

    /** Whether this topic counts as established at this level. */
    fun established(t: ObservedTopic): Boolean = t.days >= topicDays

    companion object {
        fun ofWire(s: String?): LearnLevel = entries.firstOrNull { it.wire == s } ?: Conservative
    }
}
