// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.capsule

import android.animation.ValueAnimator
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.util.TypedValue
import android.view.Gravity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntSize
import androidx.compose.runtime.snapshotFlow
import android.graphics.Rect
import com.wangzan101.mika.record.RunStore
import com.wangzan101.mika.cap.web.KeptPage
import com.wangzan101.mika.core.cap.web.KeptPageClose
import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.chat.CurrentChat
import kotlinx.coroutines.withContext
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.cap.phone.a11y.OverlayDrag
import com.wangzan101.mika.cap.phone.a11y.OverlayHold
import com.wangzan101.mika.cap.phone.a11y.OverlayPlacement
import com.wangzan101.mika.cap.phone.a11y.OverlayWindow
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.task.DeviceStateWatcher
import com.wangzan101.mika.task.TaskCenterState
import com.wangzan101.mika.task.TaskRun
import com.wangzan101.mika.task.TaskService
import com.wangzan101.mika.task.TaskService.Companion.isActive
import com.wangzan101.mika.takeover.TakeoverQueue
import com.wangzan101.mika.chat.ui.FollowUpMode
import com.wangzan101.mika.chat.ui.ChatViewModel
import com.wangzan101.mika.chat.ui.Exchange
import com.wangzan101.mika.chat.ui.ExchangeStatus
import com.wangzan101.mika.ui.ToolLabels
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/**
 * Wiring of the floating capsule: hands each task's state ([TaskCenterState.runs] and each [TaskRun]'s state, takeover stage, activity), the setting,
 * whether the Mika UI is in the foreground ([AppForeground]), whether the screen is on ([DeviceStateWatcher]) and whether the accessibility service is present to [CapsuleModel],
 * and from its result adds, moves or removes the overlay windows via [com.wangzan101.mika.cap.phone.a11y.OverlayHost].
 * Tapping the ball or the capsule immediately opens an arc of shortcuts along the edge it is docked to (see [openArc], [ArcOverlay]: one overlay window covering only the arc; tapping the capsule again, anywhere in the arc other than a button, or outside closes it,
 * and the ball steps aside while the arc is open); when something is urgent or an app has been handed to you, the card still opens directly as before ([CapsuleLauncher.opensArc]), and an open arc closes when something becomes urgent.
 * The status shortcut in the arc expands the card ([CapsuleCards] decides the content, one item only); tapping outside the card, the collapse button or back shrinks it back to the ball (what was seen is not expanded again, the model remembers); buttons on the card and capsule all map to existing task service actions.
 * The ball and the card each live in their own window at their own position (see [window]): on expand the ball's window is explicitly hidden, and the card scales and fades in within its own window from the ball's direction,
 * shrinking back on collapse, after which the ball pops out at the edge again ([OverlayMotion]: only the layer moves, the window is not moved, and the window size is not changed per frame).
 * With a screen reader, the "Send screen" action on the capsule ([previewScreen]) captures the user's current screen into that card's composer preview,
 * without sending it directly; only after the user has seen the preview and pressed send does it take the same path as sending a message in the card. The screenshot button left of the card's composer also attaches above the composer, so a message can be added before sending.
 * While capturing, the overlay hides first and comes back afterwards, and the ball flashes once.
 * The overlay can accept the keyboard only when the composer at the bottom of the card is opened, and gives it back immediately on send, collapse, tap outside or back; when the IME comes up the capsule and card move above it.
 * Long-press the ball or the capsule to talk (see [CapsuleTalk], [CapsuleVoicePanel]): while holding, the whole screen dims and a panel with two drop targets, "Cancel" and "Edit", floats beside the capsule;
 * releasing sends directly to the card [expand] would open (same target lookup as Send screen), dragging to "Edit" opens the card with the text in the composer, dragging to "Cancel" discards it;
 * on send, not heard clearly, or unavailable, a line flashes on the capsule ([note]). The panel is in another window below the ball's window and does not take touches.
 * Frames of that item are collected only while the card is expanded (at most [PREVIEW_FPS] per second, not pushed when unchanged). Normally it is an icon (the ball), expanding into the capsule when there is something to say (decided by the model);
 * it can be dragged and snaps to the nearest left or right edge on release; the docked position is stored in [FeatureFlags] as edge and height ratio, and re-placed by ratio after rotation.
 * With auto-hide at the edge on ([CapsuleEdge]) it shrinks to a half circle at the edge: the window is **always the size of the ball**, it is just moved off screen as a whole, leaving only [SLIVER_DP] visible,
 * and state changes only move the window without resizing it (so the system runs no window resize transition). Collapsing plays the tuck animation first ([CapsuleOverlays]); tapping the half circle
 * expands as usual, and only **dragging out of the half circle** jumps to place and follows the finger from the first frame.
 * The card is centered horizontally (the conversation card has a fixed height, the task card is as tall as its content, at most the same height) and is dragged up and down by its title bar; the ratio of its top edge is stored separately, and the top edge stays put when the card changes;
 * the conversation card's back-and-forth is read from [ConversationStore] (the same data as the chat screen),
 * and the apps that were operated are read from that turn's run record ([RunStore]).
 * When the overlay cannot be drawn (the service just disconnected, the system refuses), it is not retried on this service instance, the capsule does not appear, and notifications work as before. Everything runs on the main thread.
 */
