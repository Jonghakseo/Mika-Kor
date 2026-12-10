// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * All tool-call arguments in history pass through here when sent back to the model. Arguments the model gave may not be a valid JSON object (truncated, extra text, an array...),
 * and sending them back as is would make the server reject the next request with 400, leaving the task stuck; all four adapters replace them with an empty object `{}` before sending.
 * The model was already told in this step's tool result that the arguments were wrong.
 */
internal object ToolArgs {
    /** Arguments as a JSON object (Anthropic `input`, Gemini `args`). */
    fun obj(argsJson: String): JsonObject =
        runCatching { Json.parseToJsonElement(argsJson).jsonObject }.getOrDefault(JsonObject(emptyMap()))

    /** Arguments as a JSON string (`arguments` of OpenAI-compatible APIs and Responses): a valid object is sent as is, otherwise `{}`. */
    fun wire(argsJson: String): String =
        if (runCatching { Json.parseToJsonElement(argsJson).jsonObject }.isSuccess) argsJson else "{}"
}
