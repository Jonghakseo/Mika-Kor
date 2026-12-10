// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.provider.Settings
import android.speech.RecognitionService
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.wangzan101.mika.core.device.DeviceProfile
import com.wangzan101.mika.core.device.VendorFamily
import com.wangzan101.mika.i18n.AppLanguage
import kotlinx.coroutines.flow.Flow
import java.util.Locale

/** A recognition service registered on the phone, see [SystemSpeech.services]. [component] is the short form of "package name/class name". */
data class RecognizerService(val component: String, val open: Boolean, val permission: String?)

/** The phone's built-in recognition: capability detection, how error codes are classified, the language used for recognition. */
object SystemSpeech {
    /**
     * From Android 11 on, querying RecognitionService must be declared in the manifest, otherwise this is always unavailable.
     * [silent] is the mark that it was tried before and the service didn't respond (see [SpeechSettings.systemSilent]): the system can only say whether it exists; whether it responds is only known by trying.
     */
    fun capability(context: Context, silent: Boolean = false): SystemCapability {
        val onDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)
        // Mika's own registered recognition service is only a placeholder for the default digital assistant (see assist/MikaRecognitionService) and does not count
        val online = runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false) && services(context).isNotEmpty()
        return SystemCapability(available = online || onDevice, onDevice = onDevice, responsive = !silent)
    }

    /**
     * Which kind of failure a recognition service error code maps to; null means "no speech heard in this segment" (no match, no speech): restart while held, after release give the result from what was heard.
     * Codes not in the list (server errors, language not supported, vendor-specific codes etc.) are treated as the service having a problem.
     * These errors are all reported after the service is registered and recognition has started, so they must not be reported as "this phone has no built-in recognition":
     * that is the conclusion of capability detection ([capability]), and the settings page would show it as available at the same time, so the two wouldn't match (#795).
     */
    fun failureOf(code: Int): SpeechFailure? = when (code) {
        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> null
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY, ERROR_TOO_MANY_REQUESTS -> SpeechFailure.Busy
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
        SpeechRecognizer.ERROR_SERVER, ERROR_SERVER_DISCONNECTED -> SpeechFailure.Network
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> SpeechFailure.NoPermission
        SpeechRecognizer.ERROR_AUDIO -> SpeechFailure.AudioError
        SpeechRecognizer.ERROR_CLIENT -> SpeechFailure.Unavailable(SpeechEngineSpec.Why.SystemFailed)
        else -> SpeechFailure.Unavailable(SpeechEngineSpec.Why.SystemFailed)
    }

    /**
     * When local recognition reports this code and nothing has been heard yet, whether to try once more with online recognition: switch when the service itself failed (the local model isn't ready,
     * it doesn't accept this request, etc.); don't switch for network, busy, permission, mic and similar errors that a different service wouldn't fix; no speech heard restarts as usual.
     */
    fun onDeviceFallsBack(code: Int): Boolean = failureOf(code) is SpeechFailure.Unavailable

    /** What to do when an error code arrives: restart, wrap up with what was heard, or report failure. */
    sealed interface Outcome {
        data object Retry : Outcome
        /** The current entry point can't be used; try the next recognition service of this session instead. */
        data object NextService : Outcome
        data object Finish : Outcome
        data class Fail(val why: SpeechFailure) : Outcome
    }

    /**
     * [holding] means the finger is still down, [heard] means text has already been heard. Text already heard is not lost: after release, or an error midway while held, wrap up with what was heard.
     * After release some services report ERROR_CLIENT following stopListening; when nothing was heard that means not caught, not a broken mic.
     */
    fun afterError(code: Int, holding: Boolean, heard: Boolean, canTryNext: Boolean = false): Outcome {
        val failure = failureOf(code)
        return when {
            failure == null && holding -> Outcome.Retry
            failure == null || heard -> Outcome.Finish
            !holding && code == SpeechRecognizer.ERROR_CLIENT -> Outcome.Finish
            code == SpeechRecognizer.ERROR_CLIENT && canTryNext -> Outcome.NextService
            else -> Outcome.Fail(failure)
        }
    }

    /**
     * What to do when the recognition service gives no callback at all within [SystemSpeechSession.NO_RESPONSE_MS] after listening starts.
     * [answered] means this recognizer answered before (so the service works and only this segment got stuck): wrap up with what was heard; if nothing was heard, that counts as "didn't catch that".
     * If it never answered, this phone's recognition service ignores requests from third-party apps and waiting won't produce text; report [SpeechEngineSpec.Why.SystemNoResponse].
     */
    fun afterSilence(answered: Boolean): Outcome =
        if (answered) Outcome.Finish else Outcome.Fail(SpeechFailure.Unavailable(SpeechEngineSpec.Why.SystemNoResponse))

    /**
     * How to wrap up when there is still no final result after waiting [SystemSpeechSession.FINAL_WAIT_MS] after release.
     * Same as [afterSilence]: if it answered, wrap up with what was heard; if it never answered, it is not responding.
     * It can't do nothing just because it never answered, otherwise the floating capsule would stay on "Converting...".
     */
    fun afterReleaseWait(answered: Boolean): Outcome = afterSilence(answered)

    /**
     * Recognition services registered on the phone (components that declare RecognitionService). [RecognizerService.open] means it is open to other apps (exported);
     * [RecognizerService.permission] is the permission needed to bind it. Used for diagnostics and [attempts].
     */
    fun services(context: Context): List<RecognizerService> = runCatching {
        context.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            // Mika's own is a placeholder for the default digital assistant and can't recognize
            .filter { it.serviceInfo.packageName != context.packageName }
            .map { r ->
                val s = r.serviceInfo
                RecognizerService(ComponentName(s.packageName, s.name).flattenToShortString(), s.exported, s.permission)
            }
    }.getOrDefault(emptyList())

    /**
     * Whether the system's default recognition service is Mika itself: when the user sets Mika as the default digital assistant, Android usually switches the default recognition service to the one the assistant registered (the placeholder) as well.
     * Then it can't be handed to the system default; see skipDefault of [attempts].
     */
    fun defaultIsSelf(context: Context): Boolean = runCatching {
        Settings.Secure.getString(context.contentResolver, "voice_recognition_service")
            ?.let(ComponentName::unflattenFromString)?.packageName == context.packageName
    }.getOrDefault(false)

    /** Connects [attempts] to this phone: registered recognition services (excluding Mika itself) and whether the default is Mika. */
    fun attempts(context: Context, remembered: String?, compatibility: Boolean = false): List<String?> =
        attempts(services(context), remembered, compatibility, skipDefault = defaultIsSelf(context))

    /**
     * Recognition services a session tries in turn; null is the system default (not named, the system picks).
     * One tried by name before that answered ([remembered], still on the phone) goes first; when the default gives no callback at all, try the others by name, those open to other apps first.
     * In compatibility mode named candidates are kept even if only one service is registered: a registered service doesn't mean the system has picked a default.
     * Other devices keep the original candidate rules; try at most [MAX_ATTEMPTS], so the person holding doesn't wait in vain.
     * [skipDefault]: the system default is Mika itself (see [defaultIsSelf]); don't try the default, try the other registered ones by name instead (even if there's only one).
     */
    fun attempts(
        services: List<RecognizerService>, remembered: String?, compatibility: Boolean = false, skipDefault: Boolean = false,
    ): List<String?> {
        val known = remembered?.takeIf { r -> services.any { it.component == r } }
        val others = if (services.size < 2 && !compatibility && !skipDefault) emptyList() else
            services.filter { it.component != known }.sortedBy { !it.open }.map { it.component }
        val default = if (skipDefault) emptyList() else listOf(null)
        return (listOfNotNull(known) + default + others).take(MAX_ATTEMPTS)
    }

    /**
     * Enables the recognition service compatibility path only for verified device families, without a whitelist of individual models.
     * Identified by the public manufacturer and incremental build number; doesn't read or change the system's default recognition setting; other devices keep the original way of calling.
     */
    fun serviceCompatibility(
        manufacturer: String = Build.MANUFACTURER,
        incremental: String = Build.VERSION.INCREMENTAL,
        sdk: Int = Build.VERSION.SDK_INT,
    ): Boolean = sdk >= 34 && DeviceProfile.family(manufacturer, null) == VendorFamily.Xiaomi &&
        Regex("""^OS[0-9]+\..*""").matches(incremental.trim())

    /** Maximum number of recognition services tried per session (including the default). */
    const val MAX_ATTEMPTS = 3

    /** Local recognition says this language can't be used (language pack not installed etc.): retry with online recognition. */
    internal fun languageMissing(code: Int) = code == ERROR_LANGUAGE_NOT_SUPPORTED || code == ERROR_LANGUAGE_UNAVAILABLE

    /** The recognition language (BCP-47) for the App language; when following the system, the system language. When the chosen language is the same as the system language (except Chinese), keep the system region. */
    fun speechTag(language: AppLanguage, system: Locale = Locale.getDefault()): String = when {
        language == AppLanguage.System -> languageRegion(system)
        // For Chinese the region follows the chosen Simplified/Traditional, not the system
        language.language == "zh" -> language.speechTag!!
        // When the system uses this language too, use the system region (British English, Mexican Spanish...), otherwise the most common region for this language.
        // After choosing a language in the App, the process default locale is that language without a region (en): then there is no region to keep, and sending just en isn't accepted by the recognition service
        AppLanguage.modernCode(system.language) == language.language && system.country.isNotEmpty() -> languageRegion(system)
        else -> language.speechTag!!
    }

    /**
     * Keeps only "language-region": system locales often carry a script subtag (zh-Hans-CN), recognition services generally only accept forms like zh-CN,
     * and an extra part may make it count as an unsupported language. Extensions and variants are dropped too.
     */
    private fun languageRegion(locale: Locale): String =
        Locale.Builder().setLanguage(locale.language).setRegion(locale.country).build().toLanguageTag()

    /**
     * Among the languages installed for local recognition ([installed], from checkRecognitionSupport), the form with the same language and region as [tag]; null if none.
     * Vendors register different forms: Pixel's local recognition registers Taiwan Chinese as zh-Hant-TW and cmn-Hant-TW, and sending zh-TW gets a "not installed" error.
     * The comparison ignores the script subtag and treats cmn (Mandarin) as zh; when [tag] has no region, any of the same language counts. If [tag] itself is installed, use it.
     */
    fun installedTag(tag: String, installed: List<String>): String? {
        if (tag in installed) return tag
        val (language, region) = languageAndRegion(tag)
        return installed.firstOrNull { languageAndRegion(it) == language to region }
            ?: installed.firstOrNull { region.isEmpty() && languageAndRegion(it).first == language }
    }

    private fun languageAndRegion(tag: String): Pair<String, String> {
        val locale = Locale.forLanguageTag(tag)
        val language = AppLanguage.modernCode(locale.language)
        return (if (language == "cmn") "zh" else language) to locale.country
    }

    /** ISO-639-1 language code required by the transcription API. */
    fun isoCode(tag: String): String = Locale.forLanguageTag(tag).language

    // Error codes only available from Android 12; written as numbers, so lower versions that never receive them aren't affected
    private const val ERROR_TOO_MANY_REQUESTS = 10
    private const val ERROR_SERVER_DISCONNECTED = 11
    private const val ERROR_LANGUAGE_NOT_SUPPORTED = 12
    private const val ERROR_LANGUAGE_UNAVAILABLE = 13
}

