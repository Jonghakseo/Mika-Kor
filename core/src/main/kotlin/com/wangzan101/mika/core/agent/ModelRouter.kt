// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.tool.Verb

/** What happened in the previous step, looked at when deciding which model to use for the next step. */
data class StepContext(
    val step: Int,
    val lastOk: Boolean,
    val lastHadGuard: Boolean,
    /** Whether the screen changed after the previous step; null when a screen-reading kind of step does not report it. */
    val lastChanged: Boolean?,
    /** Replay hand back, batch stop, sent back by the check, or resuming after a takeover or after asking the user. */
    val lastWasRecovery: Boolean,
    val sameAppAsLast: Boolean,
    /** The context to be sent contains a screenshot; a light model that cannot view images cannot take it. */
    val hasImages: Boolean = false,
    /** The user spoke again after the last model reply (steer): the goal must be understood again, so this step goes to the main model. */
    val userSpoke: Boolean = false,
)

/**
 * The split under the experimental switch lightSteps: simple steps go to the light model, the rest go to the main model.
 * When no light model is configured or it does not support tool calling, the main model is always used. When a step has an error, a guard notice, or an unchanged screen, the next [TROUBLE_STEPS] steps are forced onto the main model.
 * The step in which the user has just steered ([StepContext.userSpoke]) also goes to the main model.
 *
 * The light side keeps the multi-level fallback (Light Waterfall Chain): when the current light model is unavailable it switches to the next one in turn, and falls back to the main model only once all are used up.
 * Both the main model and the light models can be model groups ([ModelPool]); [pick] returns the pool itself, the pool then picks one of its members and switches to another member on failure.
 */
class ModelRouter(
    private val main: ChatModel,
    private val light: ChatModel?,
    private val fallbacks: List<ChatModel> = emptyList(),
) {
    private val mainPool: ModelPool = main.asPool()
    /** The light-side fallback chain; each level may be a single model or a model group. */
    private val lightChain: List<ChatModel> = listOfNotNull(light) + fallbacks
    private val lightPools: List<ModelPool> = lightChain.map { it.asPool() }
    private var lightIndex = 0
    private var forcedMain = 0
    private var disabled = false

    /** The currently active light model (may be a group). */
    val currentLight: ChatModel? get() = lightChain.getOrNull(lightIndex)
    private val currentPool: ModelPool? get() = lightPools.getOrNull(lightIndex)

    /** Whether the light model can take phone steps; when it cannot, lightSteps has no effect. One member in the group that supports tools is enough; each step then filters by need. */
    val active: Boolean get() = !disabled && currentPool?.members?.any { it.model.capabilities.toolCalls } == true

    /**
     * The light model hit an error that retrying won't fix (key, quota, model name, bad request):
     * if there is a fallback light model, switch to the next fallback; otherwise use the main model for the rest.
     */
    fun disable() {
        if (!switchToNextLight()) {
            disabled = true
        }
    }

    /** Try to switch to the next light fallback model; returns true on success, false when there are no more fallbacks */
    fun switchToNextLight(): Boolean {
        if (lightIndex + 1 < lightChain.size) {
            lightIndex++
            return true
        }
        disabled = true
        return false
    }

    fun pick(ctx: StepContext): ChatModel {
        if (!ctx.lastOk || ctx.lastHadGuard || ctx.lastChanged == false) noteTrouble()
        if (forcedMain > 0) {
            forcedMain--
            return main
        }
        val l = currentLight?.takeIf { active } ?: return main
        val simple = ctx.step > 1 && !ctx.lastWasRecovery && !ctx.userSpoke && ctx.sameAppAsLast && (!ctx.hasImages || l.capabilities.vision)
        return if (simple) l else main
    }

    /** Something went wrong (including a failed light model call, or a reply reassigned to the main model): use the main model for the next [TROUBLE_STEPS] steps. */
    fun noteTrouble() { forcedMain = TROUBLE_STEPS }

    /** Whether this model is a member of the light side (including fallbacks) (not by object equality: it must be recognized even after the group swapped members); the light pool itself also counts. */
    fun isLight(m: ChatModel): Boolean = lightChain.any { it === m } || lightPools.any { it.owns(m) }

    /** Which model group this member belongs to; null for a single model. Also counts when the group itself is passed in as the member. */
    fun groupOf(m: ChatModel): String? {
        val pool = if (isLight(m)) {
            lightChain.firstOrNull { it === m }?.asPool() ?: lightPools.firstOrNull { it.owns(m) }
        } else {
            mainPool.takeIf { it === m || it.owns(m) }
        }
        return pool?.groupName
    }

    companion object {
        const val TROUBLE_STEPS = 2
        /** When the light model gives these calls (and do_steps), they are not executed and this step is asked of the main model instead: giving up, confirming, takeover, asking the user, sandbox commands and root commands are all decided by the main model. */
        private val MAIN_ONLY_VERBS = setOf(Verb.EndNotDone, Verb.RequestConfirmation, Verb.HandToUser, Verb.AskUser, Verb.HandleObstacle,
            Verb.PhoneRun, Verb.Collect, Verb.PhoneFind, Verb.PhoneDialog, Verb.PhoneGesture, Verb.PhoneCommand,
            // What runs as root is a command the model wrote; like phone_system_command, only the main model may write it
            Verb.RootCommand) +
            // What runs in the sandbox is a command the model wrote: only the main model may write it
            setOf(Verb.RunCommand, Verb.RunBundledScript, Verb.ReadFile, Verb.WriteFile, Verb.SearchFiles, Verb.ShareFile, Verb.ViewImage, Verb.ListFolderFiles,
                Verb.EditFile, Verb.ListFiles, Verb.JobStatus, Verb.JobOutput, Verb.JobStop)
        /** Calls that only the main model may give ([name] is the tool name, [verb] is the action it performs). */
        fun mainOnly(name: String, verb: Verb?): Boolean = name == DO_STEPS_TOOL || verb in MAIN_ONLY_VERBS

        /** The step after these actions counts as recovery (the user was waited on). */
        internal val RECOVERY_VERBS = setOf(Verb.HandToUser, Verb.AskUser, Verb.RequestConfirmation)
        /** These actions change the foreground app or web page (opening a URL, switching tabs); the step after them is not in the same place. */
        internal val APP_SWITCH_VERBS = setOf(Verb.LaunchApp, Verb.OpenLink, Verb.ShareText, Verb.ShowAlarms, Verb.AddCalendarEvent, Verb.Navigate, Verb.Tabs)
    }
}

/** Used by AgentLoop: records what happened in each step and builds the [StepContext] for the next step. */
internal class StepTrack {
    private var ok = true
    private var guard = false
    private var changed: Boolean? = null
    private var recovery = false
    private var app: String? = null
    private var appBefore: String? = null
    private var switched = false

    fun context(step: Int, hasImages: Boolean) =
        StepContext(step, ok, guard, changed, recovery, !switched && app != null && app == appBefore, hasImages)

    /** [app] being null means this step's result did not report the foreground app; the previous one is kept. */
    /** Just recovered from a situation such as a replay hand back or a batch stop: the next step counts as a recovery step. Call after [after]. */
    fun markRecovery() { recovery = true }

    fun after(verb: Verb?, ok: Boolean, guard: Boolean, changed: Boolean?, recovery: Boolean, app: String?) {
        this.ok = ok
        this.guard = guard
        this.changed = changed
        this.recovery = recovery || verb in ModelRouter.RECOVERY_VERBS
        appBefore = this.app
        if (app != null) this.app = app
        switched = verb in ModelRouter.APP_SWITCH_VERBS
    }
}
