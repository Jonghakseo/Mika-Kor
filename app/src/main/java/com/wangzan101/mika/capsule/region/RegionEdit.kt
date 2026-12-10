// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.capsule.region

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Holding the camera button: once the hold reaches its time and counts as a long press, releasing no longer counts as a short press. */
internal class CameraPress(private val slopPx: Float) {
    enum class Phase { Idle, Down, Long, Drag }
    enum class Release { Click, Ignore }

    var phase: Phase = Phase.Idle
        private set

    fun down() {
        phase = Phase.Down
    }

    fun move(dist: Float): Phase {
        if (phase == Phase.Down && dist > slopPx) phase = Phase.Drag
        return phase
    }

    /** Only counts as a long press while still pressed and not slid away, and only once. */
    fun longPress(): Boolean {
        if (phase != Phase.Down) return false
        phase = Phase.Long
        return true
    }

    fun up(): Release {
        val click = phase == Phase.Down
        phase = Phase.Idle
        return if (click) Release.Click else Release.Ignore
    }

    fun cancel() {
        phase = Phase.Idle
    }
}

/** Selection demo: draw one corner diagonally, pause about one second, then fade out. Played only this once. */
internal object HintMotion {
    const val DRAW_MS = 900L
    const val PAUSE_MS = 1000L
    const val FADE_MS = 400L
    const val TOTAL_MS = DRAW_MS + PAUSE_MS + FADE_MS
    const val START_X = 0.239f
    const val START_Y = 0.321f
    const val END_X = 0.761f
    const val END_Y = 0.551f

    fun frame(elapsedMs: Long, viewW: Int, viewH: Int): HintFrame? {
        if (elapsedMs < 0 || viewW <= 0 || viewH <= 0 || elapsedMs >= TOTAL_MS) return null
        val sx = viewW * START_X
        val sy = viewH * START_Y
        val ex = viewW * END_X
        val ey = viewH * END_Y
        val drawT = elapsedMs.coerceAtMost(DRAW_MS).toFloat() / DRAW_MS
        val eased = 1f - (1f - drawT) * (1f - drawT) * (1f - drawT)
        val x = sx + (ex - sx) * eased
        val y = sy + (ey - sy) * eased
        val opacity = if (elapsedMs <= DRAW_MS + PAUSE_MS) 1f
        else 1f - (elapsedMs - DRAW_MS - PAUSE_MS).toFloat() / FADE_MS
        return HintFrame(
            left = min(sx, x),
            top = min(sy, y),
            right = max(sx, x).coerceAtLeast(min(sx, x) + HINT_MIN),
            bottom = max(sy, y).coerceAtLeast(min(sy, y) + HINT_MIN),
            opacity = opacity.coerceIn(0f, 1f),
            fingerX = x,
            fingerY = y,
        )
    }

    private const val HINT_MIN = 8f
}

internal data class HintFrame(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val opacity: Float,
    val fingerX: Float,
    val fingerY: Float,
)

/** Mosaic is a top-level redaction tool. Mark holds box, circle and arrow. Smear is no longer offered. */
internal enum class RegionTool { Mosaic, Box, Oval, Smear, Arrow, Text }

/** Mark's pop-up: box, circle, arrow. No smear. */
internal val editorMarkTools = listOf(RegionTool.Box, RegionTool.Oval, RegionTool.Arrow)

internal enum class RegionStage { Hint, Idle, Dragging, Selected, Editing }

/**
 * Before selecting and while dragging there is only Cancel. After release: Redraw, Edit, Done.
 * Edit switches to Mosaic, Mark, Text, Undo, Done; Mark pops up Box, Circle and Arrow above it.
 */
internal enum class RegionChrome { None, Actions, Tools }

internal enum class BoxHandle { Create, Move, N, S, E, W, NE, NW, SE, SW, Start, End, Body }

internal sealed class RegionMark {
    data class Mosaic(val points: List<Pair<Float, Float>>, val radius: Float) : RegionMark()
    data class Box(val rect: PxRect) : RegionMark()
    data class Oval(val rect: PxRect) : RegionMark()
    data class Smear(val points: List<Pair<Float, Float>>, val radius: Float) : RegionMark()
    data class Arrow(val x1: Float, val y1: Float, val x2: Float, val y2: Float) : RegionMark()
    data class Label(val text: String, val bounds: PxRect, val fontPx: Float = bounds.height * 0.85f) : RegionMark()
}

/** A null [tool] means dragging out the selection; only with a tool is it annotating inside the selection. */
internal data class RegionDrag(
    val tool: RegionTool?,
    val handle: BoxHandle,
    val startX: Float,
    val startY: Float,
    val origin: PxRect?,
    val x: Float,
    val y: Float,
    val points: List<Pair<Float, Float>> = emptyList(),
    val markIndex: Int? = null,
    val baseMark: RegionMark? = null,
    /** Tapped on already selected text; input opens only after release. */
    val retap: Boolean = false,
)

internal data class EditorModel(
    val bitmapW: Int,
    val bitmapH: Int,
    val selection: PxRect? = null,
    val marks: List<RegionMark> = emptyList(),
    val drag: RegionDrag? = null,
    /** Index of the text being typed. An empty string is not committed yet and is dropped when leaving. */
    val editing: Int? = null,
    val selected: Int? = null,
) {
    val bounds: PxRect get() = PxRect(0, 0, bitmapW, bitmapH)

    fun canConfirm(minPx: Int = MIN_CONFIRM): Boolean {
        val s = selection ?: return false
        return s.width >= minPx && s.height >= minPx && s.l >= 0 && s.t >= 0 && s.r <= bitmapW && s.b <= bitmapH
    }
}

