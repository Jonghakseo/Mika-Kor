// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui

import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewTreeObserver
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import com.wangzan101.mika.cap.phone.display.PipInput
import com.wangzan101.mika.cap.phone.display.normalizeTouchCoord
import com.wangzan101.mika.cap.phone.display.scaleTouchToDisplay
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.hypot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val MAX_STREAM_POINTERS = 5

/**
 * When a single finger stays pressed and still past this threshold (ms) without lifting or crossing `touchSlop`, send `ACTION_DOWN` to the virtual display immediately:
 * - On shared-focus systems (Android 13 and below, or a virtual display without `OWN_FOCUS`), a finger touching the main screen triggers, at `+24~44ms`, a
 *   SurfaceFlinger -> InputDispatcher focus grab (the virtual display window receives `FocusEvent(hasFocus=false)` and runs
 *   `View.onWindowFocusChanged(false)`, clearing `PFLAG_PRESSED` / `PFLAG_PREPRESSED` / long-press callbacks);
 * - `95ms` is later than the cross-display focus switch window, matches the native scrollable container's `ViewConfiguration.getTapTimeout() (100ms)`,
 *   and leaves ample margin for a `500ms` in-place long press, so neither slow presses nor in-place long presses are interrupted by the focus switch.
 */
internal const val HOLD_FLUSH_MS = 95L

/**
 * Minimum cross-display focus settle wait (ms) before a quick tap (not past `touchSlop`, lifted before [HOLD_FLUSH_MS]) is injected into the virtual display:
 * ensures the main screen finger has lifted and the virtual display's `Focus leaving` caused by the main screen, with its main-thread `MSG_WINDOW_FOCUS_CHANGED(false)`, has been handled first,
 * before injecting a clean, undisturbed `ACTION_DOWN -> ACTION_UP` tap pair.
 */
internal const val FOCUS_SETTLE_MIN_MS = 65L

/** Upper limit (ms) of the cross-display focus settle wait, so extreme frame drops do not slow down tap response. */
internal const val FOCUS_SETTLE_MAX_MS = 110L

/** Extra margin (ms) after the host window receives `onWindowFocusChanged(true)`, for the virtual display's target process to consume the paired focus-loss message. */
internal const val POST_FOCUS_GAIN_MARGIN_MS = 25L

/** Press hold duration (ms) of taps injected into the virtual display, matching the standard tap timing of `ShellService` and `GesturePacing`. */
internal const val TAP_HOLD_MS = 45L

/** Minimum up-to-down gap (ms) between two consecutive gestures, compatible with the system's `DOUBLE_TAP_MIN_TIME (40ms)` double-tap detection. */
internal const val MIN_INTER_GESTURE_GAP_MS = 42L

/** Minimum press duration (ms) guaranteed on lift for a still tap whose `ACTION_DOWN` was flushed early. */
internal const val MIN_TAP_DURATION_MS = 45L

internal class TouchEventPacket(
    val controlVersion: Long,
    val action: Int,
    val downTime: Long,
    val eventTime: Long,
    val pointerIds: IntArray,
    val normXs: FloatArray,
    val normYs: FloatArray,
    val movedBeyondSlop: Boolean = false,
    val isDeferredTap: Boolean = false,
)

internal data class PointerSample(
    val id: Long,
    val x: Float,
    val y: Float,
    val pressed: Boolean,
    val canceled: Boolean = false,
)

internal class ActiveSlot(
    val slot: Int,
    var normX: Float,
    var normY: Float,
)

