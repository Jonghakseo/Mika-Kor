// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.device.shell

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withTimeoutOrNull

/** Mika's accessibility service as the app sees it: whether it is in the system list ([enabled]) and whether the service instance is connected ([connected]). */
data class A11yObservation(val enabled: Boolean, val connected: Boolean) {
    /**
     * If the service is not running, it needs repair: whether it is on in the system but not bound (after the process is killed the system treats it as crashed)
     * or has been removed from the system list (the system does this on a force stop). To opt out, the user turns off "Turn on accessibility for me".
     */
    val stuck: Boolean get() = !connected
}

/** How far the automatic restart of the accessibility service has got: whoever needs the service uses this to decide whether to wait a bit longer or give up right away. */
enum class RepairPhase {
    /** Nothing to repair (the service is connected, the user turned off "for me" in Mika, the helper is not there, or two attempts were made and it gave up). */
    Idle,
    /** Stuck; first wait a while to see whether the system connects it by itself. */
    Pending,
    /** Removing and adding it back, waiting for the service to connect. */
    Repairing,
}

/**
 * Result of the last automatic restart of the accessibility service (kept in memory only, so the settings page, self-check and diagnostics can mention it).
 * [error] is why the last write to system settings failed when it didn't succeed; null when all commands succeeded and the service just didn't connect.
 */
data class RepairOutcome(val restarted: Boolean, val atMillis: Long, val attempts: Int, val error: String? = null)

/**
 * Turns Mika's accessibility service on automatically when it is not running: while the built-in helper is running, it uses the helper to write Mika's service back into the system list
 * ([RecoveryPermissions.restartAccessibility]: if it is in the list, remove it and add it back so the system binds again; if not, just add it).
 * When the app itself has the permission to modify system settings ([direct]), it writes directly without waiting for the helper (it can repair even with Wireless debugging off).
 * Watches only three states: the service ([A11yObservation]), the built-in helper and whether the user has unlocked; any change triggers a new decision, no polling.
 *
 * - Repair whenever it is not running; only leave it alone if the user turned off "Turn on accessibility for me" in Mika.
 * - After boot, before the user has unlocked once (credential-encrypted storage is still locked), services that don't support direct boot can't bind anyway: don't repair then,
 *   wait for the user to unlock (unlocked in [watch] becomes true) and decide once more, repairing just the same if needed.
 * - When it has just got stuck, first wait [GRACE_MS]: right after the process starts the system usually connects it straight away, no need to act.
 * - Each time it gets stuck, try at most [MAX_ATTEMPTS] times with a growing interval; if it still doesn't connect, stop and leave the prompt for manual handling in the UI.
 *   This episode only counts as over once the service connects; a later disconnect starts the count again.
 */