/** The selection used on confirm. Not given when too small, and the selection is never quietly enlarged. */
internal fun confirmedCrop(model: EditorModel, minPx: Int = MIN_CONFIRM): PxRect? =
    model.selection?.takeIf { model.canConfirm(minPx) }

internal data class RegionEdit(val crop: PxRect, val marks: List<RegionMark>)

/** Done puts it in the pending image, cancel goes back to the original draft. Neither path sends. */
internal enum class RegionDelivery { Restore, Pending }

internal fun regionDelivery(edit: RegionEdit?): RegionDelivery {
    val crop = edit?.crop ?: return RegionDelivery.Restore
    if (crop.width < MIN_CONFIRM || crop.height < MIN_CONFIRM) return RegionDelivery.Restore
    return RegionDelivery.Pending
}

/**
 * The existing text and pending screenshot in the card: cancel leaves them as is, confirm only swaps in the new selection.
 * A null [screenToken] means there was no pending image; a non-null replacement means switching to this one.
 */
internal data class RegionInputState(val draft: String, val open: Boolean, val screenToken: String?)

internal fun regionInputAfter(previous: RegionInputState, replacement: String?): RegionInputState =
    if (replacement == null) previous else previous.copy(screenToken = replacement)

/**
 * How to attach back to the conversation after region capture.
 * Long press on the arc's "Ask about this screen" ([fromAskScreen]): only confirming opens the [launchTarget] card and attaches the selection;
 * cancelling attaches nothing, opens no card and does not reopen the arc. The camera in a typing card: always stays on the current card, and cancelling restores the existing input.
 */
internal enum class RegionCaptureAttach { RestoreCard, StageOnCard, OpenTarget, None }

internal data class RegionCaptureFinish(val attach: RegionCaptureAttach, val reopenInput: Boolean)

internal fun regionCaptureFinish(
    fromAskScreen: Boolean, confirmed: Boolean, cardOpen: Boolean, inputOpen: Boolean,
): RegionCaptureFinish = when {
    fromAskScreen && confirmed -> RegionCaptureFinish(RegionCaptureAttach.OpenTarget, reopenInput = true)
    fromAskScreen -> RegionCaptureFinish(RegionCaptureAttach.None, reopenInput = false)
    confirmed -> RegionCaptureFinish(RegionCaptureAttach.StageOnCard, reopenInput = cardOpen && inputOpen)
    else -> RegionCaptureFinish(RegionCaptureAttach.RestoreCard, reopenInput = cardOpen && inputOpen)
}

/**
 * Interaction after the freeze. The sample animation plays only once on entry, stops at the first tap, and does not replay on redraw.
 * The bottom actions appear only after the finger releases the selection.
 */