/**
 * Focus-aware + touch-slop clamping state machine (Focus-Safe Deferred Down + Touch-Slop Deadzone Clamping):
 * 1. **Pending Down**: when a finger lands on the main screen, `ACTION_DOWN` is not sent to the virtual display right away, avoiding the case on shared-focus systems where the main screen grabs focus and
 *    the virtual display window's `onWindowFocusChanged(false)` clears the tap/long-press pressed state;
 * 2. **Zero-latency unlock for swipes/multi-touch**: as soon as the press crosses [touchSlop] or a second finger lands, `ACTION_DOWN` is sent at the initial point, followed immediately by live
 *    `ACTION_MOVE` / `ACTION_POINTER_DOWN`, keeping 120Hz finger-tracking swipes and two-finger zoom at zero latency;
 * 3. **Timed flush for in-place long press**: when a still press reaches [HOLD_FLUSH_MS], [flushPendingDown] sends `ACTION_DOWN`; cross-display focus has settled by then,
 *    so native pressed feedback and the 500ms long press trigger reliably;
 * 4. **Atomic settle for quick taps**: when lifted within [HOLD_FLUSH_MS] without crossing the deadzone, the capacitive lift-off drift of the up frame is ignored and an `isDeferredTap` packet is emitted,
 *    and a background coroutine injects a precisely placed `ACTION_DOWN` + `ACTION_UP` once cross-display focus has settled.
 */
