// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate

import com.wangzan101.mika.core.capability.CapabilityKey
import com.wangzan101.mika.core.prompt.Feedback
import com.wangzan101.mika.core.tool.FAILURE_MESSAGES
import com.wangzan101.mika.core.tool.HINT_NOT_SETTLED
import com.wangzan101.mika.core.tool.HINT_TAP_UNCHANGED
import com.wangzan101.mika.core.tool.ToolContext
import com.wangzan101.mika.core.tool.ToolDispatcher
import com.wangzan101.mika.core.tool.ToolExecution
import com.wangzan101.mika.core.tool.fail
import com.wangzan101.mika.core.tool.refExpired
import com.wangzan101.mika.core.tool.okObj
import com.wangzan101.mika.core.tool.switchHint
import com.wangzan101.mika.core.screen.vision.LocateRegistry
import com.wangzan101.mika.core.screen.vision.Locator
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * The UI state in the tool context: put there at the start by [Interfaces.attach]; tools with a UI (phone, web, and general tools that name a screen) take it from here.
 * The tool engine (core/tool) does not know about these, and only reaches the UI side through [com.wangzan101.mika.core.tool.SurfaceLayer].
 */

/** The key of the UI state in the tool context. */
internal val INTERFACES = CapabilityKey<Interfaces>("interfaces")

/** This task's UI state (the one put in at the start). */
internal val ToolContext.interfaces: Interfaces get() = this[INTERFACES] ?: error("interfaces not attached")

/** The UI state of the dispatcher's task (used by the execution entry point and by replay when judging by screen reads). */
internal val ToolDispatcher.interfaces: Interfaces get() = ctx.interfaces

/** The screen-reading state of each screen, keyed by capability id. */
internal val ToolContext.sessions: Map<String, ScreenSession> get() = interfaces.sessions

/** Which screen was operated most recently. */
internal val ToolContext.focus: SurfaceFocus get() = interfaces.focus

/** The screen-reading state of the screen being operated right now (the dispatcher records it before each call from the screen the tool belongs to, see [focus]). */
internal val ToolContext.session: ScreenSession get() = sessions.getValue(focus.current.id)
internal val ToolContext.screen: ScreenPort get() = session.screen

/** The screen being operated right now. */
internal val ToolContext.surface: Surface get() = focus.current
internal val ToolContext.lastSnapshot: ScreenSnapshot? get() = session.lastSnapshot

/** Points found by find_visually on that screen right now (@vN); cleared after any write action on that screen. */
internal val ToolContext.located: LocateRegistry get() = session.located
internal val ToolContext.locatedInfo: MutableMap<String, Located> get() = session.locatedInfo

/** describe has been viewed since the last write action: coordinate taps in the meantime are treated as points obtained from vision. */
internal var ToolContext.described: Boolean
    get() = session.described
    set(v) { session.described = v }
internal val ToolContext.locator: Locator? get() = session.locator

internal fun ToolContext.clearLocated() = session.clearLocated()

