// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.PromptCaching
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Common provider templates when adding a model: they only prefill the API type, Base URL and initial capability checkboxes;
 * the user fills in the model name and key, and can change capabilities too.
 * [sessionHeader] is the request header name in which the provider wants the conversation session ID (see [com.wangzan101.mika.core.model.ModelSession]); null if not needed.
 * [selfHosted] is a service running on the user's own machine: [baseUrl] is just the local default port, the form lets the user change it to that machine's address, and the key may be left empty.
 * [familyTokens] are words (lowercase) found in all of this vendor's own model names: when the key also lists other vendors' models, the vendor's own are tried first by default (see [ModelOptions.candidates]);
 * not given for hosts of many vendors' models or self-hosted ones.
 */
data class ProviderPreset(
    val label: String,
    val kind: ProviderConfig.Kind,
    val baseUrl: String,
    val capabilities: Capabilities,
    val sessionHeader: String? = null,
    val selfHosted: Boolean = false,
    val familyTokens: List<String> = emptyList(),
    /**
     * Thinking effort levels stated in this vendor's official docs: when the list API returns no levels (true of most OpenAI-compatible protocols), the UI offers these as choices.
     * Only values confirmed by official docs, no guessing; in the order the provider states.
     */
    val reasoningLevels: List<String> = emptyList(),
    /** The address contains a parameter the user must replace (such as {account_id}) or the provider requires a personalized endpoint: the UI allows editing the address. */
    val urlEditable: Boolean = false,
)

object ProviderPresets {
    private fun caps(vision: Boolean = false, context: Int = 64_000, caching: PromptCaching = PromptCaching.Implicit) =
        Capabilities(toolCalls = true, vision = vision, contextTokens = context, reasoning = false, promptCaching = caching)

    /** Template whose Base URL matches (when another template was picked while adding, or a test passes an address directly, capability initial values are filled in by address); null if none. */
    fun forBaseUrl(url: String): ProviderPreset? {
        val raw = url.trim().trimEnd('/')
        val normalized = Provider.cleanBaseUrl(url) ?: raw
        return all.firstOrNull { preset ->
            preset.baseUrl.isNotEmpty() && (
                raw == preset.baseUrl.trimEnd('/') ||
                normalized == preset.baseUrl.trimEnd('/') ||
                (preset.baseUrl.contains('{') && (matchesTemplate(preset.baseUrl, raw) || matchesTemplate(preset.baseUrl, normalized)))
            )
        }
    }

    private fun matchesTemplate(template: String, url: String): Boolean {
        val parts = template.split("{account_id}")
        if (parts.size != 2) return false
        val prefix = parts[0]
        val suffix = parts[1].trimEnd('/')
        val trimmed = url.trim().trimEnd('/')
        if (!trimmed.startsWith(prefix) || !trimmed.endsWith(suffix)) return false
        val middle = trimmed.substring(prefix.length, trimmed.length - suffix.length)
        return middle.isNotEmpty() && !middle.contains('/')
    }

    /**
     * Which provider template has the same host name (the path may differ): when a custom entry uses some vendor's official address, suggests switching to that template.
     * Self-hosted services (local addresses) do not count. null if the address can't be recognized or nothing matches.
     */
    fun forHost(url: String, presets: List<ProviderPreset> = all): ProviderPreset? {
        val host = url.trim().toHttpUrlOrNull()?.host ?: return null
        // 같은 호스트에 프리셋이 여럿이면 경로가 더 많이 겹치는 쪽을 고른다. 한국향 포크의 목록에는 호스트가 겹치는 프리셋이 없어서
        // (원본에서는 뺀 서비스들이 그랬다) 이 규칙은 [presets]에 다른 목록을 넣는 테스트로 본다
        return presets.filter { !it.selfHosted && it.baseUrl.isNotEmpty() && it.baseUrl.toHttpUrlOrNull()?.host == host }
            .maxByOrNull { pathOverlap(it.baseUrl, url) }
    }

