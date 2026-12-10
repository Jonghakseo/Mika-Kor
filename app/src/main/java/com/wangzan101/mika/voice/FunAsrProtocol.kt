// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice

import java.net.URI
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Protocol of a self-hosted Fun-ASR realtime service (`serve_realtime_ws.py` in the Fun-ASR repository):
 * the text `START` begins a recognition (answered with `{"event":"started"}`), after which 16 kHz mono PCM16 binary frames are sent;
 * about every half second the server returns the full text so far `{"sentences":[{"text",...}],"partial":"...","is_final":false}`,
 * and each one fully replaces the previous (`sentences` are settled sentences, `partial` is the one still changing);
 * the text `STOP` wraps up: first the final result with `is_final` true, then `{"event":"stopped"}`.
 * When a recognition language is specified, `LANGUAGE:<Chinese language name>` is sent first (the server answers `language_set`), then `START`, and the language confirmation comes before "started".
 * When a stretch of speech runs long (no pause in between, VAD has not split the sentence yet), the server decodes `partial` from only the last 15 seconds (`--partial-window-sec`),
 * so the earlier words drop out of `partial` and go into `sentences` as a whole only once that stretch is over. So when the window moves forward
 * (`partial_start_ms` grows while `sentences` stays the same), the successive `partial`s are stitched here into the full text so far ([PartialStitch]):
 * the kept words are treated as settled and appended after the sentences; they are dropped once the server puts this stretch into `sentences` (or gives the final result). The final result uses only the server's.
 * Each hold to talk uses a new connection, never reused.
 *
 * These messages are not limited to Fun-ASR models: other models (such as Qwen3-ASR) work when fronted by a service speaking these messages and entered in the same field; no distinction is made here.
 */
internal class FunAsrProtocol(private val language: AsrLanguage = AsrLanguage.Auto) : LiveAsrProtocol {
    private var final: String? = null
    private var lockedCount = 0
    /** Words so far of the current stretch (not yet put into `sentences`). */
    private val stitch = PartialStitch()

    override fun opening() = listOfNotNull(language.takeIf { it != AsrLanguage.Auto }?.let { "LANGUAGE:${it.funAsrName}" }, "START")
    override fun closing() = listOf("STOP")

    override fun read(message: String): LiveAsrUpdate {
        val root = Json.parseToJsonElement(message).jsonObject
        when (root["event"]?.jsonPrimitive?.contentOrNull) {
            "started" -> return LiveAsrUpdate.Started
            // If no audio was sent the server gives no final result and answers stopped directly: treat it as not heard clearly
            "stopped" -> return LiveAsrUpdate.Ended(final ?: "")
            null -> Unit
            else -> return LiveAsrUpdate.None // Confirmations such as hotwords_set and language_set
        }
        val sentences = (root["sentences"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull?.trim() }
        val stable = joinAsr(sentences)
        if (root["is_final"]?.jsonPrimitive?.booleanOrNull == true) {
            final = stable
            return LiveAsrUpdate.Text(stable, "")
        }
        val partial = root["partial"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (sentences.size != lockedCount) {
            // This segment is now in sentences as a whole: it carries the kept text; the next partial is a new segment and is not aligned with this one
            lockedCount = sentences.size
            stitch.reset()
        }
        stitch.feed(
            partial,
            root["partial_start_ms"]?.jsonPrimitive?.contentOrNull?.toLongOrNull(),
            root["duration_ms"]?.jsonPrimitive?.contentOrNull?.toLongOrNull(),
        )
        return LiveAsrUpdate.Text(joinAsr(listOf(stable, stitch.carried)), if (partial.isEmpty()) "" else stitch.tail)
    }

    companion object {
        /** How to deploy the self-hosted service (the Fun-ASR-Nano realtime service, Qwen3-ASR + vLLM) is in this document; the "Deployment guide" on the settings page opens it. */
        const val DEPLOY_GUIDE = "https://github.com/wangzan101/Mika/blob/main/docs/dev/live-asr.md"

        /** Default server port. */
        const val DEFAULT_PORT = 10095

        /** Cards and diagnostics show only the host and port, not the path or parameters. */
        fun hostOf(url: String): String = runCatching { URI(url).let { u -> u.host + if (u.port > 0) ":${u.port}" else "" } }.getOrDefault(url)

        /**
         * Normalizes the service address the user entered into a ws(s) address: no scheme means ws, http(s) becomes ws(s), a missing port gets [DEFAULT_PORT];
         * returns null for an invalid address (no host, wrong scheme, contains a username and password).
         */
        fun normalize(input: String): String? {
            val raw = input.trim()
            if (raw.isEmpty() || raw.any(Char::isWhitespace)) return null
            val withScheme = if ("://" in raw) raw else "ws://$raw"
            val uri = runCatching { URI(withScheme) }.getOrNull() ?: return null
            val scheme = when (uri.scheme?.lowercase()) {
                "ws", "http" -> "ws"
                "wss", "https" -> "wss"
                else -> return null
            }
            val host = uri.host ?: return null
            if (uri.userInfo != null) return null
            val port = if (uri.port > 0) uri.port else if (scheme == "ws" && "://" !in raw) DEFAULT_PORT else -1
            val hostPart = if (':' in host && !host.startsWith("[")) "[$host]" else host
            val path = uri.rawPath.orEmpty().trimEnd('/')
            val query = uri.rawQuery?.let { "?$it" }.orEmpty()
            return "$scheme://$hostPart${if (port > 0) ":$port" else ""}$path$query"
        }
    }
}
