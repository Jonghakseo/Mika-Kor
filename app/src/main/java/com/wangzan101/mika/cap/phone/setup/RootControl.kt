// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.setup

import android.content.Context
import com.wangzan101.mika.core.device.shell.HelperHandoff
import com.wangzan101.mika.core.device.shell.RootGrant
import com.wangzan101.mika.core.device.shell.RootStart
import com.wangzan101.mika.core.device.shell.SuAnswer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

/**
 * The two authorizations on a phone that already has root. Detecting su only checks the files, without running su and without identifying the root implementation.
 * After the user's first explicit authorization, the phone helper automatically prefers starting as shell through su; there is no visible switch;
 * root commands are a separate switch, off by default. After a denial or no answer, only an explicit action from the user requests again.
 */
class RootControl(context: Context, private val scope: CoroutineScope, private val changed: () -> Unit) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** [startRequested] only records whether the user tapped the helper authorization; actual automatic start also requires [startGrant] to be [RootGrant.Granted]. */
    data class State(
        val suPresent: Boolean = false,
        val startRequested: Boolean = false,
        val startGrant: RootGrant = RootGrant.Unknown,
        val commands: Boolean = false,
        val commandsGrant: RootGrant = RootGrant.Unknown,
    )

    private val _state = MutableStateFlow(
        State(
            suPresent = false,
            startRequested = prefs.getBoolean(KEY_START, false),
            startGrant = RootGrant.of(answer(KEY_START_ANSWER)),
            commands = prefs.getBoolean(KEY_COMMANDS, false),
            commandsGrant = RootGrant.of(answer(KEY_COMMANDS_ANSWER)),
        ),
    )
    val state: StateFlow<State> = _state.asStateFlow()

    /** Whether su exists: checked right then on first use (just whether a few files exist), updated later by [refresh]. */
    @Volatile private var suFound: Boolean? = null
    /** Each new authorization action invalidates older requests; after unpairing, a late su answer can't turn automatic start back on either. */
    private val startRequest = AtomicInteger(0)
    private val commandsRequest = AtomicInteger(0)

    private fun suPresent(): Boolean = suFound ?: (RootShell.su() != null).also { found ->
        suFound = found
        _state.update { it.copy(suPresent = found) }
    }

    /** Look for su again (on app start, when opening the settings page). This only checks files and never requests root authorization. */
    fun refresh() {
        scope.launch(Dispatchers.IO) {
            val before = suFound
            val found = RootShell.su() != null
            suFound = found
            _state.update { it.copy(suPresent = found) }
            if (before != null && before != found && _state.value.startRequested) changed()
        }
    }

    /** What the watchdog looks at: root start is Ready only when the user requested it and su has confirmed the shell identity. */
    fun rootStart(): RootStart = RootStart.of(_state.value.startRequested, suPresent(), answer(KEY_START_ANSWER))

    /** su's answer when the watchdog starts the helper; null means the previous answer is forgotten after the user explicitly retried. */
    fun setStartAnswer(a: SuAnswer?) {
        if (a == null) prefs.edit().remove(KEY_START_ANSWER).apply()
        else prefs.edit().putString(KEY_START_ANSWER, a.name).apply()
        _state.update { it.copy(startGrant = RootGrant.of(a)) }
    }

    /** su was found missing while starting the helper or running a command through it. */
    fun suGone() {
        if (suFound == false) return
        suFound = false
        _state.update { it.copy(suPresent = false) }
    }

    /**
     * The user taps "Automatic helper start" or retries after a failure: the only entry point for the first and later su requests.
     * Repeated taps do nothing when already authorized or while asking; denial, no answer and a wrong identity are all explained in Settings.
     */
    fun requestStart() {
        val current = _state.value
        if (current.startGrant == RootGrant.Granted || current.startGrant == RootGrant.Pending) return
        val request = startRequest.incrementAndGet()
        prefs.edit().putBoolean(KEY_START, true).remove(KEY_START_ANSWER).apply()
        _state.update { it.copy(startRequested = true, startGrant = RootGrant.Pending) }
        scope.launch {
            val a = withContext(Dispatchers.IO) { RootShell.ask(HelperHandoff.SHELL_UID, ASK_TIMEOUT_MS) }
            if (request != startRequest.get()) return@launch
            if (a == null) {
                // su disappeared during authorization: it can't stay at Pending, otherwise authorization couldn't be tapped again after su comes back
                setStartAnswer(null)
                suGone()
            } else setStartAnswer(a)
            changed()
        }
    }

    /** Unpairing stops phone control: clear the automatic start request so the watchdog doesn't start the helper again. */
    fun turnOffStart() {
        startRequest.incrementAndGet()
        prefs.edit().putBoolean(KEY_START, false).remove(KEY_START_ANSWER).apply()
        _state.update { it.copy(startRequested = false, startGrant = RootGrant.Unknown) }
    }

    /** The agent can use root tools: the user turned it on, su agreed, and su is still there. */
    fun commandsAllowed(): Boolean = _state.value.commands && answer(KEY_COMMANDS_ANSWER) == SuAnswer.Granted && suPresent()

    /** Turn "Allow Mika to run root commands" on or off. When turning on, ask su once as root, and turn on only if it agrees. */
    fun setCommands(on: Boolean) {
        if (!on) {
            commandsRequest.incrementAndGet()
            prefs.edit().putBoolean(KEY_COMMANDS, false).apply()
            _state.update { it.copy(commands = false, commandsGrant = RootGrant.Unknown) }
            return
        }
        if (_state.value.commandsGrant == RootGrant.Pending) return
        val request = commandsRequest.incrementAndGet()
        _state.update { it.copy(commandsGrant = RootGrant.Pending) }
        scope.launch {
            val a = withContext(Dispatchers.IO) { RootShell.ask(0, ASK_TIMEOUT_MS) }
            if (request != commandsRequest.get()) return@launch
            if (a == null) suGone()
            val ok = a == SuAnswer.Granted
            prefs.edit().putBoolean(KEY_COMMANDS, ok).putString(KEY_COMMANDS_ANSWER, a?.name).apply()
            _state.update { it.copy(commands = ok, commandsGrant = RootGrant.of(a)) }
        }
    }

    /** su denied while running a root command: turn this off and record it (ask again the next time it is turned on). */
    fun commandsDenied(a: SuAnswer) {
        commandsRequest.incrementAndGet()
        prefs.edit().putBoolean(KEY_COMMANDS, false).putString(KEY_COMMANDS_ANSWER, a.name).apply()
        _state.update { it.copy(commands = false, commandsGrant = RootGrant.of(a)) }
    }

    private fun answer(key: String): SuAnswer? = prefs.getString(key, null)?.let { n -> SuAnswer.entries.firstOrNull { it.name == n } }

    private companion object {
        const val PREFS = "root"
        const val KEY_START = "start"
        const val KEY_START_ANSWER = "startAnswer"
        const val KEY_COMMANDS = "commands"
        const val KEY_COMMANDS_ANSWER = "commandsAnswer"
        /** When the user explicitly requests authorization, wait for the system authorization dialog, leaving time to read it and tap. */
        const val ASK_TIMEOUT_MS = 60_000L
    }
}