    val all: List<ProviderPreset> = listOf(
        // 한국향 포크: 원본의 중국 서비스 프리셋 14개는 뺐다(docs/ko-fork/CHANGES.md의 R2). 남은 항목의 내용은 원본 그대로다.
        // 처음 뜨는 입력 폼은 목록의 첫 서비스(OpenAI)이고, README의 서비스 목록도 이 순서를 따른다
        // The official API goes through Responses: new flagship models must use Responses to call tools, and Chat Completions with tools is rejected. Listing models is also GET /models
        ProviderPreset("OpenAI", ProviderConfig.Kind.OpenAiResponses, "https://api.openai.com/v1", caps(vision = true, context = 400_000), familyTokens = listOf("gpt")),
        ProviderPreset("Anthropic", ProviderConfig.Kind.Anthropic, "https://api.anthropic.com", caps(vision = true, context = 200_000), familyTokens = listOf("claude")),
        ProviderPreset("Gemini", ProviderConfig.Kind.Gemini, "https://generativelanguage.googleapis.com", caps(vision = true, context = 128_000), familyTokens = listOf("gemini")),
        ProviderPreset("OpenRouter", ProviderConfig.Kind.OpenAiCompat, "https://openrouter.ai/api/v1", caps()),
        ProviderPreset("xAI", ProviderConfig.Kind.OpenAiCompat, "https://api.x.ai/v1", caps(vision = true, context = 256_000), familyTokens = listOf("grok")),
        // The list-models API states for each model whether it can call tools, see images, and its context length
        ProviderPreset("Mistral", ProviderConfig.Kind.OpenAiCompat, "https://api.mistral.ai/v1", caps(vision = true, context = 128_000), familyTokens = listOf("mistral")),
        ProviderPreset("Groq", ProviderConfig.Kind.OpenAiCompat, "https://api.groq.com/openai/v1", caps(context = 128_000)),
        // Cloudflare Workers AI: OpenAI-compatible endpoint; {account_id} in the address must be replaced with the user's Cloudflare account ID
        ProviderPreset("Cloudflare Workers AI", ProviderConfig.Kind.OpenAiCompat, "https://api.cloudflare.com/client/v4/accounts/{account_id}/ai/v1", caps(vision = true, context = 128_000), familyTokens = listOf("llama-3.3", "gpt-oss", "llama-4", "llama", "gemma", "mistral"), urlEditable = true),
        ProviderPreset("OpenDesign Go", ProviderConfig.Kind.OpenAiCompat, "https://amr-link.open-design.ai/v1", caps()),
        // Subscription-based, one key for many vendors' models; the model list states per model which protocol and address it uses, and the API type here is only the fallback when not stated.
        // Every request must carry the conversation's session ID, or it is rejected (HTTP 400)
        ProviderPreset("OpenCode Go", ProviderConfig.Kind.OpenAiCompat, "https://opencode.ai/zen/go/v1", caps(), sessionHeader = "x-opencode-session"),
        // Runs on your own machine: the address is the local default port; when running on a computer, change it to the computer's local network address; no key needed
        ProviderPreset("Ollama", ProviderConfig.Kind.OpenAiCompat, "http://127.0.0.1:11434/v1", caps(), selfHosted = true),
        ProviderPreset("LM Studio", ProviderConfig.Kind.OpenAiCompat, "http://127.0.0.1:1234/v1", caps(), selfHosted = true),
        ProviderPreset("自定义", ProviderConfig.Kind.OpenAiCompat, "", caps()),
    )

    val custom: ProviderPreset get() = all.last()

    /** When several presets share a host, picks the closer one by the length of the matching path segments; ties at the root address keep preset order. */
    private fun pathOverlap(presetUrl: String, inputUrl: String): Int {
        val preset = presetUrl.trimEnd('/').toHttpUrlOrNull()?.pathSegments?.filter { it.isNotBlank() } ?: return 0
        val input = inputUrl.trim().toHttpUrlOrNull()?.pathSegments?.filter { it.isNotBlank() } ?: return 0
        return preset.indices.count { preset[it] == input.getOrNull(it) }
    }
}
