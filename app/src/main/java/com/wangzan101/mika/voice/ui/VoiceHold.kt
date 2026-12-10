// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.ErrorReason
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.ButtonSize
import com.wangzan101.mika.ui.components.GlassBackdrop
import com.wangzan101.mika.ui.components.GlassBar
import com.wangzan101.mika.ui.components.GlassBlurSupported
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.floatShadow
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import com.wangzan101.mika.ui.theme.MikaRadius
import com.wangzan101.mika.ui.theme.MikaShapes
import com.wangzan101.mika.voice.model.VoiceModelError
import com.wangzan101.mika.voice.HoldToTalk
import com.wangzan101.mika.voice.SpeechEngineSpec
import com.wangzan101.mika.voice.model.VoiceModelEnvironment
import com.wangzan101.mika.voice.ondevice.OnDeviceSttException
import com.wangzan101.mika.voice.SpeechFailure
import com.wangzan101.mika.voice.VoiceSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import com.wangzan101.mika.chat.ui.ChatCopy
import com.wangzan101.mika.chat.ui.ComposerMode
import com.wangzan101.mika.chat.ui.Spinner
import com.wangzan101.mika.settings.ui.models.edit

/**
 * Hold to talk in the chat input bar: the gesture on the input field ([holdToTalk]), the input bar that turns fully blue while held ([VoiceBarCover]),
 * the "Listening" card above the input bar and the "Slide up to send or cancel" hint, light hints such as didn't catch that ([VoiceFloat]),
 * and the explanations for "Voice input isn't ready" and the record-audio permission ([VoiceSheetHost]). All state is in [HoldToTalk]; this only draws and wires things up.
 */

/** Hold for about this long (milliseconds) before listening starts; shorter is a tap to type. */
private const val HOLD_MS = 300L

/** Counted from the finger going down: releasing before this long (milliseconds) counts as an accidental touch, not caught. */
private const val MIN_TOTAL_MS = 500L

/** Listen at most this long per hold; during the last [COUNTDOWN_MS] the card counts down in its bottom-right corner. */
private const val MAX_MS = 60_000L
private const val COUNTDOWN_MS = 10_000L

/** Before the "Listening" card is laid out: sliding the finger up past this much means "Let go to cancel". */
private val CancelLift = 80.dp

/** The finger has to slide up past this much and stay inside the "Listening" card to mean "Let go to send"; a slight thumb movement will not send it straight away. */
private val SendLift = 32.dp

/** Where the finger is on release: cancel, send directly, or neither (the text goes into the input field). */
internal enum class VoiceAim { Fill, Send, Cancel }

/**
 * Where the finger lands while holding to talk. [finger] and [card] (the "Listening" card) are both in root layout coordinates, [upPx] is how far it moved up from where it went down.
 * Before the card is laid out (empty), only the slide-up distance counts as before: past [cancelLiftPx] is cancel.
 * After layout: the finger above the card's top edge is cancel (the small "Slide up to send or cancel" capsule is there); inside the card and slid up past [sendLiftPx] is send directly;
 * everything else (still on the input bar, or between the card and the input bar) fills the input field. Only the vertical axis counts; the card is nearly as wide as the screen anyway.
 */
internal fun voiceAim(finger: Offset, card: Rect, upPx: Float, cancelLiftPx: Float, sendLiftPx: Float): VoiceAim = when {
    card.isEmpty -> if (upPx > cancelLiftPx) VoiceAim.Cancel else VoiceAim.Fill
    finger.y < card.top -> VoiceAim.Cancel
    finger.y <= card.bottom && upPx > sendLiftPx -> VoiceAim.Send
    else -> VoiceAim.Fill
}

/** Bottom sheet: which explanation. */
internal sealed interface VoiceSheet {
    data object Permission : VoiceSheet
    /** Recording is already allowed, but the recognition service still says it has no permission or recording failed: explain the system's microphone master switch and permission manager, or that another app is using it. */
    data object MicBlocked : VoiceSheet
    data class Unavailable(val why: SpeechEngineSpec.Why) : VoiceSheet
    /** The one missing the record-audio permission is the recognition service (another app), not Mika: explain that, and "Open settings" opens its settings page. */
    data class ServicePermission(val service: com.wangzan101.mika.voice.SpeechServiceTarget) : VoiceSheet
}

/**
 * Text heard while holding: settled text dark, text still changing light. When it does not fit in [maxLines] lines, [VoiceCopy.fitHeard] drops whole finished sentences at the front,
 * so the latest text is always visible. Shared by the input field and the floating capsule.
 */
