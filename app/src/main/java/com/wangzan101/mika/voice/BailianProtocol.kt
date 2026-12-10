// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice

import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * WebSocket protocol of Alibaba Cloud Bailian realtime speech recognition (fun-asr-realtime, paraformer-realtime-v2 and others use the same run-task commands):
 * after connecting send `run-task`, wait for `task-started`, then send 16 kHz mono PCM16 binary frames;
 * the `sentence` in `result-generated` fully replaces the same sentence by `sentence_id`, and when `sentence_end` is true the sentence is settled;
 * after the audio is sent, send `finish-task` and only treat it as done on `task-finished` (without waiting, the last sentence is lost); `task-failed` is an error, and the connection closes with it.
 */
internal class BailianProtocol(private val model: String, private val language: AsrLanguage = AsrLanguage.Auto) : LiveAsrProtocol {
    private val taskId = UUID.randomUUID().toString().replace("-", "")
    private val sentences = sortedMapOf<Int, String>()
    private val ended = mutableSetOf<Int>()

    // The official example sends one 100 ms packet every 100 ms; audio buffered before connecting catches up at double speed
    override val packetGapMs = 50L

    override fun opening() = listOf(buildJsonObject {
        putJsonObject("header") {
            put("action", "run-task"); put("task_id", taskId); put("streaming", "duplex")
        }
        putJsonObject("payload") {
            put("task_group", "audio"); put("task", "asr"); put("function", "recognition"); put("model", model)
            putJsonObject("parameters") {
                put("format", "pcm"); put("sample_rate", 16000)
                // When a language is specified give only one (fun-asr-realtime only recognizes the first)
                if (language != AsrLanguage.Auto) put("language_hints", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(language.code)) })
                // The Tongyi dictation message version gives no intermediate results by default; turn them on to show text while speaking
                if (model.startsWith("qwen-audio")) put("intermediate_result_enabled", true)
                // Hold to talk has no cap, and pausing to think in the middle means long silences: turn on heartbeat so the server does not disconnect on long silence (heartbeat results are skipped in read)
                else put("heartbeat", true)
            }
            putJsonObject("input") {}
        }
    }.toString())

    override fun closing() = listOf(buildJsonObject {
        putJsonObject("header") {
            put("action", "finish-task"); put("task_id", taskId); put("streaming", "duplex")
        }
        putJsonObject("payload") { putJsonObject("input") {} }
    }.toString())

    override fun read(message: String): LiveAsrUpdate {
        val root = Json.parseToJsonElement(message).jsonObject
        val header = root["header"] as? JsonObject ?: return LiveAsrUpdate.None
        return when (header["event"]?.jsonPrimitive?.contentOrNull) {
            "task-started" -> LiveAsrUpdate.Started
            "task-finished" -> LiveAsrUpdate.Ended(joinAsr(sentences.values.toList()))
            "task-failed" -> {
                val code = header["error_code"]?.jsonPrimitive?.contentOrNull ?: "unknown"
                // Keep only the error code: the server's own message may contain what was said
                throw LiveAsrError(code, auth = AUTH_CODES.any { code.contains(it, ignoreCase = true) })
            }
            "result-generated" -> sentence(root)
            else -> LiveAsrUpdate.None
        }
    }

    private fun sentence(root: JsonObject): LiveAsrUpdate {
        val s = root["payload"]?.jsonObject?.get("output")?.jsonObject?.get("sentence") as? JsonObject ?: return LiveAsrUpdate.None
        if (s["heartbeat"]?.jsonPrimitive?.booleanOrNull == true) return LiveAsrUpdate.None
        val text = s["text"]?.jsonPrimitive?.contentOrNull?.trim() ?: return LiveAsrUpdate.None
        // Results without an ID attach to the last sentence
        val id = s["sentence_id"]?.jsonPrimitive?.intOrNull ?: (sentences.keys.lastOrNull() ?: 1)
        if (id in ended && s["sentence_end"]?.jsonPrimitive?.booleanOrNull != true) return LiveAsrUpdate.None
        sentences[id] = text
        if (s["sentence_end"]?.jsonPrimitive?.booleanOrNull == true) ended += id
        val open = sentences.keys.filter { it !in ended }
        return LiveAsrUpdate.Text(
            joinAsr(sentences.filterKeys { it in ended }.values.toList()),
            joinAsr(open.map { sentences.getValue(it) }),
        )
    }

    companion object {
        const val DEFAULT_MODEL = "fun-asr-realtime"

        /** The ones listed on the settings page; other models with the same protocol can also be entered by hand. */
        val MODELS = listOf("fun-asr-realtime", "paraformer-realtime-v2", "qwen-audio-3.1-asr-flash-message")

        private val AUTH_CODES = listOf("ApiKey", "Access", "Arrearage", "Unauthorized", "Forbidden", "Permission")

        /**
         * Normalize the workspace ID to the segment used in the host name: trim whitespace at both ends, lowercase, and add the `llm-` prefix when missing (workspace IDs in the console start with it,
         * so copying only the second half also works); an empty string means no workspace. Only letters, digits and hyphens are allowed, otherwise returns null.
         */
        fun workspace(input: String): String? {
            val raw = input.trim().lowercase()
            if (raw.isEmpty()) return ""
            if (!raw.matches(Regex("[a-z0-9-]{1,63}")) || raw.startsWith("-") || raw.endsWith("-")) return null
            val id = if (raw.startsWith("llm-")) raw else "llm-$raw"
            return id.takeIf { it.length <= 63 && it != "llm-" }
        }

        /** The model name is spliced into JSON, so only common characters are accepted. */
        fun validModel(model: String): Boolean = model.trim().matches(Regex("[A-Za-z0-9._-]{1,80}"))
    }
}

/**
 * Bailian regions: Beijing and Singapore API keys are not interchangeable and must match the endpoint's region. The name is what is stored, so entries can only be appended.
 * [endpoint] is the general endpoint (used when no workspace ID is filled in); [maas] is the region segment in the workspace-specific endpoint.
 */
enum class BailianRegion(val endpoint: String, val maas: String) {
    Beijing("wss://dashscope.aliyuncs.com/api-ws/v1/inference", "cn-beijing"),
    Singapore("wss://dashscope-intl.aliyuncs.com/api-ws/v1/inference", "ap-southeast-1");

    /**
     * Where to connect this time: with a workspace ID filled in, its dedicated endpoint `wss://<workspace>.<region>.maas.aliyuncs.com/api-ws/v1/inference` (recommended by the docs);
     * without one, the general endpoint (still usable). [workspace] is first normalized by [BailianProtocol.workspace].
     */
    fun endpoint(workspace: String): String =
        if (workspace.isEmpty()) endpoint else "wss://$workspace.$maas.maas.aliyuncs.com/api-ws/v1/inference"
}
