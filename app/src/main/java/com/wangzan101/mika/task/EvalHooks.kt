// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import androidx.webkit.WebViewAssetLoader
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.safety.gate.ConfirmationRequest
import com.wangzan101.mika.core.cap.phone.OperatingPace

/**
 * Hooks for the evaluation runner. Only set in tests; in product code everything stays at the defaults and behavior is unchanged.
 * One per process (see [TaskEnvironment]), shared by tasks running at the same time (the auto answer only looks at the question itself, so it is the same for any task).
 */
class EvalHooks {
    /** Auto answer for follow-up questions (ask_user); returning null or blank means no answer, and the task waits until the evaluation times out. */
    @Volatile var autoAnswer: ((prompt: String, options: List<String>?) -> String?)? = null

    /** What the evaluation runner does on a takeover: cancel (cancel the task, recorded as takeover) or wait (wait for a person to handle it). Read by the runner. */
    @Volatile var onTakeover: String = "cancel"

    /** Step limit per case; null uses the agent's default. */
    @Volatile var maxSteps: Int? = null

    /**
     * Auto answer for the confirmation gate; when non-null, don't wait for the user and use its result directly (always false in evaluation: never really send, delete or place an order).
     * The gate records events as usual, and the card content is kept for the evaluation to check.
     */
    @Volatile var autoDecideConfirmation: ((ConfirmationRequest) -> Boolean)? = null

    /** Accept drafted skill drafts right away (the training round of the evaluation). */
    @Volatile var autoApproveSkillDrafts: Boolean = false

    /** Overrides the "learn skills from tasks that got done" switch; null uses the setting. Off by default in evaluation (EvalRunTest sets false); only the training round turns it on. */
    @Volatile var learnSkills: Boolean? = null

    /** Overrides the "Remember what I say" switch; null uses the setting. Off by default in evaluation; only the memory case set turns it on. */
    @Volatile var rememberMemory: Boolean? = null

    /** Overrides the operating pace in settings; null uses the setting. Evaluation and device acceptance use "Fast" by default, and switch to another only by parameter. */
    @Volatile var operatingPace: OperatingPace? = null

    /** Extra local websites the task's background browser can open (the evaluation's mock websites, packed into the test APK); empty in the product. */
    @Volatile var webAssetLoaders: List<WebViewAssetLoader> = emptyList()

    fun reset() {
        webAssetLoaders = emptyList()
        operatingPace = null
        autoApproveSkillDrafts = false
        learnSkills = null
        rememberMemory = null
        autoAnswer = null
        onTakeover = "cancel"
        maxSteps = null
        autoDecideConfirmation = null
    }

    internal fun answerFor(state: TaskState): String? {
        val s = state as? TaskState.WaitingInput ?: return null
        return autoAnswer?.invoke(s.prompt, s.options)?.trim()?.takeIf { it.isNotEmpty() }
    }

    internal fun decisionFor(state: TaskState): Boolean? {
        val s = state as? TaskState.WaitingConfirmation ?: return null
        return autoDecideConfirmation?.invoke(s.request)
    }
}
