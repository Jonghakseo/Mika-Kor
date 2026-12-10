// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voicecall

import com.wangzan101.mika.calls.CallRealtimeSession
import com.wangzan101.mika.calls.VolcRealtimeProtocol
import com.wangzan101.mika.core.frontdesk.DeskReport
import com.wangzan101.mika.core.frontdesk.DeskSurface
import com.wangzan101.mika.core.frontdesk.DeskToolExecutor
import com.wangzan101.mika.core.frontdesk.DeskTools
import com.wangzan101.mika.core.frontdesk.FrontDesk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The layer between an in-app voice call and the front desk:
 * - front-desk tools the model calls during the call go to [executor]; a dispatch returns its result right away, the task runs in the background and the call does not wait;
 * - front-desk reports become one sentence via [copy] and are handed to the current call session [session], queued after the sentence being spoken; returns false when the session is gone,
 *   and throws cancellation when interrupted by the user talking over it; in both cases the front desk hands it to the sink instead (written back to the conversation, notification). What is said is passed to [onSpoken] (for the echo window).
 *
 * The user talking over only interrupts what the call is saying, it does not touch background tasks.
 */
class VoiceDeskBridge(
    private val desk: FrontDesk,
    private val executor: DeskToolExecutor,
    private val session: () -> CallRealtimeSession?,
    private val copy: (DeskReport) -> String,
    private val onSpoken: (String) -> Unit = {},
) : DeskSurface {
    /** Attach to the front desk; after the returned handle is closed, reports all go to the sink. */
    fun attach(): AutoCloseable = desk.attach(this)

    /**
     * Attaches to the front desk following the call state, regardless of whether the call page is hidden: stays attached while not ended; on failure lets go (reports go to the chat screen or the catch-all), and attaches again once the user retries and connects;
     * on reaching Ended it lets go and returns, and the chat screen then takes the front desk back. Also lets go when cancelled.
     */
    suspend fun attachWhileLive(state: StateFlow<VoiceCallState>) {
        var handle: AutoCloseable? = null
        try {
            state.takeWhile { it !is VoiceCallState.Ended }.collect {
                if (it is VoiceCallState.Failed) {
                    handle?.close()
                    handle = null
                } else if (handle == null) {
                    handle = attach()
                }
            }
        } finally {
            handle?.close()
        }
    }

    /** Executes one tool call and returns the result to the call session; returns the result itself. */
    suspend fun onFunctionCall(callId: String, name: String, args: JsonObject): JsonObject {
        val result = execute(name, args)
        session()?.sendToolResult(callId, result)
        return result
    }

    /**
     * Executes one front-desk tool call. If the user's own words (words) exceed the one-sentence limit it is rejected outright, never truncated (once truncated they are no longer the user's own words);
     * the other fields (note, title, task_id) are truncated to the tool parameter limits.
     */
    suspend fun execute(name: String, args: JsonObject): JsonObject {
        val words = (args["words"] as? JsonPrimitive)?.content
        if (words != null && words.length > VolcRealtimeProtocol.MAX_UTTERANCE_CHARS) return WORDS_TOO_LONG
        val bounded = JsonObject(
            args.mapValues { (key, value) ->
                if (key == "words" || value !is JsonPrimitive || !value.isString) value
                else JsonPrimitive(value.content.take(VolcRealtimeProtocol.MAX_FUNCTION_ARGUMENT_CHARS))
            },
        )
        return executor.execute(name, bounded)
    }

    /** When the session cannot take typed text directly, dispatch the typed text as is as a task (the title is the first few characters). */
    suspend fun dispatchTyped(text: String): JsonObject = execute(
        DeskTools.DISPATCH,
        buildJsonObject { put("words", text) },
    )

    /**
     * Hands it to the call to speak and returns only after the sentence is finished (the front desk relies on this to send them one at a time). If it is interrupted halfway by the user talking over it, or the call drops before its turn,
     * it throws [CancellationException] as the front desk's contract requires: the front desk then hands this one to the sink to write back to the conversation, and it is not read out a second time.
     */
    override suspend fun deliver(report: DeskReport): Boolean {
        val live = session() ?: return false
        val text = copy(report).ifBlank { return true }
        val end = CompletableDeferred<Boolean>()
        if (!live.sendNotice(text) { end.complete(it) }) return false
        onSpoken(text)
        if (!end.await()) throw CancellationException("notice cut off")
        return true
    }

    private companion object {
        val WORDS_TOO_LONG = buildJsonObject { put("status", "rejected"); put("reason", "words_too_long") }
    }
}
