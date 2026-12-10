// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.assistant

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.WindowCompat
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.assistant.ui.AssistantPanel
import com.wangzan101.mika.cap.phone.a11y.OverlayOwners
import com.wangzan101.mika.cap.phone.a11y.applyShareChoice
import com.wangzan101.mika.capsule.CapsuleTalk
import com.wangzan101.mika.capsule.CapsuleVoice
import com.wangzan101.mika.capsule.handIn
import com.wangzan101.mika.chat.ui.screenThumbnail
import com.wangzan101.mika.core.screen.user.CapturedScreen
import com.wangzan101.mika.i18n.AppLanguage
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.voice.HoldToTalk
import com.wangzan101.mika.voice.SpeechFailure
import com.wangzan101.mika.voice.ui.VoiceCopy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the panel looks like right now (Compose state, changed only on the main thread). */
internal class AssistantUi {
    /** This screen, captured and processed; null when not captured (foreground is Mika, app not recognized). */
    class Screen(val shot: CapturedScreen, val thumb: ImageBitmap?)

    var draft by mutableStateOf("")
    /** Still waiting for the system to hand over the UI structure and screenshot, or still processing them. */
    var collecting by mutableStateOf(false)
    var screen by mutableStateOf<Screen?>(null)
    /** The user tapped "Don't send" for this screen. */
    var attach by mutableStateOf(true)
    /** This screen's app is on the blocklist: package name and name, waiting for the user to allow it on the panel. */
    var shareBlocked by mutableStateOf<Pair<String, String>?>(null)
    /** A one-line hint on the panel (didn't catch that, voice unavailable...); with [noteOpensMika], tapping it opens Mika. */
    var note by mutableStateOf<String?>(null)
    var noteOpensMika by mutableStateOf(false)

    fun reset(collecting: Boolean) {
        draft = ""
        this.collecting = collecting
        screen = null
        attach = true
        shareBlocked = null
        note = null
        noteOpensMika = false
    }
}

/**
 * One call-up when Mika is the default digital assistant and the user long-presses the power / home button or swipes up from a bottom corner: draws a small panel in the window the system gives the assistant
 * (no "Display over other apps" needed, no reliance on the floating capsule), turns the foreground UI structure and screenshot the system hands over into "this screen" ([AssistScreen]),
 * and sends what the user says (hold to talk, or tap to dictate, the same [CapsuleTalk] as the capsule) or types to Mika: the same path as sending the screen by double-tapping the capsule ([handIn]).
 * After sending, the panel closes; the answer shows in the capsule card and the conversation.
 */
class AssistantSession(context: Context) : VoiceInteractionSession(context) {
    private val app get() = context.applicationContext as MikaApp
    private val owners = OverlayOwners()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val ui = AssistantUi()
    internal val talk by lazy { CapsuleTalk(context, { app.voice }, scope, ::spoken) }
    /** This time dictation started with a tap (the text goes into the input field when done); hold-to-talk sends directly on release. */
    private var tapMode = false

    /** What the system handed over for this call-up; [round] increments with each call-up, and late results from the previous one don't count. */
    private var round = 0
    private val states = ArrayList<AssistState>()
    private var expected = -1
    private var screenshot: Bitmap? = null
    private var screenshotArrived = false
    private var wantsAssist = false
    private var wantsScreenshot = false
    private var waiting: Job? = null
    private var building: Deferred<Unit>? = null