internal data class RegionFlow(
    val stage: RegionStage = RegionStage.Hint,
    val model: EditorModel,
    val tool: RegionTool? = null,
    val markMenu: Boolean = false,
    val hintConsumed: Boolean = false,
    val history: List<List<RegionMark>> = emptyList(),
    /** The currently selected shape has already recorded one "before the change" snapshot. Further drags within the same selection do not record another step. */
    val reshaping: Boolean = false,
    /** Mosaic brush thickness, 0 is the thinnest, 1 the thickest. */
    val brush: Float = 0.5f,
    /** Initial font size of a new text box, in screenshot pixels. Once an anchor is dragged, the box height decides it instead. */
    val labelPx: Int = 48,
) {
    val canUndo: Boolean get() = history.isNotEmpty()
    val chrome: RegionChrome
        get() = when (stage) {
            RegionStage.Selected -> RegionChrome.Actions
            RegionStage.Editing -> RegionChrome.Tools
            RegionStage.Hint, RegionStage.Idle, RegionStage.Dragging -> RegionChrome.None
        }

    fun hintFrame(elapsedMs: Long, viewW: Int, viewH: Int): HintFrame? =
        if (stage == RegionStage.Hint) HintMotion.frame(elapsedMs, viewW, viewH) else null

    fun afterHintClock(elapsedMs: Long, viewW: Int, viewH: Int): RegionFlow {
        if (stage != RegionStage.Hint) return this
        if (HintMotion.frame(elapsedMs, viewW, viewH) != null) return this
        return copy(stage = RegionStage.Idle, hintConsumed = true)
    }

    /** When the system has turned animations off, stop directly at the blank overlay and do not play it later. */
    fun skipHint(): RegionFlow =
        if (stage == RegionStage.Hint) copy(stage = RegionStage.Idle, hintConsumed = true) else this

    fun pointerDown(map: FrameMap, vx: Float, vy: Float, handlePx: Float): RegionFlow {
        val base = if (stage == RegionStage.Hint) copy(stage = RegionStage.Idle, hintConsumed = true) else this
        return when (base.stage) {
            RegionStage.Hint -> base
            RegionStage.Idle, RegionStage.Dragging -> base.beginSelection(map, vx, vy)
            RegionStage.Selected -> base.adjustOrReselect(map, vx, vy, handlePx)
            RegionStage.Editing -> base.beginMark(map, vx, vy, handlePx)
        }
    }

    fun pointerMove(map: FrameMap, vx: Float, vy: Float): RegionFlow {
        val drag = model.drag ?: return this
        val (bx, by) = map.viewToBitmapClamped(vx, vy)
        val free = drag.markIndex != null && freeMove(drag.handle, drag.baseMark)
        val (x, y) = if (drag.tool != null && drag.origin != null && !free) clampPoint(bx, by, drag.origin) else bx to by
        if (drag.markIndex != null) return moveExisting(drag, x, y)
        val points = if (drag.tool == RegionTool.Mosaic || drag.tool == RegionTool.Smear) drag.points + (x to y) else drag.points
        val next = drag.copy(x = x, y = y, points = points)
        val selection = if (drag.tool == null) boxFromDrag(next, model.bounds) else model.selection
        return copy(model = model.copy(drag = next, selection = selection))
    }

    fun pointerUp(map: FrameMap): RegionFlow {
        val drag = model.drag ?: return this
        return if (drag.tool == null) finishSelection(map, drag) else finishMark(drag)
    }

    /** Clear the selection and the marks and return to the overlay that can be dragged again. Does not replay the sample. */
    fun redraw(): RegionFlow = copy(
        stage = RegionStage.Idle,
        tool = null,
        markMenu = false,
        hintConsumed = true,
        history = emptyList(),
        reshaping = false,
        model = model.copy(selection = null, marks = emptyList(), drag = null, editing = null, selected = null),
    )

    /** Leave the frozen full screen and edit only this selection. This edit starts with no marks, mosaic by default. */
    fun edit(): RegionFlow =
        if (stage != RegionStage.Selected && stage != RegionStage.Editing) this
        else copy(
            stage = RegionStage.Editing,
            tool = RegionTool.Mosaic,
            markMenu = false,
            history = if (stage == RegionStage.Editing) history else emptyList(),
            reshaping = if (stage == RegionStage.Editing) reshaping else false,
            model = if (stage == RegionStage.Editing) model else model.copy(marks = emptyList(), drag = null, editing = null, selected = null),
        )

    /** Discard this edit's marks and return to the selection result. Does not leave the region screenshot and does not replay the sample. */
    fun discardEdit(): RegionFlow =
        if (stage != RegionStage.Editing) this
        else copy(
            stage = RegionStage.Selected,
            tool = null,
            markMenu = false,
            history = emptyList(),
            reshaping = false,
            model = model.copy(marks = emptyList(), drag = null, editing = null, selected = null),
        )

    /** Undo one step: one stroke, or a whole move/resize within the same selection. */
    fun undo(): RegionFlow {
        if (stage != RegionStage.Editing || history.isEmpty()) return this
        return copy(
            history = history.dropLast(1),
            reshaping = false,
            markMenu = false,
            model = model.copy(marks = history.last(), drag = null, editing = null, selected = null),
        )
    }

    fun setBrush(value: Float): RegionFlow =
        if (stage != RegionStage.Editing) this else copy(brush = value.coerceIn(0f, 1f))

    fun withLabelPx(px: Int): RegionFlow {
        val next = px.coerceAtLeast(8)
        return if (next == labelPx) this else copy(labelPx = next)
    }

    fun toggleMarkMenu(): RegionFlow {
        if (stage != RegionStage.Editing) return this
        val settled = endTyping()
        return settled.copy(
            markMenu = !settled.markMenu,
            reshaping = false,
            model = settled.model.copy(selected = null, drag = null, editing = null),
        )
    }

    fun pick(next: RegionTool): RegionFlow {
        if (stage != RegionStage.Editing) return this
        val settled = endTyping()
        return settled.copy(
            tool = next,
            markMenu = false,
            reshaping = false,
            model = settled.model.copy(drag = null, editing = null, selected = null),
        )
    }

    /** The keyboard was hidden. A box without a single character is not kept. */
    fun finishTyping(): RegionFlow = if (stage != RegionStage.Editing) this else endTyping()

    fun typeText(value: String): RegionFlow {
        if (stage != RegionStage.Editing) return this
        val index = model.editing ?: return this
        val label = model.marks.getOrNull(index) as? RegionMark.Label ?: return this
        val selection = model.selection ?: return this
        val marks = model.marks.toMutableList()
        marks[index] = reflowLabel(label, value, selection)
        return copy(model = model.copy(marks = marks))
    }

    /** The marks used on finish. Empty text boxes do not go into the image. */
    fun exportMarks(): List<RegionMark> {
        val settled = if (stage == RegionStage.Editing) endTyping() else this
        return settled.model.marks.filter { it !is RegionMark.Label || it.text.isNotBlank() }
    }

    fun previewMosaic(): RegionMark.Mosaic? {
        val drag = model.drag ?: return null
        if (drag.tool != RegionTool.Mosaic || drag.markIndex != null || drag.points.isEmpty()) return null
        val crop = drag.origin ?: return null
        return RegionMark.Mosaic(drag.points, brushRadius(brush, crop))
    }

    fun previewBox(): PxRect? = previewRect(RegionTool.Box)

    fun previewOval(): PxRect? = previewRect(RegionTool.Oval)

    fun previewArrow(): RegionMark.Arrow? {
        val drag = model.drag ?: return null
        if (drag.markIndex != null || drag.tool != RegionTool.Arrow) return null
        return RegionMark.Arrow(drag.startX, drag.startY, drag.x, drag.y)
    }

    fun previewSmear(): RegionMark.Smear? {
        val drag = model.drag ?: return null
        if (drag.tool != RegionTool.Smear || drag.points.isEmpty()) return null
        val radius = drag.origin?.let(::smearRadius) ?: return null
        return RegionMark.Smear(drag.points, radius)
    }

    private fun beginSelection(map: FrameMap, vx: Float, vy: Float): RegionFlow {
        val (x, y) = map.viewToBitmap(vx, vy) ?: return this
        val drag = RegionDrag(null, BoxHandle.Create, x, y, null, x, y)
        return copy(
            stage = RegionStage.Dragging,
            tool = null,
            markMenu = false,
            model = model.copy(drag = drag, selection = boxFromDrag(drag, model.bounds), editing = null),
        )
    }

    private fun adjustOrReselect(map: FrameMap, vx: Float, vy: Float, handlePx: Float): RegionFlow {
        val sel = model.selection ?: return beginSelection(map, vx, vy)
        val handle = hitBox(sel, map, vx, vy, handlePx)
        if (handle == BoxHandle.Create) return beginSelection(map, vx, vy)
        val (x, y) = map.viewToBitmapClamped(vx, vy)
        return copy(
            stage = RegionStage.Dragging,
            markMenu = false,
            model = model.copy(drag = RegionDrag(null, handle, x, y, sel, x, y), editing = null),
        )
    }

    private fun beginMark(map: FrameMap, vx: Float, vy: Float, handlePx: Float): RegionFlow {
        val closingBlank = model.editing?.let { index ->
            val label = model.marks.getOrNull(index) as? RegionMark.Label
            label == null || label.text.isBlank()
        } == true
        val settled = endTyping()
        val selection = settled.model.selection ?: return settled.copy(markMenu = false)
        // For a selected mark, check its handles first: a text box's move handle sits above the box top and falls outside the selection when close to the selection's top edge
        settled.model.selected?.let { index ->
            val mark = settled.model.marks.getOrNull(index) ?: return@let
            val handle = hitMark(mark, map, vx, vy, handlePx) ?: return@let
            val (bx, by) = map.viewToBitmapClamped(vx, vy)
            val (x, y) = if (freeMove(handle, mark)) bx to by else clampPoint(bx, by, selection)
            return settled.startTransform(selection, index, mark, handle, x, y)
        }
        val raw = map.viewToBitmap(vx, vy) ?: return settled.closeSelection()
        if (!selection.contains(raw.first.toInt(), raw.second.toInt())) return settled.closeSelection()
        val (x, y) = clampPoint(raw.first, raw.second, selection)
        val hit = hitTopShape(settled.model.marks, map, vx, vy, handlePx)
        if (hit != null) {
            val (index, handle) = hit
            return settled.startTransform(selection, index, settled.model.marks[index], handle, x, y)
        }
        val active = settled.tool ?: return settled.closeSelection()
        if (active == RegionTool.Text && (settled.model.selected != null || closingBlank)) {
            return settled.copy(reshaping = false, markMenu = false, model = settled.model.copy(selected = null, drag = null))
        }
        val points = if (active == RegionTool.Mosaic || active == RegionTool.Smear) listOf(x to y) else emptyList()
        return settled.copy(
            markMenu = false,
            reshaping = false,
            model = settled.model.copy(
                selected = null,
                drag = RegionDrag(active, BoxHandle.Create, x, y, selection, x, y, points),
                editing = null,
            ),
        )
    }

    /** An empty box being typed into is dropped, and the step recorded for it is undone. A box with text only closes the keyboard. */
    private fun endTyping(): RegionFlow {
        val index = model.editing ?: return this
        val label = model.marks.getOrNull(index) as? RegionMark.Label
        if (label == null) return copy(model = model.copy(editing = null))
        if (label.text.isNotBlank()) return copy(model = model.copy(editing = null))
        val marks = model.marks.filterIndexed { i, _ -> i != index }
        val nextHistory = if (history.lastOrNull() == marks) history.dropLast(1) else history
        val selected = model.selected?.let { sel ->
            when {
                sel == index -> null
                sel > index -> sel - 1
                else -> sel
            }
        }
        return copy(
            history = nextHistory,
            reshaping = false,
            model = model.copy(marks = marks, editing = null, selected = selected, drag = null),
        )
    }

    private fun closeSelection(): RegionFlow =
        copy(markMenu = false, reshaping = false, model = model.copy(selected = null, drag = null))

    private fun startTransform(selection: PxRect, index: Int, mark: RegionMark, handle: BoxHandle, x: Float, y: Float): RegionFlow =
        copy(
            markMenu = false,
            reshaping = reshaping && model.selected == index,
            model = model.copy(
                selected = index,
                editing = null,
                drag = RegionDrag(
                    toolOf(mark), handle, x, y, selection, x, y,
                    markIndex = index,
                    baseMark = mark,
                    retap = model.selected == index && mark is RegionMark.Label && handle == BoxHandle.Body,
                ),
            ),
        )

    private fun moveExisting(drag: RegionDrag, x: Float, y: Float): RegionFlow {
        val index = drag.markIndex ?: return this
        val base = drag.baseMark ?: return this
        val selection = drag.origin ?: model.selection ?: return this
        val moved = transformMark(base, drag, x, y, selection) ?: return copy(model = model.copy(drag = drag.copy(x = x, y = y)))
        val changed = moved != base
        val history = if (changed && !reshaping) history + listOf(model.marks) else history
        val marks = model.marks.toMutableList()
        if (index in marks.indices) marks[index] = moved
        return copy(
            history = history,
            reshaping = reshaping || changed,
            model = model.copy(marks = marks, drag = drag.copy(x = x, y = y)),
        )
    }

    private fun finishSelection(map: FrameMap, drag: RegionDrag): RegionFlow {
        val rect = boxFromDrag(drag, model.bounds).takeIf { it.width >= 2 && it.height >= 2 }
        val fresh = drag.handle == BoxHandle.Create
        if (rect == null || rect.width < MIN_CONFIRM || rect.height < MIN_CONFIRM || (fresh && !viewLarge(map, rect))) {
            return copy(
                stage = RegionStage.Idle,
                tool = null,
                markMenu = false,
                model = model.copy(selection = null, marks = emptyList(), drag = null, editing = null),
            )
        }
        return copy(
            stage = RegionStage.Selected,
            tool = null,
            markMenu = false,
            model = model.copy(selection = rect, marks = if (fresh) emptyList() else model.marks, drag = null, editing = null),
        )
    }

    private fun finishMark(drag: RegionDrag): RegionFlow {
        if (drag.markIndex != null) {
            val moved = hypot(drag.x - drag.startX, drag.y - drag.startY) > TEXT_TAP_PX
            val editing = if (!moved && drag.retap) drag.markIndex else null
            return copy(model = model.copy(drag = null, editing = editing))
        }
        if (drag.tool == RegionTool.Text) {
            val selection = drag.origin
            val tap = hypot(drag.x - drag.startX, drag.y - drag.startY) <= TEXT_TAP_PX
            if (!tap || selection == null) return copy(model = model.copy(drag = null))
            return openText(drag.startX, drag.startY, selection)
        }
        val selection = drag.origin
        val before = model.marks
        val added: RegionMark? = when (drag.tool) {
            RegionTool.Mosaic -> {
                val box = selection ?: return copy(model = model.copy(drag = null))
                if (pathLength(drag.points) < MIN_MARK) null
                else RegionMark.Mosaic(drag.points, brushRadius(brush, box))
            }
            RegionTool.Box -> markedOne(drag, selection)?.let { RegionMark.Box(it) }
            RegionTool.Oval -> markedOne(drag, selection)?.let { RegionMark.Oval(it) }
            RegionTool.Smear -> {
                val box = selection ?: return copy(model = model.copy(drag = null))
                if (pathLength(drag.points) < MIN_MARK) null
                else RegionMark.Smear(drag.points, smearRadius(box))
            }
            RegionTool.Arrow -> {
                val far = hypot(drag.x - drag.startX, drag.y - drag.startY) >= MIN_MARK
                if (far) RegionMark.Arrow(drag.startX, drag.startY, drag.x, drag.y) else null
            }
            RegionTool.Text, null -> null
        }
        if (added == null) return copy(model = model.copy(drag = null))
        val marks = before + added
        val keepSelected = added is RegionMark.Box || added is RegionMark.Oval || added is RegionMark.Arrow
        return copy(
            history = history + listOf(before),
            reshaping = false,
            model = model.copy(marks = marks, drag = null, editing = null, selected = if (keepSelected) marks.lastIndex else null),
        )
    }

    private fun openText(x: Float, y: Float, selection: PxRect): RegionFlow {
        val font = labelPx.toFloat().coerceAtLeast(8f)
        val bounds = newLabelBounds(x, y, font, selection) ?: return copy(model = model.copy(drag = null))
        val before = model.marks
        val marks = before + RegionMark.Label("", bounds, font)
        return copy(
            history = history + listOf(before),
            reshaping = false,
            markMenu = false,
            model = model.copy(
                marks = marks,
                drag = null,
                selected = marks.lastIndex,
                editing = marks.lastIndex,
            ),
        )
    }

    private fun markedOne(drag: RegionDrag, selection: PxRect?): PxRect? =
        rectInside(drag, selection)?.takeIf { it.width >= MIN_MARK && it.height >= MIN_MARK }

    private fun previewRect(tool: RegionTool): PxRect? {
        val drag = model.drag ?: return null
        if (drag.markIndex != null || drag.tool != tool) return null
        return rectInside(drag, drag.origin)
    }

    companion object {
        fun start(bitmapW: Int, bitmapH: Int) = RegionFlow(model = EditorModel(bitmapW, bitmapH))
    }
}