class CapsuleController(
    internal val context: Context,
    internal val tasks: TaskCenterState,
    internal val foreground: AppForeground,
    /** Takeover queue shared by several tasks: the order shown on the card and the bar is read from here. */
    internal val takeoverQueue: TakeoverQueue,
) {
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val model = CapsuleModel(::reasonLabel)
    internal val flags = FeatureFlags.get(context)
    /** The page kept running in the background after a task ended (with no task the capsule talks about it, and the card can show its frame and close it). */
    internal val keeper get() = (context.applicationContext as MikaApp).pageKeeper
    internal val toolLabels by lazy { ToolLabels() }
    internal val appLabels = HashMap<String, String>()
    /** Current state of each task's question and answer, pushed the same way as in the chat screen (steps, what you need to do, result). */
    internal val exchanges = HashMap<String, Exchange>()

    internal var view by mutableStateOf<CapsuleView.Shown?>(null)
    internal var card by mutableStateOf<CardView?>(null)
    /** The in-process follow-up queue; the card shows the items explicitly queued for its own conversation. */
    internal var followUps by mutableStateOf<List<com.wangzan101.mika.task.QueuedFollowUp>>(emptyList())
    internal var preview by mutableStateOf<Bitmap?>(null)
    internal var zoomed by mutableStateOf(false)
    internal var dock by mutableStateOf(flags.capsuleDock())
    internal var edgeHidden by mutableStateOf(false)
    internal var inputUi by mutableStateOf(CardInputUi())
    /** Incremented when a screen is captured: the ball flashes once. */
    internal var flash by mutableIntStateOf(0)
    /** The arc after tapping the capsule (see [openArc]): whether it is open, its current buttons (top to bottom), and their positions in the arc window. */
    internal var arcOpen by mutableStateOf(false)
    internal var arcItems by mutableStateOf<List<ArcItem>>(emptyList())
    internal var arcFrame by mutableStateOf<ArcFrame?>(null)
    /** The arc is closing: the buttons shrink back into the capsule, the capsule is already back, and the arc window is hidden only when the animation is done ([arcClosed]); taps on arc buttons meanwhile do not count. */
    internal var arcClosing by mutableStateOf(false)
    /** Size of the capsule's window before the arc opened: the arc window also covers this area (see [ArcFrame.cover]). */
    internal var arcFoot: IntSize? = null
    /** An arc shortcut leading to the card was tapped and the card is not out yet (see [launchCard]): the capsule stays out of the way and taps on it do not count. [launchJob] is what that tap is still waiting for (disk read). */
    internal var launching by mutableStateOf(false)
    internal var launchJob: Job? = null

    /** Taking a screenshot (overlay hidden): taps and further captures meanwhile do not count. */
    internal var capturing = false
    /** Region selection in progress: closed together with [hide] when the capsule collapses or is removed (see [RegionSession]). */
    internal val regionSession = com.wangzan101.mika.capsule.region.RegionSession()
    /** The conversation a message was sent to from the card: on expand, follow its task so the answer is visible. */
    internal var follow: String? = null
    /** The most recent conversation the idle card continues (read once when the idle icon is tapped). */
    internal var idle: CardView.Chat? = null
    /**
     * Chat card specified by an arc shortcut (see [launchTarget]: a new chat when a task is in progress): while expanded the card is this one, not picked via [CapsuleCards.of].
     * Cleared on collapse ([resetCard]), when talking starts in it (after [startIn] the card follows [follow] to see the answer), or when the capsule turns urgent.
     */
    internal var pinned: CardView.Chat? = null
    /** The card currently shows the small list of saved tasks ("Saved tasks" tapped in the arc, see [SavedCard]); replaces the card content like [quitConfirm]. */
    /** Mini apps pinned in the four slots (ID → name), read in the background ([refreshMiniApps]); null until read, the slot stays and falls back to "Mini app". */
    internal var miniAppNames: Map<String, String>? = null
    internal var savedList by mutableStateOf(false)
    /** The card is currently filling in the blanks of a saved task (see [FillCard]), sent into [pinned] when filled; replaces the card content like [savedList] and is cleared with it. */
    internal var savedFill by mutableStateOf<SavedFill?>(null)
    /** The power button in the card's title bar was tapped: the card shows the "Quit Mika completely" confirmation instead of quitting right away. */
    internal var quitConfirm by mutableStateOf(false)

    /** Hold to talk; [talkIdle] is the most recent conversation read when talking starts on the idle icon (the speech is sent to it when done). */
    internal val talk = CapsuleTalk(context, { (context.applicationContext as MikaApp).voice }, scope, ::spoken)
    internal var talkIdle: Deferred<CardView.Chat>? = null
    /** Where this stretch of speech started from the arc's "Talk" goes when done (see [beginTalk]); null for hold-to-talk and the screen reader's "Talk", which pick by card as before. */
    internal var talkInto by mutableStateOf<CardView.Chat?>(null)
    /** A line flashed briefly on the capsule (sent, not heard clearly, unavailable); disappears by itself when its time is up. */
    internal var note by mutableStateOf<CapsuleNote?>(null)
    internal var noteJob: Job? = null
    internal var noteCount = 0

    /**
     * Back-and-forth of the conversation card: all recorded turns of conversation [threadOf] ([past], read in the background from [ConversationStore], the same data as the chat screen; null until read),
     * the last [shownTurns] turns are laid out, followed by tasks not yet recorded; [thread] is what the UI gets right now. [threadMark] is which tasks this conversation had at the last read and whether they had finished;
     * when it changes (a task finished or was removed, which is when that turn gets recorded in the conversation) it is read again. [placesOf] keeps, by run record ID, the apps and sites that turn operated.
     */
    internal var thread by mutableStateOf<ChatThread?>(null)
    internal var threadOf: String? = null
    internal var past: List<PastTurn>? = null
    /** The title generated for this conversation (when absent, the card uses the first message). */
    internal var pastTitle: String? = null
    internal var shownTurns = CapsuleThreads.PAGE
    internal var threadMark: Any? = null
    internal var threadJob: Job? = null
    internal val placesOf = HashMap<String, List<String>>()
    internal val runStore by lazy { RunStore(context) }

    /** Maximum visible height of the card (pixels, set by the screen and IME); 0 means not placed yet. [cardFraction] is the ratio of the card's top edge, stored in [FeatureFlags]. */
    internal var cardHeight by mutableIntStateOf(0)
    internal var cardFraction = flags.capsuleCardFraction()
    /** Position of the card's title bar in the window: the card can be dragged only by holding it. */
    internal var cardHandle: Rect? = null
    /** Top edge of the IME on the user's screen; null when not shown. Both the capsule and the card stay clear of it. */
    internal var imeTop: Int? = null
    /**
     * Top edge used to place the card while the IME is up this time: follow immediately when the keyboard gets taller; when it gets shorter, ignore one-row heights such as the candidate row or toolbar
     * (see [CapsuleDocking.tallestImeTop]). While typing pinyin in a Chinese IME it gains and loses a row, and the card does not keep growing, shrinking and moving up and down with it.
     * Cleared when the IME closes, and recorded again the next time it comes up.
     */
    internal var cardImeTop: Int? = null
    internal var imeJob: Job? = null

    /** Current alpha of the capsule (fades after a few seconds untouched); [lastActive] is when it was last touched or its state changed. */
    internal var alpha by mutableStateOf(1f)
    internal var lastActive = 0L
    internal var look: CapsuleLook? = null
    internal var lastLook: CapsuleLook? = null
    internal var fadeJob: Job? = null

    /** The card is expanded; [closing] means it is shrinking back toward the capsule (it is really collapsed only after the animation). */
    internal var expanded = false
    internal var closing by mutableStateOf(false)
    /** The card has really started to come out: only now does the ball step aside (while the card lays out and before it appears the ball stays in place, so the spot is not empty); the ball comes back as soon as the card starts shrinking back. */
    internal var cardOut by mutableStateOf(false)
    /** Center of the ball before expanding (screen y) and the top of the card window: the card grows out of and shrinks back toward the ball's direction. */
    internal var anchorY = 0
    internal var cardTop by mutableIntStateOf(0)
    internal var previewKey: String? = null
    internal var previewJob: Job? = null

    /** Height ratio of the "Your turn" bar (kept only for this run). */
    internal var barFraction = 0f
    internal var dragging = false
    /** This time it was dragged out of the half circle at the edge: the ball jumps to place (see [CapsuleOverlay]) without the expand animation, following the finger from the first frame. */
    internal var revealInstant by mutableStateOf(false)
    /** The tuck animation is playing: the ball is shrinking and fading toward the edge, and becomes the half circle at the edge only when done ([finishTuck]). */
    internal var tucking by mutableStateOf(false)
    /** The tuck animation is done and the window has moved off screen; wait for the next frame before switching to the half circle (nothing is on screen in this frame, so no flicker). */
    internal var tuckPending by mutableStateOf(false)
    internal var tuckJob: Job? = null
    internal var dragStartX = 0
    internal var dragStartY = 0
    internal var placedY = 0
    /** Top edge of the card window. */
    internal var cardY = 0
    internal var snap: ValueAnimator? = null

    /**
     * Two overlay windows, each staying at its own position, neither moved on expand or collapse: [window] holds the ball, the capsule and the bar, docked at the edge; [cardWindow] holds the card,
     * centered horizontally (explicitly set invisible when collapsed, then emptied, so it does not block the app below). If one window moved back and forth between the ball's and the card's positions, the system would animate the move as a slide
     * (stock Android window move animation), looking like the ball sliding from the middle back to the edge and the card sliding from the edge to the middle.
     */
    internal var window: OverlayWindow? = null
    internal var cardWindow: OverlayWindow? = null
    /** The arc window, above the card window; normally explicitly set invisible and empty, so it does not block the app below. */
    internal var arcWindow: OverlayWindow? = null
    /** Panel for hold-to-talk, below the ball's window (the dimming does not cover the capsule); normally empty with no size. If it cannot be added, hold-to-talk is unavailable. */
    internal var panelWindow: OverlayWindow? = null
    /** Which service instance the windows were added to; when the service changes, the old windows were already removed with the old instance. */
    internal var windowOn: ScreenAccessibility? = null
    /** Adding windows failed on this service instance: do not try again, wait for the service to reconnect. */
    internal var failedOn: ScreenAccessibility? = null
    internal var tick: Job? = null
    internal val ticks = MutableStateFlow(0)
    internal var last: Snapshot? = null

    internal val _showing = MutableStateFlow(false)
    /** The capsule is really shown on a lit screen right now; the task service uses this to post "Needs you" notifications more quietly. */
    val showing: StateFlow<Boolean> = _showing.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    fun start() {
        val screen = DeviceStateWatcher(context) { -1 }
        // The user tapped "Quit Mika completely": treated as the setting being off until the user opens Mika again (shown again after [resume] clears the flag)
        val mode = combine(flags.capsuleModeChanges(), flags.quitChanges()) { m, quit -> if (quit) CapsuleMode.Off else m }
        val fullscreen = combine(flags.capsuleHideFullscreenChanges(), ScreenAccessibility.instance, mode) { enabled, service, m ->
            service.takeIf { enabled && m != CapsuleMode.Off }
        }.flatMapLatest { service -> service?.overlays()?.fullscreenChanges() ?: flowOf(false) }
        scope.launch {
            combine(
                combine(
                    runs(),
                    combine(
                        mode,
                        flags.capsuleIdleOpacityChanges(),
                        flags.capsuleHideAtEdgeChanges(),
                        flags.capsuleCardScaleChanges(),
                    ) { m, opacity, hideAtEdge, cardScale -> RenderSettings(m, opacity, hideAtEdge, cardScale) },
                    foreground.visible, screen.locked, ScreenAccessibility.instance,
                ) { r, settings, f, l, a ->
                    Snapshot(r, settings.mode, f, l, a,
                        opacity = settings.opacity, hideAtEdge = settings.hideAtEdge, cardScale = settings.cardScale)
                }.combine(fullscreen) { s, full -> s.copy(fullscreen = full) },
                ticks,
                keeper.page,
                // Number of unread items Proactive judged worth a reminder (only the count)
                com.wangzan101.mika.proactive.NoticeHintList.unseenCount(context),
            ) { s, _, kept, notices -> s.copy(kept = kept, notices = notices) }
                // Which conversation the user has open in Mika: having the conversation of a finished item open counts as having seen the result
                .combine(ConversationStore.shared(context).current) { s, current -> s.copy(viewing = (current as? CurrentChat.Open)?.id) }
                .collect(::render)
        }
        // The "Hold capsule to talk" setting changed: long press follows the new value right away (see [applyDrag])
        scope.launch { flags.capsuleHoldToTalkChanges().collect { applyDrag() } }
        // The four fixed slots were changed or reordered in settings: if the arc is open, rebuild it with the new slots (leave it alone while closing so it can finish shrinking)
        scope.launch { flags.capsuleSlotsChanges().collect { refreshMiniApps(); if (arcOpen && !arcClosing) layoutArc() } }
        // A mini app saved a new version (possibly renamed) or was rolled back: the pinned slot updates its name
        scope.launch { com.wangzan101.mika.miniapp.MiniApps.get(context).changes.collect { refreshMiniApps() } }
        // The talk panel covers the whole screen when it comes out (dimming what is behind) and is explicitly removed when it closes (see [syncPanelWindow])
        scope.launch { snapshotFlow { talk.active to talkCancellable() }.collect { syncPanelWindow() } }
        // Queue strip: the card shows how many items remain for its own conversation
        scope.launch { (context.applicationContext as MikaApp).followUpQueue.changes.collect { followUps = it } }
        // When the wrap-up note after a stop is written (or fails to be), that turn has been changed in the conversation: read the recorded turns again
        scope.launch { tasks.summarizing.collect { threadOf?.let(::loadPast) } }
        // Conversation deleted: see [forget]
        scope.launch { ConversationStore.shared(context).deletions.collect(::forget) }
        // The title of the card's conversation changed (the user renamed it in the sidebar, or a title was generated in the background): "Continue "..."" at the top of the card updates
        scope.launch {
            val store = ConversationStore.shared(context)
            store.changes.collect { id ->
                if (id != threadOf) return@collect
                val title = withContext(Dispatchers.IO) { store.title(id) }
                if (id == threadOf && title != pastTitle) {
                    pastTitle = title
                    rebuildThread()
                }
            }
        }
        // Rotation: re-place by the recorded edge and ratio; the system may report the new size a little late, so place again after a short while
        context.registerComponentCallbacks(object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) {
                // The arc was laid out for the position before rotation: close it directly (no animation), and the next tap opens it at the new position
                closeArc(instant = true)
                // The screen size changed, so the IME position recorded last time no longer counts; record again on the IME window's next change
                cardImeTop = null
                place()
                scope.launch {
                    delay(ROTATE_SETTLE_MS)
                    place()
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = Unit
        })
    }

    /** The user tapped "Quit Mika completely": remove the overlay immediately. The process may be started again by the accessibility service; it then draws nothing because of the quit flag (see [start]). */
    fun stopNow() {
        quitConfirm = false
        hide(clearLastLook = true)
    }

    /** The user opened Mika again: the quit flag has been cleared, redraw from the current state (used when the process was not killed and comes back to the foreground). */
    fun resume() {
        quitConfirm = false
        refresh()
    }

    internal data class RenderSettings(
        val mode: CapsuleMode,
        val opacity: CapsuleIdleOpacity,
        val hideAtEdge: Boolean,
        val cardScale: CapsuleCardScale,
    )

    internal data class Snapshot(
        val runs: List<CapsuleRun>, val mode: CapsuleMode, val mikaInForeground: Boolean, val locked: Boolean,
        val service: ScreenAccessibility?,
        /** The page kept running in the background after a task ended. */
        val kept: KeptPage? = null,
        val opacity: CapsuleIdleOpacity = CapsuleIdleOpacity.DEFAULT,
        val notices: Int = 0,
        /** Scale level of the expanded card; changes take effect immediately (see [CardOverlay]). */
        val cardScale: CapsuleCardScale = CapsuleCardScale.DEFAULT,
        val hideAtEdge: Boolean = false,
        val fullscreen: Boolean = false,
        /** The conversation the user has open in Mika right now (see [CapsuleInputs.viewing]). */
        val viewing: String? = null,
    )

    /**
     * Current state of each task. A task is removed from [TaskCenterState.runs] after it finishes; at removal its state is already final,
     * and it is still carried along (until the task list changes again) so the model can record "Done" and hold it for a while; listing it after that hold does not count for the model.
     * One removed before reaching a final state (the service was destroyed) simply does not count.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun runs(): Flow<List<CapsuleRun>> {
        var previous = emptyList<TaskRun>()
        return tasks.runs.flatMapLatest { current ->
            val gone = previous.filter { r -> current.none { it === r } && !r.state.value.isActive() }
            previous = current
            val all = current + gone
            exchanges.keys.retainAll(all.map { it.key }.toSet())
            if (all.isEmpty()) flowOf(emptyList())
            else combine(all.map { r ->
                // Currently operating a screen: has its own virtual display, or is using the built-in browser (the card uses this to choose a task card or a conversation card).
                // The card shows the human-readable line ([TaskRun.shownGoal]): the goal of data sources and condition checks is written for the model
                combine(r.state, r.takeoverStage, r.activities, r.displayId, r.webOpen) { s, st, acts, display, web ->
                    CapsuleRun(
                        r.key, r.conversationId, s, st, r.shownGoal, exchange(r, s, acts),
                        runId = r.runId.value, onScreen = display >= 0 || web,
                    )
                }.combine(r.steers) { c, steers -> c.copy(steers = steers) }
            }) { it.toList() }.combine(takeoverQueue.changes) { list, _ ->
                // Order in the takeover queue: read again when the queue changes (the item ahead was handed back), and the next one becomes "Needs you" immediately
                list.map { c ->
                    val owner = all.firstOrNull { it.key == c.key }?.takeover ?: return@map c
                    val ahead = takeoverQueue.ahead(owner)
                    if (ahead < 0) c else c.copy(queueAhead = ahead, queueBehind = takeoverQueue.behind(owner))
                }
            }
        }
    }

    internal fun exchange(r: TaskRun, s: TaskState, acts: List<RunEvent.Activity>): Exchange {
        val before = exchanges[r.key] ?: Exchange(r.shownGoal, emptyList(), ExchangeStatus.Working, live = true)
        return ChatViewModel.reduce(before.copy(activities = acts), s, ::appLabel, toolLabels::label).also { exchanges[r.key] = it }
    }

    /** Collapse the card once a demonstration starts, so it does not cover what the user wants to point at. */
    fun yieldToTeaching() {
        if (expanded) collapse()
    }

    /** Drag the card up and down by its title bar (horizontal centering stays); on release record the top edge ratio, used to place it on the next expand, card change and after rotation. */
    internal val cardDrag = object : OverlayDrag {
        override fun start() {
            dragging = true
            dragStartY = cardY
        }

        override fun move(dx: Float, dy: Float) {
            val w = cardWindow ?: return
            val a = cardArea() ?: return
            if (!dragging) return
            val base = area(ime = false) ?: a
            w.place(OverlayPlacement(Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, CardDocking.dragY(dragStartY, dy, base, a, cardFull(base), w.height)))
        }

        override fun end(dx: Float, dy: Float) {
            val w = cardWindow
            val a = cardArea()
            val was = dragging
            dragging = false
            if (!was || w == null || a == null) return
            val base = area(ime = false) ?: a
            val full = cardFull(base)
            cardFraction = CardDocking.release(CardDocking.dragY(dragStartY, dy, base, a, full, w.height), base, full)
            flags.setCapsuleCardFraction(cardFraction)
            place()
        }
    }

    /** Drag the capsule (any direction) or the "Your turn" bar (up and down only); for the card see [cardDrag]. */
    internal val drag = object : OverlayDrag {
        override fun start() {
            val w = window ?: return
            val a = area() ?: return
            snap?.cancel()
            val wasHidden = edgeHidden || tuckPending
            // Grabbed right after tucking, one frame before switching to the half circle: treat it as already hidden
            tuckPending = false
            // Set dragging first: the wake() right after calls fade, which sees the drag and does not place, so the window does not jump back to its docked position first.
            // Dragging out of the half circle jumps to place (dragging must follow the finger); tapping open and auto-hide still play their animations as usual
            dragging = true
            revealInstant = wasHidden
            wake()
            // The window is always the size of the draggable ball (also when hidden, see [CapsuleEdge.tuckedOffset]):
            // dragging out only moves it without resizing the window, so the system runs no resize transition and it follows the finger from the first frame
            dragStartX = if (wasHidden) CapsuleDocking.tuckedX(dock.side, a, w.width)
                else CapsuleDocking.dockedX(dock.side, a, w.width)
            dragStartY = placedY
        }

        override fun move(dx: Float, dy: Float) {
            val w = window ?: return
            val a = area() ?: return
            if (!dragging) return
            val y = CapsuleDocking.fitY(dragStartY + dy.toInt(), a, w.height)
            if (isBar()) w.place(OverlayPlacement(Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, y))
            else w.place(OverlayPlacement(Gravity.TOP or Gravity.LEFT, CapsuleDocking.dragX(dragStartX + dx.toInt(), a, w.width), y))
        }

        override fun end(dx: Float, dy: Float) {
            val w = window
            val a = area()
            if (!dragging || w == null || a == null) {
                dragging = false
                revealInstant = false
                return
            }
            dragging = false
            revealInstant = false
            val y = CapsuleDocking.fitY(dragStartY + dy.toInt(), a, w.height)
            if (isBar()) {
                barFraction = CapsuleDocking.fraction(y, a, dp(BAR_DP))
                place()
                return
            }
            val x = CapsuleDocking.dragX(dragStartX + dx.toInt(), a, w.width)
            val base = area(ime = false) ?: a
            dock = CapsuleDocking.release(x, y, w.width, w.height, a, base)
            flags.setCapsuleDock(dock)
            wake()
            snapTo(x, y, CapsuleDocking.dockedX(dock.side, a, w.width))
        }
    }

    /** Long press handed over from the ball's window: start talking, finger movement picks the drop target, release finishes according to the drop target. */
    internal val talkHold = object : OverlayHold {
        override fun start(rawX: Float, rawY: Float) = beginTalk(byTouch = true)

        override fun move(rawX: Float, rawY: Float) {
            if (talk.byTouch) talk.move(rawX, rawY, dp(TARGET_SLOP_DP))
        }

        override fun end(rawX: Float, rawY: Float) {
            if (!talk.byTouch) return
            talk.finish(CapsuleVoice.drop(rawX, rawY, talk.cancelAt, talk.editAt, dp(TARGET_SLOP_DP)))
        }

        override fun cancel() {
            if (talk.byTouch) talk.abort()
        }
    }

    /** Long press when "Hold capsule to talk" is off: intercept it and do nothing, no vibration, no talking, and it does not count as a tap either. */
    internal val ignoreHold = object : OverlayHold {
        override fun start(rawX: Float, rawY: Float) = Unit
        override fun move(rawX: Float, rawY: Float) = Unit
        override fun end(rawX: Float, rawY: Float) = Unit
        override fun cancel() = Unit
        override val haptic = false
    }

    internal val actions = object : CardActions {
        override fun collapse() = this@CapsuleController.collapse()
        override fun stop(runKey: String) = TaskService.cancel(context, runKey)
        override fun takeOver(runKey: String) {
            // Carries this wait's ID, like "I'll handle it" on the notification: a tap on an old wait that has been replaced does not count
            TaskService.takeOver(context, waitKey = runFor(runKey)?.takeover?.waitKey, runKey = runKey)
            collapse()
        }
        override fun resume(runKey: String) = TaskService.resume(context, runKey)
        override fun answer(runKey: String, text: String) = TaskService.answer(context, text, runKey)
        override fun approve(runKey: String, requestKey: Int) = TaskService.approve(context, requestKey, runKey)
        override fun approveForTask(runKey: String, requestKey: Int) = TaskService.approveForTask(context, requestKey, runKey)
        override fun decline(runKey: String, requestKey: Int) = TaskService.decline(context, requestKey, runKey)
        override fun openMika(conversationId: String) {
            open(conversationId)
            collapse()
        }
        override fun zoom(on: Boolean) = this@CapsuleController.zoom(on)
        override fun openInput() = this@CapsuleController.openInput()
        override fun draft(text: String) {
            inputUi = inputUi.copy(draft = text)
        }
        override fun send() = this@CapsuleController.send()
        override fun freshChat(fresh: Boolean) = this@CapsuleController.freshChat(fresh)
        override fun loadEarlier() = this@CapsuleController.loadEarlier()
        override fun captureScreen() = captureForCard()
        override fun captureRegion() = startRegionCapture()
        override fun dropScreen() {
            inputUi = inputUi.copy(screen = null)
        }
        override fun setFollowUpMode(mode: FollowUpMode) {
            inputUi = inputUi.copy(followUpMode = mode)
        }
        override fun askQuit() {
            closeInput()
            // The confirmation card has no title bar of its own to drag, so do not use the previous card's position as the handle
            cardHandle = null
            applyDrag()
            quitConfirm = true
        }
        override fun cancelQuit() {
            quitConfirm = false
        }
        override fun quit() {
            com.wangzan101.mika.MikaQuit.quit(context)
        }
        override fun closeKeptPage() {
            keeper.close(KeptPageClose.User)
            collapse()
        }
        override fun teach() {
            openTeach(inputUi.draft.trim().takeIf { it.isNotEmpty() })
            collapse()
        }
        override fun voiceChat() {
            val intent = com.wangzan101.mika.task.TaskService.openAppIntent(context)
                .putExtra(com.wangzan101.mika.ui.MainActivity.EXTRA_OPEN_VOICE_CALL, true)
            runCatching { context.startActivity(intent) }
            collapse()
        }
        override fun hideCapsule() {
            // Same place as choosing "Off" in Settings › Floating capsule: once the setting changes, render removes the capsule and card per CapsuleModel (hide); tasks and notifications are not affected
            flags.setCapsuleMode(CapsuleMode.Off)
            android.widget.Toast.makeText(context, CardCopy.hiddenHint(tile = CapsuleTileService.isAvailable(context)), android.widget.Toast.LENGTH_LONG).show()
        }
    }

    internal fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).toInt()

    internal companion object {
        const val TAG = "MikaCapsule"
        /** Distance of the visible capsule from the left and right screen edges, and from the status bar and the bottom. */
        const val EDGE_MARGIN_DP = 12
        const val TOP_GAP_DP = 8
        /** Window height of the capsule and the bar including the shadow edge (used when placing by height ratio). */
        const val PILL_DP = 40 + 16
        /**
         * Window width and height of the ball (round icon) including the shadow edge on all sides: the capsule window is normally this size, and **does not shrink when hidden**;
         * it is just moved off screen as a whole, leaving only [SLIVER_DP]; when it comes out the window size stays the same, so the system runs no resize transition and dragging follows the finger from the first frame.
         */
        const val BALL_DP = 40 + 16
        /** Width of the half circle left visible at the screen edge when hidden. */
        const val SLIVER_DP = 20
        const val BAR_DP = 48 + 16
        const val SNAP_MS = 220L
        /** After the tuck animation, wait for the next frame before switching to the half circle; if no frame arrives within this time (overlay frames stopped), switch directly. */
        const val TUCK_COMMIT_MS = 50L

        const val ROTATE_SETTLE_MS = 300L
        /**
         * Only when the IME suddenly gets this much (dp) shorter is it treated as a panel switch (emoji, handwriting and the like) and the card follows back; the pinyin candidate row or toolbar
         * gaining or losing a row is far below this height and is not followed, so the card does not keep resizing while typing (see [CapsuleDocking.tallestImeTop]).
         */
        const val IME_SHRINK_JUMP_DP = 120
        /** How far each of the two drop targets extends outward to count as dragged onto while talking. */
        const val TARGET_SLOP_DP = 14
        /** How long the line flashed on the capsule stays: sent, not heard clearly, error or unavailable. */
        const val NOTE_SENT_MS = 1_500L
        const val NOTE_SHORT_MS = 2_000L
        const val NOTE_LONG_MS = 3_500L
        /** Before taking a screenshot, close the IME in the card and wait at most this long for it to go away. */
        const val IME_GONE_MS = 700L
        const val IME_POLL_MS = 30L
    }
}

/**
 * Whether the ball window and the card window should be shown right now; once the card has finished closing it must never be shown again, whatever frame the animation stopped on. The ball steps aside while the arc is open, and comes back as soon as the arc starts closing ([arcClosing]).
 * [launching]: an arc shortcut leading to the card was tapped and the card is not out yet (reading from disk, laying out): the ball stays out of the way, rather than coming back first and then being pushed away by the card, which would look like the tap missed.
 */
internal data class CapsuleWindowVisibility(val capsule: Boolean, val card: Boolean)

internal fun capsuleWindowVisibility(
    expanded: Boolean, cardOut: Boolean, closing: Boolean, arcOpen: Boolean, arcClosing: Boolean = false, launching: Boolean = false,
): CapsuleWindowVisibility =
    CapsuleWindowVisibility(capsule = !launching && (!arcOpen || arcClosing) && (!expanded || !cardOut || closing), card = expanded)

/** A line flashed briefly on the capsule: [kind] sets the marker in front (a check for done, an exclamation mark for didn't get done); with [opensMika] tapping it opens Mika; [id] differs for each line (the capsule recomputes its width by it). */
internal data class CapsuleNote(val text: String, val kind: CapsuleKind, val opensMika: Boolean, val id: Int)