@Composable
internal fun HeardText(stable: String, tail: String, style: androidx.compose.ui.text.TextStyle, maxLines: Int, modifier: Modifier = Modifier) {
    val c = MikaTheme.colors
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    androidx.compose.foundation.layout.BoxWithConstraints(modifier) {
        val width = constraints.maxWidth
        val (shownStable, shownTail) = remember(stable, tail, width, style, maxLines) {
            VoiceCopy.fitHeard(stable, tail) { st, tl ->
                measurer.measure(
                    androidx.compose.ui.text.AnnotatedString(st + tl), style,
                    constraints = androidx.compose.ui.unit.Constraints(maxWidth = width.coerceAtLeast(1)),
                ).lineCount <= maxLines
            }
        }
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = c.ink)) { append(shownStable) }
                withStyle(SpanStyle(color = c.ink2)) { append(shownTail) }
            },
            Modifier.fillMaxWidth(), style = style, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * The sentence shown to the user when on-device recognition fails: only when the cause chain has "file corrupt" ([OnDeviceSttException.Kind.Corrupt]) does it say "The voice pack is damaged. Please download it again.";
 * for timeout, out of memory, decode error ([OnDeviceSttException.Kind.Failed]), cancellation, model released, unreadable manifest and so on, downloading again does not help, so it only says "Offline recognition failed. Try again.".
 */
internal fun onDeviceFailureText(error: VoiceModelError.OnDeviceFailed): Int {
    val corrupt = generateSequence<Throwable>(error) { it.cause }.take(8)
        .any { it is OnDeviceSttException && it.kind == OnDeviceSttException.Kind.Corrupt }
    return if (corrupt) R.string.voice_pack_corrupt_error else R.string.voice_on_device_failed
}

/** Text the UI needs for hold to talk; does not touch the UI, so unit tests test it directly. */
internal object VoiceCopy {
    /** Where a sentence ends: break after these punctuation marks. */
    private val sentenceEnd = setOf('。', '！', '？', '；', '!', '?', ';', '.', '…', '\n')

    /**
     * When the text heard while holding is too long for the card: drop whole finished sentences from the front (breaking in [stable] after full stops, question marks and so on) and prefix "…",
     * keeping the last few sentences and the [tail] still being spoken; when even the sentence still being spoken does not fit, keep its end. [fits] measures whether a piece of text (settled, still changing) fits.
     * Only the display changes; the text handed over stays the same.
     */
    fun fitHeard(stable: String, tail: String, fits: (String, String) -> Boolean): Pair<String, String> {
        if (fits(stable, tail)) return stable to tail
        val cuts = stable.indices.filter { stable[it] in sentenceEnd && it + 1 < stable.length }.map { it + 1 }
        for (cut in cuts) {
            val rest = ELLIPSIS + stable.substring(cut).trimStart()
            if (fits(rest, tail)) return rest to tail
        }
        if (fits(ELLIPSIS, tail)) return ELLIPSIS to tail
        // The sentence still being spoken does not fit on its own: find the longest end that fits
        var lo = 0
        var hi = tail.length
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (fits(ELLIPSIS, tail.takeLast(mid))) lo = mid else hi = mid - 1
        }
        return ELLIPSIS to tail.takeLast(lo)
    }

    private const val ELLIPSIS = "…"

    /** Small label at the top of the card: which speech to text is in use. */
    fun engine(spec: SpeechEngineSpec): String = when (spec) {
        is SpeechEngineSpec.Doubao -> tr(R.string.speech_doubao_model)
        is SpeechEngineSpec.FunAsr -> tr(R.string.speech_funasr_model)
        is SpeechEngineSpec.Bailian -> spec.model
        is SpeechEngineSpec.System -> tr(if (spec.onDevice) R.string.voice_engine_phone_offline else R.string.voice_engine_phone)
        is SpeechEngineSpec.Provider -> spec.model
        is SpeechEngineSpec.Vendor -> spec.model
        is SpeechEngineSpec.OnDevice -> tr(R.string.voice_engine_on_device)
        is SpeechEngineSpec.Unavailable -> ""
    }

    /** The sentence above the input bar on failure; permission and engine unavailable normally go through the explanation sheet, and here only a title sentence is given as a catch-all. */
    fun failure(why: SpeechFailure): String = when (why) {
        SpeechFailure.Busy -> tr(R.string.voice_busy)
        SpeechFailure.Network -> tr(R.string.voice_network)
        SpeechFailure.MicUnavailable, SpeechFailure.AudioError -> tr(R.string.voice_mic_unavailable)
        is SpeechFailure.Provider -> when (why.error) {
            // On-device voice pack not installed: the same "Needs download" sentence as when a session cannot be opened
            is VoiceModelError.PackMissing -> unavailable(SpeechEngineSpec.Why.VoicePackMissing)
            // On-device recognition failed: say what to do, without exposing the English reason (only ask for a new download when the file is broken)
            is VoiceModelError.OnDeviceFailed -> tr(onDeviceFailureText(why.error))
            // Provider errors reuse the wording for model errors (quota, Key, model not found...)
            // 한국향 포크: 모델 오류의 글자는 중국어뿐이라 화면 언어의 사유로 바꾼다
            else -> tr(R.string.voice_provider_failed, ErrorReason.of(why.error).orEmpty())
        }
        SpeechFailure.NoPermission -> tr(R.string.voice_permission_title)
        is SpeechFailure.ServiceNoPermission -> tr(R.string.voice_service_permission_title)
        is SpeechFailure.Unavailable -> tr(R.string.voice_unavailable_title)
    }

    val NO_MATCH get() = tr(R.string.voice_no_match)

    fun unavailable(why: SpeechEngineSpec.Why): String = when (why) {
        SpeechEngineSpec.Why.DoubaoNotConfigured -> tr(R.string.speech_doubao_missing)
        SpeechEngineSpec.Why.BailianNotConfigured -> tr(R.string.speech_bailian_missing)
        SpeechEngineSpec.Why.NoSystemNoModel -> tr(R.string.voice_unavailable_no_engine)
        SpeechEngineSpec.Why.SystemGone -> tr(R.string.voice_unavailable_system_gone)
        SpeechEngineSpec.Why.SystemNoResponse -> tr(R.string.voice_unavailable_system_silent)
        SpeechEngineSpec.Why.SystemFailed -> tr(R.string.voice_unavailable_system_failed)
        SpeechEngineSpec.Why.ProviderGone -> tr(R.string.voice_unavailable_provider_gone)
        SpeechEngineSpec.Why.Off -> tr(R.string.voice_unavailable_off)
        SpeechEngineSpec.Why.VoicePackMissing -> tr(R.string.voice_unavailable_pack_missing)
        SpeechEngineSpec.Why.OnDeviceUnsupported -> tr(R.string.voice_unavailable_on_device_unsupported)
    }

    /** Whether "Voice input isn't ready" offers "Download an offline voice pack": no usable recognition, built-in recognition not responding, or the chosen voice pack not installed. */
    fun offersVoicePacks(why: SpeechEngineSpec.Why): Boolean = when (why) {
        SpeechEngineSpec.Why.NoSystemNoModel, SpeechEngineSpec.Why.SystemNoResponse, SpeechEngineSpec.Why.VoicePackMissing -> true
        else -> false
    }

    /** Countdown of the last ten seconds; null while it is still early. */
    fun countdown(elapsedMs: Long): String? {
        val left = MAX_MS - elapsedMs
        if (left > COUNTDOWN_MS) return null
        return tr(R.string.voice_left, ((left + 999) / 1000).toInt().coerceAtLeast(0))
    }
}