/** Turns the port's action result into a tool result: no change, switched to another app, and page not settled all go into hints; failures get an explanation by error code. */
internal fun ToolContext.action(r: ActionResult): ToolExecution = when (r) {
    is ActionResult.Ok -> {
        // Switched to another app (not something like a payment page the target app opened itself): the payment declaration is void
        if (r.appSwitched != null && !r.switchedByTarget) refusedPay = null
        val hints = listOfNotNull(
            HINT_TAP_UNCHANGED.takeIf { r.changed == false && !reportsEffect && r.opened == null },
            // An app that opened on the user's main screen and was moved back is explained by the line below; do not also say it was switched away
            r.appSwitched?.takeIf { r.opened == null }?.let { switchHint(it, r.switchedByTarget) },
            HINT_NOT_SETTLED.takeIf { r.settled == false },
            r.coveredBy?.let { Feedback.format("covered_by", "pkg" to it) },
            r.opened?.let { openedHint(it) },
            // The system is asking on the user's screen; leave the choice to the user: do not say how to choose
            r.chooser?.takeIf { r.opened?.picker != true }?.let { Feedback.format("launch.chooser", "pkg" to it.packageName) },
            // When the other copy is what was wanted, no need to point out that the other copy opened; when the opened copy is not the wanted one, say so plainly
            (r.opened?.inProfile ?: r.inProfile)?.takeIf { it == OpenedElsewhere.OTHER_PROFILE && r.requestedUser == null }?.let { Feedback["profile.other"] },
            r.requestedUser?.takeIf { r.profileUser != null && r.profileUser != it }?.let { wanted ->
                if (r.inProfile == OpenedElsewhere.MAIN_PROFILE) Feedback["profile.main_not_requested"]
                else Feedback.format("profile.copy_not_requested", "user" to "${r.profileUser}", "wanted" to "$wanted")
            },
            r.hint,
        )
        ToolExecution(okObj {
            r.changed?.let { put("changed", it) }
            r.appSwitched?.let { put("app_switched", it) }
            if (r.appSwitched != null && r.switchedByTarget) put("opened_by_target", true)
            if (r.relocated) put("relocated", true)
            r.relocatedTo?.takeIf { r.relocated }?.let { put("relocatedTo", it) }
            if (r.settled == false) put("settled", false)
            r.coveredBy?.let { put("coveredBy", it) }
            r.chooser?.let { put("chooser", it.toJson()) }
            r.opened?.let { put("opened", it.toJson()) }
            r.inProfile?.let { put("inProfile", it) }
            r.profileUser?.let { put("profileUser", it) }
            r.requestedUser?.let { wanted -> r.profileUser?.let { put("requestedCopy", it == wanted) } }
            if (hints.isNotEmpty()) put("hint", hints.joinToString(" "))
        }, changed = r.changed)
    }
    is ActionResult.Failed ->
        if (r.reason == "ref_expired") refExpired(Feedback["ref_expired"], "element_lost")
        else {
            val code = r.reason.takeIf { Regex("^[a-z][a-z0-9_]*$").matches(it) } ?: "action_failed"
            val message = FAILURE_MESSAGES[code] ?: Feedback.format("action_failed", "reason" to r.reason)
            fail(code, r.hint?.let { "$message $it" } ?: message)
        }
}

/**
 * The line given to the model when an action made an app open on the user's main screen: if it was moved back, say to continue on Mika's screen and not to tap again; if the system is asking on the user's screen which one to open,
 * say the choice is left to the user, not to tap again nor choose for the user, and that the next action will wait until the user has chosen; if the user dismissed that question, or the user handled it themselves, say so plainly;
 * a dialog the user must handle themselves (sign-in verification and the like) stays on the user's screen: say not to move it back and ask the user to tap there; if it stayed untouched on the user's screen (the user is using it),
 * say not to do it again and ask the user to handle it.
 */
internal fun openedHint(o: OpenedElsewhere): String {
    val app = o.app ?: o.packageName
    return when {
        o.closed -> Feedback["spill.picker_closed"]
        o.byUser -> Feedback.format("spill.user_done", "app" to app)
        o.picker && o.onUserScreen -> Feedback.format("spill.user_picking", "app" to app)
        o.needsUser && o.onUserScreen -> Feedback.format("spill.user_popup", "app" to app)
        o.onUserScreen -> Feedback.format("spill.in_use", "app" to app)
        else -> Feedback.format("spill.pulled_back", "app" to app)
    }
}

/**
 * When stable refs are on, first translate the model ref into the port ref, then hand it to [act]: a retired ref returns ref_expired and is not executed;
 * a ref from an older screen that is still in the latest screen is executed as usual and marked relocated. The run record also notes the port ref.
 */
internal suspend fun ToolContext.withPortRef(ref: Pair<String, String>?, act: suspend (Pair<String, String>?) -> ToolExecution): ToolExecution {
    val st = session.stabilizer
    if (st == null || ref == null) return act(ref)
    val r = when (val resolved = st.resolve(ref.first, ref.second)) {
        is Resolved.Current -> resolved
        is Resolved.Stale -> return refExpired(Feedback["ref_expired"], resolved.cause.wire)
    }
    val e = act(r.portRef to r.portSnapshotId)
    val content = if (r.relocated && e.content["ok"] == JsonPrimitive(true)) JsonObject(e.content + ("relocated" to JsonPrimitive(true))) else e.content
    return ToolExecution(content, changed = e.changed, outcome = e.outcome, frame = e.frame, images = e.images,
        record = JsonObject(e.record + buildJsonObject { put("portRef", r.portRef); put("portSnapshotId", r.portSnapshotId) }))
}

/** The screen used for coordinate conversion: the most recent screen read, or a fresh read if there has been none yet. */
internal suspend fun ToolContext.lastOrSnapshot(): ScreenSnapshot = session.lastSnapshot ?: session.snapshot()

/** Checks the app named in a confirmation declaration against how the current screen writes it (package name on the phone, site host name on the web). */
internal fun ToolContext.confirmTarget(app: String): String = surface.declaredTarget(app)
