// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.tool

import com.wangzan101.mika.core.safety.gate.ConfirmationRequest
import com.wangzan101.mika.core.screen.observation.Observation
import com.wangzan101.mika.core.screen.observation.Place
import com.wangzan101.mika.core.safety.gate.IrrevAction
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** Signals from terminating/interrupting tools to the Agent loop. Finishing normally doesn't go through a tool: a reply without a call is the answer to the user. */
sealed interface Outcome {
    data class Failure(val message: String, val subtype: String = "interaction_failed", val recoverable: Boolean = false) : Outcome
    /** For a payment, [item]/[amount]/[address] are listed separately on the takeover card, and the card is the confirmation of the payment. */
    data class Takeover(
        val reason: String, val message: String,
        val item: String? = null, val amount: String? = null, val address: String? = null,
    ) : Outcome
    data class Input(val prompt: String, val options: List<String>? = null) : Outcome
    /** The model declares an irreversible action; [foregroundApp] is the foreground package name read at declaration time, null when it can't be read. */
    /** [taskWide]: the card also offers "Allow for this task" for the same kind (see [com.wangzan101.mika.core.action.Risk.taskWide]). */
    data class Confirm(val request: ConfirmationRequest, val foregroundApp: String?, val taskWide: Boolean = false) : Outcome
}

/**
 * [changed]: whether the UI changed between before and after the action, as verified by the port; null when not verified.
 * [frame]: a screen-reading image only for the run record (not sent to the model); when [image] is not null, [image] is used instead.
 * [images]: images sent to the model with the result (there can be several when recalling past screenshots); [image] is the first of them.
 * [record]: fields that only go into the run record and are not sent to the model (for example the port IDs matching stable refs).
 * [screenElements]: the full element list at this moment of the screen carried by a write action's result (only the diff was sent); the anti-stuck guard compares screens by it.
 * [imageIds]: screen image IDs matching [images] one to one (only UI screen images have one; image files read are null, and missing ones count as null).
 * [observations]: what this call read (given by the capability, see [Observation]); after recording them in the evidence ledger, the dispatcher replaces them with the ledger's entries (with IDs).
 * [place]: where the task is after this call (given by the capability side based on the result); null when not stated (keeps the previous one).
 * [waitMs]: time the capability deliberately paused for pacing in this call (the dwell added when moving to another page before a page was viewed long enough); the run record counts it as waiting.
 * [followUpTools]: actions made useful by this result; expose their tools for the next model turn.
 * [committed]: this call itself committed a change in the user's data (saved a mini app, recorded or undid a batch, saved or edited memory, created or changed a scheduled task, changed Mika's own settings); declared by the tool itself on a successful result.
 *   Running successfully is not the same as changing successfully: a command exiting with 0, a successful tap or dispatching a subtask don't count. The Agent loop uses this to catch "just changed it, then says it didn't get done" (see end_not_done in AgentLoop).
 */
class ToolExecution(
    val content: JsonObject,
    image: ByteArray? = null,
    val changed: Boolean? = null,
    val outcome: Outcome? = null,
    val frame: ByteArray? = null,
    val images: List<ByteArray> = listOfNotNull(image),
    val record: JsonObject = JsonObject(emptyMap()),
    val screenElements: JsonArray? = null,
    val imageIds: List<Int?> = emptyList(),
    val observations: List<Observation> = emptyList(),
    val place: Place? = null,
    val waitMs: Long = 0,
    val followUpTools: List<Verb> = emptyList(),
    val playback: com.wangzan101.mika.core.run.record.PlaybackCapture? = null,
    val committed: Boolean = false,
) {
    val image: ByteArray? get() = images.firstOrNull()

    /** Replaces some of the parts; the rest (including the observations read) stay as before. */
    fun with(
        content: JsonObject = this.content, changed: Boolean? = this.changed, frame: ByteArray? = this.frame, images: List<ByteArray> = this.images,
        record: JsonObject = this.record, screenElements: JsonArray? = this.screenElements, imageIds: List<Int?> = this.imageIds,
        observations: List<Observation> = this.observations, place: Place? = this.place, waitMs: Long = this.waitMs,
        followUpTools: List<Verb> = this.followUpTools,
        playback: com.wangzan101.mika.core.run.record.PlaybackCapture? = this.playback,
        committed: Boolean = this.committed,
    ) = ToolExecution(content, changed = changed, outcome = outcome, frame = frame, images = images, record = record,
        screenElements = screenElements, imageIds = imageIds, observations = observations, place = place, waitMs = waitMs, followUpTools = followUpTools,
        playback = playback, committed = committed)

    /** This call committed a change (see [committed]). */
    fun committing(): ToolExecution = with(committed = true)

    /** Also read [more]. */
    fun observing(vararg more: Observation?): ToolExecution = more.filterNotNull().let { if (it.isEmpty()) this else with(observations = observations + it) }
}

/** Android package name: segments separated by dots, the first segment starts with a letter. Shared by launch_app, confirmation declarations and app links. */
val PACKAGE_NAME_RE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

/** Recall keeps the most recent screen reads; the maximum number of images recalled at once. */
internal const val RECALL_KEEP = 20
internal const val RECALL_MAX_IDS = 5

val FAILURE_SUBTYPES = listOf("blocked", "login_incomplete", "captcha_incomplete", "route_failed", "device_unavailable", "interaction_failed")
/** The target/content of request_confirmation are shortened to this length (written by the model, the UI must show them as is). */
const val CONFIRM_FIELD_MAX = 200
/** Actions accepted by request_confirmation; payments go through hand_to_user. */
val CONFIRM_ACTIONS = IrrevAction.entries.filter { it != IrrevAction.pay }.map { it.name }
val BARRIER_KINDS = listOf("popup", "login", "captcha", "access_blocked", "payment")
val TAKEOVER_REASONS = listOf("captcha", "login", "access_blocked", "payment", "decision", "other")
/** Takeover reasons commonly written in skill documents and reasons from before a rename are mapped to the reasons above here, so imported documents and saved skills need no changes. */
val TAKEOVER_REASON_ALIASES = mapOf("password_required" to "login", "2fa" to "login", "manual_review" to "other", "risk_control" to "access_blocked")

/** Outcome of a takeover. aborted means the user cancelled the whole task. */
enum class HandBackOutcome { complete, skipped, timeout, aborted }

/**
 * Result of a takeover, given to the model as the tool result of hand_to_user.
 * [userFinished]: the user said they finished it themselves; [durationMs] time in the user's hands; [inputCount] number of user operations in that app;
 * [stoppedAt] the app's page when control was handed back. Null when unknown.
 */
data class HandBack(
    val outcome: HandBackOutcome, val userFinished: Boolean = false,
    val durationMs: Long? = null, val inputCount: Int? = null, val stoppedAt: String? = null,
    /** For a web takeover, the address where the user last stopped when handing back; null for an app takeover. */
    val url: String? = null,
    /** Note the user wrote when handing back (the user's own words, can serve as the source of a memory). */
    val note: String? = null,
    /** Reason given to the model when the user has handed control back but restoring the target app failed. */
    val appReturnFailure: String? = null,
)


