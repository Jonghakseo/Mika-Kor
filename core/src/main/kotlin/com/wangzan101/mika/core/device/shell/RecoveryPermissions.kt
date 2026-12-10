// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.device.shell

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Runs one command as shell over the paired Wireless debugging connection and returns its output. Throws if the connection is broken. */
fun interface ShellCommandRunner {
    suspend fun exec(command: String): String
}

/**
 * The capabilities of phone control: on by default (Mika fills them in itself when a connection is available), each can be turned off in settings, and all are revoked on unpairing.
 * [RestoreAfterReboot] and [AutoWirelessDebugging] use the same permission to modify system settings (both only use it to turn on Wireless debugging),
 * so it is only revoked when both are turned off.
 */
enum class RecoveryCapability {
    Accessibility, BatteryWhitelist, RestoreAfterReboot,
    /** When the built-in helper needs restarting but Wireless debugging is off, turn it on for the user (see [WirelessDebuggingAutoOn]). */
    AutoWirelessDebugging;

    /** Depends on the permission to modify system settings. */
    val writesSecureSettings: Boolean get() = this == RestoreAfterReboot || this == AutoWirelessDebugging
}

/**
 * Two things are recorded separately for each capability: [applied] is what Mika has already turned on in the system for the user and is in effect now;
 * [declined] is what the user turned off by hand, which is never turned on automatically again. One that is in neither is "untouched" and on by default.
 */
data class RecoveryConsent(
    val applied: Set<RecoveryCapability> = emptySet(),
    val declined: Set<RecoveryCapability> = emptySet(),
) {
    /** Whether the user wants this one: wanted unless turned off by hand (it is what the switch shows). */
    fun wants(c: RecoveryCapability): Boolean = c !in declined

    fun isApplied(c: RecoveryCapability): Boolean = c in applied

    /** The ones the user wants that aren't in effect yet: filled in as soon as a connection is available. */
    val pending: List<RecoveryCapability> get() = RecoveryCapability.entries.filter { wants(it) && !isApplied(it) }

    fun chose(c: RecoveryCapability, on: Boolean): RecoveryConsent = copy(declined = if (on) declined - c else declined + c)

    fun withApplied(c: RecoveryCapability, on: Boolean): RecoveryConsent = copy(applied = if (on) applied + c else applied - c)
}

interface RecoveryConsentStore {
    val consent: StateFlow<RecoveryConsent>
    fun save(consent: RecoveryConsent)
}

sealed interface PermissionResult {
    data object Done : PermissionResult
    /** Phone control isn't set up yet; there is no usable connection. */
    data object NoRunner : PermissionResult
    /** [detail] is the reason the system gave (which command, what the system said), carried all the way to the settings page and diagnostics. */
    data class Failed(val detail: String) : PermissionResult
}

/** The shell commands for these capabilities (in the form stock pm / cmd deviceidle / settings use). */
object PermissionCommands {
    const val WRITE_SECURE_SETTINGS = "android.permission.WRITE_SECURE_SETTINGS"
    const val READ_ACCESSIBILITY = "settings get secure enabled_accessibility_services"
    const val EXIT_MARK = "__mika_exit="

    fun accessibilityService(pkg: String): String {
        // The package name (applicationId) may carry a suffix (a side-by-side install), while the service class stays in the app's namespace: when the package name is a prefix of the class name use the short form, otherwise write the full class name
        val service = "com.wangzan101.mika.a11y.MikaAccessibilityService"
        return "$pkg/${if (service.startsWith("$pkg.")) service.removePrefix(pkg) else service}"
    }
    fun grantWriteSecureSettings(pkg: String) = "pm grant $pkg $WRITE_SECURE_SETTINGS"
    fun revokeWriteSecureSettings(pkg: String) = "pm revoke $pkg $WRITE_SECURE_SETTINGS"
    fun whitelistAdd(pkg: String) = "cmd deviceidle whitelist +$pkg"
    fun whitelistRemove(pkg: String) = "cmd deviceidle whitelist -$pkg"

    /** Writes back the whole accessibility service list. If it is empty, delete the entry and turn off the master switch, so that no empty string is left behind. */
    fun writeAccessibility(list: String): List<String> =
        if (list.isEmpty()) listOf("settings delete secure enabled_accessibility_services", "settings put secure accessibility_enabled 0")
        else listOf("settings put secure enabled_accessibility_services ${quote(list)}", "settings put secure accessibility_enabled 1")

    fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /** The exec service can't get the exit code: append a marker line to the end of the output. When pm or cmd fail they usually just write a sentence in the output, so checking whether there is output isn't enough. */
    fun checked(command: String): String = "$command 2>&1; echo $EXIT_MARK\$?"

    fun exitCode(output: String): Int? =
        output.lineSequence().map { it.trim() }.lastOrNull { it.startsWith(EXIT_MARK) }?.removePrefix(EXIT_MARK)?.toIntOrNull()