internal fun brushRadius(fraction: Float, crop: PxRect): Float {
    val side = min(crop.width, crop.height).toFloat()
    val minR = (side * 0.012f).coerceAtLeast(3f)
    val maxR = (side * 0.16f).coerceAtLeast(minR + 8f)
    return minR + (maxR - minR) * fraction.coerceIn(0f, 1f)
}

internal data class ArrowHead(val tipX: Float, val tipY: Float, val leftX: Float, val leftY: Float, val rightX: Float, val rightY: Float)

/** The triangular arrowhead at the arrow's end. The two base points stand off the shaft, so it is not drawn as a straight line. */
internal fun arrowHead(x1: Float, y1: Float, x2: Float, y2: Float, length: Float = 28f): ArrowHead? {
    val dx = x2 - x1
    val dy = y2 - y1
    val len = hypot(dx, dy)
    if (len < 1f) return null
    val ux = dx / len
    val uy = dy / len
    val head = length.coerceAtMost(len * 0.45f).coerceAtLeast(8f)
    val spread = head * 0.55f
    return ArrowHead(
        tipX = x2,
        tipY = y2,
        leftX = x2 - ux * head - uy * spread,
        leftY = y2 - uy * head + ux * spread,
        rightX = x2 - ux * head + uy * spread,
        rightY = y2 - uy * head - ux * spread,
    )
}

