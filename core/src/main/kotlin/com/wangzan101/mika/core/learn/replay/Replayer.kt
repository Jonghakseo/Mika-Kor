// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.replay

import com.wangzan101.mika.core.net.jsonObjectOrNull
import com.wangzan101.mika.core.action.ActionExecutor
import com.wangzan101.mika.core.action.ActionOutcome
import com.wangzan101.mika.core.action.Origin
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.run.ManualControl
import com.wangzan101.mika.core.run.SKIPPED_FOR_NEW_MESSAGE
import com.wangzan101.mika.core.run.record.Redactor
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.run.record.RunSink
import com.wangzan101.mika.core.safety.gate.TargetAppRestoreFailed
import com.wangzan101.mika.core.screen.uistate.ScreenSnapshot
import com.wangzan101.mika.core.screen.uistate.UiElement
import com.wangzan101.mika.core.screen.uistate.interfaces
import com.wangzan101.mika.core.tool.ToolDispatcher
import com.wangzan101.mika.core.screen.map.ScreenGraph
import com.wangzan101.mika.core.screen.map.ScreenMapRender
import com.wangzan101.mika.core.screen.map.ScreenRecognizer
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.math.hypot
import com.wangzan101.mika.core.tool.Verb

sealed interface ReplayOutcome {
    /** Number of steps completed (or that passed the check). */
    val done: Int

    data class Completed(override val done: Int) : ReplayOutcome
    /**
     * [executed]: step done+1 really was executed (the UI may already have changed); false if it was rejected before execution (arguments, link, expired ref, app in use, etc.).
     * [error] is the error code from that step's tool result, passed on to the model on hand back.
     */
    data class Diverged(
        override val done: Int, val expected: String, val seen: String, val executed: Boolean = false, val error: String? = null,
        /** Which screen it landed on and where it can go from there (given when there is a screen map; used in the hand-back text). */
        val screenMap: String? = null,
        /** This step was not executed or could not be judged for environmental reasons (the user is using this app, another task holds it, the screen cannot be read, the page before the action is still loading...): it does not show that the route itself does not match. */
        val blocked: Boolean = false,
    ) : ReplayOutcome
    /** The next step is an irreversible action (or can't be judged); stop before it and hand back to the model to go through the normal confirmation flow. */
    data class StoppedForConfirmation(override val done: Int) : ReplayOutcome
}

/**
 * Follows a route step by step without calling the model. Each step: lock-screen gate -> read the screen -> light check (foreground package name, pre-action anchors, unique selector match) ->
 * execute through [ActionExecutor] (stop on any guard warning; stop if irreversible or unclear, replay never assumes the user approved) -> check the change after the action.
 * Stop on any mismatch and hand back to the model. Typed text only comes from fixed text in the route and slot values from this time's own words.
 */
