// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import com.wangzan101.mika.core.proactive.ProactiveCall
import com.wangzan101.mika.core.model.ListedModel

/**
 * Thinking effort levels. For models whose levels the provider list states, all four protocols (Chat Completions, Messages, generateContent, Responses) offer those
 * (the Anthropic list states each model's supported levels and thinking types per entry, see ModelCatalog; OpenAI-compatible protocols additionally get `none` stated in official docs, see [withDocumentedOff]);
 * when not stated: the Responses family gets the generic manual levels, OpenAI-compatible protocols first get the levels the official docs state in the preset (see [ProviderPreset.reasoningLevels]),
 * and third-party gateways that match no preset also get the generic manual levels; both come with a hint that actual support is up to the server, and by default the field is not sent. Other protocols are not guessed:
 * each model accepts different levels and spellings, and a wrong guess gets every request rejected.
 */
data class ReasoningOptions(val levels: List<String>, val fromProvider: Boolean) {
    companion object {
        // For manual choice when the list states no levels; does not claim every model supports them; the UI explains this, and the default is always unspecified.
        private val manualLevels = listOf("none", "minimal", "low", "medium", "high", "xhigh", "max")

        /**
         * 한국향 포크: [documented]는 그 주소의 서비스가 공식 문서에 적어 둔 추론 단계를 돌려준다(없으면 빈 목록). 기본은 프리셋에 적힌 값이다.
         * 원본에서 단계를 적어 둔 프리셋은 하나였고 이 포크에서 뺐다. 지금은 어느 주소에도 빈 목록이 나와서 아래의 두 규칙
         * (목록이 단계를 알려 주지 않을 때 문서의 단계를 주는 것, 목록에 없는 `none`을 문서대로 덧붙이는 것)이 실제로는 걸리지 않는다.
         * 규칙은 남겨 두었고, 테스트가 이 인자에 다른 값을 넣어 본다.
         */
        fun of(config: ProviderConfig, listed: ListedModel?, documented: (String) -> List<String> = ::presetLevels): ReasoningOptions? {
            listed?.reasoningEfforts?.let { declared ->
                // The plan API's model catalog once listed ultra as selectable, which the server doesn't accept. The catalog is external input too:
                // this connection only shows levels the request layer actually knows, so bad metadata can't turn every call into HTTP 400.
                val levels = if (config.kind == ProviderConfig.Kind.ChatGpt) declared.filter(manualLevels::contains) else declared
                return ReasoningOptions(withDocumentedOff(config, listed, levels, documented), fromProvider = true)
            }
            // Still returns empty options, so a saved old level can be reset to default in the UI.
            if (listed?.reasoning == false) return ReasoningOptions(emptyList(), fromProvider = true)
            return when (ProviderStore.adapterFor(config, listed?.endpoint).first) {
                ProviderConfig.Kind.OpenAiResponses, ProviderConfig.Kind.ChatGpt, ProviderConfig.Kind.Xai ->
                    ReasoningOptions(manualLevels, fromProvider = false)
                // Offers as many levels as this provider's official docs state in the preset; OpenAI-compatible addresses that match no preset (third-party gateways)
                // also get the generic levels, marked "not from the provider", so the entry point can render and the user explicitly takes the risk; the default is still "Default", which sends no field.
                ProviderConfig.Kind.OpenAiCompat ->
                    documented(config.baseUrl)
                        .takeIf { it.isNotEmpty() }?.let { ReasoningOptions(it, fromProvider = false) }
                        ?: ReasoningOptions(manualLevels, fromProvider = false)
                ProviderConfig.Kind.Anthropic, ProviderConfig.Kind.Gemini -> null
            }
        }

        /**
         * The list states the strengths available with thinking on (DeepSeek's `effort.supported_levels` is low / high / max);
         * when the official docs also state `none` to turn thinking off, it is added at the front, so reading the list doesn't make thinking impossible to turn off. Only `none` stated in the preset is added, no other levels.
         */
        private fun withDocumentedOff(
            config: ProviderConfig, listed: ListedModel, levels: List<String>, documented: (String) -> List<String>,
        ): List<String> {
            if (levels.isEmpty() || OFF in levels) return levels
            // Computed by the API this model actually uses: not added when the list states another protocol for it
            if (ProviderStore.adapterFor(config, listed.endpoint).first != ProviderConfig.Kind.OpenAiCompat) return levels
            return if (OFF in documented(config.baseUrl)) listOf(OFF) + levels else levels
        }

        /** 프리셋이 그 주소에 적어 둔 추론 단계. 주소에 맞는 프리셋이 없거나 적어 둔 것이 없으면 빈 목록. */
        private fun presetLevels(baseUrl: String): List<String> = ProviderPresets.forBaseUrl(baseUrl)?.reasoningLevels.orEmpty()

        private const val OFF = "none"
    }
}

/**
 * Reply limit and thinking effort level when building models for Proactive (cheap background calls).
 *
 * Level: only when the provider list states this model's levels ([ReasoningOptions.fromProvider]), the lowest of them is taken (ordered by [RANK],
 * since the list itself may be unsorted; unknown levels are not taken); when the list states none (manual levels, preset levels), no guessing, and the level picked for this role is used.
 * The reply limit is only sent by the Messages and generateContent protocols (see ProviderStore.buildModel), and only for the two request kinds with short replies
 * (triage and topic digest, see [ProactiveCall.long]): thinking tokens count within the limit, so when it is certain there is no thinking (level is none, or Messages with no level picked,
 * where thinking is off anyway) it gets [CAP], otherwise the wider [CAP_THINKING], so thinking doesn't eat the whole limit and leave an empty reply.
 * Segment, daily, weekly and monthly digests get no separate limit (null, adapter default as for regular tasks): one has a dozen or so sentences of a hundred-plus characters each, which a few hundred tokens can't hold;
 * a cut-off reply can't be read, so that digest would never get done.
 */
internal object ProactiveModelSetup {
    /** Triage handles at most 8 items per batch, one sentence of reason each; topic digests have at most a dozen or so short tags. It fits even with every reason written in full (1.5 tokens per character). */
    const val CAP = 2_400
    const val CAP_THINKING = 4_096
    private val RANK = listOf("none", "minimal", "low", "medium", "high", "xhigh", "max")

    /** The lowest of the levels the provider states; null when none are stated or none is recognized. */
    fun lowestDeclared(options: ReasoningOptions?): String? =
        options?.takeIf { it.fromProvider }?.levels?.filter { it in RANK }?.minByOrNull(RANK::indexOf)

    /** The level and reply limit actually used (null means none set separately). [adapter] is the protocol actually used, [roleEffort] is the level picked for this role, [call] is which kind of request. */
    fun of(adapter: ProviderConfig.Kind, options: ReasoningOptions?, roleEffort: String?, call: ProactiveCall): Pair<String?, Int?> {
        val effort = lowestDeclared(options) ?: roleEffort
        val noThinking = effort == "none" || (adapter == ProviderConfig.Kind.Anthropic && effort == null)
        return effort to when {
            call.long -> null
            noThinking -> CAP
            else -> CAP_THINKING
        }
    }
}