private fun toolOf(mark: RegionMark): RegionTool? = when (mark) {
    is RegionMark.Mosaic -> RegionTool.Mosaic
    is RegionMark.Box -> RegionTool.Box
    is RegionMark.Oval -> RegionTool.Oval
    is RegionMark.Smear -> RegionTool.Smear
    is RegionMark.Arrow -> RegionTool.Arrow
    is RegionMark.Label -> RegionTool.Text
}

private fun transformMark(base: RegionMark, drag: RegionDrag, x: Float, y: Float, bounds: PxRect): RegionMark? {
    val dx = x - drag.startX
    val dy = y - drag.startY
    return when (base) {
        is RegionMark.Box -> RegionMark.Box(transformRect(base.rect, drag, x, y, bounds))
        is RegionMark.Oval -> RegionMark.Oval(transformRect(base.rect, drag, x, y, bounds))
        is RegionMark.Arrow -> when (drag.handle) {
            BoxHandle.Start -> RegionMark.Arrow(x, y, base.x2, base.y2)
            BoxHandle.End -> RegionMark.Arrow(base.x1, base.y1, x, y)
            else -> RegionMark.Arrow(base.x1 + dx, base.y1 + dy, base.x2 + dx, base.y2 + dy)
        }
        is RegionMark.Label -> transformLabel(base, drag, x, y, bounds)
        else -> null
    }
}

