// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.proactive

import com.wangzan101.mika.core.proactive.NoticeInbox
import com.wangzan101.mika.core.proactive.NoticeTriage
import com.wangzan101.mika.core.proactive.ProactiveCall
import com.wangzan101.mika.core.proactive.TargetedModel
import com.wangzan101.mika.core.proactive.TriageConsent
import com.wangzan101.mika.core.proactive.TriageCounts
import com.wangzan101.mika.core.proactive.TriageGate
import com.wangzan101.mika.core.proactive.TriageMark
import com.wangzan101.mika.core.proactive.TriagePlan
import com.wangzan101.mika.core.proactive.TriagePlanner
import com.wangzan101.mika.core.proactive.TriageResult
import com.wangzan101.mika.core.proactive.TriageTarget
import com.wangzan101.mika.core.model.usage.ProactiveBudget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * What triage needs from elsewhere in the app is all provided by MikaApp via lambdas: none of it is touched while triage is off (provider config, usage ledger).
 * [target] is the provider and model that would be used now (doesn't build a model; for the UI and the check at the door); [model] builds the model, together with the target it was built from
 * (read from the config in the same pass; the approval is checked against it before sending); [busy] is "a task is running".
 */
class TriageHooks(
    val target: () -> TriageTarget?,
    /** Builds the model. The parameter is which kind of request is being sent this time (the reply limit is set from it). */
    val model: (ProactiveCall) -> TargetedModel?,
    val tokensToday: () -> Long,
    val callsToday: () -> Long,
    val usageVersion: () -> StateFlow<Long>,
    val busy: StateFlow<Boolean>,
)

enum class TriageStatus {
    Off,
    /** Triage is on, but Proactive isn't watching (during Quit Mika completely): do nothing. */
    Paused,
    NoModel,
    NeedsConsent,
    /** The "App access" settings can't be read: it's unknown which apps are off-limits, so pause; pending items are kept. */
    Suspended,
    /** The model can't be reached (or didn't respond before the timeout): pause everything for a while, then retry; pending items are kept. */
    Unreachable,
    Locked,
    /** A task is running; wait for it to finish. */
    Busy,
    /** Triage's token share is used up for today (or a request was refused, counted by tokens): continue tomorrow. */
    TokensUsedUp,
    /** Triage's request-count share is used up for today: continue tomorrow. */
    CallsUsedUp,
    /** Pending items are waiting for this app to fill a batch, or a judged notification got new content and is waiting for the cooldown to end. */
    Waiting,
    Sending,
    Idle,
}

/**
 * For the UI: the current state, each entry's result (by notification key; a matching post time means this round's result, one older than the record is the result from before the cooldown), and a few counts.
 */
data class TriageState(
    val status: TriageStatus = TriageStatus.Off,
    val marks: Map<String, TriageMark> = emptyMap(),
    val counts: TriageCounts = TriageCounts(),
)

/**
 * Triage scheduling: runs on [ProactiveRuntime]'s serial coroutine, alive only while watching ([watch]).
 *
 * Power saving: no polling. Look once ([evaluate]) only when the inbox changes, the lock state changes, [TriageHooks.busy] changes, or the switch or budget is changed from outside ([poke]);
 * timers (batch filling, cooldown of judged or failed notifications) exist only while unlocked and are canceled as soon as it is seen locked; what fell due while locked is looked at after unlock. A request in flight while locked is canceled too, and that batch stays pending (not a failure) and is sent after unlock.
 * Only one batch is sent at a time, and a batch has only one app. No automatic retry: a failed batch is recorded as failed and pauses for a time based on the number of consecutive failures; updates during the pause are not sent,
 * and it judges again only if there is new content after the pause; without new content it sends again only when the user taps "Retry the failed ones once" ([retryFailed]).
 * When the budget is used up (a request is refused, or the ledger has hit the limit) it quietly stops for the day.
 * Results stay only in memory ([TriagePlanner]); the log ([log]) records only result categories and counts, not notification text or reasons.
 */
internal class TriageRunner(
    private val inbox: NoticeInbox,
    private val hooks: TriageHooks,
    private val on: () -> Boolean,
    private val consent: () -> TriageConsent?,
    private val budgetLimit: () -> Long,
    private val language: () -> String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val planner: TriagePlanner = TriagePlanner(),
    private val log: (String) -> Unit = {},
    /** The maximum number of distinct conversations each app can raise notices for per day (varies with How far Mika goes). */
    private val surfaceCap: () -> Int = { TriagePlanner.SURFACE_CAP_PER_APP },
    /** "App access" can't be read: pause and send no requests; pending items are kept as before and triage resumes once it can be read. */
    private val suspended: () -> Boolean = { false },
    /** The request slot shared with digests (only one background request at a time); if none is given, it has one of its own. */
    private val slot: RequestSlot = RequestSlot(),
) {
    private val mutable = MutableStateFlow(TriageState())
    val state: StateFlow<TriageState> = mutable.asStateFlow()

    private var host: CoroutineScope? = null
    private var readLocked: () -> Boolean = { true }
    private var timer: Job? = null
    private var inFlight: Job? = null

    /**
     * When the model can't be reached (network down, proxy down), or is reached but gives no response before the timeout, everything pauses for a while, not just the few notifications in this batch: this has nothing to do with the notifications' content,
     * and with only a per-conversation cooldown, every new conversation would connect again (a new conversation isn't in cooldown); when many arrive, that means reconnecting nonstop and wasting requests.
     * The more consecutive failures to connect, the longer the pause ([TriagePlanner.failureHoldMs]). Cleared when a batch is judged, the user taps retry, the provider or model changes, or watching starts again.
     * The batch that couldn't connect stays pending triage as before and does not count as a failure; a batch that timed out counts as failed (the problem may be in the batch itself; it isn't resent automatically, the user can retry by hand).
     */
    private var unreachable = 0
    private var unreachableUntilMs = 0L
    /** Which provider's model was in use when the pause started: if it changes, the pause ends. Identified by provider id and model name (same as consent), not by display name, not by comparing objects. */
    private var unreachableTarget: TriageConsent? = null

    private fun reachableAgain() {
        unreachable = 0
        unreachableUntilMs = 0L
        unreachableTarget = null
    }

    /** For tests: whether the timer (batch gathering or cooldown expiry) is running. */
    internal val timerActive: Boolean get() = timer?.isActive == true
    internal val requestActive: Boolean get() = inFlight?.isActive == true

    /**
     * Runs for the whole watch; when cancelled (locking the screen doesn't cancel it; only turning the feature off or quitting completely does), the timer and request are cancelled with it, and the batch being sent stays pending triage as before.
     * [readLocked] reads the lock state from the system every time (also once before sending a request, not just the stale value of [locked]).
     */
    suspend fun watch(locked: StateFlow<Boolean>, readLocked: () -> Boolean) {
        var mine: CoroutineScope? = null
        try {
            coroutineScope {
                mine = this
                // Whatever the previous watch left behind (its cleanup may not have run yet) doesn't count: that batch stays pending triage as before
                timer?.cancel()
                timer = null
                inFlight?.cancel()
                inFlight = null
                slot.release(this@TriageRunner)
                planner.abort()
                // Watching starts again (switch turned off and on, back in the foreground): a pause left from the previous watch failing to connect does not carry over
                reachableAgain()
                host = this
                slot.listen(this@TriageRunner) { evaluate() }
                this@TriageRunner.readLocked = readLocked
                launch { inbox.state.collect { evaluate() } }
                launch { locked.collect { evaluate() } }
                launch { hooks.busy.collect { evaluate() } }
                awaitCancellation()
            }
        } finally {
            // When watching stops and immediately starts again, the new watch may already have taken over: only clean up our own
            if (host === mine) {
                host = null
                timer = null
                inFlight = null
                planner.abort()
                publish(if (on()) TriageStatus.Paused else TriageStatus.Off)
                slot.unlisten(this)
                slot.release(this)
                slot.wakeOthers(this)
            }
        }
    }

    /** Switch, consent, budget or the like changed: look again. Must be called on the serial coroutine. */
    fun poke() {
        if (host != null) evaluate() else publish(if (on()) TriageStatus.Paused else TriageStatus.Off)
    }

    /**
     * An App no longer received (disabled in "App access"): if the batch being sent is that App's batch, cancel it (stays pending triage as before; its records are then removed from the inbox, so it won't be sent again),
     * then look again. Must be called on the serial coroutine, after the inbox has removed the records.
     */
    fun dropApps(keep: (String) -> Boolean) {
        val pkg = planner.inFlightApp ?: return
        if (keep(pkg)) return
        stopRequest()
        poke()
    }

    /** "Retry the failed ones once": each tap retries only once more. Must be called on the serial coroutine. */
    fun retryFailed() {
        planner.retryFailed(clock())
        // The user is waiting for the result: a pause due to failing to connect ends too; retry right away
        reachableAgain()
        poke()
    }

    /** The user changed the budget: no longer trust today's refusal at request time; recompute from the ledger. */
    fun budgetChanged() {
        planner.clearBudgetLatch()
        poke()
    }

    /** When Proactive is turned off: clear the results too (they live and die with the inbox). */
    fun clear() {
        stopRequest()
        timer?.cancel()
        timer = null
        planner.clear()
        publish(if (on()) TriageStatus.Paused else TriageStatus.Off)
    }

    /**
     * Look at what should be done now. Even if the external things it uses (model config, usage ledger) throw, that must not bring down the watch (it runs in the same job as the lock-screen watch):
     * record the exception class and treat this round as doing nothing.
     */
    private fun evaluate() {
        try {
            evaluateOrThrow()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("triage evaluate failed: ${e.javaClass.simpleName}")
            // A batch was opened but the request never went out: count this batch as failed, so it doesn't stay stuck in "sending"
            if (inFlight == null && planner.inFlightNow) planner.fail(clock())
            // Leave a request already in flight alone: an error reading the config doesn't mean it should stop (stopping it after it has already been charged means sending it again later). Just don't send a new one this time.
            // But keep it only when the screen is surely unlocked: if the lock state can't be read, or it is locked, stop as before; not sending while locked is a hard rule
            val unlocked = try { !readLocked() } catch (e: CancellationException) { throw e } catch (e: Exception) { false }
            if (inFlight != null && unlocked) publish(TriageStatus.Sending) else stopAndPublish(TriageStatus.Idle)
        }
    }

    private fun evaluateOrThrow() {
        val scope = host ?: return
        timer?.cancel()
        timer = null
        val now = clock()
        planner.sync(inbox.state.value, now)
        if (!on()) return stopAndPublish(TriageStatus.Off)
        if (suspended()) return stopAndPublish(TriageStatus.Suspended)
        if (readLocked()) return stopAndPublish(TriageStatus.Locked)
        when (TriageGate.of(true, consent(), hooks.target())) {
            TriageGate.NoModel -> return stopAndPublish(TriageStatus.NoModel)
            TriageGate.NeedsConsent -> return stopAndPublish(TriageStatus.NeedsConsent)
            else -> {}
        }
        // Can't reach the model and paused: look again when the time is up (doesn't count if the clock was turned back or the remainder is longer than the longest level; a changed provider or model no longer pauses)
        if (unreachable > 0 && unreachableTarget?.covers(hooks.target()) != true) reachableAgain()
        val offlineFor = unreachableUntilMs - now
        if (unreachable > 0 && offlineFor > 0 && offlineFor <= TriagePlanner.BACKOFF_MS.last()) {
            timer = scope.launch {
                delay(offlineFor)
                timer = null
                evaluate()
            }
            return publish(TriageStatus.Unreachable)
        }
        when (val plan = planner.plan(unlocked = true, busy = hooks.busy.value, budgetLeft = budgetLeft(), nowMs = now)) {
            // The digest side is sending: wait until it finishes (when it finishes it asks this side to look again)
            is TriagePlan.Send -> if (slot.heldByOther(this)) publish(TriageStatus.Waiting) else send(scope, plan.packageName)
            is TriagePlan.WaitUntil -> {
                timer = scope.launch {
                    delay((plan.atMs - now).coerceAtLeast(0))
                    timer = null
                    evaluate()
                }
                publish(TriageStatus.Waiting)
            }
            is TriagePlan.Idle -> publish(when (plan.why) {
                TriagePlan.Why.Locked -> TriageStatus.Locked
                TriagePlan.Why.Nothing -> TriageStatus.Idle
                TriagePlan.Why.BudgetUsedUp -> budgetStatus()
                TriagePlan.Why.Busy -> TriageStatus.Busy
                TriagePlan.Why.InFlight -> TriageStatus.Sending
            })
        }
    }

    private fun send(scope: CoroutineScope, packageName: String) {
        val items = planner.begin(packageName)
        if (items.isEmpty()) return publish(TriageStatus.Idle)
        // Consent was given for this provider's this model: check it again against the target used to build the model, and once more on return
        val consented = consent()
        // An error while building the model (it needs to decrypt the Key) counts this batch as failed instead of leaving it pending: otherwise every new item would hit the same error again
        val built = try {
            hooks.model(ProactiveCall.Triage)
        } catch (e: Exception) {
            planner.fail(clock())
            log("triage model unavailable: ${e.javaClass.simpleName}")
            return publish(TriageStatus.Idle)
        }
        if (built == null || consented == null) {
            planner.abort()
            return publish(TriageStatus.NoModel)
        }
        // The config may have changed after the check at the door: if the built model isn't the one consented to, don't send (stays pending as before, until the user confirms again)
        if (!consented.covers(built.target)) {
            planner.abort()
            log("triage not sent: target is not the consented one")
            return publish(TriageStatus.NeedsConsent)
        }
        val model = built.model
        val lang = language()
        publish(TriageStatus.Sending)
        // Record the job before it starts running: the request body compares it with inFlight
        val job = scope.launch(start = CoroutineStart.LAZY) {
            // Throwing here would bring down the whole watch (lock screen and digest are both in it): even an unexpected error while reading the reply only counts this batch as failed
            val result = try {
                NoticeTriage(model, lang).triage(items)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("triage request failed: ${e.javaClass.simpleName}")
                TriageResult.Failed()
            }
            // No longer the one being sent (it was cancelled but the model still answered; a new batch may already be in flight): change nothing
            if (inFlight !== coroutineContext.job) return@launch
            inFlight = null
            slot.release(this@TriageRunner)
            // Same when applying the result: an unexpected error means this batch failed
            try {
                val now = clock()
                planner.sync(inbox.state.value, now)
                val stillConsented = runCatching { on() && consent() == consented && consented.covers(hooks.target()) }.getOrDefault(false)
                if (!stillConsented) {
                    planner.abort()
                    log("triage result dropped: consent or switch changed")
                } else when (result) {
                    is TriageResult.Judged -> {
                        planner.surfaceCap = surfaceCap()
                        planner.finish(result.verdicts, now)
                        reachableAgain()
                    }
                    is TriageResult.Failed -> {
                        // Couldn't connect: unrelated to this batch's content, so this batch stays pending as before. Other failures are recorded against this batch
                        if (result.unreachable) planner.abort() else planner.fail(now)
                        // Couldn't connect, or no response even after waiting until the timeout: pause everything for a while and retry (see unreachable)
                        if (result.unreachable || result.unanswered) {
                            unreachable++
                            unreachableUntilMs = now + TriagePlanner.failureHoldMs(unreachable)
                            unreachableTarget = TriageConsent.of(built.target)
                        }
                    }
                    TriageResult.BudgetExhausted -> planner.budgetExhausted(now)
                }
                // A failure states which kind it was (couldn't connect / reply unreadable), just these few words, no content
                val why = (result as? TriageResult.Failed)
                    ?.let { if (it.unreachable) " unreachable" else if (it.unanswered) " unanswered" else if (it.unreadable) " unreadable" else "" }.orEmpty()
                log("triage batch: ${result.javaClass.simpleName}$why, ${items.size} items")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("triage apply failed: ${e.javaClass.simpleName}")
                if (planner.inFlightNow) planner.fail(clock())
            }
            // First see whether we still have something to send (triage first), then wake the waiting digest
            evaluate()
            slot.wakeOthers(this@TriageRunner)
        }
        slot.take(this)
        inFlight = job
        job.start()
    }

    /** Whether the triage share ([ProactiveBudget.TRIAGE_SHARE_PERCENT]%) has anything left; the rest of the whole allowance is left for Proactive's other uses. */
    private fun budgetLeft(): Boolean = triageExhausted() == null

    private fun triageExhausted(): ProactiveBudget.Limit? =
        ProactiveBudget.triageExhausted(hooks.tokensToday(), hooks.callsToday(), budgetLimit())

    /**
     * Which item caused the stop: first check the triage share; if that share still has room but the request was refused (remembered for the day: other uses used up the whole allowance), see which item of the whole allowance ran out;
     * if neither tells (the ledger hasn't caught up yet), count it as Token.
     */
    private fun budgetStatus(): TriageStatus {
        val limit = triageExhausted()
            ?: ProactiveBudget.exhausted(hooks.tokensToday(), hooks.callsToday(), budgetLimit())
            ?: ProactiveBudget.Limit.Tokens
        return if (limit == ProactiveBudget.Limit.Calls) TriageStatus.CallsUsedUp else TriageStatus.TokensUsedUp
    }

    /** Cancel the request being sent (screen locked, turned off, provider changed): that batch stays pending triage as before. */
    private fun stopRequest() {
        val job = inFlight ?: return
        inFlight = null
        job.cancel()
        planner.abort()
        log("triage request cancelled")
        slot.release(this)
        slot.wakeOthers(this)
    }

    private fun stopAndPublish(status: TriageStatus) {
        stopRequest()
        publish(status)
    }

    private fun publish(status: TriageStatus) {
        mutable.value = TriageState(status, planner.marks(), planner.counts())
    }
}
