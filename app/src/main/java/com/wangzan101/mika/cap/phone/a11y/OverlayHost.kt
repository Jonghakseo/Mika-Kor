// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.a11y

import com.wangzan101.mika.i18n.AppLanguage
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.util.Log
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo
import android.graphics.Rect
import android.view.KeyEvent
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import android.view.Display
import com.wangzan101.mika.capsule.CapsuleAppBounds
import com.wangzan101.mika.capsule.CapsuleFullscreen
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlin.coroutines.resume
import kotlin.math.hypot
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Where an overlay window is placed: [gravity] is a combination of [android.view.Gravity], [x]/[y] are pixels from that edge.
 * Coordinates are for the whole screen (including the status bar, the notch and the bottom gesture bar); what to avoid is decided by the caller from [OverlayArea].
 */
data class OverlayPlacement(val gravity: Int, val x: Int = 0, val y: Int = 0)

/** Width and height of the screen at this moment (in the current orientation), and the pixels on each side taken by the status bar, notch, navigation bar or gesture bar. */
data class OverlayArea(
    val width: Int, val height: Int,
    val insetLeft: Int = 0, val insetTop: Int = 0, val insetRight: Int = 0, val insetBottom: Int = 0,
    /** Height of the gesture area at the bottom of the screen that the system always intercepts (the strip for swiping up to go home; taller than the navigation bar with gesture navigation); 0 when it can't be read. */
    val gestureBottom: Int = 0,
)

/**
 * Dragging the window: it only counts as a drag once the finger has moved past the system touch slop after going down; then the button being pressed in the window receives a cancel and no longer counts as a tap.
 * Only one part of the window (a handle, see [OverlayWindow.draggable]) can be made draggable; swipes elsewhere go to the content inside as usual (for example scrolling).
 * [move]/[end] give how many pixels the finger has moved on screen since going down (in screen coordinates, so the window does not jitter as it follows the finger).
 */
interface OverlayDrag {
    fun start()
    fun move(dx: Float, dy: Float)
    fun end(dx: Float, dy: Float)
}

/**
 * Long press: it only counts as a long press when the finger stays still (does not move past the touch slop) for holdMs after going down; moving past the slop first makes it a drag, which then no longer counts as a long press (see [HoldGesture]).
 * Once the long press starts, the window does not follow the drag; the finger's position on screen (screen coordinates) is passed here; the button being pressed in the window receives a cancel at this point and the tap no longer holds.
 */
interface OverlayHold {
    fun start(rawX: Float, rawY: Float)
    fun move(rawX: Float, rawY: Float)
    fun end(rawX: Float, rawY: Float)
    /** The system took this touch sequence away (for example the window was removed, an incoming call): this long press does not count. */
    fun cancel()
    /** Vibrates lightly when the long press holds; a receiver that only swallows the long press and does nothing gives false and does not vibrate. */
    val haptic: Boolean get() = true
}

/**
 * Whether a touch sequence is a tap, a drag or a long press (pure logic, the clock is managed by the caller): after [down] it starts as [Kind.Tap] (could still be a tap);
 * once the finger is more than [slopPx] from where it went down it is [Kind.Drag]; if still Tap at the deadline ([timeout]) it is [Kind.Hold]. Once drag or long press is decided it no longer changes; the next [down] starts over.
 */
class HoldGesture(private val slopPx: Float) {
    enum class Kind { Tap, Drag, Hold }

    var kind = Kind.Tap
        private set

    fun down(): Kind {
        kind = Kind.Tap
        return kind
    }

    /** The finger is now [dist] pixels from where it went down. */
    fun move(dist: Float): Kind {
        if (kind == Kind.Tap && dist > slopPx) kind = Kind.Drag
        return kind
    }

    fun timeout(): Kind {
        if (kind == Kind.Tap) kind = Kind.Hold
        return kind
    }
}

/**
 * Draws overlays on the user's screen (the main screen) through the accessibility service: the window type is accessibility overlay, which does not need the "Display over other apps" permission.
 * Only handles the mechanism: adding windows, moving them, dragging, toggling whether they can receive the keyboard, removing windows; what is drawn is decided by the Compose content the caller gives.
 * A window is only as large as its content; everywhere outside the content goes to the app below as usual.
 * When the service disconnects, [ScreenAccessibility] calls [closeAll] and the windows are removed with it. Main thread only.
 */
