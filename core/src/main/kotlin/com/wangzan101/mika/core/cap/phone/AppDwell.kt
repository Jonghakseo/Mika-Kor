// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.phone

import com.wangzan101.mika.core.screen.uistate.DwellInterrupted
import com.wangzan101.mika.core.screen.uistate.IdleScroll
import com.wangzan101.mika.core.screen.uistate.PageLimitReached
import com.wangzan101.mika.core.run.waitOrSteer
import com.wangzan101.mika.core.screen.uistate.ScreenPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * Dwell in apps during a task according to [AppPacing]: record each screen-changing action when done ([after]), and before the next one make up the time not yet dwelt ([before]).
 * [tempo] gives the actual pace of this App by package name ([AppTempo]; "fast" Apps are neither recorded nor waited on), [capped] says which Apps limit browsing speed (screens counted, subject to the cap).
 * When [idle] is given, this time's ranges allow it, and the caller passed a screen port (the next action does not act on a position on the screen), scroll gently a few times during the dwell per its plan ([ScreenPort.idleScroll]).
 * When an App that limits browsing speed has reached its screen-change cap in this task, [before] no longer waits and throws [PageLimitReached] (the same result page_limit as for web pages);
 * when the user steers during the dwell ([waitOrSteer]), it throws [DwellInterrupted]: the caller does not do this action, and the part not yet dwelt is still made up next time.
 */
internal class AppDwell(
    private val pacing: AppPacing,
    private val tempo: (String) -> AppTempo = { AppTempo.NORMAL },
    private val capped: (String) -> Boolean = { false },
    private val idle: IdleScroll? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    /** How long it dwelt, and how many times it scrolled gently during the dwell. */
    class Dwelt(val waitMs: Long, val idleScrolls: Int)

    /** Called after a gentle scroll during the dwell (the positions on the screen the model holds are no longer accurate). */
    var onIdleScroll: () -> Unit = {}

    private val tempos = HashMap<String?, AppTempo>()
    private val caps = HashMap<String, Boolean>()

    val paced: Boolean get() = pacing.paced

    /** A screen-changing action in [app] is done: [newScreen] it moved to a new screen, [counts] it counts toward the screen count (see [AppPacing.noteAction]). */
    fun after(app: String?, newScreen: Boolean, counts: Boolean = newScreen) {
        if (!paced) return
        val t = tempoOf(app)
        if (t == AppTempo.FAST) return
        pacing.noteAction(app, clock(), newScreen, t, counts, app?.let(::cappedOf) ?: false)
    }

    /**
     * Before the next screen-changing action in [app]: if not dwelt long enough, make up the rest. [textChars] is the number of characters on the screen right now (a new screen adds reading time by it).
     * "Fast" Apps neither wait nor check the cap. With [gate], check the screen cap first and throw [PageLimitReached] when it is reached. When [port] is given, it may scroll gently a few times during the dwell.
     */
    suspend fun before(app: String?, textChars: Int, gate: Boolean, port: ScreenPort? = null): Dwelt {
        if (!paced) return Dwelt(0, 0)
        if (tempoOf(app) == AppTempo.FAST) return Dwelt(0, 0)
        val cap = pacing.screenCap
        if (gate && app != null && cap != null && cappedOf(app) && pacing.capReached(app, true)) {
            throw PageLimitReached(app, pacing.screensIn(app), cap, PageLimitReached.Scope.APP_SCREENS)
        }
        val wait = pacing.waitBefore(clock(), textChars)
        if (wait <= 0) return Dwelt(0, 0)
        val plan = idle?.takeIf { port != null && pacing.idleAllowed() }
        val scrolls = if (plan != null) idleWait(port!!, plan, wait) else 0.also { pause(wait) }
        return Dwelt(wait, scrolls)
    }

    /** The user answered: the screen counts of all Apps start over. */
    fun userAnswered() = pacing.userAnswered()

    /** An outward action in [app] is done; with [done] (it succeeded), this App no longer has a screen cap. */
    fun outwardEnd(app: String, done: Boolean) {
        if (done) pacing.outwardDone(app)
    }

    /** Dwell [ms] milliseconds; if the user steers, stop dwelling and throw [DwellInterrupted]. */
    private suspend fun pause(ms: Long) {
        waitOrSteer { sleep(ms) } ?: throw DwellInterrupted()
    }

    /** Dwell [wait] milliseconds, scrolling gently a few times per [plan] meanwhile; when the port says scrolling is inconvenient right now (dialog, keyboard, focus), stop scrolling but still dwell the full time. Returns how many times it scrolled. */
    private suspend fun idleWait(port: ScreenPort, plan: IdleScroll, wait: Long): Int {
        val start = clock()
        var done = 0
        for (step in plan.plan(wait)) {
            val left = step.atMs - (clock() - start)
            if (left > 0) pause(left)
            val ok = try { port.idleScroll(step.fraction) } catch (e: CancellationException) { throw e } catch (e: Exception) { false }
            if (!ok) break
            done++
            onIdleScroll()
        }
        val rest = wait - (clock() - start)
        if (rest > 0) pause(rest)
        return done
    }

    private fun tempoOf(app: String?): AppTempo = if (app == null) AppTempo.NORMAL else synchronized(tempos) { tempos.getOrPut(app) { tempo(app) } }
    private fun cappedOf(app: String): Boolean = synchronized(caps) { caps.getOrPut(app) { capped(app) } }
}