internal class StreamTouchTracker(
    private val touchSlop: Float,
    private val controlVersion: Long,
) {
    private val active = LinkedHashMap<Long, ActiveSlot>()
    private var downTime: Long = 0L
    private var primaryId: Long = 0L
    private var startX: Float = 0f
    private var startY: Float = 0f
    private var slopUnlocked: Boolean = false
    private var downFlushed: Boolean = false

    val hasActivePointers: Boolean
        get() = active.isNotEmpty()

    val isDownFlushed: Boolean
        get() = downFlushed

    private fun allocSlot(): Int? {
        val used = active.values.mapTo(HashSet()) { it.slot }
        return (0 until MAX_STREAM_POINTERS).firstOrNull { it !in used }
    }

    private fun snapshotArrays(): Triple<IntArray, FloatArray, FloatArray> {
        val ordered = active.values.sortedBy { it.slot }
        val n = ordered.size
        val ids = IntArray(n) { ordered[it].slot }
        val xs = FloatArray(n) { ordered[it].normX }
        val ys = FloatArray(n) { ordered[it].normY }
        return Triple(ids, xs, ys)
    }

    private fun indexOfSlot(slot: Int): Int =
        active.values.sortedBy { it.slot }.indexOfFirst { it.slot == slot }

    fun onDown(
        id: Long,
        x: Float,
        y: Float,
        width: Int,
        height: Int,
        downTimeMs: Long,
    ) {
        active.clear()
        downTime = downTimeMs
        primaryId = id
        startX = x
        startY = y
        slopUnlocked = false
        downFlushed = false
        active[id] = ActiveSlot(
            slot = 0,
            normX = normalizeTouchCoord(x, width),
            normY = normalizeTouchCoord(y, height),
        )
    }

    /**
     * When a still press reaches [HOLD_FLUSH_MS], flush the pending `ACTION_DOWN` and align the gesture's `downTime` to the flush time,
     * so the later long-press timing (500ms) and the up event share the same base time.
     */
    fun flushPendingDown(flushTimeMs: Long): TouchEventPacket? {
        if (active.isEmpty() || downFlushed) return null
        downFlushed = true
        downTime = maxOf(downTime, flushTimeMs)
        val (ids, xs, ys) = snapshotArrays()
        return TouchEventPacket(
            controlVersion = controlVersion,
            action = MotionEvent.ACTION_DOWN,
            downTime = downTime,
            eventTime = downTime,
            pointerIds = ids,
            normXs = xs,
            normYs = ys,
            movedBeyondSlop = slopUnlocked,
        )
    }

    fun onPointerEvent(
        changes: List<PointerSample>,
        width: Int,
        height: Int,
        eventTimeMs: Long,
    ): List<TouchEventPacket> {
        if (active.isEmpty()) return emptyList()
        if (changes.any { it.canceled }) {
            return listOfNotNull(cancelRemaining(eventTimeMs))
        }
        val out = ArrayList<TouchEventPacket>(4)

        // 0) Decide whether to unlock the deadzone: multi-finger down unlocks immediately; a single finger unlocks only when it crosses touchSlop while still pressed (pressed == true), ignoring capacitive lift-off drift at the moment of lifting
        if (!slopUnlocked) {
            if (changes.any { it.pressed && it.id !in active }) {
                slopUnlocked = true
            } else {
                val primary = changes.firstOrNull { it.id == primaryId }
                if (primary != null && primary.pressed && hypot(primary.x - startX, primary.y - startY) > touchSlop) {
                    slopUnlocked = true
                }
            }
        }

        // 0.5) Once the deadzone unlocks during the press and ACTION_DOWN has not been sent yet, first send ACTION_DOWN at the initial down point, then follow with the subsequent move or multi-finger down
        if (!downFlushed && slopUnlocked) {
            downFlushed = true
            val (dIds, dXs, dYs) = snapshotArrays()
            out += TouchEventPacket(
                controlVersion = controlVersion,
                action = MotionEvent.ACTION_DOWN,
                downTime = downTime,
                eventTime = downTime,
                pointerIds = dIds,
                normXs = dXs,
                normYs = dYs,
                movedBeyondSlop = true,
            )
        }

        // 1) After the deadzone unlocks, sync the latest coordinates of the present pointers; while locked, keep the initial down coordinates strictly unchanged
        var anyPressedPositionChanged = false
        if (slopUnlocked) {
            for (c in changes) {
                val existing = active[c.id] ?: continue
                val nx = normalizeTouchCoord(c.x, width)
                val ny = normalizeTouchCoord(c.y, height)
                if (nx != existing.normX || ny != existing.normY) {
                    existing.normX = nx
                    existing.normY = ny
                    if (c.pressed) {
                        anyPressedPositionChanged = true
                    }
                }
            }
        }

        // 2) Newly pressed finger -> ACTION_POINTER_DOWN
        var emittedPointerDown = false
        for (c in changes) {
            if (c.pressed && c.id !in active) {
                val slot = allocSlot() ?: continue
                active[c.id] = ActiveSlot(
                    slot = slot,
                    normX = normalizeTouchCoord(c.x, width),
                    normY = normalizeTouchCoord(c.y, height),
                )
                val idx = indexOfSlot(slot)
                if (idx >= 0 && active.size > 1) {
                    val (ids, xs, ys) = snapshotArrays()
                    val act = MotionEvent.ACTION_POINTER_DOWN or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
                    out += TouchEventPacket(controlVersion, act, downTime, maxOf(eventTimeMs, downTime), ids, xs, ys, slopUnlocked)
                    emittedPointerDown = true
                }
            }
        }

        // 3) Move event -> ACTION_MOVE (none inside the deadzone; the frame where the last finger lifts does not add a redundant MOVE at a 0ms interval)
        val presentPressedIds = changes.filter { it.pressed }.mapTo(HashSet()) { it.id }
        if (downFlushed && slopUnlocked && anyPressedPositionChanged && !emittedPointerDown && presentPressedIds.isNotEmpty() && active.isNotEmpty()) {
            val (ids, xs, ys) = snapshotArrays()
            out += TouchEventPacket(
                controlVersion = controlVersion,
                action = MotionEvent.ACTION_MOVE,
                downTime = downTime,
                eventTime = maxOf(eventTimeMs, downTime),
                pointerIds = ids,
                normXs = xs,
                normYs = ys,
                movedBeyondSlop = true,
            )
        }

        // 4) Lifted or vanished fingers -> ACTION_POINTER_UP / ACTION_UP (if DOWN has not been sent and the deadzone was not crossed, emit it as an atomic deferred tap packet)
        val releasedIds = active.keys.filter { it !in presentPressedIds }
        for (rid in releasedIds) {
            val slotObj = active[rid] ?: continue
            if (active.size > 1) {
                val idx = indexOfSlot(slotObj.slot)
                val (ids, xs, ys) = snapshotArrays()
                active.remove(rid)
                if (idx >= 0 && downFlushed) {
                    val act = MotionEvent.ACTION_POINTER_UP or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
                    out += TouchEventPacket(controlVersion, act, downTime, maxOf(eventTimeMs, downTime), ids, xs, ys, slopUnlocked)
                }
            } else {
                val (ids, xs, ys) = snapshotArrays()
                active.remove(rid)
                if (!downFlushed) {
                    out += TouchEventPacket(
                        controlVersion = controlVersion,
                        action = MotionEvent.ACTION_UP,
                        downTime = downTime,
                        eventTime = maxOf(eventTimeMs, downTime),
                        pointerIds = ids,
                        normXs = xs,
                        normYs = ys,
                        movedBeyondSlop = false,
                        isDeferredTap = true,
                    )
                } else {
                    out += TouchEventPacket(
                        controlVersion = controlVersion,
                        action = MotionEvent.ACTION_UP,
                        downTime = downTime,
                        eventTime = maxOf(eventTimeMs, downTime),
                        pointerIds = ids,
                        normXs = xs,
                        normYs = ys,
                        movedBeyondSlop = slopUnlocked,
                    )
                }
            }
        }

        return out
    }

    fun cancelRemaining(cancelTimeMs: Long): TouchEventPacket? {
        if (active.isEmpty()) return null
        val shouldSendCancel = downFlushed
        val (ids, xs, ys) = snapshotArrays()
        active.clear()
        downFlushed = false
        if (!shouldSendCancel) return null
        return TouchEventPacket(
            controlVersion = controlVersion,
            action = MotionEvent.ACTION_CANCEL,
            downTime = downTime,
            eventTime = maxOf(cancelTimeMs, downTime),
            pointerIds = ids,
            normXs = xs,
            normYs = ys,
            movedBeyondSlop = slopUnlocked,
        )
    }
}