private fun transformRect(origin: PxRect, drag: RegionDrag, x: Float, y: Float, bounds: PxRect): PxRect = when (drag.handle) {
    BoxHandle.Move -> {
        val dx = (x - drag.startX).roundToInt().coerceIn(bounds.l - origin.l, bounds.r - origin.r)
        val dy = (y - drag.startY).roundToInt().coerceIn(bounds.t - origin.t, bounds.b - origin.b)
        PxRect(origin.l + dx, origin.t + dy, origin.r + dx, origin.b + dy)
    }
    else -> resize(origin, drag.handle, x, y, bounds)
}

internal fun hitMark(mark: RegionMark, map: FrameMap, vx: Float, vy: Float, handlePx: Float): BoxHandle? = when (mark) {
    is RegionMark.Box -> hitBox(mark.rect, map, vx, vy, handlePx).takeUnless { it == BoxHandle.Create }
    is RegionMark.Oval -> hitBox(mark.rect, map, vx, vy, handlePx).takeUnless { it == BoxHandle.Create }
    is RegionMark.Arrow -> hitArrow(mark, map, vx, vy, handlePx)
    is RegionMark.Label -> hitLabel(mark, map, vx, vy, handlePx)
    else -> null
}

private fun hitTopShape(marks: List<RegionMark>, map: FrameMap, vx: Float, vy: Float, handlePx: Float): Pair<Int, BoxHandle>? {
    for (index in marks.indices.reversed()) {
        val handle = hitMark(marks[index], map, vx, vy, handlePx) ?: continue
        if (handle == BoxHandle.Move || handle == BoxHandle.Start || handle == BoxHandle.End) return index to handle
        return index to handle
    }
    return null
}

private fun hitArrow(mark: RegionMark.Arrow, map: FrameMap, vx: Float, vy: Float, handlePx: Float): BoxHandle? {
    val (x1, y1) = map.bitmapToView(mark.x1, mark.y1)
    val (x2, y2) = map.bitmapToView(mark.x2, mark.y2)
    if (hypot(vx - x2, vy - y2) <= handlePx) return BoxHandle.End
    if (hypot(vx - x1, vy - y1) <= handlePx) return BoxHandle.Start
    if (segmentDistance(vx, vy, x1, y1, x2, y2) <= handlePx) return BoxHandle.Move
    return null
}

private fun segmentDistance(px: Float, py: Float, x1: Float, y1: Float, x2: Float, y2: Float): Float {
    val dx = x2 - x1
    val dy = y2 - y1
    val len2 = dx * dx + dy * dy
    if (len2 <= 1f) return hypot(px - x1, py - y1)
    val t = (((px - x1) * dx + (py - y1) * dy) / len2).coerceIn(0f, 1f)
    return hypot(px - (x1 + dx * t), py - (y1 + dy * t))
}

internal fun smearRadius(selection: PxRect): Float {
    val side = min(selection.width, selection.height).toFloat()
    return (side / 18f).coerceIn(10f, 36f)
}

internal fun hitBox(sel: PxRect, map: FrameMap, vx: Float, vy: Float, handlePx: Float): BoxHandle {
    val v = map.viewRectOf(sel)
    val corners = listOf(
        BoxHandle.NW to (v.l to v.t),
        BoxHandle.NE to (v.r to v.t),
        BoxHandle.SW to (v.l to v.b),
        BoxHandle.SE to (v.r to v.b),
    )
    corners.firstOrNull { (_, point) ->
        hypot(vx - point.first, vy - point.second) <= handlePx
    }?.let { return it.first }
    val withinY = vy in (v.t - handlePx)..(v.b + handlePx)
    val withinX = vx in (v.l - handlePx)..(v.r + handlePx)
    if (withinY && kotlin.math.abs(vx - v.l) <= handlePx) return BoxHandle.W
    if (withinY && kotlin.math.abs(vx - v.r) <= handlePx) return BoxHandle.E
    if (withinX && kotlin.math.abs(vy - v.t) <= handlePx) return BoxHandle.N
    if (withinX && kotlin.math.abs(vy - v.b) <= handlePx) return BoxHandle.S
    if (vx in v.l..v.r && vy in v.t..v.b) return BoxHandle.Move
    return BoxHandle.Create
}

/** The font size is a property of the text itself and does not follow the box height. Preview and export read the same number. */
internal fun labelFontPx(label: RegionMark.Label): Float = label.fontPx.coerceAtLeast(1f)

internal fun charWidth(ch: Char, font: Float): Float =
    if (ch == '\n') 0f else if (ch.code >= CJK_START) font else font * 0.55f

