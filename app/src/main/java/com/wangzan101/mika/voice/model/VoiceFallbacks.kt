// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice.model

import com.wangzan101.mika.core.agent.FailoverPolicy
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.settings.movedFallbacks
import kotlinx.coroutines.CancellationException

/**
 * How voice fallback chains ([VoiceSelections.sttFallbacks] / [VoiceSelections.ttsFallbacks]) are changed. Pure functions,
 * both [VoiceCatalogStore] and the UI compute with these; the rules are the same as the chat model fallback chain ([com.wangzan101.mika.settings.setFallback]).
 */
object VoiceFallbacks {
    /** Max fallbacks in one chain. Voice is waited on while talking, and a long chain can mean a very long worst-case wait. */
    const val MAX = 3

    /**
     * Only whole-utterance upload models: after release the whole recording is handed over for transcription, and on failure the same recording can go to the next one.
     * Streaming recognition that shows text while speaking (and system recognition) holds a connection to the service during speech and cannot be switched midway, so it is neither in the chain nor a chain head.
     */
    val UTTERANCE_STT_PROTOCOLS: Set<SttProtocol> = setOf(
        SttProtocol.AudioTranscriptions,
        SttProtocol.ChatInputAudio,
        SttProtocol.GeminiInline,
        SttProtocol.ElevenLabsUpload,
        SttProtocol.DeepgramUpload,
        SttProtocol.AzureShortAudio,
        SttProtocol.TencentSentence,
        SttProtocol.XfyunDictation,
        SttProtocol.BailianQwenAsr,
        // Voice packs also transcribe the whole utterance after release: they can be a chain head or a fallback for cloud models
        SttProtocol.OnDevice,
    )

    /** Whether [model] can join the [capability] fallback chain (also whether this chain can hang after it). Realtime calls have no fallback chain. */
    fun eligible(model: VoiceModel, capability: VoiceCapability): Boolean = when (capability) {
        VoiceCapability.STT -> model.stt?.protocol in UTTERANCE_STT_PROTOCOLS
        VoiceCapability.TTS -> model.tts != null
        VoiceCapability.REALTIME -> false
    }

    /**
     * Changes position [slot]: a null [ref] removes that position (later ones move up); one already in the chain moves to the target position (no duplicate);
     * a new one replaces the occupant of the target position, or is appended when the chain is not full. Returns null when out of range or the chain is full.
     */
    fun set(chain: List<VoiceModelRef>, slot: Int, ref: VoiceModelRef?): List<VoiceModelRef>? {
        if (slot < 0 || slot >= MAX) return null
        return when {
            ref == null -> if (slot in chain.indices) chain.toMutableList().apply { removeAt(slot) } else chain
            ref in chain -> {
                val rest = chain.filter { it != ref }
                rest.toMutableList().apply { add(minOf(slot, rest.size), ref) }
            }
            slot in chain.indices -> chain.toMutableList().apply { this[slot] = ref }
            chain.size < MAX -> chain + ref
            else -> null
        }
    }

    /** Moves position [from] to position [to]; same algorithm as the chat fallback chain. null when out of range. */
    fun moved(chain: List<VoiceModelRef>, from: Int, to: Int): List<VoiceModelRef>? = movedFallbacks(chain, from, to)

    /**
     * Tidies up before saving: dedupes, removes the chain head [primary] itself, wrong capabilities, and those [usable] says are no longer in the catalog or not allowed in the chain, truncates to [MAX].
     */
    fun normalized(
        chain: List<VoiceModelRef>,
        primary: VoiceModelRef?,
        capability: VoiceCapability,
        usable: (VoiceModelRef) -> Boolean,
    ): List<VoiceModelRef> = chain
        .asSequence()
        .distinct()
        .filter { it.capability == capability && it != primary && usable(it) }
        .take(MAX)
        .toList()
}

/**
 * Whether to try the next in the chain after a voice step fails: this is the only place that decides. Provider errors ([ModelError], possibly wrapped by the voice layer)
 * go to the same check as the chat model chain, [FailoverPolicy.canFailover] (rate limits, 5xx, network, auth, quota, model missing... switch;
 * content refused, bad request, unparsable reply do not). In voice's own categories: timeout, network, rate limit, auth, this model misconfigured
 * (missing credentials, missing address), engine missing on the device are all about this model/account, so switch; cancellation and unparsable replies do not.
 */
object VoiceFailover {
    fun canTryNext(error: Throwable): Boolean {
        if (error is CancellationException || error is VoiceModelError.Cancelled) return false
        val modelError = generateSequence(error) { it.cause }.take(8).firstOrNull { it is ModelError }
        if (modelError != null) return FailoverPolicy.canFailover(modelError)
        return when (VoiceModelError.from(error).category) {
            VoiceErrorCategory.TIMEOUT,
            VoiceErrorCategory.NETWORK,
            VoiceErrorCategory.RATE_LIMITED,
            VoiceErrorCategory.AUTH_FAILED,
            VoiceErrorCategory.MISSING_CREDENTIALS,
            VoiceErrorCategory.INCOMPLETE_CONFIG,
            VoiceErrorCategory.SYSTEM_UNAVAILABLE -> true
            VoiceErrorCategory.UNSUPPORTED,
            VoiceErrorCategory.PROTOCOL_ERROR,
            VoiceErrorCategory.CANCELLED -> false
        }
    }

    /**
     * Tries [candidates] in order: each is first [resolve]d (reads the account; misconfigured fallbacks are skipped, a misconfigured chain head throws as usual), then [attempt]ed.
     * On failure the next is tried only if [canTryNext] says switch and [mayContinue] still allows it (e.g. streaming read-aloud has not handed over audio yet);
     * if all fail, throws the error of the last request actually sent, and a configuration error only if none was sent.
     */
    suspend fun <C, M, T> run(
        candidates: List<C>,
        resolve: (C) -> M,
        mayContinue: () -> Boolean = { true },
        attempt: suspend (model: M, index: Int) -> T,
    ): T {
        require(candidates.isNotEmpty())
        var lastAttemptError: Throwable? = null
        var lastConfigError: Throwable? = null
        for ((index, candidate) in candidates.withIndex()) {
            val model = try {
                resolve(candidate)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (index == 0) throw e
                lastConfigError = e
                continue
            }
            try {
                return attempt(model, index)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastAttemptError = e
                if (!canTryNext(e) || !mayContinue()) throw e
            }
        }
        throw lastAttemptError ?: lastConfigError!!
    }
}