/**
 * UI state of one hold to talk in the input bar: whether the finger is still down ([holding]), the engine label on the card, sheets and light hints.
 * Opening the session, forwarding events and cleanup are all left to [hold].
 */
@Stable
internal class VoiceHold(private val voice: VoiceSource, private val scope: CoroutineScope) {
    // "Too short" counts less than half a second from the finger going down: HOLD_MS has already been held when listening starts, so the state machine only counts the rest
    val hold = HoldToTalk(clock = SystemClock::elapsedRealtime, maxMs = MAX_MS, minMs = MIN_TOTAL_MS - HOLD_MS)

    /** The engine is unavailable right now (the recognition service did not respond / no provider configured). The gesture still enters the voice flow (begin shows the explanation page); this only decides whether tapping the microphone shows a hint or the explanation directly. */
    internal val engineUsable: Boolean get() = voice.spec() !is SpeechEngineSpec.Unavailable

    /** Engine unavailable when the microphone is tapped: show the "Voice input isn't ready" explanation page (the reason + the way to choose an engine), so an unavailable feature does not just sit there dead. */
    fun explainUnavailable() {
        toast = null
        (voice.spec() as? SpeechEngineSpec.Unavailable)?.let { sheet = VoiceSheet.Unavailable(it.why) }
    }

    /** The finger has not left since the long press started. */
    var holding by mutableStateOf(false)
        private set
    var engine by mutableStateOf("")
        private set
    var sheet by mutableStateOf<VoiceSheet?>(null)
    var toast by mutableStateOf<String?>(null)

    /** Returns true when the record-audio permission is granted; otherwise asks for it (or shows the explanation) and returns false, and this time does not start. Installed by the UI (needs an Activity). */
    internal var ensureMic: () -> Boolean = { true }
    internal var haptic: () -> Unit = {}
    private var collector: Job? = null

    /**
     * Position of the "Listening" card in the root layout, reported after the card is laid out. Kept as is while the card is still there after release (waiting for text):
     * pressing again at that point, the card has not moved and will not report again.
     */
    internal var cardAt = Rect.Zero
    /** "Let go to send" exists only when the caller can send directly; otherwise a finger inside the card also just fills the input field. */
    internal var canSend = false

