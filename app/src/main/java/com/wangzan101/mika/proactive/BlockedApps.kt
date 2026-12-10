// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.proactive

import com.wangzan101.mika.core.device.access.AppAccessState
import com.wangzan101.mika.core.proactive.NoticeDecision
import com.wangzan101.mika.core.proactive.NoticeFilter
import com.wangzan101.mika.core.proactive.NoticeInbox
import com.wangzan101.mika.core.proactive.NoticeRecord

/**
 * What the "App access" setting looks like at this moment: [known] is whether it could be read; when it could, [blocked] are the blocked package names.
 * Unreadable does not mean nothing is blocked: then we don't know which apps are off-limits, so Proactive stops entirely (no reading, no sending, nothing brought into tasks), and what has been collected is left alone.
 */
data class AppGate(val known: Boolean, val blocked: Set<String>) {
    companion object {
        /** Built from what "App access" stores, carrying whether it could be read as well (carrying only the blocked set would treat unreadable as nothing blocked). */
        fun of(state: AppAccessState) = AppGate(state.available, state.blocked)
    }
}

/** How apps blocked in "App access" are treated in Proactive: no digest; after blocking, what was already accepted is removed too. All called on the serial coroutine of ProactiveRuntime. */
internal object BlockedApps {
    /** Whether this app's notifications can be read now (the package-name gate, before reading content): none are read when "App access" can't be read. */
    fun readable(pkg: String, allowed: Set<String>, gate: AppGate): Boolean =
        gate.known && NoticeFilter.decidePackage(pkg, allowed, gate.blocked) == NoticeDecision.Keep

    /** Whether this notification is accepted now (checked again after cleaning and splitting); none are accepted when "App access" can't be read. */
    fun admits(r: NoticeRecord, allowed: Set<String>, gate: AppGate): Boolean =
        gate.known && NoticeFilter.decide(r, allowed, gate.blocked) == NoticeDecision.Keep

    /**
     * Whether this app can be learned from now: checked, not set to "don't learn from it", not blocked in "App access", and not Mika itself.
     * "App access" being unreadable is not handled here ([blocked] is empty then): the learning side uses this to clear pending events, and when it can't be read it should only stay paused, not clear.
     */
    fun learnEligible(pkg: String, allowed: Set<String>, optOut: Set<String>, blocked: Set<String>): Boolean =
        pkg in allowed && pkg !in optOut && pkg !in blocked && !NoticeFilter.isSelf(pkg)

    /**
     * The blocked apps changed ([blocked] is the current full set): their records leave the inbox (triage results and reminders go with the inbox),
     * an in-flight triage request for one of them is cancelled, their events waiting to be learned are dropped and an in-flight learn request is cancelled (learning goes by [learnEligible]),
     * and their stored notification text and the digest lines learned from them are removed too.
     */
    fun purge(blocked: Set<String>, inbox: NoticeInbox, triage: TriageRunner, learn: LearnRunner) {
        inbox.removePackages { it !in blocked }
        triage.dropApps { it !in blocked }
        learn.forgetApps(blocked)
    }

    /**
     * "App access" changed ([gate] is the current one): if it can be read, clear by the blocked set ([purge]); if it can't be read, delete nothing (we don't know which apps are blocked).
     * In both cases triage and learning take another look: while it can't be read they stop their in-flight requests and wait; once it can be read they carry on. Clear first, then look, so blocked apps don't get sent again.
     */
    fun accessChanged(gate: AppGate, inbox: NoticeInbox, triage: TriageRunner, learn: LearnRunner) {
        if (gate.known) purge(gate.blocked, inbox, triage, learn) else learn.poke()
        triage.poke()
    }
}