/** Wrap lines by character width. When the box and the font size scale by the same ratio, the wrap positions stay the same. */
internal fun wrapText(text: String, fontPx: Float, innerWidth: Float): List<String> {
    if (text.isEmpty()) return emptyList()
    val limit = innerWidth.coerceAtLeast(1f)
    val lines = mutableListOf<String>()
    var line = ""
    var width = 0f
    for (ch in text) {
        if (ch == '\n') {
            lines.add(line)
            line = ""
            width = 0f
            continue
        }
        val w = charWidth(ch, fontPx)
        if (line.isNotEmpty() && width + w > limit) {
            lines.add(line)
            line = ch.toString()
            width = w
        } else {
            line += ch
            width += w
        }
    }
    lines.add(line)
    return lines
}

internal data class LabelRun(val text: String, val x: Float, val baseline: Float)

/**
 * Layout of the text inside the box. Lines outside the box are not returned; a line touching the bottom edge is still returned and clipped to the box when drawn.
 * The edit preview and the final export both use this result.
 */
internal fun layoutLabel(text: String, fontPx: Float, bounds: PxRect): List<LabelRun> {
    val font = fontPx.coerceAtLeast(1f)
    val padX = font * 0.25f
    val inner = (bounds.width - padX * 2f).coerceAtLeast(1f)
    val lineH = font * LABEL_LINE
    val top = bounds.t + font * 0.2f
    return wrapText(text, font, inner).mapIndexedNotNull { index, line ->
        val baseline = top + font * 0.85f + index * lineH
        val lineTop = baseline - font * 0.85f
        if (lineTop >= bounds.b) null else LabelRun(line, bounds.l + padX, baseline)
    }
}

internal fun layoutLabel(label: RegionMark.Label): List<LabelRun> =
    layoutLabel(label.text, labelFontPx(label), label.bounds)

/** The move handle sits above the box top, apart from the anchor at the midpoint of the top edge. */
internal fun labelGrip(view: ViewRect, handlePx: Float): Pair<Float, Float> {
    val cx = (view.l + view.r) / 2f
    return cx to (view.t - handlePx * 1.8f)
}

internal fun hitLabel(mark: RegionMark.Label, map: FrameMap, vx: Float, vy: Float, handlePx: Float): BoxHandle? {
    val v = map.viewRectOf(mark.bounds)
    val grip = labelGrip(v, handlePx)
    if (hypot(vx - grip.first, vy - grip.second) <= handlePx * 0.65f) return BoxHandle.Move
    val corners = listOf(
        BoxHandle.NW to (v.l to v.t),
        BoxHandle.NE to (v.r to v.t),
        BoxHandle.SW to (v.l to v.b),
        BoxHandle.SE to (v.r to v.b),
    )
    corners.firstOrNull { (_, point) -> hypot(vx - point.first, vy - point.second) <= handlePx }?.let { return it.first }
    val withinY = vy in (v.t - handlePx)..(v.b + handlePx)
    val withinX = vx in (v.l - handlePx)..(v.r + handlePx)
    if (withinY && kotlin.math.abs(vx - v.l) <= handlePx) return BoxHandle.W
    if (withinY && kotlin.math.abs(vx - v.r) <= handlePx) return BoxHandle.E
    if (withinX && kotlin.math.abs(vy - v.t) <= handlePx) return BoxHandle.N
    if (withinX && kotlin.math.abs(vy - v.b) <= handlePx) return BoxHandle.S
    if (vx in v.l..v.r && vy in v.t..v.b) return BoxHandle.Body
    return null
}

internal fun newLabelBounds(x: Float, y: Float, fontPx: Float, limit: PxRect): PxRect? {
    val font = fontPx.coerceAtLeast(8f)
    val height = (font * (0.35f + LABEL_LINE)).roundToInt().coerceAtLeast(8)
    val width = (font * 6f).roundToInt().coerceAtLeast(height)
    val left = x.roundToInt() - width / 2
    val top = y.roundToInt() - height / 2
    return shiftInside(PxRect(left, top, left + width, top + height), limit)
}

internal fun reflowLabel(label: RegionMark.Label, text: String, limit: PxRect): RegionMark.Label {
    val bounds = shiftInside(label.bounds, limit) ?: label.bounds
    return label.copy(text = text, bounds = bounds)
}

private fun transformLabel(base: RegionMark.Label, drag: RegionDrag, x: Float, y: Float, limit: PxRect): RegionMark.Label {
    val origin = base.bounds
    return when (drag.handle) {
        BoxHandle.Move -> {
            val dx = (x - drag.startX).roundToInt().coerceIn(limit.l - origin.l, limit.r - origin.r)
            val dy = (y - drag.startY).roundToInt().coerceIn(limit.t - origin.t, limit.b - origin.b)
            base.copy(bounds = PxRect(origin.l + dx, origin.t + dy, origin.r + dx, origin.b + dy))
        }
        BoxHandle.Body -> base
        BoxHandle.E, BoxHandle.W, BoxHandle.N, BoxHandle.S ->
            base.copy(bounds = resize(origin, drag.handle, x, y, limit))
        BoxHandle.NE, BoxHandle.NW, BoxHandle.SE, BoxHandle.SW -> scaleLabel(base, drag.handle, x, y, limit)
        else -> base
    }
}