    /**
     * When the long press is reached: first check whether it can be used and whether there is permission, and only start listening if both are fine.
     * Pressing again is allowed while the previous segment is still converting after release (provider stuck, or the built-in recognition finishing up): the previous segment is dropped, cancelled by [HoldToTalk.press].
     */
    fun begin() {
        if (holding) return
        toast = null
        hold.reset()
        val spec = voice.spec()
        if (spec is SpeechEngineSpec.Unavailable) {
            sheet = VoiceSheet.Unavailable(spec.why)
            return
        }
        if (!ensureMic()) return
        haptic()
        val session = voice.start()
        engine = VoiceCopy.engine(spec)
        hold.press(session)
        holding = true
        collector?.cancel()
        collector = scope.launch { session.events.collect { hold.onEvent(it) } }
    }

    /** The finger moved to [finger] in the root layout, [upPx] above where it went down: compute where it lands and tell the state machine. */
    fun move(finger: Offset, upPx: Float, cancelLiftPx: Float, sendLiftPx: Float) {
        if (!holding) return
        val aim = voiceAim(finger, cardAt, upPx, cancelLiftPx, sendLiftPx)
        hold.aim(cancel = aim == VoiceAim.Cancel, send = aim == VoiceAim.Send && canSend)
    }

    /** The finger lifted: hand over to the state machine (cancel, send directly, too short, cleanup). */
    fun end() {
        if (!holding) return
        holding = false
        hold.release()
    }

    /** Gesture interrupted, page left, screen rotated, app moved to the background: this segment is dropped. */
    fun abort() {
        holding = false
        hold.dispose()
        collector?.cancel()
        collector = null
    }
}

private val IdleState = MutableStateFlow<HoldToTalk.State>(HoldToTalk.State.Idle)

/**
 * The [VoiceHold] the input bar needs; null when there is no [voice] or the user chose "None" in settings (the input field can only type).
 * Finished text goes to [onText]; released on "Let go to send" it goes to [onSend] and is sent directly. Without [onSend] there is no "Let go to send".
 */
@Composable
internal fun rememberVoiceHold(voice: VoiceSource?, onText: (String) -> Unit, onSend: ((String) -> Unit)? = null): VoiceHold? {
    val off = remember(voice) {
        val spec = voice?.spec()
        voice == null || (spec is SpeechEngineSpec.Unavailable && spec.why == SpeechEngineSpec.Why.Off)
    }
    val scope = rememberCoroutineScope()
    val vh = remember(voice, off) { if (off || voice == null) null else VoiceHold(voice, scope) } ?: return null
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        MicDenial.InputBar.record(context, denied = !granted)
    }
    vh.haptic = { haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
    vh.canSend = onSend != null
    vh.ensureMic = {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) true
        else {
            // Ask for the permission only on the first hold; when denied before and the system no longer shows the dialog, show the explanation + go to system settings instead
            if (MicDenial.InputBar.blocked(context)) vh.sheet = VoiceSheet.Permission else launcher.launch(Manifest.permission.RECORD_AUDIO)
            false
        }
    }
    val state by vh.hold.state.collectAsState()
    LaunchedEffect(state) {
        when (val s = state) {
            is HoldToTalk.State.Done -> {
                if (s.send && onSend != null) onSend(s.text) else onText(s.text)
                vh.hold.reset()
            }
            is HoldToTalk.State.Problem -> {
                when (val why = s.why) {
                    null -> vh.toast = VoiceCopy.NO_MATCH
                    is SpeechFailure.Unavailable -> vh.sheet = VoiceSheet.Unavailable(why.why)
                    // Record-audio permission not granted yet: show the system dialog or "Open settings" as before. Permission already granted yet still reported missing, or the recognition service reports a recording error:
                    // show a separate explanation (the system's microphone master switch, permission manager). Other cases where the microphone cannot start still hint that it may be in use
                    // When it can be found out that the recognition service itself lacks the record-audio permission: say it is that service, and take the user to its settings page (Mika's permission page would be the wrong place)
                    is SpeechFailure.ServiceNoPermission -> vh.sheet = VoiceSheet.ServicePermission(why.service)
                    SpeechFailure.NoPermission -> if (vh.ensureMic()) vh.sheet = VoiceSheet.MicBlocked
                    SpeechFailure.AudioError -> vh.sheet = VoiceSheet.MicBlocked
                    else -> vh.toast = VoiceCopy.failure(why)
                }
                vh.hold.reset()
            }
            else -> Unit
        }
    }
    // While held, the UI drives it: timing, and cleanup at 60 seconds (recording stops by itself at the limit, and without cleanup the text would be lost)
    val listening = state is HoldToTalk.State.Listening
    LaunchedEffect(listening) {
        while (listening) {
            delay(100)
            vh.hold.tick()
        }
    }
    LaunchedEffect(vh.toast) {
        val t = vh.toast ?: return@LaunchedEffect
        delay(if (t == VoiceCopy.NO_MATCH) 2_000 else 3_500)
        vh.toast = null
    }
    // Page left, screen rotated, app moved to the background: drop the segment being spoken
    LifecycleStartEffect(vh) { onStopOrDispose { vh.abort() } }
    return vh
}

