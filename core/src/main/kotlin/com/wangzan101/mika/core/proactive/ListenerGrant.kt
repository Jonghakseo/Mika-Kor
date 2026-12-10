// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

import com.wangzan101.mika.core.model.takeWhole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** Result of "Let Mika's helper grant it". The UI gives only one sentence per kind and does not show the command's raw output. */
sealed interface GrantResult {
    data object Granted : GrantResult
    /** Neither the helper nor a paired connection is usable (the command did not run at all). */
    data object HelperUnavailable : GrantResult
    /** The command ran, but access is still not granted in the system; [output] is the shortened command output, for the log only. */
    data class Refused(val output: String) : GrantResult
    /** The command did not finish within the time limit. */
    data object TimedOut : GrantResult
}

/**
 * Turns on "Notification access" for Mika's notification listener as the shell user: runs once, only after the user taps the button and confirms, never automatically in the background.
 * Pure logic: running the command and waiting for the system to apply it are passed in as parameters, so it can be tested with fakes.
 */
object ListenerGrant {
    const val EXEC_TIMEOUT_MS = 10_000L
    const val WAIT_MS = 2_000L
    const val POLL_MS = 200L
    const val OUTPUT_LOG_LIMIT = 120

    /**
     * Builds the grant command. The package name and class name are first validated whole against a strict character set (only ASCII letters, digits, `_`, `.`; the class name also allows `$`);
     * if they fail, [IllegalArgumentException] is thrown, and an unvalidated string is never put into a shell command.
     * The component name is then wrapped in single quotes as a whole, so sh does not expand the `$` in the class name as a variable (validation already guarantees there are no single quotes in it).
     */
    fun command(packageName: String, className: String): String {
        require(validPackage(packageName)) { "bad package name" }
        require(validClass(className)) { "bad class name" }
        return "cmd notification allow_listener '$packageName/$className'"
    }

    fun validPackage(s: String): Boolean = valid(s, allowDollar = false)
    fun validClass(s: String): Boolean = valid(s, allowDollar = true)

    // Checks character by character, without a regex: unaffected by each platform's regex dialect (for example whether \w matches non-ASCII letters, whether $ can match before a trailing newline)
    private fun valid(s: String, allowDollar: Boolean): Boolean {
        if (s.isEmpty() || s.length > 255) return false
        if (s.first() == '.' || s.last() == '.') return false
        return s.all { c ->
            c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '.' || (allowDollar && c == '$')
        }
    }

    /**
     * The whole grant process: if access is already there, it counts as success right away; otherwise first make sure the listener component is enabled (the system revokes a grant on a disabled component),
     * run the command within [EXEC_TIMEOUT_MS], then check every [POLL_MS] within [WAIT_MS] whether the system has applied it; once it has, call [onGranted].
     * An exception from [exec] (except the caller itself being cancelled) counts as the helper being unavailable.
     */
    suspend fun run(
        command: String,
        exec: suspend (String) -> String,
        authorized: () -> Boolean,
        ensureEnabled: () -> Unit,
        onGranted: () -> Unit,
    ): GrantResult {
        if (authorized()) {
            onGranted()
            return GrantResult.Granted
        }
        ensureEnabled()
        val output = try {
            withTimeoutOrNull(EXEC_TIMEOUT_MS) { exec(command) } ?: return GrantResult.TimedOut
        } catch (e: CancellationException) {
            // Rethrow only when the caller itself was cancelled; a timeout inside the command channel and the like (also a CancellationException) counts as the helper being unavailable
            currentCoroutineContext().ensureActive()
            return GrantResult.HelperUnavailable
        } catch (e: Exception) {
            return GrantResult.HelperUnavailable
        }
        var waited = 0L
        while (true) {
            if (authorized()) {
                onGranted()
                return GrantResult.Granted
            }
            if (waited >= WAIT_MS) break
            delay(POLL_MS)
            waited += POLL_MS
        }
        return GrantResult.Refused(shorten(output))
    }

    /** Keeps only one line of the command output, shortened, for the log. */
    fun shorten(output: String): String {
        val one = output.trim().replace(Regex("\\s+"), " ")
        return if (one.length <= OUTPUT_LOG_LIMIT) one else one.takeWhole(OUTPUT_LOG_LIMIT) + "…"
    }
}
