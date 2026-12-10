// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Built-in model data (generated from models.dev, see tools/models/refresh-catalog.py), grouped by the address of the preset providers.
 * Only fills the fields the provider's own model list didn't give: context, vision, tool calling, thinking; fields the list gave are taken from the list.
 * The reply limit ([outputTokens]) is usually not in the list; it is looked up by provider address and model name when the model is built.
 * Returned unchanged when the address or model isn't recognized.
 */
object ModelFacts {
    private data class Fact(val context: Int?, val vision: Boolean?, val tools: Boolean?, val reasoning: Boolean?, val output: Int?)

    private val byProvider: Map<String, Map<String, Fact>> by lazy {
        val text = ModelFacts::class.java.getResourceAsStream("/models/catalog.json")?.use { it.readBytes().decodeToString() }
            ?: return@lazy emptyMap()
        val providers = Json.parseToJsonElement(text).jsonObject["providers"]?.jsonObject ?: return@lazy emptyMap()
        providers.mapKeys { normalize(it.key) }.mapValues { (_, models) ->
            models.jsonObject.mapValues { (_, f) ->
                val o = f as JsonObject
                Fact(o["c"]?.jsonPrimitive?.intOrNull, o["v"]?.jsonPrimitive?.booleanOrNull,
                    o["t"]?.jsonPrimitive?.booleanOrNull, o["r"]?.jsonPrimitive?.booleanOrNull,
                    o["o"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 })
            }
        }
    }

    private fun normalize(url: String) = url.trim().trimEnd('/').lowercase()

    /** Model names in the provider's list may carry a vendor prefix (openai/gpt-x); look up the original name first, then the name without the prefix. */
    private fun lookup(baseUrl: String, id: String): Fact? {
        val models = byProvider[normalize(baseUrl)] ?: return null
        val key = id.lowercase()
        return models[key] ?: models[key.substringAfterLast('/')]
    }

    /** The most tokens one reply of [id] at [baseUrl] can have; null when the data doesn't have it. */
    fun outputTokens(baseUrl: String, id: String): Int? = lookup(baseUrl, id)?.output

    fun fill(baseUrl: String, m: ListedModel): ListedModel {
        val f = lookup(baseUrl, m.id) ?: return m
        return m.copy(
            contextTokens = m.contextTokens ?: f.context,
            vision = m.vision ?: f.vision,
            toolCalls = m.toolCalls ?: f.tools,
            reasoning = m.reasoning ?: f.reasoning,
        )
    }
}