class OverlayHost internal constructor(private val service: ScreenAccessibility) {
    private val windows = mutableListOf<OverlayWindow>()
    private val injectedGestures = InjectedGestures { isolate ->
        forEachGestureWindow(windows.toList()) { it.isolateInjectedGestures(isolate) }
    }

    /** Gestures are being injected: all windows temporarily take no touches (see [OverlayWindow.isolateInjectedGestures]). */
    internal val gesturesIsolated: Boolean get() = injectedGestures.isolated

    /**
     * Adds an overlay window that wraps the content size. Normally it does not take focus, and touches where it isn't go to the app below as usual;
     * when [onOutside] is given, a press outside the window notifies it (used to collapse cards). When [touchable] is false the window only draws and takes no touches (pressing on it is pressing on the app below).
     * When [allowOffscreen] is true the window can be placed off screen and the system no longer clamps it back on screen; only for windows that really need to be half off screen (the capsule docked at the edge); other overlays keep this protection.
     * Returns null instead of throwing when it can't be added (service already disconnected, system disallows it).
     */
    fun open(
        placement: OverlayPlacement,
        onOutside: (() -> Unit)? = null,
        touchable: Boolean = true,
        secure: Boolean = false,
        allowOffscreen: Boolean = false,
        content: @Composable () -> Unit,
    ): OverlayWindow? {
        val owners = OverlayOwners()
        val frame = OverlayFrame(service).apply {
            setViewTreeLifecycleOwner(owners)
            setViewTreeSavedStateRegistryOwner(owners)
            setViewTreeViewModelStoreOwner(owners)
            addView(
                ComposeView(AppLanguage.wrap(service)).apply { setContent(content) },
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            this.onOutside = onOutside
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                // When the capsule docks at the edge the whole window is moved out, leaving only a half circle; the system must not clamp it back on screen
                (if (allowOffscreen) WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS else 0) or
                (if (touchable && !injectedGestures.isolated) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) or
                (if (secure) WindowManager.LayoutParams.FLAG_SECURE else 0),
            PixelFormat.TRANSLUCENT,
        ).apply {
            // Placed relative to the whole screen; do not let the system push the window inside the status bar and navigation bar: what to avoid is decided by the caller from area().
            // fitInsetsTypes exists only since Android 11; older systems don't have it, and windows are placed relative to the whole screen anyway.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) fitInsetsTypes = 0
            // Extending into the notch needs ALWAYS (since Android 11); older systems use SHORT_EDGES, which can also draw into the notch area in portrait.
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            place(placement)
        }
        val window = OverlayWindow(this, frame, params, owners, touchable)
        owners.start()
        return try {
            wm().addView(frame, params)
            windows += window
            window
        } catch (e: RuntimeException) {
            // Right after the service disconnects the window token is already invalid, or the system does not allow this kind of window: treat it as no overlay
            Log.w(TAG, "overlay unavailable", e)
            owners.destroy()
            null
        }
    }

    /** The screen size at this moment and the parts on each side taken by system bars and the notch (follows rotation). When it can't be read, falls back to the display size, leaving a typical status bar height at top and bottom. */
    fun area(): OverlayArea = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) fallbackArea() else runCatching {
        val m = wm().currentWindowMetrics
        val i = m.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val g = runCatching { m.windowInsets.getInsets(WindowInsets.Type.mandatorySystemGestures()).bottom }.getOrDefault(0)
        OverlayArea(m.bounds.width(), m.bounds.height(), i.left, i.top, i.right, i.bottom, gestureBottom = g)
    }.getOrElse { fallbackArea() }

    private fun fallbackArea(): OverlayArea {
        val d = service.resources.displayMetrics
        val bar = (FALLBACK_INSET_DP * d.density).toInt()
        return OverlayArea(d.widthPixels, d.heightPixels, insetTop = bar, insetBottom = bar)
    }