/** Corner handles scale the font size and the box by the same ratio; existing line wraps stay unchanged. */
private fun scaleLabel(base: RegionMark.Label, handle: BoxHandle, x: Float, y: Float, limit: PxRect): RegionMark.Label {
    val origin = base.bounds
    val anchorLeft = handle == BoxHandle.NE || handle == BoxHandle.SE
    val anchorTop = handle == BoxHandle.SW || handle == BoxHandle.SE
    val ax = if (anchorLeft) origin.l.toFloat() else origin.r.toFloat()
    val ay = if (anchorTop) origin.t.toFloat() else origin.b.toFloat()
    val ox = if (anchorLeft) origin.r.toFloat() else origin.l.toFloat()
    val oy = if (anchorTop) origin.b.toFloat() else origin.t.toFloat()
    val orig = hypot(ox - ax, oy - ay).coerceAtLeast(1f)
    val now = hypot(x - ax, y - ay).coerceAtLeast(8f)
    val roomW = if (anchorLeft) (limit.r - origin.l).toFloat() else (origin.r - limit.l).toFloat()
    val roomH = if (anchorTop) (limit.b - origin.t).toFloat() else (origin.b - limit.t).toFloat()
    val fit = min(roomW / origin.width.coerceAtLeast(1), roomH / origin.height.coerceAtLeast(1))
    val scale = (now / orig).coerceIn(0.35f, fit.coerceAtLeast(0.35f))
    val width = (origin.width * scale).roundToInt().coerceAtLeast(8)
    val height = (origin.height * scale).roundToInt().coerceAtLeast(8)
    val left = if (anchorLeft) origin.l else origin.r - width
    val top = if (anchorTop) origin.t else origin.b - height
    val bounds = shiftInside(PxRect(left, top, left + width, top + height), limit) ?: origin
    return base.copy(bounds = bounds, fontPx = (base.fontPx * scale).coerceAtLeast(8f))
}

internal fun shiftInside(rect: PxRect, box: PxRect): PxRect? {
    if (box.width < 4 || box.height < 4) return null
    val w = minOf(rect.width, box.width)
    val h = minOf(rect.height, box.height)
    if (w < 4 || h < 4) return null
    var l = rect.l
    var t = rect.t
    if (l < box.l) l = box.l
    if (t < box.t) t = box.t
    if (l + w > box.r) l = box.r - w
    if (t + h > box.b) t = box.b - h
    return PxRect(l, t, l + w, t + h)
}

private fun boxFromDrag(drag: RegionDrag, bounds: PxRect): PxRect = when (drag.handle) {
    BoxHandle.Create -> boxInside(drag.startX.roundToInt(), drag.startY.roundToInt(), drag.x.roundToInt(), drag.y.roundToInt(), bounds)
    BoxHandle.Move -> {
        val origin = drag.origin ?: return boxInside(drag.x.roundToInt(), drag.y.roundToInt(), drag.x.roundToInt() + 1, drag.y.roundToInt() + 1, bounds)
        val dx = (drag.x - drag.startX).roundToInt().coerceIn(bounds.l - origin.l, bounds.r - origin.r)
        val dy = (drag.y - drag.startY).roundToInt().coerceIn(bounds.t - origin.t, bounds.b - origin.b)
        PxRect(origin.l + dx, origin.t + dy, origin.r + dx, origin.b + dy)
    }
    else -> resize(drag.origin ?: bounds, drag.handle, drag.x, drag.y, bounds)
}

private fun resize(origin: PxRect, handle: BoxHandle, x: Float, y: Float, bounds: PxRect): PxRect {
    val px = x.roundToInt()
    val py = y.roundToInt()
    var l = origin.l
    var t = origin.t
    var r = origin.r
    var b = origin.b
    when (handle) {
        BoxHandle.E, BoxHandle.NE, BoxHandle.SE -> r = px
        BoxHandle.W, BoxHandle.NW, BoxHandle.SW -> l = px
        else -> Unit
    }
    when (handle) {
        BoxHandle.S, BoxHandle.SE, BoxHandle.SW -> b = py
        BoxHandle.N, BoxHandle.NE, BoxHandle.NW -> t = py
        else -> Unit
    }
    return boxInside(l, t, r, b, bounds)
}

private fun rectInside(drag: RegionDrag, bounds: PxRect?): PxRect? {
    val box = bounds ?: return null
    return boxInside(drag.startX.roundToInt(), drag.startY.roundToInt(), drag.x.roundToInt(), drag.y.roundToInt(), box)
}

private fun viewLarge(map: FrameMap, rect: PxRect): Boolean {
    val view = map.viewRectOf(rect)
    return view.r - view.l >= MIN_SELECTION_VIEW && view.b - view.t >= MIN_SELECTION_VIEW
}

/** A whole move does not confine the finger to the selection; [transformRect] / [transformLabel] keep the result inside the selection. A whole arrow move has no such clamping, so the finger is still confined. */
private fun freeMove(handle: BoxHandle, mark: RegionMark?): Boolean =
    handle == BoxHandle.Move && mark != null && mark !is RegionMark.Arrow

private fun clampPoint(x: Float, y: Float, box: PxRect): Pair<Float, Float> {
    val right = (box.r - 1).coerceAtLeast(box.l).toFloat()
    val bottom = (box.b - 1).coerceAtLeast(box.t).toFloat()
    return x.coerceIn(box.l.toFloat(), right) to y.coerceIn(box.t.toFloat(), bottom)
}

private fun pathLength(points: List<Pair<Float, Float>>): Float {
    var total = 0f
    for (i in 0 until points.lastIndex) {
        val a = points[i]
        val b = points[i + 1]
        total += hypot(b.first - a.first, b.second - a.second)
    }
    return total
}

/** A selection whose short side is below this can't be finished, to avoid cropping an empty image; the crop is never enlarged to reach it. */
internal const val MIN_CONFIRM = 8

/** A newly dragged selection counts as finished only when its short side on screen is at least this much. */
internal const val MIN_SELECTION_VIEW = 36f

private const val MIN_MARK = 8
private const val TEXT_TAP_PX = 12f
private const val CJK_START = 0x2E80
private const val LABEL_LINE = 1.25f