class Replayer(
    private val tools: ToolDispatcher,
    private val executor: ActionExecutor,
    private val gate: suspend () -> Unit,
    private val sink: RunSink,
    private val clock: () -> Long = System::currentTimeMillis,
    /** This app's screen map (if present, checks against the map; otherwise falls back to the current behaviour). */
    private val graph: ScreenGraph? = null,
) {
    private var seq = 0

    suspend fun run(choice: RouteChoice): ReplayOutcome {
        val steps = choice.route.steps
        val total = steps.size
        fun event(i: Int, matched: Boolean, detail: String) =
            emit(RunEvent.Replay(clock(), choice.route.id, i + 1, total, matched, Redactor.text(detail)))

        for ((i, step) in steps.withIndex()) {
            fun diverged(why: String, seen: String, executed: Boolean = false, error: String? = null, screenMap: String? = null, blocked: Boolean = false): ReplayOutcome {
                event(i, false, why)
                return ReplayOutcome.Diverged(i, describe(step, choice.slots) + " ($why)", seen, executed, error, screenMap, blocked)
            }
            val verb = tools.index[step.tool]?.takeIf { it.routable }?.verb ?: return diverged("not a replayable action", "")
            // Wait first if the screen is locked or taken; after waiting, read the screen, and both the check and the execution go by the screen after the wait (the execution entry point does not wait a second time)
            try { gate() } catch (_: com.wangzan101.mika.core.safety.gate.ScreenRecoveryRequired) {
                return diverged("screen changed during lock; read the current state before continuing", "", blocked = true)
            } catch (e: TargetAppRestoreFailed) {
                return diverged("could not restore the target app", e.message.orEmpty(), error = TargetAppRestoreFailed.CODE, blocked = true)
            }
            var snap = read() ?: return diverged("the screen could not be read", "", blocked = true)
            // The page was still changing during the read and the check did not match: anchors and target may just not be there yet; wait for it to settle, read again and check again
            if (snap.changedDuringRead && !fits(snap, step, choice.slots)) {
                tools.settle(SETTLE_MS)
                snap = read() ?: return diverged("the screen could not be read", "", blocked = true)
            }
            if (snap.protected) return diverged("the page is protected", PROTECTED_SEEN)
            val seen = summary(snap)
            // The screen is still changing after the wait (animations, marquees, live streams and the like): a failed check does not show the route does not match, so it counts as an environmental reason (too many in a row also disables it, see RouteReplay)
            val loading = snap.changedDuringRead
            step.before.packageName?.let { if (snap.packageName != it) return diverged("the foreground app is not $it", seen) }
            if (!anchored(snap, step)) return diverged("the page before the action does not match", seen, blocked = loading)

            val args = build(step, choice.slots) ?: return diverged("the slots in the arguments cannot be filled", seen)
            val target = step.target?.let { sel ->
                find(snap, sel, choice.slots) ?: return diverged("the target element is not unique or not found", seen, blocked = loading)
            }
            if (verb == Verb.Tap && target == null) return diverged("the tap has no target to check", seen)
            // Only open links still present in the reference material at this moment: if the material changed, the link recorded in the route is no longer allowed
            if (verb == Verb.OpenLink) {
                fun arg(k: String) = (args[k] as? JsonPrimitive)?.contentOrNull
                if (!tools.linkAllowed(arg("action"), arg("uri"), arg("package"))) return diverged("the link is no longer in the reference material", seen)
            }
            val call = target?.let { JsonObject(args + mapOf("ref" to JsonPrimitive(it.ref), "snapshotId" to JsonPrimitive(snap.snapshotId))) } ?: args

            val id = "replay-${++seq}"
            val out = when (val o = executor.run(Part.ToolCall(id, step.tool, call.toString()), Origin.Replay)) {
                is ActionOutcome.Ran -> o
                is ActionOutcome.Refused -> when (o.code) {
                    "guard_stopped", "guard_warning" -> return diverged("the action guard raised a warning", seen)
                    "confirmation_required", "confirmation_mismatch" -> {
                        event(i, false, "irreversible action, handed back to the model for confirmation")
                        return ReplayOutcome.StoppedForConfirmation(i)
                    }
                    "target_unresolved" -> return diverged("cannot tell which element the tap would hit", seen)
                    "own_app" -> return diverged("it acts on Mika itself", seen)
                    // #217: when replay from a non-Ui/unattended source reaches a payment step, the approval policy rejects it automatically; this turn will never
                    // get approval, so it is not "waiting for confirmation": hand back to the model to explain to the user, then wrap up as not done.
                    "approval_unavailable" -> return diverged(
                        "this run cannot get approval for a payment step", seen,
                        error = "approval_unavailable",
                    )
                    // The user took over midway and touched the screen: this step was not done, which says nothing about whether the route is right
                    ManualControl.CHANGED -> return diverged("the user took over the screen", seen, error = o.code, blocked = true)
                    // App access settings do not allow touching this app (or the foreground cannot be recognized), and other refusals: this step was not done; hand the error code back to the model
                    else -> return diverged("the action was refused", seen, error = o.code)
                }
                is ActionOutcome.Cancelled -> return diverged("cancelled", seen, blocked = true)
            }
            val exec = out.exec
            // Read only one screen after the action: used both for route anchors and for "did the expected text appear"
            val fresh = out.seen ?: tools.interfaces.peek()
            val effective = effectiveWrite(verb, exec.content)
            val now = fresh?.let { if (it.protected) PROTECTED_SEEN else summary(it) } ?: seen
            if (exec.outcome != null || exec.content["ok"] != JsonPrimitive(true)) {
                val error = (exec.content["error"] as? JsonPrimitive)?.contentOrNull
                // Refused before execution (the app is held and the like): this step was not done, which says nothing about whether the route is right
                val executed = exec.outcome != null || error !in NOT_EXECUTED
                return diverged("the action failed" + error?.let { ": $it" }.orEmpty(), now, executed = executed, error = error,
                    blocked = !executed && error in BLOCKED_BEFORE)
            }
            val shown = fresh?.elements?.map { it.name.trim() }?.toSet().orEmpty()
            val landed = exec.content["changed"] == JsonPrimitive(true) || exec.content["verification"] == JsonPrimitive("match") ||
                (effective && verb in OPENS) ||
                step.after.texts.any { it in shown }
            if (!landed) return diverged("no expected change after the action", now, executed = true)
            // Screen map check: changed=true may still land on the wrong screen; recognize the screen landed on and compare it with the expected one; if wrong, read again once (during a transition the read may lag behind navigation), and hand back only if still wrong
            val g = graph
            if (g != null && step.after.texts.isNotEmpty()) {
                val expected = ScreenRecognizer.identify(step.after.texts.toSet(), g.nodes())
                if (expected != null) {
                    var landedId = fresh?.let { ScreenRecognizer.identify(RouteAnchors.texts(it).toSet(), g.nodes())?.id }
                    if (landedId != expected.id) {
                        val retry = tools.interfaces.peek()
                        landedId = retry?.let { ScreenRecognizer.identify(RouteAnchors.texts(it).toSet(), g.nodes())?.id }
                        if (landedId != expected.id) {
                            val pos = ScreenMapRender.renderPosition(g, landedId)
                            return diverged("landed on a different screen", pos.ifEmpty { now }, executed = true, screenMap = ScreenMapRender.renderMap(g, landedId))
                        }
                    }
                }
            }
            event(i, true, describe(step, choice.slots))
        }
        return ReplayOutcome.Completed(total)
    }

    /** Anchors before the action: at least two of the texts recorded (all of them when fewer than two) are still there. */
    private fun anchored(s: ScreenSnapshot, step: RouteStep): Boolean {
        val names = s.elements.map { it.name.trim() }.toSet()
        return step.before.texts.count { it in names } >= minOf(2, step.before.texts.size)
    }

    /** This screen fits this step: the foreground app, the anchors before the action and the target element (if any) all match. */
    private fun fits(s: ScreenSnapshot, step: RouteStep, slots: List<String>): Boolean =
        (step.before.packageName == null || s.packageName == step.before.packageName) && anchored(s, step) &&
            (step.target == null || find(s, step.target, slots) != null)

    private suspend fun read(): ScreenSnapshot? = try {
        // Read the screen the route is on at this moment (the one of the most recent action)
        val dump = tools.index.nameOf(Verb.ListElements, tools.surface)!!
        val r = tools.executeRead(Part.ToolCall("replay-read-${++seq}", dump, "{}"), 0)
        (r.content["snapshotId"] as? JsonPrimitive)?.contentOrNull?.let { tools.interfaces.snapshotFor(tools.declared(dump), JsonObject(mapOf("snapshotId" to JsonPrimitive(it)))) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** Removes refs; `{n}` in every string argument is replaced with the slot value. null if a slot number is out of range, or a non-string argument contains a slot. */
    private fun build(step: RouteStep, slots: List<String>): JsonObject? {
        val o = Json.jsonObjectOrNull(step.argsJson) ?: return null
        val out = mutableMapOf<String, JsonElement>()
        for ((k, v) in o) {
            if (k == "ref" || k == "snapshotId" || k == "target") continue
            out[k] = when {
                v is JsonPrimitive && v.isString -> JsonPrimitive(fill(v.content, slots) ?: return null)
                SLOT.containsMatchIn(v.toString()) -> return null
                else -> v
            }
        }
        return JsonObject(out)
    }

    /**
     * Find the unique target on the current screen by selector. An empty name is not compared; `{n}` is first replaced with the slot value.
     * Unique at recording time but now more than one: the page is no longer what it was (e.g. the list has gained an item with the same name), reject.
     * Not unique at recording time: take the one with the same ordinal, and accept it only if it is within 15% of the screen width of the recorded position.
     */
    private fun find(s: ScreenSnapshot, sel: Selector, slots: List<String>): UiElement? {
        val name = fill(sel.name, slots) ?: return null
        val same = s.elements.filter { it.role == sel.role && it.resourceId == sel.resourceId && (name.isEmpty() || it.name.trim() == name) }
        if (same.size == 1) return same.single()
        if (same.isEmpty() || sel.uniqueAtRecord || sel.bounds.size != 4) return null
        fun near(e: UiElement) = e.bounds.size == 4 && hypot(cx(e.bounds) - cx(sel.bounds), cy(e.bounds) - cy(sel.bounds)) <= NEAR
        val pick = same.getOrNull(sel.ordinal)?.takeIf(::near) ?: return null
        return pick.takeIf { same.count(::near) == 1 }
    }

    private fun cx(b: List<Int>) = (b[0] + b[2]) / 2.0
    private fun cy(b: List<Int>) = (b[1] + b[3]) / 2.0

    private fun summary(s: ScreenSnapshot): String =
        "${s.packageName ?: "unknown app"}: " + s.elements.map { it.name.trim() }.filter { it.isNotEmpty() }.distinct().take(8).joinToString(", ")

    private fun emit(e: RunEvent) {
        try { sink.event(e) } catch (x: CancellationException) { throw x } catch (x: Exception) { /* A failed record does not affect replay */ }
    }

    companion object {
        /** These errors reject before the action is executed; the UI was not touched. */
        private val NOT_EXECUTED = setOf(
            "invalid_arguments", "unknown_tool", "invalid_link", "link_unresolved", "ref_expired", "app_in_use_by_other_task",
            "app_wait_would_deadlock", "app_wait_timed_out",
            "app_in_use_by_user", "app_not_found", "no_app_open", "confirmation_required", "batch_stopped",
            SKIPPED_FOR_NEW_MESSAGE,
        )

        /**
         * Those among them that are environmental and do not show the route itself does not match: the user is using this app on their own screen, another task holds it (and waiting did not help),
         * the user cut in before the action. Unlike "app not installed" or "link cannot be opened", these usually clear up after a while or on another request.
         * A takeover by the user midway (manual_control_changed) comes back as a refusal and is recognized separately at execution.
         */
        private val BLOCKED_BEFORE = setOf(
            "app_in_use_by_user", "app_in_use_by_other_task", "app_wait_would_deadlock", "app_wait_timed_out",
            SKIPPED_FOR_NEW_MESSAGE,
        )

        /** The page was still changing during the screen read: wait at most this long for it to settle before reading again. */
        private const val SETTLE_MS = 1_500L

        /** 15% of the screen width (0-999 coordinates). */
        private const val NEAR = 150.0
        private const val PROTECTED_SEEN = "a protected page"
        private val SLOT = Regex("\\{(\\d+)\\}")

        /** Replaces `{n}` with the n-th slot value; null if the slot number does not exist. */
        internal fun fill(s: String, slots: List<String>): String? {
            var bad = false
            val out = SLOT.replace(s) { m -> slots.getOrNull(m.groupValues[1].toInt() - 1) ?: run { bad = true; "" } }
            return out.takeUnless { bad }
        }

        /** Description of one step for the model. */
        fun describe(step: RouteStep, slots: List<String>): String {
            val o = Json.jsonObjectOrNull(step.argsJson)
            val what = listOfNotNull(
                step.target?.name?.let { fill(it, slots) }?.takeIf { it.isNotEmpty() }?.let { "「$it」" },
                (o?.get("text") as? JsonPrimitive)?.contentOrNull?.let { fill(it, slots) }?.let { "type 「$it」" },
                (o?.get("package") as? JsonPrimitive)?.contentOrNull,
                (o?.get("direction") as? JsonPrimitive)?.contentOrNull,
                (o?.get("key") as? JsonPrimitive)?.contentOrNull,
            ).joinToString(" ")
            return if (what.isEmpty()) step.tool else "${step.tool} $what"
        }
    }
}