    /**
     * The top of the input method on the user's screen (screen coordinates); null when not shown. Whichever app the input method was shown for (including Mika's own overlays),
     * the capsule and cards move out of its way accordingly. Re-read on every window change; when windows can't be read, treat it as not shown.
     */
    fun imeTop(): Flow<Int?> = service.windowChanges().onStart { emit(Unit) }
        .map { readImeTop() }
        .distinctUntilChanged()

    /** Enabled only for the optional fullscreen preference. No screenshots, text or app content. */
    fun fullscreenChanges(): Flow<Boolean> = flow {
        while (currentCoroutineContext().isActive) {
            // Reading window metrics and status bar visibility needs Android 11; older systems do not detect full screen
            emit(if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) false else runCatching {
                val metrics = wm().currentWindowMetrics
                val windows = service.windowsOn(Display.DEFAULT_DISPLAY)
                val app = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.maxByOrNull { it.layer }
                val bounds = app?.let { Rect().also(it::getBoundsInScreen) }
                val safe = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars() or WindowInsets.Type.displayCutout())
                CapsuleFullscreen.matches(metrics.bounds.width(), metrics.bounds.height(),
                    metrics.windowInsets.isVisible(WindowInsets.Type.statusBars()),
                    bounds?.let { CapsuleAppBounds(it.left, it.top, it.right, it.bottom) },
                    safe.bottom, safe.left, safe.top, safe.right)
            }.getOrDefault(false))
            delay(500)
        }
    }.distinctUntilChanged()

    private fun readImeTop(): Int? = runCatching {
        service.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            ?.let { w -> Rect().also(w::getBoundsInScreen) }
            ?.takeIf { !it.isEmpty }?.top
    }.getOrNull()

    /**
     * While our own injected gestures run, no overlay takes touches, so a gesture landing where the capsule or a card is also goes to the app below.
     * Afterwards each window's original touchability is restored; panels that originally took no touches are not mistakenly made touchable. Nested gestures restore only when the outermost one ends.
     * When the caller cancels the coroutine it still waits for the system gesture to finish before restoring: cancelling the wait does not withdraw touches already injected into the system.
     */
    suspend fun <T> passInjectedGesturesThrough(block: suspend () -> T): T = injectedGestures.passThrough(block)

    /**
     * Temporarily hides all overlays present at this moment and returns the restore action. Region screenshots call it before capturing, so that, besides the ball, cards and keyboard, our own bars are not captured either.
     * Temporary hiding and the window owner's own visibility stack separately (see [OverlayWindow.setVisible]): while hidden the owner can still change visibility, and restoring only removes the temporary hiding.
     * Windows added afterwards (the frozen frame) are not on this list and are not hidden along with them.
     */
    internal fun conceal(): OverlayConceal = OverlayConceal(windows.map { it.show })

    /** Waits for the hidden frame to be handed to the compositor. Even with no windows it idles for two frames, to give the input method time to move away. */
    internal suspend fun awaitFrames() {
        val anchor = windows.firstOrNull { it.isOpen }
        if (anchor != null) anchor.awaitPresented()
        else repeat(2) {
            kotlinx.coroutines.suspendCancellableCoroutine { cont ->
                Choreographer.getInstance().postFrameCallback { if (cont.isActive) cont.resume(Unit) }
            }
        }
    }

    /** Removes all overlays (when the service disconnects). */
    fun closeAll() {
        windows.toList().forEach(OverlayWindow::close)
    }

    internal fun wm(): WindowManager = service.getSystemService(WindowManager::class.java)

    internal fun forget(window: OverlayWindow) {
        windows.remove(window)
    }

    private companion object {
        const val TAG = "MikaOverlay"
        const val FALLBACK_INSET_DP = 24
    }
}

/**
 * Visibility of one overlay window: whether the window owner wants it shown ([want]) and the host's temporary hiding ([setConcealed]) are recorded separately;
 * actually visible = owner wants it shown && not temporarily hidden. Visibility changes by the owner during temporary hiding are still recorded, and once the temporary hiding is removed it shows according to the owner's latest wish.
 */
internal class OverlayShow(private val apply: (visible: Boolean) -> Unit) {
    var wanted = true
        private set
    var concealed = false
        private set
    val visible: Boolean get() = wanted && !concealed

