// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate

import com.wangzan101.mika.core.tool.StepTimer
import com.wangzan101.mika.core.tool.ToolDispatcher
import com.wangzan101.mika.core.screen.visual.FrameDiff
import com.wangzan101.mika.core.screen.visual.FrameGrid
import com.wangzan101.mika.core.screen.visual.Recall
import com.wangzan101.mika.core.screen.visual.Shots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.roundToInt
import com.wangzan101.mika.core.screen.vision.LocateRegistry
import com.wangzan101.mika.core.screen.vision.Locator
import com.wangzan101.mika.core.screen.vision.VisionService
import com.wangzan101.mika.core.screen.observation.InputHints
import com.wangzan101.mika.core.screen.observation.Look
import com.wangzan101.mika.core.screen.observation.ObsKind
import com.wangzan101.mika.core.screen.observation.Observation
import com.wangzan101.mika.core.screen.observation.Place
import com.wangzan101.mika.core.screen.observation.Trust
import com.wangzan101.mika.core.prompt.Feedback
import com.wangzan101.mika.core.tool.HINT_PROTECTED
import com.wangzan101.mika.core.tool.HINT_DISPLAY_CAPTURE
import com.wangzan101.mika.core.tool.MAX_READ_CHARS
import com.wangzan101.mika.core.tool.NOTE_CHANGED_DURING_READ
import com.wangzan101.mika.core.tool.ToolExecution
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.tool.okObj
import com.wangzan101.mika.core.net.UrlHost

internal const val MAX_ELEMENTS = 200
/** How many diffs at most may follow one full screen. */
private const val MAX_CHAIN_DIFFS = 5
/** Upper limit for waiting for the UI to settle before reading the screen after a write action. */
private const val INLINE_SETTLE_MS = 1500L
/** OCR supplements screen reading and must not block the next model call indefinitely. */
private const val OCR_WAIT_MS = 2000L
/** When the tree is not good enough, the on-screen text is the main material: wait a bit longer (the port first waits for the frame to settle before recognizing). */
private const val OCR_WAIT_POOR_MS = 5000L
/** The irreversibility judgment looks up elements in the screen read the ref belongs to, so keep the last few. */
private const val RECENT_SNAPSHOTS = 8
/** How many issued snapshotIds to remember. */
private const val ISSUED_MEMORY = 256
/** Maximum length kept for the "limit reached" sentence in the result. */
private const val LIMIT_TEXT_MAX = 120
/** When a read returns an empty tree, wait this long and read once more: a window that just switched away, a redraw in progress, or accessibility not yet emitting nodes can all make the screen briefly empty. */
private const val BLANK_RETRY_MS = 300L

/** A point found by find_visually: what was looked for, the original text given, and the text the vision model saw; the irreversibility judgment looks at all of them. [unverified]: based only on vision, without corroboration. */
internal class Located(val target: String, val text: String?, val seen: String?, val unverified: Boolean = false)

/**
 * The screen-reading state of one screen: stable refs, the screen and diff chain the model last received, the last few screen reads, and points found by vision. One per screen;
 * each set of screen tools only uses its own; frame numbering and looking back are shared across screens ([shots]).
 */
