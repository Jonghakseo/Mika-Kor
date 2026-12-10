// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.phone

import com.wangzan101.mika.core.screen.uistate.Pace
import kotlin.random.Random
import com.wangzan101.mika.core.screen.uistate.IdleScroll

/**
 * The pace of step-by-step operation in an App (pure logic, touches neither clock nor UI): after a tap a person always looks before tapping again, and on a new screen looks for a while first.
 * After each screen-changing action ([noteAction]), whether it moved to a new screen sets the minimum gap before the next action; before the next action ask [waitBefore]:
 * if the gap is not yet long enough, make up the remaining time.
 *
 * - Continuing on the same screen (typing, flipping a switch, only one or two elements changed): dwell a random span from [Limits.sameScreenMs];
 * - Moved to a new screen (UI changed a lot, switched App): dwell a span from [Limits.newScreenMs], plus reading time by the number of characters on that screen
 *   ([Limits.readMsPerChar], at most [Limits.maxReadMs]);
 * - Occasionally ([Limits.pauseChance]) dwell a bit longer ([Limits.pauseMs]); one dwell does not exceed [Limits.maxDwellMs];
 * - The dwell counts from when the previous action finished; time the model spends thinking and reading the screen counts too, and only the shortfall is made up.
 * - When this App's actual pace is [AppTempo.CAREFUL] (Human-like in settings, a per-app override, or app knowledge saying it limits browsing speed), dwell with the [careful] ranges (longer);
 *   actions done in an [AppTempo.FAST] App record no dwell and also clear what was recorded before: no waiting inside, and no making up an old dwell on leaving.
 * - For Apps that limit browsing speed ([capped] true), moves to a new screen are still counted; when [screenCap] is given, a task changes screens at most that many times, after which [capReached] is true
 *   and the caller stops changing screens; the count restarts after the user answers ([userAnswered]); once this task has succeeded in an outward action in this App ([outwardDone], sending, submitting and the like)
 *   the cap no longer applies. By default there is no cap ([screenCap] is null): a hard stop to ask the user would keep reading/summarizing tasks and tasks with nobody around from finishing,
 *   so the risk of getting blocked is kept down by longer dwells. Same terminology as the page-by-page pace on the web ([com.wangzan101.mika.core.cap.web.PagePacing]).
 *
 * [Off] never waits and sets no cap (used for "fast", tests, and callers that need no pacing).
 */