    fun want(visible: Boolean) {
        wanted = visible
        apply(this.visible)
    }

    fun setConcealed(concealed: Boolean) {
        this.concealed = concealed
        apply(visible)
    }
}

/** One [OverlayHost.conceal]: immediately hides the windows on the list temporarily; [restore] only removes this temporary hiding, and only the first of repeated calls takes effect. */
internal class OverlayConceal(private val targets: List<OverlayShow>) {
    private var restored = false

    init {
        targets.forEach { it.setConcealed(true) }
    }

    fun restore() {
        if (restored) return
        restored = true
        targets.forEach { it.setConcealed(false) }
    }
}

/** One window added by [OverlayHost.open]. After it is removed, calls do nothing. */
class OverlayWindow internal constructor(
    private val host: OverlayHost,
    private val frame: OverlayFrame,
    private val params: WindowManager.LayoutParams,
    private val owners: OverlayOwners,
    private var touchable: Boolean,
) {
    var isOpen = true
        private set

    /** The owner's visibility ([setVisible]) and the host's temporary hiding ([OverlayHost.conceal]) together decide actual visibility. */
    internal val show = OverlayShow { visible ->
        if (isOpen) {
            if (!visible && frame.visibility == View.VISIBLE) hiddenAt = SystemClock.uptimeMillis()
            frame.visibility = if (visible) View.VISIBLE else View.INVISIBLE
        }
    }

    /** Width and height of the window at this moment (pixels); 0 before layout. */
    val width: Int get() = frame.width
    val height: Int get() = frame.height

    /** Moves it. */
    fun place(placement: OverlayPlacement) {
        if (!isOpen || params.gravity == placement.gravity && params.x == placement.x && params.y == placement.y) return
        params.place(placement)
        update()
    }

    /**
     * Give [drag] when it can be dragged, null when it can't. [handle] means it is dragged only when pressed inside this area (pixel coordinates within the window, for example a card's title bar);
     * when null it can be dragged from anywhere; when empty it can't be dragged from anywhere.
     */
    fun draggable(drag: OverlayDrag?, handle: Rect? = null) {
        if (!isOpen) return
        frame.drag = drag
        frame.handle = handle?.let(::Rect)
    }

    /**
     * Give [hold] when it can be long-pressed, null when it can't: pressing still for [holdMs] milliseconds is a long press (mutually exclusive with the drag of [draggable]; moving first makes it a drag).
     * Vibrates lightly when the long press starts, and buttons in the window receive a cancel.
     */
    fun holdable(hold: OverlayHold?, holdMs: Long = 400) {
        if (!isOpen) return
        frame.setHold(hold, holdMs)
    }

    /**
     * Fills the whole screen (for example the layer that dims the background during hold to talk), or goes back to wrapping the content size. A window that is normally empty has no size when it wraps its content,
     * so it does not take up a full-screen canvas; it only fills when it needs to (the system first measures a content-wrapping window at dialog width, so even content that fills it does not reach full screen).
     */
    fun setFullScreen(full: Boolean) {
        if (!isOpen) return
        val size = if (full) WindowManager.LayoutParams.MATCH_PARENT else WindowManager.LayoutParams.WRAP_CONTENT
        if (params.width == size && params.height == size) return
        params.width = size
        params.height = size
        update()
    }

    /** The user pressed back while it can receive the keyboard (see [setFocusable]); when the input method is open, back first hides the input method and does not reach here. */
    fun onBack(onBack: (() -> Unit)?) {
        if (isOpen) frame.onBack = onBack
    }

    /** Calls [onTouch] when pressed inside the window (anywhere): the caller uses it to restore opacity, and reads where this real touch landed and its source. */
    fun onTouch(onTouch: ((MotionEvent) -> Unit)?) {
        if (isOpen) frame.onTouch = onTouch
    }

    /**
     * Whether it takes touches: when not, it only draws, and pressing on it is pressing on the app below (the touchable of [OverlayHost.open] at creation).
     * While gestures are being injected it is only recorded, and applied after the injection.
     */
    fun setTouchable(touchable: Boolean) {
        if (!isOpen || this.touchable == touchable) return
        this.touchable = touchable
        isolateInjectedGestures(host.gesturesIsolated)
    }

    /** Temporarily takes no touches while gestures are injected; when done, restored from this window's current [touchable]. */
    internal fun isolateInjectedGestures(isolate: Boolean) {
        if (!isOpen) return
        val flags = if (touchable && !isolate) params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            else params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        if (flags == params.flags) return
        params.flags = flags
        update()
    }

    /** Calls [onResize] when the content size changes (capsule turns into a card, relayout after rotation); the caller repositions accordingly. */
    fun onResize(onResize: (() -> Unit)?) {
        if (isOpen) frame.onResize = onResize
    }

    /**
     * Shows or hides the whole window. Merely clearing the Compose content waits for the next layout and frame swap, and the old frame may stay on the system's window canvas;
     * when closing or alternating two windows, visibility must be switched explicitly; empty content must not be taken as already invisible.
     */
    fun setVisible(visible: Boolean) {
        if (!isOpen) return
        show.want(visible)
    }

    /** The window is showing at this moment: not removed yet and not hidden by [setVisible]. */
    val visible: Boolean get() = isOpen && frame.visibility == View.VISIBLE

    /** When it was last hidden by [setVisible] ([SystemClock.uptimeMillis]). */
    private var hiddenAt = 0L

    /**
     * Just hidden by [setVisible], and the system may not have taken it off the screen yet: the layout after hiding sets the window hidden, and the compositor swaps that in on the next refresh.
     * Windows hidden for more than [GONE_SETTLE_MS], showing, or removed do not count. When it must really be off the screen (screenshots), see [awaitOverlaysGone].
     */
    val settling: Boolean get() = isOpen && frame.visibility != View.VISIBLE && SystemClock.uptimeMillis() - hiddenAt < GONE_SETTLE_MS

    /** Makes the content fill the window. The full-screen frozen frame needs it; content-wrapping measurement does not reach the screen edges. */
    fun fillContent() {
        if (!isOpen) return
        val child = frame.getChildAt(0) ?: return
        child.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        child.requestLayout()
    }

    /**
     * Whether it can receive the keyboard: turned on to type in the overlay (only then does the input method show up for it), turned off right away when collapsed, giving focus back to the app below.
     * When [showIme] is false the window can receive back but does not bring up the input method yet (the frozen frame has to stay 1:1 and must not be squeezed out of shape by the keyboard).
     */
    fun setFocusable(focusable: Boolean, showIme: Boolean = focusable) {
        if (!isOpen) return
        val flags = if (focusable) params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
            else params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        val mode = when {
            focusable && showIme ->
                WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            focusable ->
                WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            else -> WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
        }
        if (flags == params.flags && params.softInputMode == mode) return
        params.flags = flags
        params.softInputMode = mode
        update()
        if (focusable) {
            frame.isFocusable = true
            frame.isFocusableInTouchMode = true
            frame.requestFocus()
        }
    }

    /**
     * Hides what is in the window first, waits until it is really off the screen, then runs [block] (for example capturing the user's screen), and shows it again afterwards.
     * "Really off": after the hidden frame is drawn and handed to the system (frame commit callback), wait another [GONE_FRAMES] refreshes for the compositor to swap in this frame;
     * if the frame commit callback does not come (the window is not drawing then), wait at most [GONE_WAIT_MS]. The window itself stays (position and state unchanged); it is just transparent during this time.
     */
    suspend fun <T> hiddenWhile(block: suspend () -> T): T {
        val content = frame.getChildAt(0)
        if (!isOpen || content == null) return block()
        content.visibility = View.INVISIBLE
        try {
            withTimeoutOrNull(GONE_WAIT_MS) {
                suspendCancellableCoroutine { cont ->
                    frame.viewTreeObserver.registerFrameCommitCallback { if (cont.isActive) cont.resume(Unit) }
                    frame.invalidate()
                }
            }
            repeat(GONE_FRAMES) { nextFrame() }
            return block()
        } finally {
            if (isOpen) content.visibility = View.VISIBLE
        }
    }

    /** Waits for the hidden or just-added frame to be handed to the compositor, then two more refreshes. */
    internal suspend fun awaitPresented() {
        if (!isOpen) return
        withTimeoutOrNull(GONE_WAIT_MS) {
            suspendCancellableCoroutine { cont ->
                frame.viewTreeObserver.registerFrameCommitCallback { if (cont.isActive) cont.resume(Unit) }
                frame.invalidate()
            }
        }
        repeat(GONE_FRAMES) {
            suspendCancellableCoroutine { cont ->
                Choreographer.getInstance().postFrameCallback { if (cont.isActive) cont.resume(Unit) }
            }
        }
    }

    fun close() {
        if (!isOpen) return
        isOpen = false
        frame.release()
        host.forget(this)
        runCatching { host.wm().removeViewImmediate(frame) }
        owners.destroy()
    }

    private fun update() {
        runCatching { host.wm().updateViewLayout(frame, params) }.onFailure { close() }
    }

    internal companion object {
        /** How many refreshes to wait after the hidden frame is handed to the system: the compositor swaps it in on the next refresh. */
        const val GONE_FRAMES = 2
        const val GONE_WAIT_MS = 300L
        /** After being hidden with [setVisible] for this long, the system has certainly taken it down (a few refreshes are enough; this is more generous). */
        const val GONE_SETTLE_MS = 200L
    }
}

