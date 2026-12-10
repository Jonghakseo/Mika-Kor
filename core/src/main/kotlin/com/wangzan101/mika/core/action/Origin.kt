// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.action

/** How sub-step frames are saved: left to the caller (a single model step saves them in its own order), saved right away only when the screen changed, or not saved. */
enum class Frames { Caller, WhenChanged, None }

/** Who the explanation for a block is written for: the model (Chinese explanation, confirmation flow), a page script (the error the script gets), or the caller explaining by code itself. */
enum class RefusalStyle { Model, Script, Code }

/**
 * The places where one origin intentionally differs from the others are written only here; the execution order itself is the same for all origins.
 * [source] is the source in the run record.
 */
data class OriginPolicy(
    val source: String,
    /** Can let a payment through with the user's approval; other origins stop at a payment and hand back to the model, never assuming the user approved. */
    val usesGrant: Boolean,
    /** Judges irreversibility even without a confirmation gate: a sub-step that hits stops, without relying on the gate. */
    val judgeWithoutGate: Boolean,
    /** Which element is tapped cannot be found: true does not execute; false lets it through but leaves a trace. */
    val refuseUnresolved: Boolean,
    /** Does not execute as soon as a guard gives any warning (replay follows the route; any anomaly is handed back to the model). */
    val stopOnGuardWarning: Boolean,
    /** The caller has just waited on the lock screen gate before reading the screen (replay checks against the screen after the wait), so it does not wait again before executing. */
    val gatedByCaller: Boolean,
    /** Reads are counted only within the call they belong to; at most a reminder, never stopping the task (polling reads in a page script). */
    val isolatedReads: Boolean,
    /** The longest an action may wait; when time is up it hands back with action_timeout (the action did not finish; the caller should read the screen first and then continue). */
    val actionCapMs: Long,
    /** Once an action starts it is finished and recorded (not cancellable): neither a page script timeout nor task cancellation may cut it off halfway. */
    val finishOnceStarted: Boolean = false,
    val frames: Frames,
    /** Records the target element and the anchors before and after, which routes need (when replay is on). */
    val routeTargets: Boolean,
    /** The call blocked by the confirmation gate is itself the result handed to the model, and is written to the run record as usual. */
    val recordsRefusal: Boolean,
    val refusals: RefusalStyle,
)

/** Where an action comes from; [step] is the loop turn it belongs to. */
sealed interface Origin {
    val step: Int
    val policy: OriginPolicy

    /** One tool call by the model. */
    data class Model(override val step: Int) : Origin {
        override val policy get() = MODEL
    }

    /** One step in do_steps. */
    data class Batch(override val step: Int) : Origin {
        override val policy get() = BATCH
    }

    /** One `mika.*` action in web_script. */
    data class Script(override val step: Int) : Origin {
        override val policy get() = SCRIPT
    }

    /** One step of route replay (no model call). */
    data object Replay : Origin {
        override val step = 0
        override val policy get() = REPLAY
    }

    /** A low-level tool call from the MCP server; there is no model, but it still has to pass through the same execution entry point. */
    data class McpTool(override val step: Int) : Origin {
        override val policy get() = MCP_TOOL
    }

    companion object {
        /** Cap for one page script action: opening a URL waits up to 20 seconds for loading, plus a margin to wait for the page to settle. */
        const val SCRIPT_ACTION_CAP_MS = 40_000L
        /**
         * Total time limit for one action from the other origins: only catches actions that hang and have no time limit of their own. It must be longer than the tool with the longest built-in limit (a sandbox command's timeoutSec up to 600 seconds,
         * waiting for another task to release an App up to 180 seconds), so it does not cut them off early; time spent waiting on the user (follow-up questions, takeover, confirmation) is not part of the action and is not limited by it.
         */
        const val ACTION_CAP_MS = 11 * 60_000L

        // Only a single model step can let a payment through with the user's approval; other origins stop at a payment and hand back
        private val MODEL = OriginPolicy(
            "model", usesGrant = true, judgeWithoutGate = false, refuseUnresolved = false, stopOnGuardWarning = false,
            gatedByCaller = false, isolatedReads = false, actionCapMs = ACTION_CAP_MS, frames = Frames.Caller, routeTargets = true,
            recordsRefusal = true, refusals = RefusalStyle.Model,
        )
        private val BATCH = OriginPolicy(
            "batch", usesGrant = false, judgeWithoutGate = true, refuseUnresolved = true, stopOnGuardWarning = false,
            gatedByCaller = false, isolatedReads = false, actionCapMs = ACTION_CAP_MS, frames = Frames.WhenChanged, routeTargets = true,
            recordsRefusal = false, refusals = RefusalStyle.Code,
        )
        // A script is a piece of program on a web page and cannot be replayed as a step of a route
        private val SCRIPT = OriginPolicy(
            "script", usesGrant = false, judgeWithoutGate = true, refuseUnresolved = true, stopOnGuardWarning = false,
            gatedByCaller = false, isolatedReads = true, actionCapMs = SCRIPT_ACTION_CAP_MS, finishOnceStarted = true, frames = Frames.WhenChanged, routeTargets = false,
            recordsRefusal = false, refusals = RefusalStyle.Script,
        )
        // Replay matches the single model step: without a confirmation gate it does not judge
        private val REPLAY = OriginPolicy(
            "replay", usesGrant = false, judgeWithoutGate = false, refuseUnresolved = true, stopOnGuardWarning = true,
            gatedByCaller = true, isolatedReads = false, actionCapMs = ACTION_CAP_MS, frames = Frames.None, routeTargets = true,
            recordsRefusal = false, refusals = RefusalStyle.Code,
        )
        private val MCP_TOOL = OriginPolicy(
            "mcp_tool", usesGrant = false, judgeWithoutGate = true, refuseUnresolved = true, stopOnGuardWarning = true,
            gatedByCaller = false, isolatedReads = false, actionCapMs = ACTION_CAP_MS, frames = Frames.None, routeTargets = false,
            recordsRefusal = true, refusals = RefusalStyle.Code,
        )
    }
}

/** The initiator of an action. Origin is kept as the name for old callers; RunOrigin only says where this run comes from. */
typealias Invoker = Origin