internal class ScreenSession(
    val surface: Surface,
    stableRefs: Boolean,
    private val visionEnabled: Boolean,
    private val recordFrames: Boolean,
    /** The most recently read screen text (shared by all screens); if what is read after an action is the same, it isn't recorded again. */
    private val lastRead: () -> String?,
    val shots: Shots,
    vision: VisionService? = null,
    private val adaptiveVision: Boolean = false,
) {
    /** Phone results for the model are not truncated by element count; the web still keeps its own output budget. */
    private val modelElementsLimit get() = if (surface.id == "phone") Int.MAX_VALUE else MAX_ELEMENTS
    val screen: ScreenPort get() = surface.screen
    private var textOnlyDepth = 0

    /** Inside a compound phone command only text and state are kept; images are requested by the model when needed. */
    suspend fun <T> textOnly(block: suspend () -> T): T {
        textOnlyDepth++
        try { return block() } finally { textOnlyDepth-- }
    }

    val stabilizer = if (stableRefs) RefStabilizer(surface.family.snapshotPrefix) else null
    /** The screen the model received most recently (observe, or the screen in a write action's result); the base for diffs. */
    private var shown: ModelSnapshot? = null
    /** snapshotIds of the most recent full screen and each diff after it: diffs only make sense with the whole chain; if one is missing, send a full screen. */
    private val chain = mutableListOf<String>()
    /** snapshotIds of screen reads the model can still see right now; null means the loop has not said yet (all visible). */
    var visible: Set<String>? = null
    var lastSnapshot: ScreenSnapshot? = null
    val recentSnapshots = ArrayDeque<ScreenSnapshot>()
    val readAt = mutableMapOf<String, Long>()
    /** snapshotIds this screen has issued (longer than [RECENT_SNAPSHOTS]: the model may use a very old ID). */
    private val issued = object : LinkedHashMap<String, Unit>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?) = size > ISSUED_MEMORY
    }

    /** Points found by find_visually on this screen (@vN); cleared after any write action on this screen. */
    val located = LocateRegistry()
    val locatedInfo = mutableMapOf<String, Located>()
    /** describe has been viewed since the last write action: coordinate taps in the meantime are treated as points obtained from vision. */
    var described = false
    val locator = vision?.let { Locator(screen, it, located, surface.family) }

    fun clearLocated() { located.clear(); locatedInfo.clear(); described = false }

    private var accessRevision = screen.appAccess.current().revision

    suspend fun checkAppAccess(current: Boolean = true) {
        val state = screen.appAccess.current()
        if (state.revision != accessRevision) {
            clearLocated()
            clearPrimed()
            lastSnapshot = null
            recentSnapshots.clear()
            readAt.clear()
            shown = null
            chain.clear()
            stale = true
            accessRevision = state.revision
        }
        if (current) screen.checkAppAccess()
    }

    /** This snapshotId (from a screen read, or from a point found by vision) was issued by this screen. */
    fun owns(snapshotId: String): Boolean = snapshotId in issued || located.has(snapshotId)

    /** How many times this screen has been read (reads that register refs); effect judgment uses this to know whether there was a read after the action. */
    var reads = 0
        private set

    /**
     * The latest screen the model holds is out of date: the UI changed after an action, and the result did not bring back the screen after the action. Stays true until the next screen read.
     */
    var stale = false
        private set

    /** Mika moved this screen itself (scrolled gently a few times while dwelling): the positions in the screen the model holds are no longer accurate, so mark it out of date. */
    fun movedByMika() { stale = true }

    /**
     * Reads a screen and registers refs. [internal]: not for the model (when finding a target by description); whether the model's screen is out of date stays as before;
     * this screen, as the port returned it, is kept as the "before" of the action that follows ([probe] uses it instead of reading again).
     * When a read returns an empty tree, it waits [BLANK_RETRY_MS] and reads once more, using the read that has content: a momentary failure to read should not be taken as this screen really being empty.
     */
    suspend fun snapshot(internal: Boolean = false): ScreenSnapshot = screen.snapshot().let { first ->
        // A read returned an empty tree: wait a moment and read again; only if both are empty does it go to judgment. A momentary failure to read should not get the whole screen judged unusable and push the model into full-page OCR.
        val second = if (blankTree(first)) {
            delay(BLANK_RETRY_MS)
            screenAttempt { screen.snapshot() }
        } else null
        (if (second != null && !blankTree(second)) second else first).let { p ->
            (stabilizer?.next(p)?.screen ?: p).also { primed = if (internal) it.snapshotId to p else null }
        }
    }.also {
        reads++
        if (!internal) stale = false
        lastSnapshot = it
        recentSnapshots.addLast(it)
        readAt[it.snapshotId] = System.currentTimeMillis()
        issued[it.snapshotId] = Unit
        while (recentSnapshots.size > RECENT_SNAPSHOTS) recentSnapshots.removeFirst().snapshotId.let { id -> readAt.remove(id) }
    }

    /** This screen's tree has not a single named element: most likely it just switched away / is redrawing / nodes are not emitted yet, so it is worth reading again. */
    private fun blankTree(s: ScreenSnapshot): Boolean {
        if (s.protected) return false
        // No retry when the window cannot be read (unreadableApp): that is a lasting state at the accessibility service or permission level, not nodes not yet emitted, and reading again will not get it either;
        // treating it as momentary would waste one re-read on every screen read of this app.
        if (s.unreadableApp != null) return false
        if (!s.hasWindow) return false
        val named = s.elements.count { it.name.isNotBlank() }
        return s.elements.isEmpty() || (named == 0 && s.elements.size <= 1)
    }

    /** Reads the screen afresh right now, without registering refs or changing the model's screen read; null if it cannot be read. */
    suspend fun peek(): ScreenSnapshot? = screenAttempt { screen.peek() }

    suspend fun observe(withImage: Boolean, adaptiveImage: Boolean = false, recordFrame: Boolean = true): ToolExecution {
        val s = snapshot()
        val (tree, ocr, ocrStatus) = readTree(s)
        val imageReason = if (adaptiveImage && tree.poor) tree.reason else null
        val sendImage = withImage || imageReason != null
        stabilizer?.latest?.let { shown = it; chain.clear(); chain += it.snapshotId }
        val seen = interfaceRead(s, ocr.orEmpty())
        val (elements, hidden) = ScreenJson.elements(s, modelElementsLimit)
        val shotId = shots.next()
        val content = okObj {
            val w = s.web
            if (w == null) put("currentApp", s.packageName ?: s.unreadableApp)
            else { put("currentSite", UrlHost.of(w.url)); put("url", w.url); put("title", w.title); put("tabId", w.tabId) }
            w?.dialog?.let { put("dialog", dialogJson(it)) }
            put("snapshotId", s.snapshotId)
            put("screenshotId", shotId)
            imageReason?.let { put("imageReason", it) }
            quality(tree)?.let { put("treeQuality", it) }
            ocrStatus?.let { put("ocr", it) }
            put("screenChangedDuringRead", s.changedDuringRead)
            if (s.changedDuringRead) put("note", NOTE_CHANGED_DURING_READ)
            s.opened?.let { put("opened", openedJson(it)) }
            if (s.captureError != null) {
                put("captureError", s.captureError)
                put("hint", HINT_DISPLAY_CAPTURE)
            }
            else if (s.protected) { put("protected", true); put("hint", HINT_PROTECTED) }
            else if (unreadable(s) != null && ocr.isNullOrEmpty()) {
                put("readable", false)
                // An unreadable window does not mean an unusable frame: when there is a screenshot and visual location, it must not be overridden into "only Back or hand to the user".
                put("hint", unreadableHint(s, tree, ocrStatus))
            }
            else if (s.packageName == null && s.elements.isEmpty() && !s.hasWindow) put("hint", Feedback[surface.family.emptyHint])
            else treeHint(tree, ocrStatus)?.let { put("hint", it) }
            put("viewport", buildJsonObject { put("width", s.width); put("height", s.height) })
            put("elements", elements)
            if (surface.id == "phone" && s.windows.isNotEmpty()) put("tree", UiTreeJson.windows(s))
            ocr?.let { put("visibleText", VisibleText.json(it)) }
            if (surface.id == "phone") ScreenMap.json(s, ocr.orEmpty())?.let { put("screenMap", it) }
            val omitted = s.web?.omitted ?: 0
            put("truncated", hidden > 0 || omitted > 0)
            if (omitted > 0) put("omitted", hidden + omitted)
        }
        // Neither protected frames nor persistently all-black frames go to the vision model; for the latter, readable controls are still kept for fallback operation.
        val png = if ((sendImage && textOnlyDepth == 0 || (recordFrames && recordFrame && textOnlyDepth == 0)) &&
            !s.protected && s.captureError == null) screen.screenshotPng() else null
        // Keep the image only if the main model can see images; payment pages and ordinary pages follow the same rule
        val kept = png?.takeIf { visionEnabled }
        shots.remember(Recall(shotId, shots.step, s.packageName, kept, observationText(s, ocr.orEmpty())))
        val image = png.takeIf { sendImage }
        return ToolExecution(content, image = image, frame = png, imageIds = listOfNotNull(image?.let { shotId }), observations = listOf(seen))
    }

    /**
     * When the main model can see images, a frame of the current screen (original image) and its screenshotId, registered for looking back. The same rules as screen reading:
     * no capture on protected pages; null when there is no app on the screen yet or nothing can be captured.
     */
    /** Local playback frame: does not depend on the vision model, does not register a model screenshot ID, and does not update the screen-reading state. */
    suspend fun playbackFrame(): ByteArray? = kotlinx.coroutines.withTimeoutOrNull(1_000L) {
        if (!recordFrames || textOnlyDepth != 0) return@withTimeoutOrNull null
        screenAttempt {
            screen.checkAppAccess()
            val s = screen.peek()
            if (s.protected || !s.hasWindow || screen.isProtected()) null else screen.screenshotPng()
        }
    }

    suspend fun currentFrame(): Pair<ByteArray, Int>? {
        if (!visionEnabled) return null
        val s = screenAttempt { screen.peek() } ?: return null
        if (s.protected || s.captureError != null) return null
        if (s.packageName == null && s.elements.isEmpty() && !s.hasWindow) return null
        val png = screenAttempt { if (screen.isProtected()) null else screen.screenshotPng() } ?: return null
        val shotId = shots.next()
        shots.remember(Recall(shotId, shots.step, s.packageName, png, screenText(s)))
        return png to shotId
    }

    /**
     * The screen sent after an action when the main model can see images: the frame and the element table must be from the same moment; the model operates by the ref/snapshotId in the element table, and the frame is only for understanding.
     * Same as observe: no frame is sent on protected pages; null when there is no app on the screen yet.
     */
    suspend fun currentView(): ToolDispatcher.Glance? {
        if (!visionEnabled && !adaptiveVision) return null
        val peeked = screenAttempt { screen.peek() } ?: return null
        if (peeked.packageName == null && peeked.elements.isEmpty() && !peeked.hasWindow) return null
        if (textOnlyDepth > 0) {
            val obs = screenAttempt { observe(withImage = false, recordFrame = false) } ?: return null
            val shotId = (obs.content["screenshotId"] as? JsonPrimitive)?.content?.toIntOrNull() ?: return null
            return ToolDispatcher.Glance(JsonObject(obs.content - "ok"), null, shotId, obs.observations)
        }
        if (adaptiveVision) {
            val obs = screenAttempt { observe(withImage = false, adaptiveImage = visionEnabled) } ?: return null
            val shotId = (obs.content["screenshotId"] as? JsonPrimitive)?.content?.toIntOrNull() ?: return null
            return ToolDispatcher.Glance(JsonObject(obs.content - "ok"), obs.image, shotId, obs.observations)
        }
        // Read the element table first (registering the snapshotId), then decide from this screen whether to capture: no capture on protected pages
        val obs = screenAttempt { observe(withImage = false) } ?: return null
        val s = lastSnapshot ?: return null
        val shotId = (obs.content["screenshotId"] as? JsonPrimitive)?.content?.toIntOrNull() ?: return null
        val png = if (s.protected || s.captureError != null) null else screenAttempt { obs.frame ?: if (screen.isProtected()) null else screen.screenshotPng() }
        // Fill in the frame for this entry in the look-back
        val recalls = shots.recalls
        if (png != null) recalls.indexOfLast { it.id == shotId }.takeIf { it >= 0 }?.let { i ->
            val r = recalls[i]; recalls[i] = Recall(r.id, r.step, r.app, png, r.elementsText)
        }
        return ToolDispatcher.Glance(JsonObject(obs.content - "ok"), png, shotId, obs.observations)
    }

    /** After a successful action, attaches the current screen (the port already waited for the UI to change during the action): the element table goes into the screen field, the frame is attached separately, and its screenshotId is written in the result. */
    suspend fun withFrame(r: ToolExecution): ToolExecution {
        val v = currentView() ?: return r
        return r.with(content = JsonObject(r.content + ("screen" to v.content) + ("screenshotId" to JsonPrimitive(v.imageId))), images = listOfNotNull(v.image),
            screenElements = v.content["elements"] as? JsonArray ?: r.screenElements, imageIds = if (v.image != null) listOf(v.imageId) else emptyList(),
            observations = r.observations + v.observations)
    }

    /**
     * After a successful write action: wait for the UI to settle (at most [INLINE_SETTLE_MS]), then read a screen, compare it with the screen the model last received, and put the diff into the screen field.
     * Send a full screen when the model can no longer see the base or the most recent full screen. If the screen cannot be read, return the action result as is.
     */
    suspend fun withScreen(r: ToolExecution): ToolExecution {
        val cur = try {
            StepTimer.settle { screen.waitStable(INLINE_SETTLE_MS) }
            snapshot()
            stabilizer!!.latest!!
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.rethrowAppAccess()

            return r
        }
        val v = visible
        // After at most MAX_CHAIN_DIFFS consecutive diffs, send a full screen: the longer the chain, the harder it is to read, and the more round trips compaction has to keep
        val seen = chain.isNotEmpty() && chain.size - 1 < MAX_CHAIN_DIFFS && (v == null || chain.all { it in v })
        val s = cur.screen
        val (tree, ocr, ocrStatus) = readTree(s)
        val shotId = shots.next()
        val diff = if (s.protected) {
            // On a protected page neither the frame nor the elements can be seen; start again from a full screen next time
            shown = null; chain.clear()
            buildJsonObject {
                put("snapshotId", cur.snapshotId); put("currentApp", s.packageName); put("full", false)
                put("protected", true); put("hint", HINT_PROTECTED)
                put("screenshotId", shotId)
            }
        } else {
            val d = InterfaceUpdate.between(shown, cur, seen, modelElementsLimit)
            shown = cur
            if (d["full"] == JsonPrimitive(true)) chain.clear()
            chain += cur.snapshotId
            JsonObject(d + ("screenshotId" to JsonPrimitive(shotId)) +
                (ocr?.let { mapOf("visibleText" to VisibleText.json(it)) } ?: emptyMap()) +
                (if (surface.id == "phone") ScreenMap.json(s, ocr.orEmpty())?.let { mapOf("screenMap" to it) } ?: emptyMap() else emptyMap()) +
                (if (s.changedDuringRead) mapOf("note" to JsonPrimitive(NOTE_CHANGED_DURING_READ)) else emptyMap()) +
                (s.opened?.let { mapOf("opened" to openedJson(it)) } ?: emptyMap()) +
                (s.web?.dialog?.let { mapOf("dialog" to dialogJson(it)) } ?: emptyMap()) +
                (quality(tree)?.let { mapOf("treeQuality" to JsonPrimitive(it)) } ?: emptyMap()) +
                (ocrStatus?.let { mapOf("ocr" to JsonPrimitive(it)) } ?: emptyMap()) +
                (s.captureError?.let { mapOf("captureError" to JsonPrimitive(it), "hint" to JsonPrimitive(HINT_DISPLAY_CAPTURE)) } ?:
                    (unreadable(s)?.takeIf { ocr.isNullOrEmpty() }?.let {
                        mapOf("readable" to JsonPrimitive(false), "hint" to JsonPrimitive(unreadableHint(s, tree, ocrStatus)))
                    } ?: treeHint(tree, ocrStatus)?.let { mapOf("hint" to JsonPrimitive(it)) } ?: emptyMap())))
        }
        val text = observationText(s, ocr.orEmpty())
        // If it is the same as the previous read, do not record it again, so earlier screen reads are not pushed out
        val read = if (lastRead() != text) interfaceRead(s, ocr.orEmpty()) else null
        // Same rules as observe: no capture of unusable frames; keep the image for looking back only if the main model can see images
        val imageReason = if (adaptiveVision && visionEnabled && tree.poor) tree.reason else null
        val sendImage = visionEnabled && (!adaptiveVision || imageReason != null)
        val png = if ((recordFrames || sendImage) && textOnlyDepth == 0 && !s.protected && s.captureError == null) {
            screenAttempt { screen.screenshotPng() }
        } else null
        val kept = png?.takeIf { visionEnabled }
        shots.remember(Recall(shotId, shots.step, s.packageName, kept, text))
        // The old mode always attaches the frame; the tiered mode attaches it only when elements are clearly insufficient.
        val attach = kept?.takeIf { sendImage && r.images.isEmpty() }
        val shownDiff = if (imageReason == null) diff else JsonObject(diff + ("imageReason" to JsonPrimitive(imageReason)))
        return r.with(content = JsonObject(r.content + ("screen" to onSurface(shownDiff))),
            frame = r.frame ?: png?.takeIf { recordFrames }, images = attach?.let { listOf(it) } ?: r.images,
            screenElements = ScreenJson.elements(s, modelElementsLimit).first, imageIds = if (attach != null) listOf(shotId) else r.imageIds).observing(read)
    }

    /** The UI state before the action (without registering refs) and a frame, for effect judgment; null for whatever could not be read. */
    class EffectProbe internal constructor(before: ScreenSnapshot?, frame: FrameGrid?) {
        var before: ScreenSnapshot? = before
            internal set
        var frame: FrameGrid? = frame
            internal set
    }

    /** The look taken before this action, kept until the action's effect is judged: if Mika moved the UI itself before the action started, [reprobe] looks again. */
    private var pendingProbe: EffectProbe? = null

    /** The effect of this action has been judged (or will not be judged). */
    fun probeDone() { pendingProbe = null }

    /**
     * Mika moved the UI itself before the action started (scrolled the page gently while dwelling on a web page): look again and take that as the before state, so the scrolling is not counted as the action's effect;
     * the positions in the screen the model holds are no longer accurate either, so mark it out of date. Does nothing when no action is waiting for effect judgment.
     */
    suspend fun reprobe() {
        val p = pendingProbe ?: return
        stale = true
        withTimeoutOrNull(EffectTuning.PROBE_MS) { p.before = peek(); p.frame = grid() }
    }

    /** The screen just read to find a target by description: the snapshotId given to the model and the screen as the port returned it; valid until [probe] takes it or it is discarded. */
    private var primed: Pair<String, ScreenSnapshot>? = null

    fun clearPrimed() { primed = null }

    /**
     * Takes a look before the action, spending at most [EffectTuning.PROBE_MS]; the parts that did not make it in time are null (judged afterwards only from the port's facts).
     * If the action uses exactly the screen just read by description ([snapshotId] matches), that is used instead of reading again.
     */
    suspend fun probe(snapshotId: String? = null): EffectProbe {
        val ready = primed?.takeIf { it.first == snapshotId }?.second
        primed = null
        if (ready != null) {
            var frame: FrameGrid? = null
            withTimeoutOrNull(EffectTuning.PROBE_MS) { frame = grid() }
            return EffectProbe(ready, frame).also { pendingProbe = it }
        }
        var before: ScreenSnapshot? = null
        var frame: FrameGrid? = null
        withTimeoutOrNull(EffectTuning.PROBE_MS) { before = peek(); frame = grid() }
        return EffectProbe(before, frame).also { pendingProbe = it }
    }

    private suspend fun grid(): FrameGrid? = screenAttempt { screen.frameGrid() }

    /**
     * After a successful action, judges its actual effect on the UI state (see [ActionEffect]), writes it into the result's effect field, and gives hints based on the effect; the result's changed follows the effect.
     * If there has already been a read after the action (another read after [readsAtAction], i.e. the result carried the UI), that one is used. Otherwise: if the port already waited for the UI during the action (reporting whether it changed or whether the page settled)
     * just take a look; only if it did not wait, wait for the UI to settle (at most [EffectTuning.SETTLE_MS]). If it looks unchanged, wait [EffectTuning.RECHECK_MS] and look once more (asynchronous updates).
     * The whole judgment spends at most [EffectTuning.BUDGET_MS] extra; when that runs out, it concludes from the port's facts. It only reads the UI and captures frames, and performs no actions.
     * When the UI changed and the result has no new UI, the copy the model holds is marked out of date ([stale]).
     */
    suspend fun withEffect(
        r: ToolExecution, probe: EffectProbe, verb: Verb, readsAtAction: Int, target: UiElement?, region: List<Int>?, typed: String?,
    ): ToolExecution {
        val c = r.content
        val opened = c["opened"] as? JsonObject
        val port = PortFacts(
            changed = r.changed,
            switchedTo = (c["app_switched"] as? JsonPrimitive)?.content,
            verified = c["verification"] == JsonPrimitive("match"),
            loading = c["settled"] == JsonPrimitive(false),
            onUserScreen = opened?.takeIf { it["onUserScreen"] == JsonPrimitive(true) }?.let { (it["package"] as? JsonPrimitive)?.content },
        )
        val portWaited = r.changed != null || "settled" in c
        val fresh = reads > readsAtAction
        fun judge(after: ScreenSnapshot?, frame: FrameGrid?) = ActionEffect.classify(
            verb, probe.before, after, port, FrameDiff.compare(probe.frame, frame, region), target, typed,
            pressedEnter = c["pressedEnter"] == JsonPrimitive(true), secret = c["secret"] == JsonPrimitive(true),
        )
        var effect: ActionEffect? = judge(null, null)
        // Wording newly appearing in the UI after the action saying a "limit has been reached" (when looked at twice, either one counts: toast bars disappear quickly)
        var limit: String? = null
        withTimeoutOrNull(EffectTuning.BUDGET_MS) {
            if (!fresh && !portWaited) settle(EffectTuning.SETTLE_MS)
            val after = if (fresh) lastSnapshot else peek()
            limit = LimitNotice.find(probe.before, after)
            effect = judge(after, grid())
            if (effect?.kind == EffectKind.NoEffect) {
                // The UI may update asynchronously: wait a bit and look once more; only if still unchanged does it count as no effect
                delay(EffectTuning.RECHECK_MS)
                val again = peek()
                limit = limit ?: LimitNotice.find(probe.before, again)
                effect = judge(again, grid())
            }
        }
        // Where the tree cannot read the tapped spot (judged only on the phone: on the web there is no question of whether the tree is good enough): not seeing a change does not mean the tap missed
        val e = effect?.let { judged ->
            if (surface.id != "phone") return@let judged
            val quality = probe.before?.let { TreeAdequacy.ofTree(it).quality } ?: lastTree?.quality
            if (judged.kind == EffectKind.NoEffect && ActionEffect.treeBlind(verb, quality, probe.before, target, region)) judged.copy(treeBlind = true) else judged
        } ?: return r
        if ("screen" !in c && e.kind != EffectKind.NoEffect) stale = true
        val changed = e.kind != EffectKind.NoEffect
        val hint = listOfNotNull(limit?.let { Feedback.format("effect.limit_reached", "text" to it.take(LIMIT_TEXT_MAX)) },
            EffectFeedback.hint(e, verb, portSwitched = "app_switched" in c || opened != null),
            Feedback["effect.stale"].takeIf { stale && e.kind != EffectKind.SmallChange }, (c["hint"] as? JsonPrimitive)?.content)
        val content = JsonObject(c - "hint" + ("effect" to e.toJson()) +
            (if ("changed" in c) mapOf("changed" to JsonPrimitive(changed)) else emptyMap()) +
            (if (verb == Verb.Scroll && e.kind == EffectKind.NoEffect) mapOf("atEnd" to JsonPrimitive(true)) else emptyMap()) +
            (if (stale) mapOf("interfaceStale" to JsonPrimitive(true)) else emptyMap()) +
            (limit?.let { mapOf("limitReached" to JsonPrimitive(it.take(LIMIT_TEXT_MAX))) } ?: emptyMap()) +
            (if (hint.isNotEmpty()) mapOf("hint" to JsonPrimitive(hint.joinToString(" "))) else emptyMap()))
        return r.with(content = content, changed = changed)
    }

    /** Whether the tree was good enough, as judged at the most recent screen read; effect judgment uses it to say "cannot see a change" or "the tap missed". */
    private var lastTree: TreeCheck? = null

    /**
     * This screen's tree is missing a part or is unusable (judged only on the phone, on the same basis as treeQuality in the screen-read result): when the tree alone cannot tell, use the judgment from the most recent screen read (which read the on-screen text).
     * When finding an input field by description fails to find it in the tree, this makes it switch to finding it by vision.
     */
    fun treeBlind(s: ScreenSnapshot): Boolean = surface.id == "phone" &&
        (TreeAdequacy.ofTree(s).quality ?: lastTree?.quality).let { it == TreeQuality.Partial || it == TreeQuality.Unusable }

    private suspend fun settle(ms: Long) {
        screenAttempt { screen.waitStable(ms) }
    }

    /** An app just moved back from the user's main screen before the screen read: the same fields as opened in an action result, plus that explanatory line. */
    private fun openedJson(o: OpenedElsewhere): JsonObject = JsonObject(o.toJson() + ("note" to JsonPrimitive(openedHint(o))))

    /**
     * The note given to the model when the foreground app is open but its window cannot be read (it is not "not opened"; do not launch it again); null when readable or when the foreground app is unknown.
     */
    private fun unreadable(s: ScreenSnapshot): String? {
        val app = s.unreadableApp ?: return null
        if (s.elements.any { it.meaningful }) return null
        return Feedback.format("unreadable_window", "app" to app)
    }

    /** When the window is unreadable but screenshots work, keep "do not launch again", and the route from here switches to the OCR/vision fallback for this tree. */
    private fun unreadableHint(s: ScreenSnapshot, tree: TreeCheck, ocrStatus: String?): String {
        val fallback = treeHint(tree, ocrStatus) ?: return unreadable(s)!!
        return Feedback.format("unreadable_window.fallback", "app" to s.unreadableApp!!, "fallback" to fallback)
    }

    /** The UI state from this read: text of readable elements, where it is, the web page title, the text in input fields. */
    private fun interfaceRead(s: ScreenSnapshot, ocr: List<VisibleTextLine> = emptyList()): Observation {
        val f = inputFields(s)
        val place = s.web?.url?.let(Place::page) ?: s.packageName?.let(Place::app)
        return Observation(ObsKind.Read, observationText(s, ocr), source = surface.id, place = place, title = s.web?.title,
            trust = if (s.web != null) Trust.Untrusted else Trust.Trusted, inputs = InputHints(f.names, f.focused))
    }

    /**
     * Whether this screen's tree is good enough ([TreeAdequacy]), and the on-screen text to add (OCR, keeping only lines not in the tree and dropping misrecognized lines).
     * No text is read when the tree is clearly good enough or the page is protected; when it cannot tell, the text is read to decide; when the tree is not good enough, the text is always read: a main model that cannot see images relies on it,
     * a main model that can see images also taps by its positions, and the evidence ledger (answer sources, checks) and phone_collect can only learn from here what is written on the screen.
     */
    private suspend fun readTree(s: ScreenSnapshot): TreeRead {
        val tree = TreeAdequacy.ofTree(s)
        if (tree.quality == TreeQuality.Adequate || tree.quality == TreeQuality.Protected) return TreeRead(tree, null, null).also { lastTree = it.tree }
        val (ocr, status) = visibleText(s, if (tree.poor) OCR_WAIT_POOR_MS else OCR_WAIT_MS)
        val checked = TreeAdequacy.withText(tree, ocr)
        lastTree = checked
        // The tree is not good enough and there is not a single line of on-screen text either: say plainly why, so the model knows to find it by vision rather than read again
        return TreeRead(checked, ocr, status.takeIf { quality(checked) != null && ocr.isNullOrEmpty() })
    }

    /**
     * On-screen text not in the tree, and the reason when not a single line was read: empty (no text recognized in the frame), illegible (everything recognized was misrecognized),
     * timeout (recognition did not finish within the time limit), unavailable (the port cannot provide it: no frame, or the frame keeps changing a lot), failed (recognition error).
     * Both are null when it is not read (web, protected, no window). It still reads even if the tree changed during the read: text positions come from the frame itself,
     * the port waits for the frame to settle by itself, and re-recognizes if the whole page changed during recognition.
     */
    private suspend fun visibleText(s: ScreenSnapshot, waitMs: Long): Pair<List<VisibleTextLine>?, String?> {
        if (surface.id != "phone" || s.protected || s.captureError != null || !s.hasWindow) return null to null
        var timedOut = true
        val raw = try {
            withTimeoutOrNull(waitMs) { screen.readVisibleText().also { timedOut = false } }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { e.rethrowAppAccess(); return null to "failed" }
        if (raw == null) return null to if (timedOut) "timeout" else "unavailable"
        if (raw.isEmpty()) return raw to "empty"
        val legible = VisibleText.legible(raw)
        if (legible.isEmpty()) return legible to "illegible"
        return VisibleText.missing(s, legible) to null
    }

    /** The treeQuality written into the screen-read result: written only on the phone and when the tree is not good enough (the web has no on-screen text to add). */
    private fun quality(tree: TreeCheck): String? = tree.quality?.takeIf { surface.id == "phone" && tree.poor }?.wire

    /** The note to the model when the tree is not good enough: where the on-screen text comes from and how to tap; with a vision model configured, also how to find icons without text; when even text cannot be read, why and how to find things. */
    private fun treeHint(tree: TreeCheck, ocrStatus: String? = null): String? = when {
        quality(tree) == null -> null
        ocrStatus != null && locator != null -> Feedback.format("tree_poor.no_text.visual", "ocr" to ocrStatus)
        ocrStatus != null -> Feedback.format("tree_poor.no_text", "ocr" to ocrStatus)
        locator != null -> Feedback.format("tree_poor.visual", "tree_poor" to Feedback["tree_poor"])
        else -> Feedback["tree_poor"]
    }

    /**
     * One more look before a check: reads this screen afresh right now (without registering refs, so refs the model holds are not affected), and with [withImage] also takes a screenshot (not on screenshot-protected pages);
     * when the read succeeds, adds the [extra] the capability provides (the beginning of the web page body: the screen read only has elements in the viewport). Returns even if it cannot read (no observation).
     */
    suspend fun freshLook(withImage: Boolean, extra: (suspend () -> Observation?)? = null): Look {
        val s = screenAttempt { screen.snapshot() }
        val png = if (withImage && s != null && !s.protected && s.captureError == null) {
            screenAttempt { screen.screenshotPng() }
        } else null
        // Read the on-screen text even when the tree is not good enough: a check needs what is written on the screen
        val seen = s?.let { interfaceRead(it, readTree(it).ocr.orEmpty()) }?.takeIf { it.text.isNotEmpty() }
        val more = if (s != null) extra?.invoke() else null
        return Look(listOfNotNull(seen, more), png, s?.protected == true)
    }

    /** Reports "where" in this screen's terms (the site on the web): as with observe, phone and web "where" are not mixed. */
    private fun onSurface(o: JsonObject): JsonObject {
        val key = surface.family.placeKey
        if (key == ScreenFamily.APP_PLACE || ScreenFamily.APP_PLACE !in o) return o
        return JsonObject(o.filterKeys { it != ScreenFamily.APP_PLACE } + (key to (o[ScreenFamily.APP_PLACE] ?: JsonNull)))
    }
}

