// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate

import com.wangzan101.mika.core.net.UrlHost
import com.wangzan101.mika.core.prompt.Feedback
import com.wangzan101.mika.core.learn.replay.Anchors
import com.wangzan101.mika.core.learn.replay.Selector
import com.wangzan101.mika.core.tool.AgentTool
import com.wangzan101.mika.core.tool.LOCATED_REF
import com.wangzan101.mika.core.tool.SurfaceLayer
import com.wangzan101.mika.core.tool.ToolContext
import com.wangzan101.mika.core.tool.ToolDispatcher
import com.wangzan101.mika.core.tool.ToolConfig
import com.wangzan101.mika.core.tool.ToolExecution
import com.wangzan101.mika.core.tool.ToolIndex
import com.wangzan101.mika.core.tool.Until
import com.wangzan101.mika.core.tool.UntilOutcome
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.tool.argStr
import com.wangzan101.mika.core.tool.fail
import com.wangzan101.mika.core.tool.failCode
import com.wangzan101.mika.core.tool.writesScreen
import com.wangzan101.mika.core.screen.visual.Shots
import com.wangzan101.mika.core.screen.vision.LocateResult
import com.wangzan101.mika.core.screen.vision.Locator
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Where an action lands, given by the interface side; the execution entry point's irreversibility judgment and approval only read this:
 * [args] are the arguments used for the judgment (a tap on an @vN found by vision is replaced by its registered coordinates and what was seen), [aimed] is the model's look (the screen read found by snapshotId,
 * or, without a ref, the screen that coordinate conversion would use), [bySight] means the tap is at a position found by vision, [seen] is the visible text confirmed by the vision model on a second look,
 * [readAgeMs] is how long ago that screen read was (null if unknown). [now] is a fresh look at this moment (read only when irreversibility has to be judged; no refs registered).
 */
class ActionTarget internal constructor(
    val args: JsonObject,
    val aimed: ScreenSnapshot?,
    val bySight: Boolean,
    val seen: String?,
    val readAgeMs: Long?,
    private val look: suspend () -> ScreenSnapshot?,
) {
    suspend fun now(): ScreenSnapshot? = look()
}

/** Arguments for pointing at a target by description: the text the element shows, its name or an input field's hint; optionally plus a role. */
const val DESCRIBED_ELEMENT = "element"
const val DESCRIBED_ROLE = "role"
/** When given together with a description, there's no knowing which one to go by. */
private val DESCRIBED_CONFLICTS = listOf("ref", "snapshotId", "x", "y")
/** Error code when a page dialog is open (see DIALOG_OPEN in cap/web). */
private const val DIALOG_OPEN_CODE = "dialog_open"
/** Maximum number listed when more than one matches. */
private const val DESCRIBED_LISTED = 6
/** Reasons meaning a vision search was done but found nothing or wasn't confirmed (the others mean the frame couldn't be obtained or can't be viewed). */
private val SIGHT_MISSED = setOf("not_found", "name_mismatch", "not_confirmed", "unverified_grounding", "vision_unavailable")

/** Result of finding a target by description: [Resolved] holds the arguments converted to a ref and the element found, [Failed] the failure result for the model. */
sealed interface Described {
    /**
     * [note]: an explanation attached to the action result when matched by prefix or containment (what was described, what actually matched); null when identical.
     * [element] is null: not in the tree, a point found by vision (arguments replaced by @vN).
     */
    class Resolved(val args: JsonObject, val element: UiElement?, val note: JsonObject? = null) : Described
    class Failed(val result: ToolExecution) : Described
}

/**
 * UI state shared by the capabilities with a screen in a task (phone, web): one screen-reading state per screen, which screen is being operated, the action target seen by the execution entry point, and the target and anchors routes need.
 * The dispatcher goes through it before and after each call to finish up on the screen (a look before the action, working out the actual effect, attaching the screen after the action, clearing points found by vision);
 * the dispatcher and the core loop don't know it and only use it through [SurfaceLayer]. At the start [attach] puts it into the tool context, and tools with a screen take it from there.
 */