    override fun onCreate() {
        super.onCreate()
        owners.start()
        // The content itself makes room for the system bars and the keyboard (see the panel's imePadding)
        window?.window?.let {
            WindowCompat.setDecorFitsSystemWindows(it, false)
            it.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    override fun onCreateContentView(): View = ComposeView(AppLanguage.wrap(context)).apply {
        setViewTreeLifecycleOwner(owners)
        setViewTreeSavedStateRegistryOwner(owners)
        setViewTreeViewModelStoreOwner(owners)
        setContent {
            MikaTheme {
                AssistantPanel(
                    ui, talk,
                    onSend = { send(null) },
                    onDismiss = ::hide,
                    onMicTap = ::micTap,
                    onHoldStart = { begin(byTouch = true) },
                    onHoldEnd = { talk.finish(CapsuleVoice.Drop.Send) },
                    onShareChoice = ::allowShare,
                    onOpenMika = ::openMika,
                )
            }
        }
    }

    override fun onPrepareShow(args: Bundle?, showFlags: Int) {
        super.onPrepareShow(args, showFlags)
        round++
        states.clear()
        expected = -1
        screenshot = null
        screenshotArrived = false
        building = null
        wantsAssist = showFlags and SHOW_WITH_ASSIST != 0
        wantsScreenshot = showFlags and SHOW_WITH_SCREENSHOT != 0
        ui.reset(collecting = wantsAssist || wantsScreenshot)
        waiting?.cancel()
        // Don't wait forever even when the system doesn't hand everything over (the user turned off "Use text from screen" in the system, etc.)
        if (ui.collecting) waiting = scope.launch {
            delay(WAIT_MS)
            build()
        }
    }

    override fun onHandleAssist(state: AssistState) {
        states += state
        expected = state.count
        collected()
    }

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        this.screenshot = screenshot
        screenshotArrived = true
        collected()
    }

    private fun collected() {
        val assistDone = !wantsAssist || (expected >= 0 && states.size >= expected)
        val shotDone = !wantsScreenshot || screenshotArrived
        if (assistDone && shotDone) build()
    }

    /** Turns what was handed over into this screen (in the background) and puts it in the panel when ready. Processed only once. */
    private fun build() {
        if (building != null || !ui.collecting) return
        waiting?.cancel()
        val r = round
        val st = states.toList()
        val bmp = screenshot
        building = scope.async {
            val shot = runCatching { AssistScreen.build(context, st, bmp) }
                .onFailure { Log.w(TAG, "could not read the screen", it) }.getOrNull()
            if (r != round) return@async
            ui.collecting = false
            shot ?: return@async
            val thumb = withContext(Dispatchers.Default) { shot.jpeg?.let(::screenThumbnail) }
            ui.screen = AssistantUi.Screen(shot, thumb)
            val access = app.appAccess.current()
            shot.sourcePackages.firstOrNull { !access.canShare(it) }?.let { pkg ->
                ui.shareBlocked = pkg to (shot.screen.appLabel ?: pkg)
            }
        }
    }

    /** "Allow screen sharing only" and "Remove from blocked" on the panel: the same choices as the question shown during a capsule screenshot. */
    private fun allowShare(choice: Int) {
        val (pkg, _) = ui.shareBlocked ?: return
        if (runCatching { applyShareChoice(choice, pkg, app.appAccess) }.getOrDefault(false)) ui.shareBlocked = null
    }

    /**
     * Send: waits until this screen is processed (while still waiting for the system, uses what has already arrived), and attaches it only if allowed; nothing is sent with neither text nor screen.
     * When Mika is paused or a teaching session is in progress, the panel stays (the hint comes from [handIn]).
     */
    private fun send(spoken: String?) {
        val words = (spoken ?: ui.draft).trim()
        scope.launch {
            if (ui.collecting) build()
            building?.await()
            val shot = ui.screen?.shot?.takeIf { ui.attach && ui.shareBlocked == null }
            if (words.isEmpty() && shot == null) return@launch
            val label = words.ifEmpty { tr(R.string.assistant_this_screen) }
            val ok = app.capsule.handIn(shot, words) { kind ->
                Toast.makeText(context, CapsuleVoice.sent(kind, label), Toast.LENGTH_SHORT).show()
            }
            if (ok) {
                ui.draft = ""
                hide()
            }
        }
    }

    private fun micTap() {
        if (talk.active && !talk.released) {
            talk.finish(CapsuleVoice.Drop.Edit)
            return
        }
        begin(byTouch = false)
        tapMode = true
    }

    private fun begin(byTouch: Boolean) {
        tapMode = false
        ui.note = null
        when (talk.begin("", byTouch)) {
            CapsuleTalk.Begin.Started -> Unit
            CapsuleTalk.Begin.NoPermission -> note(tr(R.string.capsule_voice_need_mic), opensMika = true)
            is CapsuleTalk.Begin.Unavailable -> note(tr(R.string.capsule_voice_not_ready), opensMika = true)
        }
    }

    /** Done speaking: text dictated by a tap goes into the input field, hold-to-talk sends directly; when nothing was caught or on error, the panel says so (same wording as the capsule). */
    private fun spoken(drop: CapsuleVoice.Drop, state: HoldToTalk.State) {
        val tapped = tapMode
        tapMode = false
        when (state) {
            is HoldToTalk.State.Done -> {
                val text = HoldToTalk.join(ui.draft.trim(), state.text)
                if (tapped || drop == CapsuleVoice.Drop.Edit) ui.draft = text else send(text)
            }
            is HoldToTalk.State.Problem -> when (val why = state.why) {
                null -> note(VoiceCopy.NO_MATCH, opensMika = false)
                SpeechFailure.NoPermission -> note(tr(R.string.capsule_voice_need_mic), opensMika = true)
                is SpeechFailure.ServiceNoPermission -> note(tr(R.string.capsule_voice_service_need_mic), opensMika = true)
                is SpeechFailure.Unavailable -> note(tr(R.string.capsule_voice_not_ready), opensMika = true)
                else -> note(VoiceCopy.failure(why), opensMika = false)
            }
            else -> Unit
        }
    }

    private fun note(text: String, opensMika: Boolean) {
        ui.note = text
        ui.noteOpensMika = opensMika
    }

    /** Opens Mika (record audio permission and voice settings are handled there) and closes the panel. */
    private fun openMika() {
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        hide()
    }

    override fun onHide() {
        talk.abort()
        waiting?.cancel()
        super.onHide()
    }

    override fun onDestroy() {
        talk.abort()
        scope.cancel()
        owners.destroy()
        super.onDestroy()
    }

    private companion object {
        const val TAG = "MikaAssistant"
        /** Longest wait for the system to hand over the UI structure and screenshot. */
        const val WAIT_MS = 2_500L
    }
}
