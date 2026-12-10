// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.tool

import kotlinx.serialization.json.JsonObject

/**
 * What the layer shared by capabilities with a UI (phone, web) does before and after each call: which screen is being operated, a look before and after the action to report the actual effect, attaching the UI after the action,
 * waiting for the UI to settle, what it looks like at this moment. The dispatcher only uses it through this interface and knows nothing of UI state such as screen reads, elements and refs; the concrete implementation is given by the assembly layer at the start.
 * Screens are referred to by capability id.
 */
internal interface SurfaceLayer {
    /** The screen being operated right now; with no call in progress, the one most recently operated successfully, and the first one at the start of the task. */
    val current: String

    /** A call starts, acting on the screen [id]; if it is not a screen or not given, keep the current one. */
    fun enter(id: String?)

    /** That call ended; when [succeeded], its screen becomes the most recently operated one. */
    fun leave(succeeded: Boolean)

    /** Which screen this tool acts on; null for a non-screen tool. */
    fun surfaceOf(tool: AgentTool?): String?

    /** The result given to the model (without executing) when a tool for this screen is used with a ref from another screen; null when it can't be told or wasn't misused. */
    fun misaimed(tool: AgentTool, args: JsonObject, tools: ToolIndex): ToolExecution?

    /** This call isn't on the UI (or never reached [around]): the action target left over from the previous call is not kept. */
    fun skip()

    /**
     * Wrap one tool execution: UI preparation before it, [body] receives whether "the UI side reports the actual effect this time", and UI wrap-up after it
     * (per [inlineScreen], attach the UI diff, attach the frame, report the effect, clear points obtained by vision).
     */
    suspend fun around(tool: AgentTool, args: JsonObject, inlineScreen: Boolean, body: suspend (reportsEffect: Boolean) -> ToolExecution): ToolExecution

    /** When on, the target element and anchors are taken before a write is executed (set by the loop when the replay switch is on). */
    var captureTargets: Boolean

    /** For run records: the port IDs that the model's refs currently map to; empty if none. */
    fun portRecord(tool: AgentTool?, args: JsonObject): JsonObject

    /** Which reads (by ID) the model can still see right now. */
    fun setVisible(ids: Set<String>)

    /** Waits for the most recently operated screen to settle, at most [timeoutMs]; returns as usual even when the state can't be read. */
    suspend fun settle(timeoutMs: Long)

    /** The text visible right now on the most recently operated screen (one entry per element, no refs registered); empty when it can't be read. */
    suspend fun visibleText(): List<String>

    /**
     * On the most recently operated screen, wait until [until] holds, or stop waiting on seeing something unexpected, hitting the time limit, or [interrupted] being true (the user steered);
     * time is measured by [clock]. Screen reads register no refs.
     */
    suspend fun waitUntil(until: Until, clock: () -> Long, interrupted: () -> Boolean): UntilOutcome

    /** The current frame of the most recently operated screen and its frame ID; null when protected or it can't be captured. */
    suspend fun imageNow(): Pair<ByteArray, Int>?

    /** What it looks like at this moment (content and screen image from the same moment); null when nothing is open. The observations are not yet recorded in the ledger. */
    suspend fun viewNow(): ToolDispatcher.Glance?

    /** The version of the current place (mobile or desktop version of a web page); null when there is none or it can't be read. */
    suspend fun mode(): String?
}

/** A task with no screen at all (a turn that only chats, in a group where the speaker is not the owner): there is no screen to look at or wait on, so calls run directly. */
internal object NoSurfaces : SurfaceLayer {
    override val current: String get() = ""
    override fun enter(id: String?) {}
    override fun leave(succeeded: Boolean) {}
    override fun surfaceOf(tool: AgentTool?): String? = null
    override fun misaimed(tool: AgentTool, args: JsonObject, tools: ToolIndex): ToolExecution? = null
    override fun skip() {}
    override suspend fun around(tool: AgentTool, args: JsonObject, inlineScreen: Boolean, body: suspend (reportsEffect: Boolean) -> ToolExecution) = body(false)
    override var captureTargets: Boolean = false
    override fun portRecord(tool: AgentTool?, args: JsonObject) = JsonObject(emptyMap())
    override fun setVisible(ids: Set<String>) {}
    override suspend fun settle(timeoutMs: Long) {}
    override suspend fun visibleText(): List<String> = emptyList()
    override suspend fun waitUntil(until: Until, clock: () -> Long, interrupted: () -> Boolean) = UntilOutcome(false, UntilOutcome.TIMEOUT, 0)
    override suspend fun imageNow(): Pair<ByteArray, Int>? = null
    override suspend fun viewNow(): ToolDispatcher.Glance? = null
    override suspend fun mode(): String? = null
}
