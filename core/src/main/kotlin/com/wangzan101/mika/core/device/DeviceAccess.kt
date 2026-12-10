// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.device

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Main-screen state, unrelated to the Agent's virtual display. When the state can't be read, the port reports an error; unlocked is never assumed. */
data class DeviceState(val interactive: Boolean, val keyguardShowing: Boolean, val deviceLocked: Boolean,
    val secure: Boolean, val helperAvailable: Boolean, val userUnlocked: Boolean) {
    val ready: Boolean get() = interactive && !keyguardShowing && !deviceLocked && userUnlocked
}

enum class CredentialKind { Pin, Password }

/** Result of one screen-on scan. Diagnostics contain only limited technical attributes, never on-screen text or credentials. */
data class CredentialProbe(val ready: Boolean, val detectedKind: CredentialKind? = null,
    val diagnostics: List<String> = emptyList())

/** The credential exists only briefly, within a deterministic flow on this phone; there is no toString that shows the plain text. Wiped after use. */
class DeviceCredential(val kind: CredentialKind, val value: CharArray, val revision: String = "") : AutoCloseable {
    override fun close() { value.fill('\u0000') }
    override fun toString() = "DeviceCredential($kind, redacted)"

    companion object {
        fun valid(kind: CredentialKind, value: CharArray): Boolean = when (kind) {
            CredentialKind.Pin -> value.size in 4..16 && value.all { it in '0'..'9' }
            CredentialKind.Password -> value.size in 4..64 && value.all { it in ' '..'~' }
        }
    }
}

/** Platform adapter: wake, show the system credential page, confirm the input target, enter. Never changes the system screen lock credential. */
interface DeviceAccessPort {
    suspend fun state(): DeviceState
    /** Makes a best-effort request to turn the screen on. The return value only reflects whether the request was sent; whether the screen came on is judged by the caller reading [state]. */
    suspend fun wake(): Boolean
    suspend fun dismiss(): Boolean
    /**
     * When the system lock screen panel exposes an explicit credential navigation action (in the AOSP lock screen panel, accessibility scroll-up = showPrimaryBouncer, without touch injection),
     * it can be tried once before dismiss changes the panel; if the credential page isn't recognized, it is tried once more during polling (dismiss may have switched to a fingerprint-only page).
     * true only means the action was sent; whether the credential page appeared is still judged by the scan.
     */
    suspend fun revealCredentialFromLockscreen(afterWake: Boolean, authorized: () -> Boolean): Boolean = false
    /** When the secure lock screen is still on the notification/fingerprint page, try one generic system navigation to reveal the credential page; doesn't recognize text, doesn't enter the credential. */
    suspend fun revealCredential(): Boolean = false
    /** When it is still a biometric-first page with no credential field after swiping up, make one generic fallback tap (on the largest clickable target); do nothing if no target is found. */
    suspend fun revealCredentialFallback(): Boolean = false
    /** Read-only: the lock screen already shows a recognizable credential input area (the user brought up the password page themselves, etc.). In that case do no navigation at all, so as not to switch it away. */
    suspend fun credentialShowing(): Boolean = false
    /** Confirms the target using the same scan, keeping the recognition result and diagnostics; returns null when the screen or lock screen is no longer active. */
    suspend fun probeCredential(kind: CredentialKind): CredentialProbe?
    suspend fun enter(credential: DeviceCredential): Boolean
    /**
     * Asked right after [enter] fails: did the system refuse key injection for lack of permission (not a single key reached the lock screen)?
     * Some systems have a separate debugging security switch in Developer options; while it is off, the shell has no permission to inject keys. This is not a mistyped credential, so no "may have been mistyped" placeholder should be left.
     */
    suspend fun keysRefused(): Boolean = false
}

/** Permission and credential come from the phone's settings; the computer can't change them. A placeholder is persisted before entry; after a failure/cancel/crash there is no automatic retry. */
interface DeviceAccessStore {
    val enabled: Boolean
    /** Separate switch for tasks on this phone, independent of [enabled] in both directions; off by default. */
    val localEnabled: Boolean get() = false
    val credentialConfigured: Boolean
    val attemptBlocked: Boolean
    fun credential(): DeviceCredential?
    fun beginAttempt(credential: DeviceCredential): Boolean
    /** Before a task on this phone enters the credential, record its own placeholder; returns false when the switch is off or paused. */
    fun beginLocalAttempt(): Boolean = false
    fun completeAttempt(credential: DeviceCredential)
    /** Not a single key reached the lock screen after the placeholder (keys refused by the system): remove the placeholder just recorded; the credential wasn't tried. */
    fun releaseAttempt(local: Boolean) {}
}