/** The text in this screen's input fields (not hints, not password fields), and the one with input focus; the evidence ledger uses it to tell input field echo from text the user filled in during a takeover. */
internal fun inputFields(s: ScreenSnapshot): InputFields {
    val fields = s.elements.filter { it.editable && !it.hint && !it.secret && it.name.isNotBlank() }
    return InputFields(fields.map { it.name.replace('\n', ' ') }, fields.firstOrNull { it.focused }?.name?.replace('\n', ' '))
}

internal class InputFields(val names: List<String>, val focused: String?)

/** One screen read's tree judgment, the on-screen text added, and the reason when the tree is not good enough and there is not a single line of text (see ScreenSession.visibleText). */
internal data class TreeRead(val tree: TreeCheck, val ocr: List<VisibleTextLine>?, val ocrStatus: String?)

/** Element text from a screen read, one per line; the first line is the foreground app. An empty string when there is no text. Text in password fields is not recorded. */
internal fun screenText(s: ScreenSnapshot): String {
    val names = s.elements.filter { it.meaningful && it.name.isNotBlank() && !it.secret }.map { it.name.replace('\n', ' ') }
    // The web page title is not among the elements but is also a fact of this screen (given by the page, material to be checked just like element text); kept even for web pages with no readable elements
    val title = s.web?.title?.takeIf { it.isNotBlank() }?.let { "网页标题:${it.replace('\n', ' ')}" }
    val dialog = s.web?.dialog?.let { "网页弹框(${it.kind}):${it.message.replace('\n', ' ')}" }
    if (names.isEmpty() && title == null && dialog == null) return ""
    val where = s.web?.let { "当前网页:${it.url}" } ?: "当前 App:${s.packageName ?: "未知"}"
    return (listOfNotNull(where, title, dialog) + names).joinToString("\n").take(MAX_READ_CHARS)
}

/** Accessibility text remains the main evidence; on-device OCR only appends on-screen text missing from the tree. */
private fun observationText(s: ScreenSnapshot, ocr: List<VisibleTextLine>): String {
    val tree = screenText(s)
    if (ocr.isEmpty()) return tree
    return listOf(tree, "屏幕可见文字(OCR):", ocr.joinToString("\n") { it.text }).filter(String::isNotEmpty)
        .joinToString("\n").take(MAX_READ_CHARS)
}

internal fun toPx(n: Int, size: Int) = (n * (size - 1) / 999.0).roundToInt()

/** A page dialog in the screen-read result: the model has to answer it first with web_interact's dialog before the page will continue. */
internal fun dialogJson(d: PageDialog): JsonObject = buildJsonObject {
    put("kind", d.kind)
    put("message", d.message.take(PageDialog.MAX_MESSAGE))
    d.defaultText?.let { put("defaultText", it.take(PageDialog.MAX_MESSAGE)) }
    put("hint", Feedback["page_dialog"])
}