class AccessibilityRepair(
    private val restart: suspend (gapMs: Long) -> PermissionResult,
    private val consent: () -> RecoveryConsent,
    /** True when the app can write system settings itself (it has the permission to modify system settings): then there is no need to wait for the built-in helper. */
    private val direct: () -> Boolean = { false },
    private val now: () -> Long = System::currentTimeMillis,
    /** False after an explicit quit: don't write accessibility back; the next manual open makes the active flow in [watch] decide again. */
    private val allowed: () -> Boolean = { true },
    /** True when the user has paused Mika (reads the persisted pause flag): don't turn accessibility on automatically, even if the helper state hasn't caught up yet. */
    private val paused: () -> Boolean = { false },
) {
    private val _last = MutableStateFlow<RepairOutcome?>(null)
    val last: StateFlow<RepairOutcome?> = _last.asStateFlow()

    private val _phase = MutableStateFlow(RepairPhase.Idle)
    val phase: StateFlow<RepairPhase> = _phase.asStateFlow()

    private enum class Result { Restored, GaveUp, Interrupted }

    private data class WatchInputs(
        val service: A11yObservation,
        val helper: BuiltinShellStatus,
        val unlocked: Boolean,
        val active: Boolean,
    )

    /**
     * Watches until cancelled. State changes during a repair (including our own remove and add-back) are decided once more on the latest value.
     * [unlocked] is whether the user has unlocked since boot; no repair while locked, and its change on unlock makes this decide again.
     * [active] is true when there has been no explicit quit; changes from quitting and opening manually also trigger a new decision.
     */
    suspend fun watch(
        service: StateFlow<A11yObservation>,
        helper: StateFlow<BuiltinShellStatus>,
        unlocked: StateFlow<Boolean> = MutableStateFlow(true),
        active: Flow<Boolean> = flowOf(true),
    ) {
        var exhausted = false
        combine(service, helper, unlocked, active, ::WatchInputs).conflate().collect { (s, h, u, activeNow) ->
            if (!activeNow) return@collect
            if (s.connected) {
                exhausted = false
                return@collect
            }
            if (exhausted || !eligible(s, h, u)) return@collect
            try {
                _phase.value = RepairPhase.Pending
                delay(GRACE_MS)
                if (!eligible(service.value, helper.value, unlocked.value)) return@collect
                _phase.value = RepairPhase.Repairing
                exhausted = repair(service, helper, unlocked) == Result.GaveUp
            } finally {
                _phase.value = RepairPhase.Idle
            }
        }
    }

    private fun eligible(s: A11yObservation, h: BuiltinShellStatus, unlocked: Boolean) =
        // Never turn accessibility on automatically while paused: pausing itself turned it off, so repairing it would undo the pause.
        // After resume repair as usual; if the repair fails, the resume page asks the user to turn it on in system settings.
        allowed() && !paused() && s.stuck && unlocked && h != BuiltinShellStatus.Paused &&
            (direct() || h == BuiltinShellStatus.Running) && consent().wants(RecoveryCapability.Accessibility)

    private suspend fun repair(
        service: StateFlow<A11yObservation>,
        helper: StateFlow<BuiltinShellStatus>,
        unlocked: StateFlow<Boolean>,
    ): Result {
        var error: String? = null
        for (attempt in 1..MAX_ATTEMPTS) {
            if (attempt > 1) {
                delay(BACKOFF_MS * (attempt - 1))
                val s = service.value
                if (s.connected) return Result.Restored.also { record(true, attempt - 1) }
                if (!eligible(s, helper.value, unlocked.value)) return Result.Interrupted
            }
            val result = restart(GAP_MS * attempt)
            error = (result as? PermissionResult.Failed)?.detail
            if (result == PermissionResult.Done &&
                withTimeoutOrNull(CONNECT_TIMEOUT_MS) { service.first { it.connected } } != null
            ) {
                return Result.Restored.also { record(true, attempt) }
            }
        }
        record(false, MAX_ATTEMPTS, error)
        return Result.GaveUp
    }

    private fun record(restarted: Boolean, attempts: Int, error: String? = null) {
        _last.value = RepairOutcome(restarted, now(), attempts, error)
    }

    companion object {
        const val GRACE_MS = 3_000L
        const val MAX_ATTEMPTS = 2
        /** Pause between removing and adding back, growing each time (1 s, 2 s): if the two writes are too close together, the system may only see the final list. */
        const val GAP_MS = 1_000L
        const val BACKOFF_MS = 5_000L
        const val CONNECT_TIMEOUT_MS = 8_000L
        /** The longest it takes from stuck to giving up: an initial wait, two remove-and-add-backs each waiting for a connection, one backoff in between, plus some margin for running commands. */
        const val WORST_CASE_MS = GRACE_MS + MAX_ATTEMPTS * CONNECT_TIMEOUT_MS + GAP_MS * 3 + BACKOFF_MS + 2_000L

        /**
         * Waits for the accessibility service when it is needed: first wait [baseMs] as usual; if it still isn't connected but a repair is about to start or under way ([phase] is not Idle),
         * keep waiting until it connects or the repair side stops (once repaired the service is already connected; if it gave up, return null), no longer than [capMs] in total.
         * With nothing to repair it behaves as before and returns null once [baseMs] is up.
         */
        suspend fun <T : Any> awaitService(
            service: StateFlow<T?>,
            phase: StateFlow<RepairPhase>,
            baseMs: Long,
            capMs: Long = WORST_CASE_MS,
        ): T? {
            withTimeoutOrNull(baseMs) { service.filterNotNull().first() }?.let { return it }
            if (phase.value == RepairPhase.Idle) return service.value
            return withTimeoutOrNull((capMs - baseMs).coerceAtLeast(0)) {
                combine(service, phase, ::Pair).first { (s, p) -> s != null || p == RepairPhase.Idle }.first
            }
        }
    }
}