private suspend fun consumeTouchChannel(
    channel: ReceiveChannel<TouchEventPacket>,
    input: PipInput,
    lastHostFocusGainUptimeMs: () -> Long,
) {
    var pending: TouchEventPacket? = null
    var streaming = false
    var gestureActive = false
    var activeVersion = 0L
    var activeDownTime = 0L
    var lastInjectedUpTime = 0L
    var fallbackMoved = false
    val fallbackPoints = ArrayList<Pair<Float, Float>>(32)

    suspend fun inject(packet: TouchEventPacket, action: Int, eventTime: Long): Boolean = input.injectTouch(
        packet.controlVersion, action, activeDownTime, eventTime, packet.pointerIds, packet.normXs, packet.normYs,
    )

    fun addFallbackPoint(packet: TouchEventPacket) {
        fallbackPoints += packet.normXs[0] to packet.normYs[0]
        fallbackMoved = fallbackMoved || packet.movedBeyondSlop
    }

    try {
        while (true) {
            var packet = pending ?: channel.receiveCatching().getOrNull() ?: break
            pending = null
            val action = packet.action and MotionEvent.ACTION_MASK
            // Only merge MOVEs of the same gesture; keep the order of downs, ups and multi-finger changes.
            if (action == MotionEvent.ACTION_MOVE) {
                while (true) {
                    val next = channel.tryReceive().getOrNull() ?: break
                    if (next.action != MotionEvent.ACTION_MOVE || next.controlVersion != packet.controlVersion ||
                        next.downTime != packet.downTime) {
                        pending = next
                        break
                    }
                    packet = next
                }
            }
            if (packet.controlVersion != input.controlVersion) continue

            if (packet.isDeferredTap) {
                // Leave a gap after main screen focus and between consecutive taps. If focus changes during the wait, compute it again.
                repeat(2) {
                    val focusGain = lastHostFocusGainUptimeMs()
                    val focusTarget = if (focusGain >= packet.downTime) {
                        (focusGain + POST_FOCUS_GAIN_MARGIN_MS).coerceAtMost(packet.downTime + FOCUS_SETTLE_MAX_MS)
                    } else 0L
                    val gapTarget = if (lastInjectedUpTime > 0L) lastInjectedUpTime + MIN_INTER_GESTURE_GAP_MS else 0L
                    val target = maxOf(packet.downTime + FOCUS_SETTLE_MIN_MS, focusTarget, gapTarget)
                    val wait = (target - SystemClock.uptimeMillis()).coerceAtMost(FOCUS_SETTLE_MAX_MS)
                    if (wait > 0L) delay(wait)
                }
                activeVersion = packet.controlVersion
                activeDownTime = SystemClock.uptimeMillis()
                gestureActive = true
                if (inject(packet, MotionEvent.ACTION_DOWN, activeDownTime)) {
                    delay(TAP_HOLD_MS)
                    val upTime = maxOf(SystemClock.uptimeMillis(), activeDownTime + TAP_HOLD_MS)
                    if (inject(packet, MotionEvent.ACTION_UP, upTime)) lastInjectedUpTime = upTime
                } else {
                    input.tap(packet.controlVersion, packet.normXs[0], packet.normYs[0])
                }
                gestureActive = false
                continue
            }

            if (action != MotionEvent.ACTION_DOWN && (!gestureActive || activeVersion != packet.controlVersion)) continue
            when (action) {
                MotionEvent.ACTION_DOWN -> {
                    activeVersion = packet.controlVersion
                    activeDownTime = if (lastInjectedUpTime > 0L && packet.downTime <= lastInjectedUpTime) {
                        maxOf(SystemClock.uptimeMillis(), lastInjectedUpTime)
                    } else packet.downTime
                    gestureActive = true
                    streaming = inject(packet, packet.action, activeDownTime)
                    fallbackPoints.clear()
                    fallbackMoved = false
                    if (!streaming) addFallbackPoint(packet)
                }
                MotionEvent.ACTION_UP -> {
                    if (streaming) {
                        var upTime = maxOf(packet.eventTime, activeDownTime)
                        if (!packet.movedBeyondSlop) {
                            upTime = maxOf(upTime, activeDownTime + MIN_TAP_DURATION_MS)
                            val wait = (upTime - SystemClock.uptimeMillis()).coerceAtMost(MIN_TAP_DURATION_MS)
                            if (wait > 0L) {
                                delay(wait)
                                upTime = maxOf(upTime, SystemClock.uptimeMillis())
                            }
                        }
                        if (inject(packet, packet.action, upTime)) lastInjectedUpTime = upTime
                    } else {
                        addFallbackPoint(packet)
                        if (fallbackMoved) {
                            val duration = (packet.eventTime - packet.downTime).coerceIn(80L, 600L)
                            input.swipe(packet.controlVersion, fallbackPoints, duration)
                        } else {
                            val (x, y) = fallbackPoints.first()
                            input.tap(packet.controlVersion, x, y)
                        }
                    }
                    gestureActive = false
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (streaming) {
                        input.cancelTouch(activeVersion, activeDownTime)
                        lastInjectedUpTime = SystemClock.uptimeMillis()
                    }
                    gestureActive = false
                }
                else -> {
                    if (streaming) inject(packet, packet.action, maxOf(packet.eventTime, activeDownTime))
                    else if (action == MotionEvent.ACTION_MOVE) addFallbackPoint(packet)
                }
            }
        }
    } finally {
        if (gestureActive) withContext(NonCancellable) { input.cancelTouch(activeVersion, activeDownTime) }
    }
}