/**
 * One session of the phone's built-in recognition. [SpeechRecognizer] can only be created and called on the main thread, so every operation on it here is posted to the main thread.
 * While held, when the recognition service ends a segment on its own (final result or "nothing heard"), restart immediately; segments are joined by [Segments];
 * after release, stopListening and wait at most [FINAL_WAIT_MS] for the final result, otherwise use the last partial result.
 * If the service gives no callback at all within [NO_RESPONSE_MS] after each startListening: while the finger is still down and [attempts] has untried services, switch to the next one to listen;
 * once all are tried, wrap up per [SystemSpeech.afterSilence]. If it never answered call [onNoResponse]; if it answered, call [onAnswered] once with the service that answered
 * (null is the system default): settings uses this to count consecutive non-responses, records only after enough, and remembers the one that passed by name.
 * When local recognition reports this language as unusable, first ask which languages it has installed: if there is the same language in a different form (see [SystemSpeech.installedTag])
 * switch to that form and keep using local recognition; only otherwise switch to online recognition.
 */
class SystemSpeechSession(
    context: Context,
    private val onDevice: Boolean,
    private val languageTag: String,
    private val onNoResponse: () -> Unit = {},
    private val onAnswered: (String?) -> Unit = {},
    /** Recognition services to try in turn, see [SystemSpeech.attempts]; null is the system default. */
    private val attempts: List<String?> = listOf(null),
    /** Off by default: only turned on by the entry point for devices already confirmed to need compatibility. */
    private val compatibility: Boolean = false,
    /**
     * Asked when the recognition service says it has no permission: is it the service used this time that lacks the record permission itself? Given the package name of the service named this time (null if not named)
     * and whether local recognition is used; returns it only if it is certain that it lacks the permission (see [SpeechServiceMic.missing]), otherwise null.
     */
    private val serviceWithoutMic: (String?, Boolean) -> SpeechServiceTarget? = { _, _ -> null },
) : SpeechSession {
    private val context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val out = SessionEvents()
    private val segments = Segments()
    override val events: Flow<SpeechEvent> = out.flow
    override val live = true

    // The following are read and written on the main thread only
    private var recognizer: SpeechRecognizer? = null
    private var serviceLease: SpeechServiceLease? = null
    private var bindingPending = false
    /** Invalidates old connection callbacks when switching recognizers or finishing. */
    private var generation = 0L
    private var usingOnDevice = false
    /** The language sent to the recognition service this time; switched to another form when local recognition has that one installed, see [retag]. */
    private var tag = languageTag
    /** This session has already asked local recognition which languages are installed; asked only once. */
    private var retagged = false
    /** Waiting for local recognition to answer which languages are installed. */
    private var asking = false
    /** Which entry of [attempts] is being tried. */
    private var attempt = 0
    private var holding = true
    private val restarts = Restarts()
    private var restartPending = false
    /** Whether the current recognizer has answered (decides how to wrap up); errors don't make it the preferred service for next time. */
    private var answered = false
    /** The current recognizer has already reported [onAnswered]; only once per recognizer, recorded again after switching, so settings aren't written on every level callback. */
    private var reported = false
    /** This session has already been recorded once as not responding. The post-release wait and the silence timer may both fire, one after the other; it must not count twice. */
    private var notedSilent = false
    // After release, wait another [FINAL_WAIT_MS]. If it answered, wrap up with what was heard; with no callback at all it must still end and not stay on "Converting..."
    private val timeout = Runnable { concludeRelease() }
    private val silence = Runnable {
        if (done()) return@Runnable
        if (!answered && holding && attempt + 1 < attempts.size) {
            // This service gave no callback at all: the finger is still down, switch to the next service and keep listening
            attempt++
            open(preferOnDevice = false)
            return@Runnable
        }
        concludeSilence()
    }

    /** The extra bind also needs a wait limit; cancel/release must not leave a session waiting for a connection. */
    private val bindingTimeout = Runnable {
        if (!bindingPending || done()) return@Runnable
        bindingPending = false
        if (holding && attempt + 1 < attempts.size) {
            attempt++
            open(preferOnDevice = false)
        } else concludeSilence()
    }

    /** Silence timer fired and no further service to switch to: wrap up depending on whether it answered. Non-response is recorded only once per session. */
    private fun concludeSilence() {
        if (done()) return
        when (val o = SystemSpeech.afterSilence(answered)) {
            is SystemSpeech.Outcome.Fail -> {
                noteSilent()
                finish(SpeechEvent.Failed(o.why))
            }
            else -> finish(SpeechEvent.Final(segments.full()))
        }
    }
    // Asked local recognition which languages are installed and got no answer in time: stop waiting, switch to online recognition
    private val askTimeout = Runnable {
        if (!asking || done()) return@Runnable
        asking = false
        toOnline()
    }
    private val restart = Runnable {
        restartPending = false
        if (done()) return@Runnable
        if (holding) listen() else concludeRelease()
    }

    /** The post-release wait fired, or on restart the finger was found to be lifted: always end this session. */
    private fun concludeRelease() {
        if (done()) return
        when (val o = SystemSpeech.afterReleaseWait(answered)) {
            is SystemSpeech.Outcome.Fail -> {
                noteSilent()
                finish(SpeechEvent.Failed(o.why))
            }
            else -> finish(SpeechEvent.Final(segments.full()))
        }
    }

    private fun noteSilent() {
        if (notedSilent) return
        notedSilent = true
        onNoResponse()
    }

    override fun release() = onMain {
        if (!holding || done()) return@onMain
        holding = false
        if (bindingPending) {
            // Not connected yet, so not listening yet either: don't suddenly open recording after release.
            finish(SpeechEvent.Final(segments.full()))
            return@onMain
        }
        if (restartPending) {
            // The previous segment ended and hasn't restarted: nothing is listening, wrap up with what was heard directly
            finish(SpeechEvent.Final(segments.full()))
            return@onMain
        }
        try {
            // While asking local recognition which languages are installed nothing is listening; stop after listening again once the answer is in, see [afterSwitch]
            if (!asking) recognizer?.stopListening()
        } catch (_: RuntimeException) {
            handleError(SpeechRecognizer.ERROR_CLIENT)
        } finally {
            // A synchronous callback inside stopListening may already have ended the session, or removed the wait; if not ended, always schedule it again
            if (!done()) main.postDelayed(timeout, FINAL_WAIT_MS)
        }
    }

    override fun cancel() {
        // Close the event outlet first (takes effect immediately on any thread), then clean up the recognizer on the main thread
        if (!out.cancel()) return
        onMain {
            try { recognizer?.cancel() } catch (_: RuntimeException) {
                // Even if cancel fails, the extra bind must be released.
            } finally { teardown() }
        }
    }

    private fun done() = out.finished || out.cancelled

    private fun open(preferOnDevice: Boolean) {
        if (done()) return
        teardown()
        answered = false
        reported = false
        val thisGeneration = generation
        val local = if (preferOnDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }.getOrNull()
        } else null
        usingOnDevice = local != null
        if (local != null) {
            startRecognizer(local)
            return
        }
        val named = attempts.getOrNull(attempt)?.let(ComponentName::unflattenFromString)
        fun begin() {
            if (done() || generation != thisGeneration) return
            val rec = runCatching { SpeechRecognizer.createSpeechRecognizer(context, named) }.getOrNull()
            if (rec == null) handleError(SpeechRecognizer.ERROR_CLIENT) else startRecognizer(rec)
        }
        // The default entry point is bound by the system as before. The compatibility path names a public service and, for the duration of this voice session, brings along the caller's existing foreground capability;
        // listening starts only once the connection is established; doesn't change the default service or grant permissions for the user; teardown unbinds it at the end.
        val lease = if (compatibility && named != null) SpeechServiceLease.forService(context, named,
            onReady = {
                if (generation == thisGeneration && !done() && bindingPending) {
                    bindingPending = false
                    main.removeCallbacks(bindingTimeout)
                    begin()
                }
            },
            onUnavailable = {
                if (generation == thisGeneration && !done()) {
                    bindingPending = false
                    main.removeCallbacks(bindingTimeout)
                    handleError(SpeechRecognizer.ERROR_CLIENT)
                }
            },
        ) else null
        if (lease != null) {
            serviceLease = lease
            bindingPending = true
            main.postDelayed(bindingTimeout, NO_RESPONSE_MS)
            if (lease.start() || done() || generation != thisGeneration) return
            serviceLease = null
            bindingPending = false
            main.removeCallbacks(bindingTimeout)
            lease.close()
        }
        begin()
    }

    private fun startRecognizer(rec: SpeechRecognizer) {
        recognizer = rec
        try {
            rec.setRecognitionListener(listenerFor(rec))
            listen()
        } catch (_: RuntimeException) {
            handleError(SpeechRecognizer.ERROR_CLIENT)
        }
    }

    /** An initialization failure can switch to another entry point within compatibility mode; heard text and the post-release wrap-up take priority; never record again. */
    private fun handleError(error: Int) {
        if (done()) return
        if (usingOnDevice && SystemSpeech.languageMissing(error) && segments.full().isEmpty()) {
            heard(remember = false)
            if (!retag()) toOnline()
            return
        }
        if (usingOnDevice && holding && segments.full().isEmpty() && SystemSpeech.onDeviceFallsBack(error)) {
            android.util.Log.i(TAG, "on-device recognition failed with code $error; trying online recognition")
            heard(remember = false)
            toOnline()
            return
        }
        val outcome = SystemSpeech.afterError(error, holding, heard = segments.full().isNotEmpty(),
            canTryNext = compatibility && attempt + 1 < attempts.size)
        if (outcome == SystemSpeech.Outcome.NextService) {
            attempt++
            open(preferOnDevice = false)
            return
        }
        // An error callback alone doesn't prove the service works, so the component must not be recorded as the preferred service for next time.
        heard(remember = SystemSpeech.failureOf(error) == null)
        when (outcome) {
            SystemSpeech.Outcome.Retry -> emptySegment()
            SystemSpeech.Outcome.Finish -> finish(SpeechEvent.Final(segments.full()))
            is SystemSpeech.Outcome.Fail -> finish(SpeechEvent.Failed(explained(outcome.why)))
            SystemSpeech.Outcome.NextService -> Unit
        }
    }

    /**
     * The recognition service says it has no permission: Mika's record permission was checked before opening the session, so most likely the recognition service's own wasn't granted. If that can be determined, say truthfully it's that service;
     * if not, keep the original wording. Must ask before cleaning up the recognizer: only then is it known which entry point was used this time.
     */
    private fun explained(why: SpeechFailure): SpeechFailure {
        if (why != SpeechFailure.NoPermission) return why
        val named = attempts.getOrNull(attempt)?.let(ComponentName::unflattenFromString)?.packageName
        return serviceWithoutMic(named, usingOnDevice)?.let { SpeechFailure.ServiceNoPermission(it) } ?: why
    }

    private fun request(): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            // For online recognition: if the phone has local recognition capability, ask the service to recognize offline where possible
            if (!usingOnDevice && onDevice) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }

    private fun listen() {
        val intent = request()
        main.removeCallbacks(silence)
        main.postDelayed(silence, NO_RESPONSE_MS)
        try {
            recognizer?.startListening(intent)
        } catch (_: RuntimeException) {
            handleError(SpeechRecognizer.ERROR_CLIENT)
        }
    }

    /**
     * Local recognition reports this language as unusable: ask which languages it has installed (Android 13+); if the same language exists in a different form, switch to that form and listen again.
     * Returns false when it can't ask (system too old, already asked this session, call failed); the caller switches to online recognition.
     */
    private fun retag(): Boolean {
        val rec = recognizer ?: return false
        if (retagged || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        retagged = true
        val callback = object : RecognitionSupportCallback {
            override fun onSupportResult(support: RecognitionSupport) = answer(support.installedOnDeviceLanguages)
            override fun onError(error: Int) = answer(emptyList())

            private fun answer(installed: List<String>) {
                if (!asking || recognizer !== rec || done()) return
                asking = false
                main.removeCallbacks(askTimeout)
                val other = SystemSpeech.installedTag(tag, installed)
                if (other == null || other == tag) {
                    toOnline()
                    return
                }
                tag = other
                listen()
                afterSwitch()
            }
        }
        asking = runCatching { rec.checkRecognitionSupport(request(), context.mainExecutor, callback) }.isSuccess
        if (asking) main.postDelayed(askTimeout, NO_RESPONSE_MS)
        return asking
    }

    /** Local recognition can't use this language: switch to online recognition, sending the language in its original form. */
    private fun toOnline() {
        tag = languageTag
        open(preferOnDevice = false)
        afterSwitch()
    }

    /** After switching recognizer or language form and listening again: if already released, only wrap up, with the wait limit restarted. */
    private fun afterSwitch() {
        if (holding || done()) return
        recognizer?.stopListening()
        main.removeCallbacks(timeout)
        main.postDelayed(timeout, FINAL_WAIT_MS)
    }

    private fun finish(e: SpeechEvent) {
        main.removeCallbacks(timeout)
        out.finish(e)
        teardown()
    }

    /** This segment came back empty while held: [Restarts] decides how long to wait before restarting, or to stop restarting and wrap up with what was heard. Restarts are always posted to the main thread for a bit later, never opened directly inside the callback. */
    private fun emptySegment() {
        when (val d = restarts.onEmpty(android.os.SystemClock.elapsedRealtime())) {
            Restarts.Decision.GiveUp -> finish(SpeechEvent.Final(segments.full()))
            is Restarts.Decision.Restart -> {
                restartPending = true
                main.postDelayed(restart, d.delayMs)
            }
        }
    }

    /** The service answered: this segment doesn't count as not responding. */
    private fun heard(remember: Boolean = true) {
        answered = true
        main.removeCallbacks(silence)
        if (remember && !reported) {
            reported = true
            onAnswered(if (usingOnDevice) null else attempts.getOrNull(attempt))
        }
    }

    private fun teardown() {
        generation++
        bindingPending = false
        main.removeCallbacks(bindingTimeout)
        main.removeCallbacks(timeout)
        main.removeCallbacks(silence)
        main.removeCallbacks(restart)
        main.removeCallbacks(askTimeout)
        asking = false
        restartPending = false
        val rec = recognizer
        recognizer = null
        // Detach first, then destroy: destroy may call onError synchronously, and switching engines then would nest a restart inside failure handling
        usingOnDevice = false
        rec?.let { runCatching { it.destroy() } }
        val lease = serviceLease
        serviceLease = null
        lease?.close()
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private fun firstText(results: Bundle?): String =
        results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()

    private fun listenerFor(rec: SpeechRecognizer) = object : RecognitionListener {
        // One default entry point may report two client errors in a row; old callbacks after a switch must not end or corrupt the new recognizer.
        private fun current() = recognizer === rec && !done()
        override fun onReadyForSpeech(params: Bundle?) { if (current()) heard() }
        override fun onBeginningOfSpeech() { if (current()) heard() }
        override fun onBufferReceived(buffer: ByteArray?) { if (current()) heard() }
        override fun onEndOfSpeech() { if (current()) heard() }
        override fun onEvent(eventType: Int, params: Bundle?) { if (current()) heard() }

        override fun onRmsChanged(rmsdB: Float) {
            if (!current()) return
            heard()
            // The recognition service gives roughly -2..10 dB; squeeze it into 0..1 for the waveform
            out.send(SpeechEvent.Level(((rmsdB + 2f) / 12f).coerceIn(0f, 1f)))
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (!current()) return
            heard()
            val text = firstText(partialResults)
            if (text.isBlank()) return
            restarts.onSpeech()
            out.send(Segments.split(segments.partial(text)))
        }

        override fun onResults(results: Bundle?) {
            if (!current()) return
            heard()
            val text = firstText(results)
            segments.segmentDone(text)
            if (holding) {
                // The recognition service thinks a sentence is finished, but the finger is still down: keep listening for the next segment
                if (text.isBlank()) {
                    emptySegment()
                } else {
                    restarts.onSpeech()
                    out.send(Segments.split(segments.full()))
                    restartPending = true
                    main.post(restart)
                }
            } else {
                finish(SpeechEvent.Final(segments.full()))
            }
        }

        override fun onError(error: Int) {
            if (!current()) return
            handleError(error)
        }
    }

    // Placed after all properties: onMain runs immediately on the main thread, and properties open uses, such as the timers, are initialized by then
    init {
        // When the default comes first (no remembered service that passed by name), or the default is Mika itself and not among the candidates, use local recognition first
        onMain { open(onDevice && (attempts.firstOrNull() == null || null !in attempts)) }
    }

    companion object {
        private const val TAG = "MikaSystemSpeech"

        /** Upper limit for waiting for the final result after release. */
        const val FINAL_WAIT_MS = 2_000L

        /**
         * Upper limit for waiting for the recognition service's first callback after listening starts (usually onReadyForSpeech, normally within a few hundred ms).
         * Leaves time for a cold start of the recognition service process; beyond it, this segment counts as not responding.
         */
        const val NO_RESPONSE_MS = 3_000L
    }
}
