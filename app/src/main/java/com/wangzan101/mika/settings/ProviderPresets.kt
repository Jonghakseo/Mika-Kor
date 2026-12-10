// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.PromptCaching
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 添加模型时的常用服务商模板:只预填接口类型、Base URL 和能力的初始勾选,
 * 模型名和 Key 由用户填,能力也可以改。
 * [sessionHeader] 是服务商要求放对话会话号的请求头名(见 [com.wangzan101.mika.core.model.ModelSession]);不要的为 null。
 * [selfHosted] 是用户自己机器上跑的服务:[baseUrl] 只是本机的默认端口,表单里让用户改成那台机器的地址,Key 可以不填。
 * [familyTokens] 是这家自己的模型名里都有的词(小写):Key 下列出的还有别家的模型时,默认先试自家的(见 [ModelOptions.candidates]);
 * 托管多家模型的、自己跑的不给。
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
     * 这家官方文档写明的思考档位:列表接口不回档位时(OpenAI 兼容协议大多如此),界面上按它给可选档。
     * 只填官方文档确认过的值,不猜;照服务商写明的顺序。
     */
    val reasoningLevels: List<String> = emptyList(),
    /** 地址中含有需要用户替换的参数(如 {account_id})或服务商要求填入个性化端点:界面上允许编辑地址。 */
    val urlEditable: Boolean = false,
)

object ProviderPresets {
    private fun caps(vision: Boolean = false, context: Int = 64_000, caching: PromptCaching = PromptCaching.Implicit) =
        Capabilities(toolCalls = true, vision = vision, contextTokens = context, reasoning = false, promptCaching = caching)

    /** Base URL 对得上的模板(添加时选了别的模板、或测试里直接给地址时,按地址补上能力的初始值);没有为 null。 */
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
     * 主机名和哪个服务商模板的地址一样(路径可以不同):自定义填了某家的官方地址时,建议改用那个模板。
     * 自己跑的服务(本机地址)不算。认不出地址或没有对得上的为 null。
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
        // 官方 API 走 Responses:新的主力模型调用工具必须用 Responses,Chat Completions 带工具会被拒。列模型同样是 GET /models
        ProviderPreset("OpenAI", ProviderConfig.Kind.OpenAiResponses, "https://api.openai.com/v1", caps(vision = true, context = 400_000), familyTokens = listOf("gpt")),
        ProviderPreset("Anthropic", ProviderConfig.Kind.Anthropic, "https://api.anthropic.com", caps(vision = true, context = 200_000), familyTokens = listOf("claude")),
        ProviderPreset("Gemini", ProviderConfig.Kind.Gemini, "https://generativelanguage.googleapis.com", caps(vision = true, context = 128_000), familyTokens = listOf("gemini")),
        ProviderPreset("OpenRouter", ProviderConfig.Kind.OpenAiCompat, "https://openrouter.ai/api/v1", caps()),
        ProviderPreset("xAI", ProviderConfig.Kind.OpenAiCompat, "https://api.x.ai/v1", caps(vision = true, context = 256_000), familyTokens = listOf("grok")),
        // 列模型接口写明每个模型能不能调用工具、看图和上下文长度
        ProviderPreset("Mistral", ProviderConfig.Kind.OpenAiCompat, "https://api.mistral.ai/v1", caps(vision = true, context = 128_000), familyTokens = listOf("mistral")),
        ProviderPreset("Groq", ProviderConfig.Kind.OpenAiCompat, "https://api.groq.com/openai/v1", caps(context = 128_000)),
        // Cloudflare Workers AI: OpenAI 兼容端点,地址中的 {account_id} 需替换为用户的 Cloudflare 账户 ID
        ProviderPreset("Cloudflare Workers AI", ProviderConfig.Kind.OpenAiCompat, "https://api.cloudflare.com/client/v4/accounts/{account_id}/ai/v1", caps(vision = true, context = 128_000), familyTokens = listOf("llama-3.3", "gpt-oss", "llama-4", "llama", "gemma", "mistral"), urlEditable = true),
        ProviderPreset("OpenDesign Go", ProviderConfig.Kind.OpenAiCompat, "https://amr-link.open-design.ai/v1", caps()),
        // 订阅制,一个 Key 用多家模型;各模型走哪种协议、哪个地址由模型列表逐个写明,这里的接口类型只是没写明时的退路。
        // 每个请求都要带对话的会话号,不带就拒绝(HTTP 400)
        ProviderPreset("OpenCode Go", ProviderConfig.Kind.OpenAiCompat, "https://opencode.ai/zen/go/v1", caps(), sessionHeader = "x-opencode-session"),
        // 自己机器上跑的:地址是本机的默认端口,跑在电脑上时改成电脑的局域网地址;不要 Key
        ProviderPreset("Ollama", ProviderConfig.Kind.OpenAiCompat, "http://127.0.0.1:11434/v1", caps(), selfHosted = true),
        ProviderPreset("LM Studio", ProviderConfig.Kind.OpenAiCompat, "http://127.0.0.1:1234/v1", caps(), selfHosted = true),
        ProviderPreset("自定义", ProviderConfig.Kind.OpenAiCompat, "", caps()),
    )

    val custom: ProviderPreset get() = all.last()

    /** 同主机有多家预设时，按逐段路径相同的长度挑更贴近的一个；根地址并列时保持预设顺序。 */
    private fun pathOverlap(presetUrl: String, inputUrl: String): Int {
        val preset = presetUrl.trimEnd('/').toHttpUrlOrNull()?.pathSegments?.filter { it.isNotBlank() } ?: return 0
        val input = inputUrl.trim().toHttpUrlOrNull()?.pathSegments?.filter { it.isNotBlank() } ?: return 0
        return preset.indices.count { preset[it] == input.getOrNull(it) }
    }
}