internal class Interfaces(
    surfaces: List<Surface>,
    stableRefs: Boolean,
    private val config: ToolConfig,
    val shots: Shots,
    /** The most recently read screen text (shared by all screens); if what is read after an action is the same, it isn't recorded again. */
    lastRead: () -> String?,
) : SurfaceLayer {
    companion object {
        /**
         * The UI state of this task: [surfaces] are the screens with a port attached; with [stableRefs] on, stable refs are used across screen reads (always on when actions carry the screen or elements are preferred).
         * Put into [ctx], from which tools with a screen take it.
         */
        fun attach(ctx: ToolContext, surfaces: List<Surface>, stableRefs: Boolean): Interfaces =
            Interfaces(surfaces, stableRefs || ctx.config.inlineScreen || ctx.config.adaptiveVision, ctx.config, ctx.shots) {
                ctx.evidence.recentReads.lastOrNull()
            }.also { ctx[INTERFACES] = it }
    }

    val focus = SurfaceFocus(surfaces)
    val sessions: Map<String, ScreenSession> = focus.surfaces.associate { s ->
        s.id to ScreenSession(s, stableRefs, config.visionEnabled, config.recordFrames, lastRead, shots, config.vision, config.adaptiveVision)
    }
    private val gateView = GateView()

    suspend fun checkAppAccess(tool: AgentTool?, after: Boolean = false) {
        if (tool == null || tool.offScreen || tool.capability !in sessions || tool.verb == Verb.ListApps) return
        sessionFor(tool).checkAppAccess(current = after || tool.verb !in APP_TARGET_VERBS)
    }

    /** Screen-reading state of the screen being operated right now. */
    val session: ScreenSession get() = sessions.getValue(focus.current.id)

    override val current: String get() = focus.current.id

    override fun enter(id: String?) = focus.enter(id)

    override fun leave(succeeded: Boolean) = focus.leave(succeeded)

    /** When on, the target element and anchors are taken before a write is executed (set by the loop when the replay switch is on). */
    override var captureTargets: Boolean = false

    /** Screen-reading state of the screen of tool [tool]; for a non-screen tool, the most recently operated screen. */
    private fun sessionFor(tool: AgentTool?): ScreenSession = tool?.capability?.let(sessions::get) ?: session

    /** Which screen this tool acts on; null for a non-screen tool. */
    override fun surfaceOf(tool: AgentTool?): String? = tool?.capability?.takeIf { it in sessions }

    /**
     * A tool operating this screen with a ref from another screen: the result is wrong_surface, saying which screen the ref belongs to and which tool to use.
     * When it can't tell which screen the ref is from (expired too long ago, misspelled), null, and the call goes to the tool as usual (handled as expired).
     */
    override fun misaimed(tool: AgentTool, args: JsonObject, tools: ToolIndex): ToolExecution? {
        val own = tool.capability?.let(sessions::get) ?: return null
        val sid = args.argStr("snapshotId") ?: return null
        if (own.owns(sid)) return null
        val owner = sessions.values.firstOrNull { it.owns(sid) }
            ?: sessions.values.firstOrNull { s -> sid.startsWith(s.surface.family.snapshotPrefix) && sid.drop(s.surface.family.snapshotPrefix.length).firstOrNull()?.isDigit() == true }
            ?: return null
        if (owner === own) return null
        val ownerId = owner.surface.id
        return fail("wrong_surface", Feedback.format("wrong_surface",
            "id" to sid, "owner" to ownerId, "tool" to tool.name, "surface" to own.surface.id,
            "instead" to (tools.counterpart(tool.name, ownerId) ?: tools.nameOf(Verb.Observe, ownerId) ?: ownerId),
            "observe" to (tools.nameOf(Verb.Observe, own.surface.id) ?: tool.name)))
    }

    /** What is done on the screen before a call: the target routes need, and a look before an action that changes the screen. Finished by [finish]. */
    private class Prep(
        val session: ScreenSession,
        val probe: ScreenSession.EffectProbe?,
        val aimed: Pair<UiElement?, List<Int>?>?,
        val playback: com.wangzan101.mika.core.run.record.PlaybackCapture? = null,
    ) {
        /** The interface side reports the actual effect (effect) of this call. */
        val reportsEffect: Boolean get() = probe != null
    }

    override suspend fun around(tool: AgentTool, args: JsonObject, inlineScreen: Boolean, body: suspend (reportsEffect: Boolean) -> ToolExecution): ToolExecution {
        if (tool.offScreen || tool.verb == Verb.ListApps) return body(false)
        // Launching by target may leave a restricted app; in that case the old page is not captured, and only the permitted page is attached after launch.
        if (tool.verb in APP_TARGET_VERBS) {
            val raw = body(false)
            return finish(tool, args, Prep(session, null, null), raw, inlineScreen)
        }
        val prep = prepare(tool, args)
        return finish(tool, args, prep, body(prep.reportsEffect), inlineScreen)
    }

    private suspend fun prepare(tool: AgentTool, o: JsonObject): Prep {
        val session = this.session
        gateView.capture = if (captureTargets && tool.routable) gateView.captureTarget(session, tool.verb, o) else null
        // An action that changes the screen: a look before the action (element table + frame), and the actual effect worked out after the action
        val probe = if (tool.reportsEffect) session.probe(o.argStr("snapshotId")) else null
        val aimed = probe?.let { effectTarget(session, tool.verb, o, it.before) }
        val playback = if (config.recordFrames && tool.writesScreen) {
            val frame = session.playbackFrame()
            val checked = gateView.gateArgs(session, tool.verb, o)
            val snap = gateView.snapshotFor(session, o) ?: probe?.before
            val element = aimed?.first ?: snap?.elements?.firstOrNull { it.ref == o.argStr("ref") }
            com.wangzan101.mika.core.run.record.PlaybackCapture(frame, null,
                com.wangzan101.mika.core.run.record.PlaybackMark.of(tool.verb, checked, element, snap))
        } else null
        return Prep(session, probe, aimed, playback)
    }

    /** The call is not on a screen (or did not reach [prepare]): no route target is kept. */
    override fun skip() { gateView.capture = null }

    /**
     * After a call: a successful action gets the UI diff attached according to [inlineScreen]; the frame is attached according to the observation policy, and the actual effect is reported back;
     * after this screen has been acted on (failures count too, calls not executed due to bad arguments don't), points found earlier by vision on this screen can no longer be trusted.
     */
    private suspend fun finish(tool: AgentTool, o: JsonObject, prep: Prep, raw: ToolExecution, inlineScreen: Boolean): ToolExecution {
        val session = prep.session
        session.probeDone()
        val readsAtAction = session.reads
        var result = raw
        val ok = result.content["ok"] == JsonPrimitive(true)
        if (inlineScreen && tool.showsScreenAfter && ok) result = session.withScreen(result)
        // In the old mode, a vision-capable main model looks at the frame after the action directly; in tiered mode an image is only added when the UI diff or the next observe needs it.
        if (tool.showsScreenAfter && ok && !config.adaptiveVision && result.images.isEmpty() && "screen" !in result.content) result = session.withFrame(result)
        val probe = prep.probe
        val aimed = prep.aimed
        if (ok && probe != null && aimed != null) {
            val typed = if (tool.verb == Verb.TypeText) o.argStr("text") else null
            result = session.withEffect(result, probe, tool.verb, readsAtAction, aimed.first, aimed.second, typed)
        }
        // The place before the action is used for attribution; opening an app or a web page instead reads the destination each of them returns.
        if (ok && tool.verb != Verb.LaunchApp && tool.verb != Verb.Navigate) {
            probe?.before?.let { before ->
                val location = if (before.web != null) UrlHost.of(before.web.url)?.let { "actionSite" to JsonPrimitive(it) }
                else (before.packageName ?: before.unreadableApp)?.let { "actionApp" to JsonPrimitive(it) }
                if (location != null) result = result.with(record = JsonObject(result.record + location))
            }
        }
        if (tool.writesScreen && result.content["error"] != JsonPrimitive("invalid_arguments")) session.clearLocated()
        if (config.recordFrames && tool.writesScreen && result.content["error"] != JsonPrimitive("invalid_arguments")) {
            // Re-check the current page's permission and screenshot-protection state; only capture the screen this action was on.
            result = result.with(playback = com.wangzan101.mika.core.run.record.PlaybackCapture(
                prep.playback?.before, result.frame ?: result.image ?: session.playbackFrame(), if (ok) prep.playback?.mark else null))
        }
        return result
    }

    /**
     * The target used to judge the effect: for an action by ref, that element in the model's screen; for typing or clearing without a ref, the input field focused before the action;
     * the frame region is the target's bounds, or for a coordinate action (including points found by vision) a small area around the touch point. (null, null) if neither.
     */
    private fun effectTarget(session: ScreenSession, verb: Verb, o: JsonObject, before: ScreenSnapshot?): Pair<UiElement?, List<Int>?> {
        val ref = o.argStr("ref")?.takeIf { !LOCATED_REF.matches(it) }
        val el = when {
            ref != null -> gateView.snapshotFor(session, o)?.elements?.firstOrNull { it.ref == ref }
            verb == Verb.TypeText || verb == Verb.ClearText -> before?.elements?.firstOrNull { it.focused && it.editable }
            else -> null
        }
        fun num(a: JsonObject, k: String) = (a[k] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()?.toInt()
        val point = gateView.gateArgs(session, verb, o).let { a -> num(a, "x")?.let { x -> num(a, "y")?.let { y -> x to y } } }
        val region = el?.bounds?.takeIf { it.size == 4 } ?: point?.let { (x, y) ->
            val d = EffectTuning.POINT_REGION
            listOf((x - d).coerceAtLeast(0), (y - d).coerceAtLeast(0), (x + d).coerceAtMost(999), (y + d).coerceAtMost(999))
        }
        return el to region
    }

    /**
     * Taps and typing that point at the target by description (the [DESCRIBED_ELEMENT] argument, no ref or coordinates): reads a screen again right now (registering refs), finds the unique matching element,
     * and replaces the arguments with its ref + snapshotId; the judgment, approval, execution and verification that follow are the same as for a ref.
     * When typing and the tree is missing a part or unusable and has no matching input field, it searches by vision (see [bySight]).
     * null for calls that are not of this kind; not found, more than one, or conflicting arguments give a failure result for the model, and nothing is executed.
     */
    suspend fun described(tool: AgentTool?, args: JsonObject): Described? {
        val verb = tool?.verb
        if (verb != Verb.Tap && verb != Verb.TypeText) return null
        val session = tool.capability?.let(sessions::get) ?: return null
        val text = args.argStr(DESCRIBED_ELEMENT)
        if (text == null) {
            if (DESCRIBED_ROLE in args) return Described.Failed(fail("invalid_arguments", "$DESCRIBED_ROLE: only used together with $DESCRIBED_ELEMENT"))
            return null
        }
        DESCRIBED_CONFLICTS.firstOrNull { it in args }?.let {
            return Described.Failed(fail("invalid_arguments", "$DESCRIBED_ELEMENT: give either $DESCRIBED_ELEMENT or $it, not both"))
        }
        val role = args.argStr(DESCRIBED_ROLE)?.trim()?.ifEmpty { null }
        // A screen read internally: the model didn't see it, so it doesn't count as read by the model (doesn't clear "the screen in hand is stale"); this screen is kept as the "before action" for the action that follows
        val snap = screenAttempt { session.snapshot(internal = true) }
            ?: return Described.Failed(fail("screen_unavailable", Feedback["screen_unavailable"]))
        // A page dialog is open: the page is halted and nothing can be tapped
        if (snap.web?.dialog != null) {
            session.clearPrimed()
            return Described.Failed(failCode(DIALOG_OPEN_CODE))
        }
        val observe = session.surface.family.tool("observe")
        val shown = text.trim().take(80)
        val m = DescribedTarget.match(snap.elements, ElementQuery(text, role, field = verb == Verb.TypeText))
        if (m !is DescribedMatch.Found) session.clearPrimed()
        return when (m) {
            is DescribedMatch.Found -> Described.Resolved(
                JsonObject(args.filterKeys { it != DESCRIBED_ELEMENT && it != DESCRIBED_ROLE } +
                    mapOf("ref" to JsonPrimitive(m.element.ref), "snapshotId" to JsonPrimitive(snap.snapshotId))),
                m.element,
                // Not an identical name: say truthfully which one matched the description
                if (m.exact) null else JsonObject(mapOf("resolvedFrom" to JsonPrimitive(shown), "matched" to JsonPrimitive(m.element.name.take(80)),
                    "matchedRef" to JsonPrimitive(m.element.ref), "snapshotId" to JsonPrimitive(snap.snapshotId))),
            )
            is DescribedMatch.Ambiguous -> Described.Failed(fail("element_ambiguous", Feedback.format("described.ambiguous",
                "text" to shown, "count" to m.candidates.size, "snapshot" to snap.snapshotId,
                "candidates" to m.candidates.take(DESCRIBED_LISTED).joinToString("; ") { e ->
                    val near = DescribedTarget.neighbour(e, snap.elements)?.let { " near 「${it.take(30)}」" }.orEmpty()
                    val off = if (DescribedTarget.usable(e, verb == Verb.TypeText)) "" else " (not actionable)"
                    "${e.ref} ${e.role} 「${e.name.take(40)}」 at ${e.bounds}$near$off"
                })))
            DescribedMatch.None -> {
                // Typing while this screen's tree is missing a part or unusable: no match in the tree doesn't mean it isn't on screen, so search for the field by vision instead
                val locator = session.locator
                val named = DescribedTarget.match(snap.elements, ElementQuery(text, role)) as? DescribedMatch.Found
                val unexposedField = named?.exact == true && !named.element.role.endsWith("Button", ignoreCase = true)
                if (verb == Verb.TypeText && locator != null && (session.treeBlind(snap) || unexposedField)) bySight(session, locator, args, shown)
                else Described.Failed(fail("element_not_found", Feedback.format("described.none",
                    "text" to shown, "role" to (role?.let { " with role $it" } ?: ""), "observe" to observe)))
            }
        }
    }

    /**
     * Searches by vision for the input field pointed at by description (the same checks as find_visually: a second look with a red box, unsupported ones are flagged), and replaces the arguments with the @vN found:
     * from then on it is the same as the model passing @vN itself: first check the frame hasn't changed, the tap goes through the irreversibility judgment, and after pasting the on-screen text is used to check whether the tap hit.
     */
    private suspend fun bySight(session: ScreenSession, locator: Locator, args: JsonObject, shown: String): Described =
        when (val r = locator.locate(shown, null)) {
            // Looked but not found (or the vision look failed): rephrase or give a point; when the frame can't be obtained or can't be viewed (protected, no app open yet), follow the find_visually explanation
            is LocateResult.NotFound -> Described.Failed(fail("element_not_found", Feedback.format("described.not_seen",
                "text" to shown, "reason" to r.reason,
                "next" to if (r.reason in SIGHT_MISSED) Feedback["described.not_seen.retry"] else r.message)))
            is LocateResult.Found -> {
                session.locatedInfo[r.ref] = Located(shown, null, r.seen, r.unverified)
                Described.Resolved(
                    JsonObject(args.filterKeys { it != DESCRIBED_ELEMENT && it != DESCRIBED_ROLE } +
                        mapOf("ref" to JsonPrimitive(r.ref), "snapshotId" to JsonPrimitive(r.snapshotId))),
                    null,
                    JsonObject(listOfNotNull("resolvedFrom" to JsonPrimitive(shown), "foundBySight" to JsonPrimitive(true),
                        r.seen?.let { "seen" to JsonPrimitive(it) }).toMap()),
                )
            }
        }

    /** The target of this step as seen by the execution entry point (see [ActionTarget]); read-only, it performs no action. */
    fun actionTarget(tool: AgentTool?, args: JsonObject): ActionTarget {
        val session = sessionFor(tool)
        val verb = tool?.verb
        val checked = gateView.gateArgs(session, verb, args)
        return ActionTarget(checked, gateView.snapshotFor(session, checked), gateView.visionSourced(session, verb, args),
            gateView.confirmedSeen(session, verb, args), snapshotAgeMs(args.argStr("snapshotId")), ::peek)
    }

    /** How many milliseconds ago that screen read was; null if it isn't among the recent reads of any screen. */
    private fun snapshotAgeMs(snapshotId: String?): Long? = sessions.values.firstNotNullOfOrNull { s ->
        s.recentSnapshots.firstOrNull { it.snapshotId == snapshotId }?.let { snap -> s.readAt[snap.snapshotId]?.let { System.currentTimeMillis() - it } }
    }

    /** That screen read (looked up by the snapshotId in the arguments on the screen of tool [tool]); null if it isn't among the recent reads. */
    fun snapshotFor(tool: AgentTool?, args: JsonObject): ScreenSnapshot? = gateView.snapshotFor(sessionFor(tool), args)

    /** For the run record: the port ref that the model ref maps to right now; empty when stable refs are off, there is no @eN, or the ref has expired. */
    override fun portRecord(tool: AgentTool?, args: JsonObject): JsonObject = gateView.portRecord(sessionFor(tool), args)

    /** When the previous call was a write, its target element (null if none or unrecognized) and the anchors before the action; otherwise null. */
    fun lastActionTarget(): Pair<Selector?, Anchors>? = gateView.capture?.let { it.target to it.before }

    /** The screen before the previous write was protected by the system against screenshots. */
    fun lastActionProtected(): Boolean = gateView.capture?.snapshot?.protected == true

    /** Reads a screen now, after the previous write (no refs registered), and takes the text that appeared after the action; null if it wasn't a write or can't be read. */
    suspend fun actionAfter(): Anchors? {
        if (gateView.capture == null) return null
        return peek()?.let(::anchorsAfter)
    }

    /** Same as above, using the post-action screen the caller has already read. */
    fun anchorsAfter(after: ScreenSnapshot): Anchors? = gateView.anchorsAfter(after)

    /** Reads the most recently operated screen again right now, without registering refs or changing the screen read the model holds; null if it can't be read. */
    suspend fun peek(): ScreenSnapshot? = session.peek()

    /** Waits for the most recently operated screen to settle, at most [timeoutMs]; returns as usual even when the state can't be read. */
    override suspend fun settle(timeoutMs: Long) {
        screenAttempt { session.screen.waitStable(timeoutMs) }
    }

    /** The current frame (original image) of the most recently operated screen and its frame ID, registered for playback; protected pages and payment pages are not captured; null when it can't be captured. */
    override suspend fun visibleText(): List<String> = peek()?.elements?.map { it.name }.orEmpty()

    override suspend fun waitUntil(until: Until, clock: () -> Long, interrupted: () -> Boolean): UntilOutcome =
        UntilWait(session.screen, ::peek, clock, interrupted).run(until)

    override suspend fun imageNow(): Pair<ByteArray, Int>? = session.currentFrame()

    /** The screen sent after an action when the main model can view images: the frame and element table are from the same moment; null when there is no app on the screen yet. */
    override suspend fun viewNow(): ToolDispatcher.Glance? = session.currentView()

    /** Which screen reads the model can still see right now (after trimming and compaction); when the base of a diff isn't among them, the full version is sent. */
    override fun setVisible(ids: Set<String>) { sessions.values.forEach { it.visible = ids } }

    /** The current version of this screen written in the run state (mobile or desktop version of a web page); null if none or unreadable. */
    override suspend fun mode(): String? = focus.surfaces.firstNotNullOfOrNull { it.mode }?.invoke()
}

private val APP_TARGET_VERBS = setOf(Verb.LaunchApp, Verb.OpenLink, Verb.ShareText, Verb.SetAlarm, Verb.SetTimer, Verb.ShowAlarms, Verb.AddCalendarEvent)