class AppPacing(
    private val random: Random?,
    val limits: Limits = Limits(),
    val careful: Limits = Limits.CAREFUL,
    /** How many times at most an App that limits browsing speed may move to a new screen in a task (between user answers); null means no cap (default). */
    val screenCap: Int? = null,
) {
    /** Durations are in milliseconds. */
    data class Limits(
        /** Dwell range when continuing on the same screen. */
        val sameScreenMs: LongRange = 500L..1_200L,
        /** Dwell range after moving to a new screen (excluding reading time). */
        val newScreenMs: LongRange = 900L..2_000L,
        /** How much reading time to add per character on a new screen; 0 adds none. */
        val readMsPerChar: Long = 0L,
        /** Upper limit of the reading time. */
        val maxReadMs: Long = 0L,
        /** The chance of dwelling a bit longer. */
        val pauseChance: Double = 0.05,
        /** The extra range added when dwelling a bit longer. */
        val pauseMs: LongRange = 600L..1_500L,
        /** Upper limit of one dwell. */
        val maxDwellMs: Long = 3_500L,
        /** When dwelling long enough on a new screen, it may scroll gently a few times during the dwell (see [com.wangzan101.mika.core.screen.uistate.IdleScroll]). */
        val idleScroll: Boolean = false,
    ) {
        companion object {
            /** Apps that limit browsing speed (and all Apps when "Human-like"): dwell longer, read by character count, scroll gently a few times during the dwell. */
            val CAREFUL = Limits(
                sameScreenMs = 900L..2_200L, newScreenMs = 2_500L..5_000L, readMsPerChar = 15L, maxReadMs = 8_000L,
                pauseChance = 0.1, pauseMs = 2_000L..5_000L, maxDwellMs = 15_000L, idleScroll = true,
            )
        }
    }

    private class Last(val app: String?, val atMs: Long, val newScreen: Boolean, val baseMs: Long, val limits: Limits)

    private var last: Last? = null

    /** How many times each App that limits browsing speed has moved to a new screen in this task (since the user last answered). */
    private val screens = HashMap<String, Int>()

    /** Apps where an outward action was done in this task: the screen cap no longer applies to them; a user answer does not clear this either. */
    private val outward = HashSet<String>()

    /** Paced (not [Off]). */
    val paced: Boolean get() = random != null

    /**
     * A screen-changing action is done in [app] (package name; null if unknown): [newScreen] means it moved to a new screen,
     * with [counts] this screen counts toward the screen count of an App that limits browsing speed (scrolling down to read the rest of the same page does not count).
     * [tempo] is this App's actual pace ([AppTempo.FAST] records no dwell), [capped] says whether it limits browsing speed (screens counted, subject to the cap).
     */
    @Synchronized
    fun noteAction(app: String?, nowMs: Long, newScreen: Boolean, tempo: AppTempo = AppTempo.NORMAL, counts: Boolean = newScreen, capped: Boolean = false) {
        val r = random ?: return
        // An action done in a "fast" App clears the dwell recorded before: no waiting inside, and no making up an old dwell on leaving
        if (tempo == AppTempo.FAST) {
            last = null
            return
        }
        val l = limitsFor(tempo)
        var base = Pace.pick(r, if (newScreen) l.newScreenMs else l.sameScreenMs)
        if (r.nextDouble() < l.pauseChance) base += Pace.pick(r, l.pauseMs)
        last = Last(app, nowMs, newScreen, base.coerceAtMost(l.maxDwellMs), l)
        if (newScreen && counts && capped && app != null) screens[app] = (screens[app] ?: 0) + 1
    }

    /**
     * How long to wait before the next action: the remaining time if not dwelt long enough since the previous action, otherwise 0.
     * [textChars] is the number of characters on the screen right now: when the previous action moved to a new screen, reading time is added by it. Always 0 for [Off].
     */
    @Synchronized
    fun waitBefore(nowMs: Long, textChars: Int = 0): Long {
        val l = last ?: return 0
        val read = if (l.newScreen) (textChars.coerceAtLeast(0) * l.limits.readMsPerChar).coerceAtMost(l.limits.maxReadMs) else 0L
        val dwell = (l.baseMs + read).coerceAtMost(l.limits.maxDwellMs)
        return (dwell - (nowMs - l.atMs)).coerceIn(0, l.limits.maxDwellMs)
    }

    /** This dwell may scroll gently a few times: the previous action moved to a new screen, and the ranges in use allow it. */
    @Synchronized
    fun idleAllowed(): Boolean = last?.let { it.newScreen && it.limits.idleScroll } == true

    /** How many times [app] has moved to a new screen in this task (since the user last answered). */
    @Synchronized
    fun screensIn(app: String): Int = screens[app] ?: 0

    /** The number of times [app] moved to a new screen has reached the cap (only checked for [capped] Apps): before changing screens again it must stop first (and only go on looking once the user agrees). Always false for ordinary Apps, Apps where an outward action was done, and [Off]. */
    @Synchronized
    fun capReached(app: String?, capped: Boolean): Boolean =
        random != null && app != null && capped && app !in outward && screenCap != null && screensIn(app) >= screenCap

    /** This task did an outward action (send, submit) in [app]: for the rest of the time this App has no screen cap. */
    @Synchronized
    fun outwardDone(app: String) {
        if (random != null) outward += app
    }

    /** The user answered (answered a follow-up question, handed back a takeover): the screen counts of all Apps start over. */
    @Synchronized
    fun userAnswered() = screens.clear()

    private fun limitsFor(tempo: AppTempo) = if (tempo == AppTempo.CAREFUL) careful else limits

    companion object {
        /** Never waits. */
        val Off = AppPacing(null)

        /** A human-like pace of step-by-step operation in Apps; [random] can be swapped for a fixed seed (tests). */
        fun human(random: Random = Random.Default, limits: Limits = Limits(), careful: Limits = Limits.CAREFUL) =
            AppPacing(random, limits, careful)
    }
}