private suspend fun nextFrame() {
    suspendCancellableCoroutine { cont -> Choreographer.getInstance().postFrameCallback { if (cont.isActive) cont.resume(Unit) } }
}

/**
 * For several windows just hidden by [OverlayWindow.setVisible] ([OverlayWindow.settling]), waits until they are really off the screen: the layout on the refresh after hiding sets the window hidden,
 * then wait [OverlayWindow.GONE_FRAMES] refreshes for the compositor to swap it in. Waits once for all of them, not one by one; does not wait when all were hidden long ago (or are showing, which [OverlayWindow.hiddenWhile] handles).
 */
suspend fun awaitOverlaysGone(windows: List<OverlayWindow?>) {
    if (windows.none { it?.settling == true }) return
    repeat(OverlayWindow.GONE_FRAMES + 1) { nextFrame() }
}

/**
 * Root of an overlay window, holding the Compose content. Receives presses outside the window ([onOutside]); when draggable ([drag]) and the finger goes down inside the handle ([handle], or the whole window when absent)
 * and moves past the touch slop, it intercepts this touch sequence, and the buttons inside receive a cancel. Dragging is in screen coordinates.
 * When long-pressable ([hold]) the timer starts on press; staying still for the time limit intercepts this touch sequence and passes it to [hold] (neither tap nor drag holds any more).
 */