data class DeviceAccessResult(val status: String, val state: DeviceState?, val enabled: Boolean,
    val credentialConfigured: Boolean, val attemptBlocked: Boolean,
    val storedKind: CredentialKind? = null, val detectedKind: CredentialKind? = null,
    val keyguardDiagnostics: List<String> = emptyList(),
    /** This flow really brought the phone from screen-off/locked to usable (wake, swipe up or credential injection); the user unlocking it themselves midway doesn't count. */
    val performedUnlock: Boolean = false)

/** One instance shared by the whole process. Concurrent calls are serialized; success is based on the system state, not on the return code of a key press or command. */
class DeviceAccess(private val port: DeviceAccessPort, private val store: DeviceAccessStore,
    private val pollMs: Long = 150, private val waitMs: Long = 5_000,
    private val monotonicMillis: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val mutex = Mutex()

    suspend fun state(): DeviceAccessResult {
        val s = read()
        return result(if (s == null) "device_unavailable" else "state", s)
    }

    suspend fun wake(): DeviceAccessResult = mutex.withLock {
        prepare(local = false) { true }?.let { return@withLock it }
        val before = read() ?: return@withLock result("device_unavailable")
        if (before.interactive) return@withLock result("awake", before)
        // wake()'s return only says whether the screen-on request was sent, not whether the screen came on: whatever it returns, wait for the system state to show the screen on before judging.
        port.wake()
        val after = await { it.interactive }
        result(if (after?.interactive == true) "awake" else "wake_failed", after)
    }

    /** Unlock for remote sources (computer connection): only accepts the remote switch. */
    suspend fun unlock(authorized: () -> Boolean = { true }): DeviceAccessResult = unlockUsing(local = false, authorized)

    /** Unlock for tasks on this phone (started from the UI/scheduled): only accepts the local switch, independent of the remote switch. */
    suspend fun unlockLocal(authorized: () -> Boolean = { true }): DeviceAccessResult = unlockUsing(local = true, authorized)

    /** Source authorization can only narrow the corresponding switch further; recheck after waiting for the lock and the system UI, and before every operation. */
    private suspend fun unlockUsing(local: Boolean, authorized: () -> Boolean): DeviceAccessResult = mutex.withLock {
        fun allowed() = (if (local) store.localEnabled else store.enabled) && authorized()
        prepare(local, authorized)?.let { return@withLock it }
        var now = read() ?: return@withLock result("device_unavailable")
        if (now.ready) return@withLock result("unlocked", now)
        var woke = false
        if (!now.interactive) {
            if (!allowed()) return@withLock result("disabled", now)
            port.wake() // Same as above: the return value isn't taken as the screen state; wait on interactive below
            woke = true
            now = await { !allowed() || it.interactive } ?: return@withLock result("device_unavailable")
            if (!allowed()) return@withLock result("disabled", now)
            if (!now.interactive) return@withLock result("wake_failed", now)
        }
        if (!allowed()) return@withLock result("disabled", now)
        val wasSecure = now.secure
        // One budget shared from dismiss on. A synchronous system call already made may return late, but after the deadline no new scan or navigation is started.
        val budget = WaitBudget()
        val steps = linkedMapOf<String, NavigationStep>()
        suspend fun navigate(name: String, action: suspend () -> Boolean): Boolean {
            val started = budget.elapsedMillis()
            val sent = action()
            steps[name] = NavigationStep(sent, budget.elapsedMillis() - started, (steps[name]?.attempts ?: 0) + 1)
            return sent
        }
        fun navigationDiagnostics() = steps.map { (name, step) ->
            "$name[sent=${step.sent},elapsed_ms=${step.elapsedMillis},attempts=${step.attempts}]"
        }
        // The credential page is already showing (the user brought it up): on some systems the panel action and dismiss switch it back to a biometric-only page, so don't take a single step.
        val alreadyShowing = wasSecure && budget.hasTime() && allowed() &&
            navigate("credential_showing", port::credentialShowing)
        // The panel action being "sent" doesn't mean the credential page came up: the dismiss skipped here is made up below when the credential page isn't recognized.
        val panelRevealed = wasSecure && !alreadyShowing && budget.hasTime() && allowed() &&
            navigate("reveal_credential_from_lockscreen") {
                port.revealCredentialFromLockscreen(woke) { budget.hasTime() && allowed() }
            }
        if (!alreadyShowing && !panelRevealed && !retrying(budget, enabled = woke, ::allowed) { navigate("dismiss", port::dismiss) }) {
            if (!allowed()) return@withLock result("disabled", now)
            return@withLock result("dismiss_failed", read() ?: now, keyguardDiagnostics = navigationDiagnostics())
        }
        now = await(budget, now) { !allowed() || it.ready || it.secure && it.keyguardShowing }
            ?: return@withLock result("device_unavailable")
        if (!allowed()) return@withLock result("disabled", now)
        // A non-secure lock screen swiped open by this flow, or a screen-off woken by this flow: counts as unlocked by this run; a secure lock screen that opened without the credential being entered was unlocked by the user at the same time
        if (now.ready) return@withLock result("unlocked", now, performedUnlock = woke || !wasSecure)
        if (!now.secure) return@withLock result("unlock_failed", now)
        // The remote path checks the placeholder before loading the credential, saving one decryption; the local path's separate placeholder is checked atomically by beginLocalAttempt before entry
        if (!local && store.attemptBlocked) return@withLock result("attempt_blocked", now)
        val credential = store.credential() ?: return@withLock result("credential_required", now)
        credential.use {
            if (!DeviceCredential.valid(it.kind, it.value)) return@withLock result("credential_unavailable", now)
            var targetReady = false
            // When the credential page isn't recognized, try each of these once in order, giving one polling period after each step before scanning again:
            // make up the dismiss skipped at the start -> the panel action without touch injection (on AOSP phones with an under-display fingerprint sensor, dismiss switches to a fingerprint-only page,
            // while this pulls up the password page directly; directed touches are refused when the lock screen passes touches to a live wallpaper) -> generic swipe up -> fallback tap.
            // If a step can't be sent (no target found, injection refused), try the next step right away instead of waiting for nothing.
            // When the credential page is recognized at the start, don't navigate at all: if the focus or type can't be pinned down, report why, rather than switching away the page the user brought up.
            val navigation = ArrayDeque<Pair<String, suspend () -> Boolean>>()
            if (!alreadyShowing) navigation.apply {
                if (panelRevealed) add("dismiss" to port::dismiss)
                add("reveal_credential_from_lockscreen" to {
                    port.revealCredentialFromLockscreen(false) { budget.hasTime() && allowed() }
                })
                add("reveal_credential" to port::revealCredential)
                add("reveal_credential_fallback" to port::revealCredentialFallback)
            }
            var lastProbe: CredentialProbe? = null
            var nextNavigationAt = budget.elapsedMillis() + pollMs
            while (!targetReady && budget.hasTime()) {
                val current = read() ?: return@withLock result("device_unavailable")
                now = current
                if (current.ready) return@withLock result("unlocked", current)
                if (!allowed()) return@withLock result("disabled", current)
                if (!current.helperAvailable) return@withLock result("helper_unavailable", current)
                if (!current.interactive || !budget.hasTime()) break
                val probe = port.probeCredential(it.kind)
                if (probe != null) lastProbe = probe
                if (!budget.hasTime()) break
                targetReady = probe?.ready == true
                // After dismiss, first give the system credential page one polling period; only if it still isn't recognized, do one navigation, avoiding an extra swipe on a PIN page that is already usable.
                if (!targetReady) {
                    if (!allowed()) return@withLock result("disabled", current)
                    if (probe != null && budget.elapsedMillis() >= nextNavigationAt) {
                        while (navigation.isNotEmpty() && budget.hasTime() && allowed()) {
                            val (name, action) = navigation.removeFirst()
                            if (navigate(name, action)) break
                        }
                        nextNavigationAt = budget.elapsedMillis() + pollMs
                    }
                    budget.pause()
                }
            }
            if (!targetReady) {
                // The user may have unlocked it themselves during the last scan: report according to the state at wrap-up
                read()?.let { now = it }
                if (now.ready) return@withLock result("unlocked", now)
                if (!allowed()) return@withLock result("disabled", now)
                val active = now.interactive && now.keyguardShowing && now.deviceLocked
                val detected = lastProbe?.detectedKind?.takeIf { active }
                val diagnostics = navigationDiagnostics() +
                    (lastProbe?.diagnostics ?: if (active) emptyList() else listOf("keyguard_not_active"))
                if (detected != null && detected != it.kind) {
                    return@withLock result("credential_kind_mismatch", now, it.kind, detected, diagnostics)
                }
                return@withLock result("unsupported_keyguard", now, keyguardDiagnostics = diagnostics)
            }
            if (!allowed()) return@withLock result("disabled", read())
            val reserved = if (local) store.beginLocalAttempt() else store.beginAttempt(it)
            if (!reserved) return@withLock result("attempt_blocked", read())
            // From this moment on, the placeholder is kept even on interruption, so the credential isn't entered twice. It is cleared only when the system is unlocked, or when the keys were refused by the system (not a single key got in).
            if (!allowed()) return@withLock result("disabled", read())
            if (!port.enter(it)) {
                val after = read()
                if (after?.ready == true) { store.completeAttempt(it); return@withLock result("unlocked", after) }
                // Keys refused by the system: the credential never reached the lock screen, so it doesn't count as possibly mistyped; remove the placeholder. Once the switch in Developer options is fixed, the next attempt runs as usual
                if (port.keysRefused()) { store.releaseAttempt(local); return@withLock result(KEYS_REFUSED, after) }
                return@withLock result("input_failed", after)
            }
            now = await { s -> s.ready } ?: return@withLock result("device_unavailable")
            if (now.ready) { store.completeAttempt(it); result("unlocked", now, performedUnlock = true) }
            else result("unlock_failed", now)
        }
    }

    private suspend fun prepare(local: Boolean, authorized: () -> Boolean): DeviceAccessResult? {
        val on = if (local) store.localEnabled else store.enabled
        if (!on || !authorized()) return result("disabled", read())
        val s = read() ?: return result("device_unavailable")
        if (!s.userUnlocked) return result("first_unlock_required", s)
        if (!s.helperAvailable) return result("helper_unavailable", s)
        return null
    }

    private suspend fun read(): DeviceState? = try { port.state() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
    private suspend fun await(budget: WaitBudget = WaitBudget(), previous: DeviceState? = null,
        done: (DeviceState) -> Boolean): DeviceState? {
        var latest = previous
        while (budget.hasTime()) {
            latest = read() ?: return null
            if (done(latest)) break
            budget.pause()
        }
        return latest
    }
    private suspend fun retrying(budget: WaitBudget, enabled: Boolean, allowed: () -> Boolean, action: suspend () -> Boolean): Boolean {
        while (budget.hasTime() && allowed()) {
            if (action()) return true
            if (!enabled || !allowed()) break
            budget.pause()
        }
        return false
    }

    private data class NavigationStep(val sent: Boolean, val elapsedMillis: Long, val attempts: Int)

    private inner class WaitBudget {
        private val start = monotonicMillis()
        fun elapsedMillis() = monotonicMillis() - start
        fun hasTime() = elapsedMillis() < waitMs
        suspend fun pause() {
            val remaining = waitMs - elapsedMillis()
            if (remaining > 0) delay(minOf(pollMs, remaining))
        }
    }
    private fun result(status: String, s: DeviceState? = null, storedKind: CredentialKind? = null, detectedKind: CredentialKind? = null,
        keyguardDiagnostics: List<String> = emptyList(), performedUnlock: Boolean = false) =
        DeviceAccessResult(status, s, store.enabled, store.credentialConfigured, store.attemptBlocked, storedKind, detectedKind,
            keyguardDiagnostics, performedUnlock)

    companion object {
        /** The credential page is ready, but the system refused the keys for lack of permission (not a single key reached the lock screen); no placeholder is left, and the next attempt runs as usual. */
        const val KEYS_REFUSED = "key_inject_denied"
    }
}
