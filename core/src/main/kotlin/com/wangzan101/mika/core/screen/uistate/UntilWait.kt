// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate

import com.wangzan101.mika.core.tool.Until
import com.wangzan101.mika.core.tool.UntilOutcome
import com.wangzan101.mika.core.run.waitOrSteer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** Minimum gap between two screen reads: UI events come in bursts, so there is no need to read once for each. */
private const val MIN_GAP_MS = 200L
/** When the port does not report UI events, re-read at this interval; also the longest gap between two checks for whether the user has steered. */
private const val POLL_MS = 500L
/** When waiting for "UI stable", the upper limit handed to the port for each wait (the port judges by its own quiet duration). */
private const val STABLE_SLICE_MS = 1_500L
/** How many consecutive reads an anomaly needs before it counts (old and new windows briefly coexist during a page change). */
private const val CONFIRM_READS = 2

/**
 * The wait after one step in a multi-step batch is done: reads the screen repeatedly per [Until] (without registering refs) and compares literally; the same for phone and web, going only through [ScreenPort] and screen-read results.
 * Wakes early when the port has UI events ([ScreenPort.awaitChange]), otherwise re-reads after a while. When it sees an anomaly (a dialog, another package covering it, a switched app),
 * the user steering, or the time limit, it stops waiting and hands back for the model to judge. The baseline is the screen when the wait started: switches caused by the step itself are checked separately by the execution entry point.
 */
internal class UntilWait(
    private val screen: ScreenPort,
    private val read: suspend () -> ScreenSnapshot?,
    private val clock: () -> Long,
    private val interrupted: () -> Boolean,
) {
    suspend fun run(until: Until): UntilOutcome {
        val start = clock()
        val timeout = until.timeoutMs.coerceIn(0, Until.MAX_MS)
        // Always ends even when the clock does not advance (tests, clock errors): each round spends at least MIN_GAP_MS
        val maxRounds = timeout / MIN_GAP_MS + 2
        var base: ScreenSnapshot? = null
        var stableNow = false
        var suspect: String? = null
        var seen = 0
        fun done(met: Boolean, stopped: String?) = UntilOutcome(met, stopped, (clock() - start).coerceAtLeast(0))
        repeat(maxRounds.toInt()) {
            val snap = read()
            if (snap != null) {
                val first = base ?: snap.also { base = it }
                // With an anomaly this round does not count as satisfied: text showing behind a dialog does not mean the work can continue
                val odd = unexpected(first, snap, until)
                if (odd == null && (!until.stable || stableNow) && holds(until, snap)) return done(true, null)
                if (odd != null && odd == suspect) seen++ else { suspect = odd; seen = if (odd == null) 0 else 1 }
                // While a page dialog is up the page is paused, so no need to read once more to confirm
                if (suspect != null && (seen >= CONFIRM_READS || snap.web?.dialog != null)) return done(false, suspect)
            }
            if (interrupted()) return done(false, UntilOutcome.NEW_MESSAGE)
            val left = timeout - (clock() - start)
            if (left <= 0) return done(false, UntilOutcome.TIMEOUT)
            // Each wait segment ends immediately when the user steers (see waitOrSteer), rather than waiting for the next round to check
            if (until.stable) {
                stableNow = waitOrSteer { waitStable(minOf(left, STABLE_SLICE_MS)) } ?: return done(false, UntilOutcome.NEW_MESSAGE)
            } else if (waitOrSteer { awaitChange(minOf(left, POLL_MS)) } ?: return done(false, UntilOutcome.NEW_MESSAGE)) {
                delay(MIN_GAP_MS)
            }
        }
        return done(false, UntilOutcome.TIMEOUT)
    }

    private suspend fun waitStable(ms: Long): Boolean =
        try { screen.waitStable(ms) } catch (e: CancellationException) { throw e } catch (e: Exception) { delay(ms); false }

    private suspend fun awaitChange(ms: Long): Boolean =
        try { screen.awaitChange(ms) } catch (e: CancellationException) { throw e } catch (e: Exception) { delay(ms); false }

    companion object {
        /** Whether the condition holds right now (only the items given are checked); compared by element name, case-insensitive, the same as the expect check in action results. */
        fun holds(until: Until, s: ScreenSnapshot): Boolean {
            val names = s.elements.map { it.name }
            until.appears?.trim()?.let { want -> if (names.none { it.contains(want, ignoreCase = true) }) return false }
            // Reading nothing at all (protected, unreadable) does not count as "already gone"
            until.gone?.trim()?.let { gone -> if (names.isEmpty() || names.any { it.contains(gone, ignoreCase = true) }) return false }
            until.place?.trim()?.let { p -> if (!inPlace(s, p)) return false }
            return true
        }

        private fun inPlace(s: ScreenSnapshot, p: String) =
            s.packageName?.contains(p, ignoreCase = true) == true || s.web?.url?.contains(p, ignoreCase = true) == true

        /**
         * Compared with the screen [base] when the wait started, whether there is an obvious anomaly in [now] right now; null if none.
         * A page dialog up, or an extra application window from the same app, is [UntilOutcome.POPUP]; an extra application or system window from another package is [UntilOutcome.SYSTEM_DIALOG];
         * the foreground switched to another app (and not the one [until] is waiting for) is [UntilOutcome.APP_SWITCHED]. Changing sites on the web is normal navigation and does not count as switching apps.
         */
        fun unexpected(base: ScreenSnapshot, now: ScreenSnapshot, until: Until): String? {
            if (now.web?.dialog != null && base.web?.dialog == null) return UntilOutcome.POPUP
            val top = now.packageName
            val foreign = { s: ScreenSnapshot ->
                s.windows.filter { it.type in OVERLAY_TYPES && it.packageName != null && it.packageName != s.packageName }.map { it.id }.toSet()
            }
            if ((foreign(now) - foreign(base)).isNotEmpty()) return UntilOutcome.SYSTEM_DIALOG
            if (now.web == null && top != null && top != base.packageName && until.place?.let { inPlace(now, it.trim()) } != true) return UntilOutcome.APP_SWITCHED
            val own = { s: ScreenSnapshot -> s.windows.count { it.type == APPLICATION && it.packageName == top } }
            if (top == base.packageName && own(now) > own(base)) return UntilOutcome.POPUP
            return null
        }

        private const val APPLICATION = "application"
        private val OVERLAY_TYPES = setOf(APPLICATION, "system")
    }
}
