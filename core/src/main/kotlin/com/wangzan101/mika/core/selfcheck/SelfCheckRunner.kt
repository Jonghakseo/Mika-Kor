// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.selfcheck

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What a self-check looks like at this moment: [results] follow the order of [SelfCheck], one entry per item. */
data class SelfCheckState(
    val phase: Phase = Phase.Idle,
    val results: List<CheckResult> = SelfCheck.entries.map { CheckResult(it) },
    val facts: DeviceFacts? = null,
    val elapsedMs: Long = 0,
) {
    enum class Phase { Idle, Running, Done, Cancelled }

    fun of(check: SelfCheck): CheckResult = results[check.ordinal]

    /** Finished or cancelled: a report can be produced. */
    val ended: Boolean get() = phase == Phase.Done || phase == Phase.Cancelled
}

/**
 * Run every item of [SelfCheck] in order: when a prerequisite didn't pass, skip it and state which item was missing; each item has its own time limit, and the whole run also has a total limit [budgetMs];
 * when time runs out, everything left is recorded as skipped. An error counts as a failure and doesn't stop the later items. Whether finished, errored or cancelled, [SelfCheckPort.release] is always called at the end.
 * [state] gives progress at any time, and the UI draws from it. One instance runs only once.
 */
class SelfCheckRunner(
    private val port: SelfCheckPort,
    private val now: () -> Long = System::currentTimeMillis,
    private val budgetMs: Long = TOTAL_BUDGET_MS,
) {
    private val _state = MutableStateFlow(SelfCheckState())
    val state: StateFlow<SelfCheckState> = _state.asStateFlow()

    suspend fun run(): SelfCheckState {
        val start = now()
        _state.value = SelfCheckState(SelfCheckState.Phase.Running)
        try {
            for (c in SelfCheck.entries) step(c, start)
            finish(SelfCheckState.Phase.Done, start)
        } catch (e: CancellationException) {
            finish(SelfCheckState.Phase.Cancelled, start)
            throw e
        } finally {
            withContext(NonCancellable) { runCatching { port.release() } }
        }
        return _state.value
    }

    private suspend fun step(c: SelfCheck, start: Long) {
        val results = _state.value.results
        c.needs.firstOrNull { !results[it.ordinal].status.passed }?.let { blocker ->
            set(CheckResult(c, CheckStatus.Skipped, "needs ${blocker.key} (${results[blocker.ordinal].status.name.lowercase()})", blockedBy = blocker))
            return
        }
        val left = budgetMs - (now() - start)
        if (left <= 0) {
            set(CheckResult(c, CheckStatus.Skipped, "out of time", Advice.OutOfTime))
            return
        }
        set(CheckResult(c, CheckStatus.Running))
        val t0 = now()
        val limit = minOf(c.timeoutMs, left)
        val outcome = try {
            withTimeoutOrNull(limit) { if (c == SelfCheck.DEVICE) device() else port.check(c) }
                ?: CheckOutcome.fail("timed out after ${seconds(limit)} s", Advice.TimedOut)
        } catch (e: TimeoutCancellationException) {
            // The port's own time limit was reached (not this self-check being cancelled)
            CheckOutcome.fail("timed out inside the check", Advice.TimedOut)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CheckOutcome.fail("error: ${e.javaClass.simpleName}", Advice.Error)
        }
        set(CheckResult(c, outcome.status, outcome.detail, outcome.advice, durationMs = now() - t0))
        _state.value = _state.value.copy(elapsedMs = now() - start)
    }

    private suspend fun device(): CheckOutcome {
        val f = port.facts()
        _state.value = _state.value.copy(facts = f)
        return judgeDevice(f)
    }

    private fun set(r: CheckResult) {
        val s = _state.value
        _state.value = s.copy(results = s.results.map { if (it.check == r.check) r else it })
    }

    /** Finish: items without a conclusion yet (the one running at cancellation and those after it) are all recorded as skipped. */
    private fun finish(phase: SelfCheckState.Phase, start: Long) {
        val s = _state.value
        _state.value = s.copy(
            phase = phase,
            elapsedMs = now() - start,
            results = s.results.map { if (it.status.final) it else CheckResult(it.check, CheckStatus.Skipped, "cancelled", Advice.Cancelled) },
        )
    }

    companion object {
        /** Total time limit for the whole self-check: the items' limits add up to more than this, and normally it is far from used up. */
        const val TOTAL_BUDGET_MS = 90_000L

        private fun seconds(ms: Long) = (ms + 999) / 1000

        /**
         * The "device" item: below Android 12 phone control can't be used; it can't be used either when this environment has no way to start the helper;
         * without Wireless debugging it can only be started from a computer, which counts as partially available.
         */
        fun judgeDevice(f: DeviceFacts): CheckOutcome {
            val detail = "Android ${f.androidRelease} (SDK ${f.sdk}), ${f.abis.firstOrNull() ?: "unknown ABI"}" +
                ", wireless debugging ${when (f.wirelessDebugging) { true -> "present"; false -> "missing"; null -> "unknown" }}"
            return when {
                f.sdk < DeviceFacts.MIN_PHONE_SDK -> CheckOutcome.fail("$detail; phone control needs Android 12+", Advice.PhoneTooOld)
                f.phoneControlUnavailable -> CheckOutcome.fail(
                    "$detail, developer options page missing; phone control unavailable in this environment", Advice.PhoneControlUnavailable,
                )
                f.wirelessDebugging == false -> CheckOutcome.partial(detail, Advice.NoWirelessDebugging)
                else -> CheckOutcome.pass(detail)
            }
        }
    }
}