/** The state of [vh] at this moment; always idle when there is no [vh]. */
@Composable
internal fun voiceState(vh: VoiceHold?): HoldToTalk.State = (vh?.hold?.state ?: IdleState).collectAsState().value

/**
 * Gesture laid over the unfocused input field: a tap types as before ([onTap] focuses and shows the keyboard), holding about 0.3 seconds starts listening,
 * while holding, sliding up into the "Listening" card sends directly and sliding past the card's top edge cancels (see [voiceAim]); release is handed to the state machine.
 */
@Composable
internal fun Modifier.holdToTalk(vh: VoiceHold, onTap: () -> Unit): Modifier {
    val density = LocalDensity.current
    val cancelLift = with(density) { CancelLift.toPx() }
    val sendLift = with(density) { SendLift.toPx() }
    // Position of this gesture area in the root layout: finger coordinates are relative to it, the card's are in the root layout
    val origin = remember { arrayOf(Offset.Zero) }
    return onGloballyPositioned { origin[0] = it.positionInRoot() }.pointerInput(vh, cancelLift, sendLift) {
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            // true: a tap; false: the finger moved or went away, not ours; null: held long enough to start listening. When the engine is unavailable begin also shows the explanation page, so the feature's entry point does not disappear
            val tapped = withTimeoutOrNull<Boolean>(HOLD_MS) {
                var result: Boolean? = null
                while (result == null) {
                    val ch = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                    result = when {
                        ch == null -> false
                        !ch.pressed -> { ch.consume(); true }
                        (ch.position - down.position).getDistance() > viewConfiguration.touchSlop -> false
                        else -> null
                    }
                }
                result
            }
            when (tapped) {
                true -> { onTap(); return@awaitEachGesture }
                false -> return@awaitEachGesture
                null -> Unit
            }
            vh.begin()
            if (!vh.holding) {
                // Listening did not start: the explanation page / permission dialog is already showing. If held, keep the explanation page; this is how the user discovers the voice entry point and is led to settings;
                // releasing within half a second still falls back to a tap: dismiss the explanation page and treat it as a tap, without swallowing the gesture
                while (true) {
                    val ch = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                    if (!ch.pressed) {
                        ch.consume()
                        if (ch.uptimeMillis - down.uptimeMillis < MIN_TOTAL_MS) { vh.sheet = null; onTap() }
                        return@awaitEachGesture
                    }
                    ch.consume()
                }
            }
            var ended = false
            try {
                while (true) {
                    val ch = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                    if (ch == null || !ch.pressed) {
                        ch?.consume()
                        ended = true
                        vh.end()
                        // Held too briefly (most likely meant as a tap): the state machine has already cancelled it as not caught, so here it is also treated as a tap (open the keyboard / show a hint), without swallowing the gesture
                        if (ch != null && ch.uptimeMillis - down.uptimeMillis < MIN_TOTAL_MS) onTap()
                        break
                    }
                    ch.consume()
                    vh.move(origin[0] + ch.position, down.position.y - ch.position.y, cancelLift, sendLift)
                }
            } finally {
                if (!ended) vh.abort()
            }
        }
    }
}

/** While held the whole input bar turns blue (red when slid up to cancel, green when slid into the card to send directly), with the waveform and "Let go to fill in" in the middle; laid over the glass input bar. */
@Composable
internal fun VoiceBarCover(vh: VoiceHold, state: HoldToTalk.State, reduceMotion: Boolean, modifier: Modifier = Modifier) {
    val s = state as? HoldToTalk.State.Listening
    if (!vh.holding || s == null) return
    val c = MikaTheme.colors
    val label = when {
        s.cancelArmed -> stringResource(R.string.voice_release_cancel)
        s.sendArmed -> stringResource(R.string.voice_release_send)
        s.live -> stringResource(R.string.voice_release_fill)
        else -> stringResource(R.string.voice_release_convert)
    }
    Row(
        modifier.clip(CircleShape).background(aimTone(s, c.accent)).testTag("voice-bar"),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VoiceWave(s.level, flat = s.cancelArmed, reduceMotion = reduceMotion, color = c.onAccent)
        Text(label, style = BarLabel, color = c.onAccent, maxLines = 1)
    }
}

