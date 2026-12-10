// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import com.wangzan101.mika.about.Diagnostics
import com.wangzan101.mika.core.model.chatgpt.SignInException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The most recent sign-in failure, for diagnostics only: time, reason category, server error code, a short description (redacted). */
data class ChatGptSignInFailureRecord(val atMs: Long, val kind: String, val code: String?, val detail: String)

/** Which provider this sign-in is for. The foreground service and a recreated UI identify it by this, so another provider's sign-in isn't shown as ChatGPT. */
enum class SignInTarget { None, ChatGpt, Xai, OpenRouter }

/** The user code, verification page and expiry time shown to the user for device-code sign-in. The device code itself isn't here. */
data class DevicePrompt(val userCode: String, val openUrl: String, val expiresAtMs: Long = 0)

/**
 * Result of one account sign-in (xAI, OpenRouter): on success the saved provider id, on failure the reason shown to the user.
 * Kept in [ChatGptSignIns] rather than in UI state: the UI may be recreated during sign-in, and the result has to go to whichever UI is there at that time.
 */
data class AccountOutcome(val target: SignInTarget, val providerId: String? = null, val failure: String? = null)

/**
 * The in-process instance of account sign-in (ChatGPT, xAI, OpenRouter). Sign-in waits for the user to enter a password and pass two-step verification in an external browser, while Mika is in the background:
 * it runs in the App scope [scope] (survives UI recreation and going to the background), and at start calls [keepAlive] to keep the process alive (a foreground service,
 * so the process isn't frozen and the local callback has someone to receive it); if that can't start, it's only logged and sign-in goes on as usual. The foreground service watches [running] and stops itself when it turns false,
 * so it stops on success, failure, cancel and timeout alike. Only one sign-in at a time; [cancel] abandons it ("Cancel" on the notification also goes through here).
 */
class ChatGptSignIns(
    private val scope: CoroutineScope,
    private val keepAlive: () -> Unit = {},
    private val log: (String, Throwable) -> Unit = { _, _ -> },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private var job: Job? = null

    /** The most recent failure (see [recordFailure]); kept in memory only. */
    @Volatile var lastFailure: ChatGptSignInFailureRecord? = null
        private set

    /** The most recent sign-in failure of the other account sign-ins (xAI, OpenRouter); the description is redacted as well. */
    @Volatile var lastAccountFailure: ChatGptSignInFailureRecord? = null
        private set

    /** Which provider is in progress; [SignInTarget.None] when no sign-in is running. */
    @Volatile var target: SignInTarget = SignInTarget.None
        private set

    /** Text on the foreground notification; if empty, ChatGPT's two lines are used. */
    @Volatile var noticeTitle: String? = null
        private set

    @Volatile var noticeBody: String? = null
        private set

    private val _device = MutableStateFlow<DevicePrompt?>(null)
    /** The user code being shown for device-code sign-in; cleared when sign-in ends. A recreated UI keeps showing it from this. */
    val device: StateFlow<DevicePrompt?> = _device.asStateFlow()
    val devicePrompt: DevicePrompt? get() = _device.value

    fun showDevice(prompt: DevicePrompt) {
        _device.value = prompt
    }

    private val _outcome = MutableStateFlow<AccountOutcome?>(null)
    /** Result of the most recent account sign-in; the UI calls [consumeOutcome] after showing it. */
    val outcome: StateFlow<AccountOutcome?> = _outcome.asStateFlow()

    fun finishAccount(o: AccountOutcome) {
        _outcome.value = o
    }

    fun consumeOutcome(o: AccountOutcome) {
        _outcome.compareAndSet(o, null)
    }

    /** Start a sign-in and run [block]; if one is already running, don't start and return false. */
    fun start(
        target: SignInTarget = SignInTarget.ChatGpt,
        noticeTitle: String? = null,
        noticeBody: String? = null,
        block: suspend CoroutineScope.() -> Unit,
    ): Boolean = synchronized(this) {
        if (_running.value) return false
        this.target = target
        this.noticeTitle = noticeTitle
        this.noticeBody = noticeBody
        _device.value = null
        _outcome.value = null
        _running.value = true
        runCatching(keepAlive).onFailure { log("sign-in keep-alive could not start", it) }
        // The App scope has no exception handler: leaked exceptions are only logged, so the process doesn't crash
        val j = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("sign-in ended with an unexpected error", e)
            }
        }
        job = j
        j.invokeOnCompletion {
            synchronized(this) {
                if (job === j) {
                    job = null
                    _running.value = false
                    this.target = SignInTarget.None
                    _device.value = null
                    this.noticeTitle = null
                    this.noticeBody = null
                }
            }
        }
        true
    }

    fun cancel() {
        synchronized(this) { job }?.cancel()
    }

    fun recordFailure(e: SignInException) {
        val detail = Diagnostics.sanitize(e.message.orEmpty()).take(MAX_DETAIL)
        lastFailure = ChatGptSignInFailureRecord(now(), e.reason.name, e.code, detail)
    }

    /** Subscription account sign-in failed. Only the category and error code are recorded; the description goes through redaction once more. */
    fun recordAccountFailure(provider: String, reason: String, code: String?) {
        val detail = Diagnostics.sanitize(listOfNotNull(reason, code).joinToString(": ")).take(MAX_DETAIL)
        lastAccountFailure = ChatGptSignInFailureRecord(now(), provider, code, detail)
    }

    private companion object {
        const val MAX_DETAIL = 160
    }
}
