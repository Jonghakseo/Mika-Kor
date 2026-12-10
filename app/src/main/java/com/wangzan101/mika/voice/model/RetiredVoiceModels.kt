// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice.model

import java.net.URI
import java.time.LocalDate

/**
 * Voice models the provider has announced as retired, in two kinds:
 * - [table]: old id → official replacement id, separated by request host and capability. When the voice catalog loads, stored old ids are replaced once
 *   ([VoiceCatalogStore.retireModels]); before sending a request the table is applied again (transcription, realtime calls) to catch old config not yet in the catalog.
 *   When the replacement uses another read-aloud API, [Retirement.ttsProtocol] gives the new API and the read-aloud config is moved over during migration.
 * - [shutdowns]: models on the same API that have no replacement and stop entirely on a date. Used as usual until then; afterwards that capability is removed from the catalog,
 *   selections using it fall back to built-in (read-aloud falls back to system read-aloud), and the name is recorded so the voice models page shows a notice once; presets and chat-account derivation stop offering it too.
 * Add future model retirements to these two tables.
 */
object RetiredVoiceModels {
    data class Retirement(
        val host: String, val capability: VoiceCapability, val from: String, val to: String,
        /** Read-aloud API of the replacement model; null means the same API as the old model, only the id changes. */
        val ttsProtocol: TtsProtocol? = null,
    )

    /** [ids] doing [capability] on [host] stop from [date], with no replacement on the same API. */
    data class Shutdown(val host: String, val capability: VoiceCapability, val ids: Set<String>, val date: LocalDate)

    const val OPENAI_HOST = "api.openai.com"

    /** Source: https://developers.openai.com/api/docs/deprecations */
    val table: List<Retirement> = buildList {
        // Retired 2027-02-26; gpt-live-transcribe is a separate realtime transcription session, Mika's whole-utterance uploads use gpt-transcribe
        listOf("gpt-4o-transcribe", "gpt-4o-mini-transcribe", "gpt-4o-mini-transcribe-2025-12-15", "whisper-1").forEach {
            add(Retirement(OPENAI_HOST, VoiceCapability.STT, it, "gpt-transcribe"))
        }
        // Retired 2027-01-20
        listOf("gpt-realtime", "gpt-realtime-2025-08-28").forEach {
            add(Retirement(OPENAI_HOST, VoiceCapability.REALTIME, it, "gpt-realtime-2.1"))
        }
        listOf("gpt-realtime-mini", "gpt-realtime-mini-2025-12-15", "gpt-realtime-mini-2025-10-06").forEach {
            add(Retirement(OPENAI_HOST, VoiceCapability.REALTIME, it, "gpt-realtime-2.1-mini"))
        }
        // Retired 2027-01-06; the official replacement gpt-realtime-2.1-mini does not support /v1/audio/speech, so read-aloud moves to Realtime
        listOf("gpt-4o-mini-tts", "gpt-4o-mini-tts-2025-03-20", "gpt-4o-mini-tts-2025-12-15", "tts-1", "tts-1-hd").forEach {
            add(Retirement(OPENAI_HOST, VoiceCapability.TTS, it, "gpt-realtime-2.1-mini", TtsProtocol.OpenAiRealtimeSpeech))
        }
    }

    /** Currently no model is due to stop without a replacement; add them here when there are. */
    val shutdowns: List<Shutdown> = emptyList()

    /** Whether [id] doing [capability] on [host] has stopped by [today] (no replacement). */
    fun shutDown(
        host: String?, capability: VoiceCapability, id: String, today: LocalDate = LocalDate.now(), list: List<Shutdown> = shutdowns,
    ): Boolean {
        if (host == null) return false
        return list.any {
            it.capability == capability && id in it.ids && it.host.equals(host, ignoreCase = true) && !today.isBefore(it.date)
        }
    }

    /** The replacement entry when [id] doing [capability] on [host] is retired; null if not in the table. */
    fun retirement(host: String?, capability: VoiceCapability, id: String): Retirement? {
        if (host == null) return null
        return table.firstOrNull { it.capability == capability && it.from == id && it.host.equals(host, ignoreCase = true) }
    }

    /** Replacement id when [id] doing [capability] on [host] is retired; null if not in the table. */
    fun replacement(host: String?, capability: VoiceCapability, id: String): String? = retirement(host, capability, id)?.to

    /** Whether the tables list this id (ignoring host); used to skip host lookups for unrelated models. */
    fun listed(capability: VoiceCapability, id: String, list: List<Shutdown> = shutdowns): Boolean =
        table.any { it.capability == capability && it.from == id } || list.any { it.capability == capability && id in it.ids }

    /** The replacement id if retired, otherwise unchanged. */
    fun current(host: String?, capability: VoiceCapability, id: String): String = replacement(host, capability, id) ?: id

    /** Host of an endpoint URL (https or wss); null if it cannot be parsed. */
    fun hostOf(url: String): String? = runCatching { URI(url.trim()).host }.getOrNull()
}