/** Waveform: 14 thin bars whose heights follow the volume; with animations off they follow only the volume and do not sway on their own. Shared by the input bar and the floating capsule's speaking panel. */
@Composable
internal fun VoiceWave(level: Float, flat: Boolean, reduceMotion: Boolean, color: Color) {
    val loud by animateFloatAsState(if (flat) 0f else level.coerceIn(0f, 1f), if (reduceMotion) snap() else tween(120), label = "wave-level")
    val phase = if (reduceMotion || flat) 0f else rememberInfiniteTransition(label = "wave").animateFloat(
        0f, (2 * Math.PI).toFloat(), infiniteRepeatable(tween(1000, easing = LinearEasing), RepeatMode.Restart), label = "wave-phase",
    ).value
    Row(Modifier.height(22.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(WAVE_BARS) { k ->
            val peak = 8f + kotlin.math.abs(kotlin.math.sin(k * 1.7f)) * 14f
            val swing = if (reduceMotion) 1f else 0.55f + 0.45f * kotlin.math.sin(phase + k * 0.9f)
            val h = if (flat) 4f else 5f + (peak - 5f) * (0.25f + 0.75f * loud) * swing
            Box(Modifier.width(3.dp).height(h.dp).background(color, MikaShapes.Micro))
        }
    }
}

private const val WAVE_BARS = 14

/**
 * The layer that floats above the input bar, taking no layout space (placed before the input bar, counted as 0 height, drawn upward):
 * the "Slide up to send or cancel" hint while holding, the "Listening" card, and light hints such as didn't catch that.
 * [title] is the sentence at the top of the card ("Listening" normally, "Telling "..."" while a task is running).
 */
@Composable
internal fun VoiceFloat(vh: VoiceHold, state: HoldToTalk.State, title: String, backdrop: GlassBackdrop?, reduceMotion: Boolean) {
    val gap = with(LocalDensity.current) { 12.dp.roundToPx() }
    val listening = state as? HoldToTalk.State.Listening
    // The card's collapse animation still has to draw the content of the last moment
    val last = remember { arrayOfNulls<HoldToTalk.State.Listening>(1) }
    if (listening != null) last[0] = listening
    Box(
        Modifier.fillMaxWidth().layout { m, cons ->
            val p = m.measure(cons.copy(minHeight = 0, maxHeight = Constraints.Infinity))
            layout(cons.maxWidth, 0) { p.place(0, -p.height - gap) }
        },
    ) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            val armed = listening?.cancelArmed == true
            AnimatedVisibility(vh.holding && listening != null, enter = fadeIn(tween(if (reduceMotion) 0 else 200)), exit = fadeOut(tween(if (reduceMotion) 0 else 150))) {
                CancelHint(armed, Modifier.padding(bottom = 14.dp))
            }
            AnimatedVisibility(
                listening != null,
                enter = if (reduceMotion) fadeIn(snap()) else
                    fadeIn(tween(200)) + slideInVertically(tween(200)) { it / 12 } + scaleIn(tween(200), initialScale = 0.98f),
                exit = fadeOut(tween(if (reduceMotion) 0 else 150)),
            ) {
                last[0]?.let { ListenCard(it, title, vh.engine, backdrop) { at -> vh.cardAt = at } }
            }
            val toast = vh.toast
            if (toast != null && listening == null) VoiceToast(toast)
        }
    }
}