/**
 * Modifier for live streaming multi-touch on the virtual display (used by the expanded [AgentPip]):
 * - passes `DOWN` / `POINTER_DOWN` / `MOVE` / `POINTER_UP` / `UP` through to [PipInput.injectTouch] in real time;
 * - uses [StreamTouchTracker] with host window focus listening to defuse cross-display focus grabs on shared-focus systems, and clamps the touch deadzone,
 *   so taps trigger reliably while zero-latency swipes, in-place long press and two-finger zoom are kept;
 * - a single background coroutine sends in order and merges backlogged `MOVE`s automatically, without blocking the UI main thread;
 * - always sends `ACTION_CANCEL` when a gesture is interrupted, the coroutine is cancelled or the component is disposed, so no pressed state is left on the virtual display;
 * - if the underlying helper has not been upgraded and does not support streaming injection, silently falls back to [PipInput.tap] / [PipInput.swipe].
 */
@Composable
internal fun Modifier.virtualScreenTouch(input: PipInput): Modifier {
    val hostView = LocalView.current
    val lastHostFocusGainUptimeMs = remember { AtomicLong(0L) }
    DisposableEffect(hostView) {
        val listener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
            if (hasFocus) {
                lastHostFocusGainUptimeMs.set(SystemClock.uptimeMillis())
            }
        }
        hostView.viewTreeObserver.addOnWindowFocusChangeListener(listener)
        onDispose {
            hostView.viewTreeObserver.removeOnWindowFocusChangeListener(listener)
        }
    }

    return this.pointerInput(input) {
        coroutineScope {
            val channel = Channel<TouchEventPacket>(Channel.UNLIMITED)
            val worker = launch(Dispatchers.IO) {
                consumeTouchChannel(
                    channel = channel,
                    input = input,
                    lastHostFocusGainUptimeMs = lastHostFocusGainUptimeMs::get,
                )
            }

            try {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    if (size.width <= 0 || size.height <= 0) return@awaitEachGesture

                    val tracker = StreamTouchTracker(viewConfiguration.touchSlop, input.controlVersion)
                    val holdStartedAt = SystemClock.uptimeMillis()
                    tracker.onDown(
                        id = down.id.value,
                        x = down.position.x,
                        y = down.position.y,
                        width = size.width,
                        height = size.height,
                        downTimeMs = down.uptimeMillis,
                    )

                    var finishedCleanly = false
                    try {
                        while (tracker.hasActivePointers) {
                            val event = if (!tracker.isDownFlushed) {
                                val elapsed = (SystemClock.uptimeMillis() - holdStartedAt).coerceAtLeast(0L)
                                val remainMs = (HOLD_FLUSH_MS - elapsed).coerceAtLeast(1L)
                                withTimeoutOrNull(remainMs) { awaitPointerEvent() }
                            } else {
                                awaitPointerEvent()
                            }

                            if (event == null) {
                                tracker.flushPendingDown(SystemClock.uptimeMillis())?.let { channel.trySend(it) }
                                continue
                            }

                            if (size.width <= 0 || size.height <= 0) break
                            val changes = event.changes
                            val samples = changes.map { c ->
                                PointerSample(
                                    id = c.id.value,
                                    x = c.position.x,
                                    y = c.position.y,
                                    pressed = c.pressed,
                                    canceled = c.isConsumed,
                                )
                            }
                            changes.forEach { if (!it.isConsumed) it.consume() }
                            val eventTime = changes.maxOfOrNull { it.uptimeMillis } ?: SystemClock.uptimeMillis()

                            val packets = tracker.onPointerEvent(
                                changes = samples,
                                width = size.width,
                                height = size.height,
                                eventTimeMs = eventTime,
                            )

                            for (pkt in packets) {
                                channel.trySend(pkt)
                                val maskedAction = pkt.action and MotionEvent.ACTION_MASK
                                if (maskedAction == MotionEvent.ACTION_UP || maskedAction == MotionEvent.ACTION_CANCEL) {
                                    finishedCleanly = true
                                }
                            }
                            if (samples.any { it.canceled }) {
                                finishedCleanly = true
                                break
                            }
                        }
                    } finally {
                        if (!finishedCleanly && tracker.hasActivePointers) {
                            tracker.cancelRemaining(SystemClock.uptimeMillis())?.let { channel.trySend(it) }
                        }
                    }
                }
            } finally {
                channel.close()
                worker.cancel()
            }
        }
    }
}