    /**
     * The human-readable reason when a command fails: strip the exit code marker and the Java stack trace (pm prints the whole trace on failure) and join the remaining lines into one;
     * if nothing was said, report the exit code.
     */
    fun reason(output: String): String =
        output.lineSequence().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith(EXIT_MARK) && !it.startsWith("at ") && !it.startsWith("... ") }
            .joinToString(" ")
            .ifEmpty { "exit ${exitCode(output)}" }
}

/** `enabled_accessibility_services` is colon-separated component names; a component name is written either as "package/.Class" or as "package/full.class.Name". */
object AccessibilityList {
    fun entries(raw: String?): List<String> {
        val v = raw?.trim().orEmpty()
        if (v == "null") return emptyList() // `settings get` prints null for an entry that was never written
        return v.split(':').map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun contains(raw: String?, component: String): Boolean = entries(raw).any { same(it, component) }

    fun with(raw: String?, component: String): String {
        val list = entries(raw)
        return (if (list.any { same(it, component) }) list else list + component).joinToString(":")
    }

    fun without(raw: String?, component: String): String = entries(raw).filterNot { same(it, component) }.joinToString(":")

    private fun same(a: String, b: String) = expand(a) == expand(b)

    private fun expand(c: String): String {
        if ('/' !in c) return c
        val pkg = c.substringBefore('/')
        val cls = c.substringAfter('/')
        return if (cls.startsWith('.')) "$pkg/$pkg$cls" else c
    }
}

/**
 * Turns these capabilities on or revokes them per the user's choice. All of them need the paired connection (shell identity) to change system settings; [runner] null means there is no usable connection yet.
 * The user's choice ([RecoveryConsent.declined]) and whether it is in effect in the system ([RecoveryConsent.applied]) are recorded separately:
 * a choice to turn something on is recorded even without a connection, and [applyPending] fills it in later; when a command fails both stay as they were and the UI shows things as they are.
 * The entry points run one after another, so automatic fill-in and the user flipping a switch never interleave.
 */
class RecoveryPermissions(
    private val runner: () -> ShellCommandRunner?,
    private val store: RecoveryConsentStore,
    private val packageName: String,
    /** The user has paused Mika (reads the persisted pause flag): while paused nothing is turned on automatically, and accessibility isn't added back. */
    private val paused: () -> Boolean = { false },
) {
    private val lock = Mutex()
    private val _autoFailed = MutableStateFlow<Map<RecoveryCapability, String>>(emptyMap())

    /** The ones that failed during automatic fill-in, with the reason the system gave (the user isn't disturbed; only a line under that item on the settings page); removed once it succeeds later. */
    val autoFailed: StateFlow<Map<RecoveryCapability, String>> = _autoFailed.asStateFlow()

    /** The user flips a switch: turning on runs directly without another confirmation; turning off revokes right away and records "turned off by the user by hand". */
    suspend fun set(capability: RecoveryCapability, on: Boolean): PermissionResult = lock.withLock {
        val now = store.consent.value
        val shell = runner()
        if (shell == null) {
            return@withLock when {
                // Record that it is wanted first and fill it in automatically when a connection is available; the UI asks to finish setup first
                on -> PermissionResult.NoRunner.also { store.save(now.chose(capability, true)) }
                // Never took effect, so there is nothing to revoke
                !now.isApplied(capability) -> PermissionResult.Done.also { store.save(now.chose(capability, false)) }
                else -> PermissionResult.NoRunner
            }
        }
        val result = run(shell, listOf(capability), on)
        if (result == PermissionResult.Done) {
            store.save(store.consent.value.chose(capability, on).withApplied(capability, on))
            _autoFailed.update { it - capability }
        }
        result
    }

    /**
     * Called when the connection has just become available: turns on the items the user has not turned off and that are not yet in effect. Shows nothing; failures are recorded in [autoFailed]
     * and retried the next time the connection is available. Does nothing when there is no connection.
     */
    suspend fun applyPending(): PermissionResult = lock.withLock {
        if (paused()) return@withLock PermissionResult.Failed(PAUSED)
        val shell = runner() ?: return@withLock PermissionResult.NoRunner
        var failure: PermissionResult? = null
        for (c in store.consent.value.pending) {
            val r = run(shell, listOf(c), on = true)
            if (r == PermissionResult.Done) store.save(store.consent.value.withApplied(c, true))
            else if (failure == null) failure = r
            _autoFailed.update { if (r is PermissionResult.Failed) it + (c to r.detail) else it - c }
        }
        failure ?: PermissionResult.Done
    }

    /** Keeps watching the built-in helper's status: every time it becomes running (the connection has just become available), calls [applyPending]; does not touch system settings while explicitly quit. */
    suspend fun applyWhenRunning(status: Flow<BuiltinShellStatus>, active: Flow<Boolean> = flowOf(true)) {
        combine(status, active, ::Pair).collect { (state, allowed) ->
            if (allowed && state == BuiltinShellStatus.Running) applyPending()
        }
    }

    /**
     * Used when unpairing: takes back every item Mika turned on here, plus the permission to modify system settings (revoked once whatever the records say; revoking a permission that is not there is harmless).
     * Accessibility services or allowlists the user turned on in the system themselves were not granted here and are left alone. "In effect" is cleared whether or not this succeeds: with the pairing gone, these capabilities no longer take effect either;
     * the user's choices are kept: on re-pairing, the items not turned off are still turned on automatically, and the ones the user turned off by hand stay off.
     */
    suspend fun revokeAll(): PermissionResult = lock.withLock {
        val now = store.consent.value
        // The permission to modify system settings is shared by two items, so revoking it once is enough: keep only the RestoreAfterReboot one
        val granted = now.applied.filterNot { it.writesSecureSettings }.toSet() + RecoveryCapability.RestoreAfterReboot
        store.save(now.copy(applied = emptySet()))
        _autoFailed.value = emptyMap()
        val shell = runner() ?: return@withLock PermissionResult.NoRunner
        run(shell, granted.toList(), on = false)
    }

    /**
     * Gets Mika's accessibility service running again (used when the service is not running, see [AccessibilityRepair]), without touching any other service:
     * if Mika is not in the list, add it directly; if it is there but not bound, remove it first, wait [gapMs] for the system to process that, then re-read the list and add it back.
     * Once removed it is always added back, even if cancelled midway, so that the service is not left turned off (it is not added back only if the user paused Mika in the meantime); if adding it back fails, the original list is written back and a failure is still reported. Does not change [RecoveryConsent]: this is not turning a capability on or taking it back.
     */
    suspend fun restartAccessibility(gapMs: Long): PermissionResult = lock.withLock {
        if (paused()) return@withLock PermissionResult.Failed(PAUSED)
        val shell = runner() ?: return@withLock PermissionResult.NoRunner
        val me = PermissionCommands.accessibilityService(packageName)
        try {
            val current = shell.exec(PermissionCommands.READ_ACCESSIBILITY)
            // Not in the list (the system removes it on a force stop): add it directly; in the list but not bound: remove it and add it back so that the system binds it again
            if (!AccessibilityList.contains(current, me)) return@withLock runAll(shell, PermissionCommands.writeAccessibility(AccessibilityList.with(current, me)))
            val removed = runAll(shell, PermissionCommands.writeAccessibility(AccessibilityList.without(current, me)))
            if (removed != PermissionResult.Done) return@withLock removed
            withContext(NonCancellable) {
                delay(gapMs)
                // The user paused Mika after the removal and before adding it back: don't add it back, pausing requires accessibility to be off anyway
                if (paused()) return@withContext PermissionResult.Failed(PAUSED)
                val now = shell.exec(PermissionCommands.READ_ACCESSIBILITY)
                val back = runAll(shell, PermissionCommands.writeAccessibility(AccessibilityList.with(now, me)))
                // When adding back fails, write back the original list (including the master switch): better to return to "there but not bound" than to let Mika disappear from the list;
                // the write-back is only a last resort, and this attempt is still reported as an add-back failure
                // (what was read keeps its line breaks as is; it already contains Mika, and with only tidies it into a clean list without changing its content)
                if (back != PermissionResult.Done) runCatching { runAll(shell, PermissionCommands.writeAccessibility(AccessibilityList.with(current, me))) }
                back
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PermissionResult.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    private companion object {
        const val PAUSED = "paused"
    }

    /** Runs each item separately; one failing item does not block the ones after it. Returns the first failure. */
    private suspend fun run(shell: ShellCommandRunner, capabilities: List<RecoveryCapability>, on: Boolean): PermissionResult {
        var failure: PermissionResult? = null
        for (c in capabilities) {
            val r = try {
                runAll(shell, commands(shell, c, on))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PermissionResult.Failed(e.message ?: e.javaClass.simpleName)
            }
            if (r != PermissionResult.Done && failure == null) failure = r
        }
        return failure ?: PermissionResult.Done
    }

    private suspend fun commands(shell: ShellCommandRunner, c: RecoveryCapability, on: Boolean): List<String> = when (c) {
        RecoveryCapability.RestoreAfterReboot, RecoveryCapability.AutoWirelessDebugging -> when {
            on -> listOf(PermissionCommands.grantWriteSecureSettings(packageName))
            // Another item still needs this permission: only record it as turned off, do not revoke
            RecoveryCapability.entries.any { it != c && it.writesSecureSettings && store.consent.value.isApplied(it) } -> emptyList()
            else -> listOf(PermissionCommands.revokeWriteSecureSettings(packageName))
        }
        RecoveryCapability.BatteryWhitelist ->
            listOf(if (on) PermissionCommands.whitelistAdd(packageName) else PermissionCommands.whitelistRemove(packageName))
        RecoveryCapability.Accessibility -> {
            val current = shell.exec(PermissionCommands.READ_ACCESSIBILITY)
            val me = PermissionCommands.accessibilityService(packageName)
            PermissionCommands.writeAccessibility(if (on) AccessibilityList.with(current, me) else AccessibilityList.without(current, me))
        }
    }

    private suspend fun runAll(shell: ShellCommandRunner, commands: List<String>): PermissionResult {
        for (cmd in commands) {
            val out = shell.exec(PermissionCommands.checked(cmd))
            if (PermissionCommands.exitCode(out) != 0) return PermissionResult.Failed("$cmd: ${PermissionCommands.reason(out)}")
        }
        return PermissionResult.Done
    }
}