/** The small "Slide up to send or cancel" capsule: sliding up into the card is send, sliding further past the card to here is cancel; when slid here it turns red and says "Let go to cancel". */
@Composable
private fun CancelHint(armed: Boolean, modifier: Modifier = Modifier) {
    val c = MikaTheme.colors
    val shape = MikaShapes.Card
    Row(
        modifier.floatShadow(c, shape).background(if (armed) c.bad else c.surface, shape)
            .padding(horizontal = 14.dp, vertical = 7.dp).testTag("voice-cancel-hint"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val fg = if (armed) c.onAccent else c.ink2
        Icon(MikaIcons.Up, null, Modifier.size(15.dp), tint = fg)
        Text(stringResource(if (armed) R.string.voice_release_cancel else R.string.voice_slide_send_cancel), style = HintText, color = fg)
    }
}

/**
 * The "Listening" card: at the top a red dot (recording), who it is said to, which speech to text is used, elapsed time; in the middle the live text (the last few characters that may still change are lighter);
 * at the bottom what happens after release, and a countdown in the last ten seconds. Slid up to cancel, the text is struck through and the border turns red; slid into the card to send directly, the border turns green.
 * After layout it hands its position in the root layout to [onPlaced] (a finger inside the card means send directly).
 */
@Composable
private fun ListenCard(
    s: HoldToTalk.State.Listening, title: String, engine: String, backdrop: GlassBackdrop?, onPlaced: (Rect) -> Unit,
) {
    val c = MikaTheme.colors
    val shape = RoundedCornerShape(MikaRadius.Bubble)
    GlassBar(
        Modifier.fillMaxWidth().testTag("voice-listen").onGloballyPositioned { onPlaced(it.boundsInRoot()) }
            .then(if (s.cancelArmed || s.sendArmed) Modifier.border(1.5.dp, aimTone(s, c.accent), shape) else Modifier),
        backdrop, shape,
    ) {
        Column(Modifier.weight(1f).padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RecDot(s)
                Text(title, Modifier.weight(1f, fill = false), style = HeadText, color = c.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (engine.isNotEmpty()) {
                    Text(
                        engine, Modifier.background(c.fill, MikaShapes.Tile).padding(horizontal = 8.dp, vertical = 2.dp),
                        style = ChipText, color = c.ink2, maxLines = 1,
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(ChatCopy.clock(s.elapsedMs), style = TimeText, color = c.ink3)
            }
            val heard = s.stable + s.tail
            val style = if (s.cancelArmed) ListenText.copy(textDecoration = TextDecoration.LineThrough) else ListenText
            val modifier = Modifier.fillMaxWidth().padding(top = 10.dp).heightIn(min = 54.dp).alpha(if (s.cancelArmed) 0.4f else 1f)
            if (heard.isEmpty()) {
                Text(
                    stringResource(if (s.live) R.string.voice_say_now else R.string.voice_recording), modifier,
                    style = style, color = c.ink3, maxLines = 6, overflow = TextOverflow.Ellipsis,
                )
            } else {
                HeardText(s.stable, s.tail, style, maxLines = 6, modifier)
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Text(
                    stringResource(if (s.live) R.string.voice_foot_live else R.string.voice_foot_convert),
                    Modifier.weight(1f), style = FootText, color = c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (!s.unlimited) VoiceCopy.countdown(s.elapsedMs)?.let { Text(it, style = FootText, color = c.warn) }
            }
        }
    }
}

/** The dot at the top of the card: while recording, blue rings ripple outward; it turns red to cancel and green to send directly, both without motion. */
@Composable
private fun RecDot(s: HoldToTalk.State.Listening) {
    val c = MikaTheme.colors
    val reduce = MikaTheme.reduceMotion
    val armed = s.cancelArmed || s.sendArmed
    val halo = if (armed || reduce) 0f else rememberInfiniteTransition(label = "rec").animateFloat(
        0f, 1f, infiniteRepeatable(tween(600), RepeatMode.Reverse), label = "rec-halo",
    ).value
    val dot = aimTone(s, c.accent)
    val soft = c.accentSoft
    Box(
        Modifier.size(8.dp).drawBehind {
            if (halo > 0f) drawCircle(soft, radius = size.minDimension / 2 + 5.dp.toPx() * halo)
            drawCircle(dot)
        },
    )
}

/** Color of the landing spot: red for cancel, green for send directly, [idle] otherwise. Shared by the input bar, the card border and the dot on the card, in the same style as cancel. */
@Composable
private fun aimTone(s: HoldToTalk.State.Listening, idle: Color): Color {
    val c = MikaTheme.colors
    return when {
        s.cancelArmed -> c.bad
        s.sendArmed -> c.ok
        else -> idle
    }
}

/** A light hint above the input bar (didn't catch that, recognition service busy...), which disappears by itself after a while. */
@Composable
private fun VoiceToast(text: String) {
    val c = MikaTheme.colors
    Text(
        text,
        Modifier.background(c.ink.copy(alpha = 0.88f), MikaShapes.Card).padding(horizontal = 16.dp, vertical = 9.dp).testTag("voice-toast"),
        style = ToastText, color = c.bg, maxLines = 2,
    )
}

/** Provider converting after release: a spinner plus "Converting…" in the input field. */
@Composable
internal fun VoiceConverting(modifier: Modifier = Modifier) {
    val c = MikaTheme.colors
    Row(modifier.testTag("voice-converting"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Spinner(Modifier.size(13.dp), spinning = !MikaTheme.reduceMotion, track = c.accentSoft, head = c.accent)
        Text(stringResource(R.string.voice_converting), style = MikaType.Body, color = c.ink2, maxLines = 1)
    }
}

/** Gray placeholder when hold to talk is available: left-aligned, matching the cursor position (this row is first of all a text field). */
@Composable
internal fun VoicePlaceholder(mode: ComposerMode, modifier: Modifier = Modifier) {
    val c = MikaTheme.colors
    Row(modifier.fillMaxWidth()) {
        Text(ChatCopy.voicePlaceholder(mode), style = MikaType.Body, color = c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** While holding to talk, the chat content blurs and fades, so attention is on the card; below Android 12 it only fades. */
@Composable
internal fun Modifier.voiceDim(on: Boolean, reduceMotion: Boolean): Modifier {
    val p by animateFloatAsState(if (on) 1f else 0f, if (reduceMotion) snap() else tween(250), label = "voice-dim")
    if (p == 0f) return this
    return graphicsLayer {
        alpha = 1f - 0.55f * p
        if (GlassBlurSupported) {
            val r = 1.5.dp.toPx() * p
            renderEffect = if (r >= 0.5f) BlurEffect(r, r, TileMode.Clamp) else null
        }
    }
}

/** Explanations for "Voice input isn't ready" ("Pick one" goes to settings to choose speech to text) and the record-audio permission ("Open settings" goes to Mika's permission page in the system). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VoiceSheetHost(
    vh: VoiceHold,
    onPickSpeech: () -> Unit,
    onOpenVoicePacks: () -> Unit = {},
    /** Whether this device has an offline voice pack it can run (if not, "Download an offline voice pack" is not offered); null means check the app's voice pack environment. Replaced in tests. */
    voicePacksAvailable: (() -> Boolean)? = null,
) {
    val sheet = vh.sheet ?: return
    val c = MikaTheme.colors
    val context = LocalContext.current
    val packsHere = remember(sheet) {
        (sheet as? VoiceSheet.Unavailable)?.let { VoiceCopy.offersVoicePacks(it.why) } == true &&
            (voicePacksAvailable?.invoke() ?: VoiceModelEnvironment.get(context).hasRunnableVoicePacks())
    }
    // Voice pack missing: the main button goes to download; the other no-engine cases add one more below
    val packFirst = packsHere && (sheet as VoiceSheet.Unavailable).why == SpeechEngineSpec.Why.VoicePackMissing
    val title: String
    val body: String
    val action: String
    val go: () -> Unit
    when (sheet) {
        is VoiceSheet.Unavailable -> {
            title = stringResource(R.string.voice_unavailable_title)
            body = VoiceCopy.unavailable(sheet.why)
            action = stringResource(if (packFirst) R.string.voice_go_voice_packs else R.string.voice_go_pick)
            go = if (packFirst) onOpenVoicePacks else onPickSpeech
        }
        is VoiceSheet.ServicePermission -> {
            val service = sheet.service
            title = stringResource(R.string.voice_service_permission_title)
            body = stringResource(R.string.voice_service_permission_body, service.label)
            action = stringResource(R.string.voice_permission_open)
            // Mika cannot request permissions for another app, it can only take the user to that app's settings page. After coming back it does not record again by itself: it tries again on the next hold.
            // When this page cannot be opened (some systems do not allow viewing the details of certain apps), tell the user where to find it
            go = {
                try {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", service.packageName, null))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                } catch (_: RuntimeException) {
                    vh.toast = tr(R.string.voice_service_settings_failed, service.label)
                }
            }
        }
        VoiceSheet.Permission, VoiceSheet.MicBlocked -> {
            val blocked = sheet == VoiceSheet.MicBlocked
            title = stringResource(if (blocked) R.string.voice_mic_blocked_title else R.string.voice_permission_title)
            body = stringResource(if (blocked) R.string.voice_mic_blocked_body else R.string.voice_permission_body)
            action = stringResource(R.string.voice_permission_open)
            go = {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
    }
    ModalBottomSheet(
        onDismissRequest = { vh.sheet = null },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surface,
        shape = MikaShapes.SheetTop,
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 20.dp, end = 20.dp, bottom = 18.dp).testTag("voice-sheet")) {
            Text(title, style = MikaType.Title, color = c.ink)
            Text(body, Modifier.padding(top = 8.dp), style = SheetBody, color = c.ink2)
            Row(Modifier.fillMaxWidth().padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MikaButton(stringResource(R.string.ok_got_it), { vh.sheet = null }, Modifier.weight(1f), kind = ButtonKind.Tonal, size = ButtonSize.Medium)
                MikaButton(action, { vh.sheet = null; go() }, Modifier.weight(1f), size = ButtonSize.Medium)
            }
            if (packsHere && !packFirst) {
                MikaButton(
                    stringResource(R.string.voice_go_voice_packs),
                    { vh.sheet = null; onOpenVoicePacks() },
                    Modifier.fillMaxWidth().padding(top = 10.dp).testTag("voice-sheet-voice-packs"),
                    kind = ButtonKind.Tonal,
                    size = ButtonSize.Medium,
                )
            }
        }
    }
}

private val BarLabel = MikaType.Value.copy(fontWeight = FontWeight.Medium)
private val HintText = MikaType.Label
private val HeadText = MikaType.Hint
private val ChipText = MikaType.Micro
private val TimeText = MikaType.Hint.copy(fontFeatureSettings = "tnum")
private val ListenText = MikaType.Title
private val FootText = MikaType.Hint
private val ToastText = MikaType.Caption
private val SheetBody = MikaType.Body
