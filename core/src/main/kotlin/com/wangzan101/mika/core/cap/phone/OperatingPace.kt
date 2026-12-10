// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.phone

import com.wangzan101.mika.core.screen.uistate.PlacePace
import kotlin.random.Random

/**
 * "Operating pace" in settings: whether operation in Apps is fast or human-like. The gestures themselves (pause before touch-down, hold duration, landing offset, arc) are human-like in all three; see [GesturePacing].
 *
 * - [FAST] (default): no extra pauses between actions, typing writes the whole text at once, no screen cap; Apps that limit browsing speed are preset to "Human-like" in the per-app overrides and are still slowed down as before;
 * - [STANDARD]: typing comes out in chunks, with a short pause between actions (about 0.5–1.2 s on the same screen, about 1–2 s on a new screen),
 *   and Apps that limit browsing speed use the slow set (longer dwells, reading by character count, a screen cap, slower typing);
 * - [HUMAN]: all Apps use the slow set of dwelling and typing; the screen cap still only applies to Apps that limit browsing speed.
 *
 * The global level and the per-app overrides ([AppPacePlan]) together decide the actual pace of each App.
 */
enum class OperatingPace {
    FAST, STANDARD, HUMAN;

    /** The pace of step-by-step operation in Apps for this task (as it is without per-app overrides; with overrides see [AppPacePlan]). */
    fun appPacing(random: Random = Random.Default): AppPacing = when (this) {
        FAST -> AppPacing.Off
        STANDARD -> AppPacing.human(random)
        HUMAN -> AppPacing.human(random, limits = AppPacing.Limits.CAREFUL)
    }

    /** Which pace Apps are operated at under this level (dwelling and typing; see [AppTempo]). */
    val tempo: AppTempo
        get() = when (this) {
            FAST -> AppTempo.FAST
            STANDARD -> AppTempo.NORMAL
            HUMAN -> AppTempo.CAREFUL
        }

    /** The typing pace in an App whose app knowledge says [pace]. */
    fun typing(pace: PlacePace, random: Random = Random.Default): TypingPacing = when {
        this == FAST -> TypingPacing.Instant
        this == HUMAN || pace == PlacePace.CAREFUL -> TypingPacing.human(random, TypingPacing.Limits.CAREFUL)
        else -> TypingPacing.human(random)
    }

    /** The typing pace in an App at the [tempo] pace (fast writes at once, careful types slower). */
    fun typing(tempo: AppTempo, random: Random = Random.Default): TypingPacing = when (tempo) {
        AppTempo.FAST -> TypingPacing.Instant
        AppTempo.CAREFUL -> TypingPacing.human(random, TypingPacing.Limits.CAREFUL)
        AppTempo.NORMAL -> TypingPacing.human(random)
    }

    /** The typing pace in Apps under this level (fast writes at once, human-like/careful is slower; used for the level after per-app overrides). */
    fun typing(random: Random = Random.Default): TypingPacing = typing(tempo, random)

    companion object {
        val DEFAULT = FAST

        /** The stored name (case-insensitive); null if not recognized. */
        fun parse(value: String?): OperatingPace? = entries.firstOrNull { it.name.equals(value?.trim(), ignoreCase = true) }
    }
}