internal class OverlayFrame(context: Context) : FrameLayout(context) {
    var onOutside: (() -> Unit)? = null
    var onResize: (() -> Unit)? = null
    var onBack: (() -> Unit)? = null
    var onTouch: ((MotionEvent) -> Unit)? = null
    var drag: OverlayDrag? = null
    var handle: Rect? = null
    private var hold: OverlayHold? = null
    private var holdMs = 400L
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val gesture = HoldGesture(slop.toFloat())
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var tracking = false
    private var dragging = false
    private var holding = false
    /** The cancel we send to the content ourselves when a long press starts: when it goes through [track] it is not treated as a system cancel. */
    private var ownCancel = false
    private val holdTimer = Runnable(::holdReached)
    /** The long-press timer runs on a main-thread Handler, not View.postDelayed: when the window is not attached yet, the latter waits until it is attached before running. */
    private val timer = Handler(Looper.getMainLooper())

    init {
        addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) onResize?.invoke()
        }
    }

    /**
     * Changes the long-press receiver ([hold] null means long press is no longer possible). Installing the same receiver again (it is installed on every redraw) changes nothing;
     * when replaced or removed, a long press in progress first notifies the old one to cancel, and the lift at the end of this touch sequence is not passed to anyone; otherwise the old one would never get to finish.
     */
    fun setHold(hold: OverlayHold?, holdMs: Long) {
        this.holdMs = holdMs
        if (hold === this.hold) return
        val old = this.hold
        this.hold = hold
        timer.removeCallbacks(holdTimer)
        if (holding) {
            holding = false
            tracking = false
            old?.cancel()
        }
    }

    fun release() {
        timer.removeCallbacks(holdTimer)
        hold = null
        holding = false
        drag = null
        handle = null
        onResize = null
        onOutside = null
        onBack = null
        onTouch = null
        tracking = false
        dragging = false
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            val outside = onOutside ?: return false
            outside()
            return true
        }
        if (e.actionMasked == MotionEvent.ACTION_DOWN) onTouch?.invoke(e)
        return super.dispatchTouchEvent(e)
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val back = onBack
        if (back != null && e.keyCode == KeyEvent.KEYCODE_BACK) {
            if (e.action == KeyEvent.ACTION_UP && !e.isCanceled) back()
            return true
        }
        return super.dispatchKeyEvent(e)
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean = track(e) && (dragging || holding)

    /** Dragging also works when pressing a spot in the content that nothing handles. */
    @SuppressLint("ClickableViewAccessibility") // Dragging only moves it; with a screen reader, use "Move to the other side" on the capsule
    override fun onTouchEvent(e: MotionEvent): Boolean = track(e)

    /** Follows this touch sequence; returns true to keep receiving it (when draggable or long-pressable). */
    private fun track(e: MotionEvent): Boolean {
        if (ownCancel) return true
        val d = drag
        val h = hold
        if (d == null && h == null) {
            timer.removeCallbacks(holdTimer)
            tracking = false
            dragging = false
            holding = false
            return false
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX
                downY = e.rawY
                lastX = e.rawX
                lastY = e.rawY
                tracking = handle?.contains(e.x.toInt(), e.y.toInt()) ?: true
                dragging = false
                holding = false
                gesture.down()
                timer.removeCallbacks(holdTimer)
                if (tracking && h != null) timer.postDelayed(holdTimer, holdMs)
            }
            MotionEvent.ACTION_MOVE -> if (tracking) {
                lastX = e.rawX
                lastY = e.rawY
                val dx = e.rawX - downX
                val dy = e.rawY - downY
                if (holding) {
                    hold?.move(e.rawX, e.rawY)
                } else if (gesture.move(hypot(dx, dy)) == HoldGesture.Kind.Drag) {
                    timer.removeCallbacks(holdTimer)
                    if (d != null) {
                        if (!dragging) {
                            dragging = true
                            d.start()
                        }
                        d.move(dx, dy)
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                timer.removeCallbacks(holdTimer)
                val up = e.actionMasked == MotionEvent.ACTION_UP
                if (holding) {
                    if (up) hold?.end(e.rawX, e.rawY) else hold?.cancel()
                } else if (dragging) d?.end(e.rawX - downX, e.rawY - downY)
                tracking = false
                dragging = false
                holding = false
            }
        }
        return tracking
    }

    /** Pressed without moving until the time limit: it is a long press. The button being pressed inside receives a cancel right away (without waiting for the next touch event); tap and double tap no longer hold. */
    private fun holdReached() {
        val h = hold ?: return
        if (!tracking || dragging || gesture.timeout() != HoldGesture.Kind.Hold) return
        holding = true
        if (h.haptic) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        ownCancel = true
        try {
            super.dispatchTouchEvent(cancel)
        } finally {
            ownCancel = false
            cancel.recycle()
        }
        h.start(lastX, lastY)
    }
}

private fun WindowManager.LayoutParams.place(p: OverlayPlacement) {
    gravity = p.gravity
    x = p.x
    y = p.y
}

/** Outside an Activity, Compose needs its own host for lifecycle, saved state and ViewModel; it goes to RESUMED when the window is added and is destroyed when the window is removed. */
internal class OverlayOwners : SavedStateRegistryOwner, ViewModelStoreOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
    override val viewModelStore = ViewModelStore()

    fun start() {
        saved.performRestore(null)
        registry.currentState = Lifecycle.State.RESUMED
    }

    fun destroy() {
        if (registry.currentState == Lifecycle.State.DESTROYED) return
        // One that was never started (failed before the window was added) also has to go to CREATED first before it can be destroyed
        if (registry.currentState == Lifecycle.State.INITIALIZED) registry.currentState = Lifecycle.State.CREATED
        registry.currentState = Lifecycle.State.DESTROYED
        viewModelStore.clear()
    }
}
