// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ListedModel
import com.wangzan101.mika.core.model.ModelFacts
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * One selectable model in the list. [capabilities] are the merged capabilities: what the API gave is used as is, what it didn't give falls back to the preset's initial values;
 * [toolCallsKnown] and [visionKnown] record which ones the API stated explicitly (the UI marks the rest "unconfirmed" based on them).
 * [chat] is whether the API said it is a chat model (see [ListedModel.chat]); null if not said.
 * [typed] true means it isn't among the listed models and was typed in by the user (the UI marks it "Typed in").
 * [visionByUser] is what the user said about whether it can see images (see [Provider.visionOverrides]); null if not said; if said, it's already counted into [capabilities].
 */
data class ModelOption(
    val id: String,
    val capabilities: Capabilities,
    val toolCallsKnown: Boolean,
    val visionKnown: Boolean,
    val contextKnown: Boolean,
    val displayName: String = "",
    val chat: Boolean? = null,
    val typed: Boolean = false,
    val visionByUser: Boolean? = null,
) {
    /** Capability markers for reference; models aren't filtered by them when the user picks one. */
    val canBeMain: Boolean get() = capabilities.toolCalls
    val canSee: Boolean get() = capabilities.vision
}

object ModelOptions {
    /**
     * Merge the listed models with the preset capabilities. Those that can be the main model come first; the rest keep the provider's order.
     * Models that only declare API protocols Mika doesn't speak (see [ListedModel.usable]) would always fail chat calls, so they aren't listed by default;
     * when [includeUnsupported] is true they're listed too (provider details and voice models need the full catalog).
     */
    fun merge(listed: List<ListedModel>, base: Capabilities, includeUnsupported: Boolean = false): List<ModelOption> =
        listed.filter { includeUnsupported || it.usable }.map { m ->
            ModelOption(
                id = m.id,
                capabilities = base.copy(
                    toolCalls = m.toolCalls ?: base.toolCalls,
                    vision = m.vision ?: base.vision,
                    contextTokens = m.contextTokens ?: base.contextTokens,
                    reasoning = m.reasoning ?: base.reasoning,
                    // Whether vision grounding is accurate only counts once actually tested; newly connected ones are always unverified
                    groundingVerified = false,
                ),
                toolCallsKnown = m.toolCalls != null,
                visionKnown = m.vision != null,
                contextKnown = m.contextTokens != null,
                displayName = m.displayName,
                chat = m.chat,
            )
        }.sortedBy { if (it.canBeMain) 0 else 1 }

    /**
     * Order for using as the main model and trying calls: only those that can be the main model and don't look meant for another use (see [looksNonChat]);
     * the provider's own models first (model name or display name contains a word from [familyTokens], see [ProviderPreset.familyTokens]),
     * then those the API explicitly says can call tools; within the same group of the provider's own models, newer versions in the model name first (see [ModelVersion]:
     * for the same version the stable release first, unreadable versions after readable ones), the rest in list order.
     * Provider lists often put old models first, and old models may already be retired; other vendors' models each have their own version numbers, so they aren't compared together.
     */
    fun candidates(options: List<ModelOption>, familyTokens: List<String> = emptyList()): List<String> =
        options.filter { it.canBeMain && !looksNonChat(it) }
            .map { Triple(it, inFamily(it, familyTokens), ModelVersion.of(it.id)) }
            .sortedWith(
                compareBy<Triple<ModelOption, Boolean, ModelVersion>>({ if (it.second) 0 else 1 }, { if (it.first.toolCallsKnown) 0 else 1 })
                    .thenComparator { a, b -> if (a.second) ModelVersion.NEWEST_FIRST.compare(a.third, b.third) else 0 },
            )
            .map { it.first.id }

    /** Default main model: the first of [candidates]; if there are none, pick the first one that can be the main model. */
    fun defaultMain(options: List<ModelOption>, familyTokens: List<String> = emptyList()): String? =
        candidates(options, familyTokens).firstOrNull() ?: options.firstOrNull { it.canBeMain }?.id

    /** The own-model words of the preset whose address matches; empty if the address isn't recognized. */
    fun familyOf(baseUrl: String): List<String> = ProviderPresets.forBaseUrl(baseUrl.trim())?.familyTokens.orEmpty()

    private fun inFamily(o: ModelOption, tokens: List<String>): Boolean =
        tokens.any { t -> o.id.contains(t, ignoreCase = true) || o.displayName.contains(t, ignoreCase = true) }

    /**
     * Looks like it isn't a chat model (embedding, rerank, speech, image generation, moderation...): if the API said, follow the API; if not, split the model name at punctuation and slashes,
     * and it counts if any segment starts with a word in [NON_CHAT_WORDS].
     */
    fun looksNonChat(o: ModelOption): Boolean =
        o.chat?.not() ?: o.id.lowercase().split(Regex("[^a-z0-9]+")).any { part -> NON_CHAT_WORDS.any { part.startsWith(it) } }

    private val NON_CHAT_WORDS = listOf(
        "embed", "rerank", "tts", "whisper", "transcribe", "speech", "audio", "realtime", "image", "dall", "moderation", "ocr", "asr",
    )

    /** Short form of context length: 64K, 1M. */
    fun contextLabel(tokens: Int): String = when {
        tokens >= 1_000_000 && tokens % 1_000_000 < 50_000 -> "${tokens / 1_000_000}M"
        tokens >= 1_000_000 -> String.format("%.1fM", tokens / 1_000_000.0)
        tokens >= 1000 -> if (tokens % 1024 == 0) "${tokens / 1024}K" else "${(tokens + 500) / 1000}K"
        else -> "$tokens"
    }

    /**
     * Whether a model counts as able to see images when doing work: what the user said on this model ([userSaid]) wins; if not said, also using it for vision ([usedForVision]:
     * chosen as the vision model, or vision set to "Use main model") means the user said it can see; only if neither, go by [stored] (what the list states; if not stated, the preset's initial value).
     */
    fun seesImages(stored: Boolean, userSaid: Boolean?, usedForVision: Boolean): Boolean = userSaid ?: (usedForVision || stored)

    /** Initial capabilities of a provider: the preset's if the address matches a preset, otherwise those of "Custom". */
    fun baseOf(p: Provider): Capabilities = (ProviderPresets.forBaseUrl(p.baseUrl) ?: ProviderPresets.custom).capabilities

    /**
     * All selectable models of a provider: the remembered list (merged with initial capabilities; those with a configuration use the configuration's capabilities),
     * plus models that have a configuration but aren't in the list (e.g. entered by hand), and those typed in that have no configuration yet ([Provider.typedModels]).
     * When [includeTts] is true, models in the list that state API protocols Mika doesn't speak are listed too (provider details need the full catalog).
     * Where the user said whether it can see images ([Provider.visionOverrides]), follow what the user said.
     */
    fun ofProvider(p: Provider, configs: List<ProviderConfig>, includeTts: Boolean = false): List<ModelOption> =
        listedOf(p, configs, includeTts).mapNotNull { o ->
            val said = p.visionOverrides[o.id] ?: return@mapNotNull o
            o.copy(capabilities = o.capabilities.copy(vision = said), visionByUser = said)
        }

    private fun listedOf(p: Provider, configs: List<ProviderConfig>, includeTts: Boolean): List<ModelOption> {
        val saved = configs.filter { it.providerId == p.id }
        val byModel = saved.associateBy { it.model }
        val base = baseOf(p)
        // Capabilities the list didn't give are filled first from the built-in model data, then fall back to the preset's initial values
        val listed = merge(p.models.orEmpty().map { ModelFacts.fill(p.baseUrl, it) }, base, includeUnsupported = includeTts).map { o -> byModel[o.id]?.let { o.copy(capabilities = it.capabilities) } ?: o }
        val rest = saved.filter { c -> listed.none { it.id == c.model } }.map {
            // For a provider that can't list models, all models are typed in; for one with a list, a model that later disappeared from the list doesn't count as typed in
            val typed = it.model in p.typedModels || p.models?.isEmpty() == true
            ModelOption(it.model, it.capabilities, toolCallsKnown = false, visionKnown = false, contextKnown = false, typed = typed)
        }
        val options = listed + rest
        val knownIds = options.mapTo(mutableSetOf()) { it.id }
        // Typed in but not yet used for any role (no configuration): still listed, with this provider's initial capabilities
        val typed = p.typedModels.filter { it !in knownIds }.sorted().map {
            ModelOption(it, base, toolCallsKnown = false, visionKnown = false, contextKnown = false, typed = true)
        }
        return options + typed
    }
}

/**
 * Version read from the model name, only used to order one provider's models, not to judge which tier (flash, pro, lite...) is better.
 * The model name is split into segments at `-` `_` `:` `/` and so on (lowercase, decimal points kept):
 * - [numbers] is the first segment that looks like a version number: 1-2 digits, optionally with a decimal (`2.5`, `3.1`), optionally preceded by letters (`qwen3`, `v3.2`, `k2`, `x4`),
 *   optionally followed by one letter (`4o`, `1v`); those ending in b / k / m are parameter counts or context lengths (`72b`, `8k`) and don't count.
 *   Directly following all-digit segments of 1-2 digits join on as minor versions (`claude-3-5` -> 3.5, `seed-1-6` -> 1.6).
 * - [date] is the date or snapshot number built from the remaining all-digit segments: with a 4-digit year, read as year-month-day (`-2025-08-07`, `-09-2025`),
 *   otherwise the number as written (`-0827`, `-20241022`, `-001`; 6 digits are taken as a date with a two-digit year); null if none.
 * - [stage]: 0 stable release; 1 a changing alias like `latest`; 2 preview, experimental (`preview`, `exp`, `beta`, `alpha`, `rc`...).
 * With neither a version number nor a date it can't be read ([parsed] is false).
 */
internal data class ModelVersion(val numbers: List<Int>, val stage: Int, val date: Long?) {
    val parsed: Boolean get() = numbers.isNotEmpty() || date != null

    companion object {
        /** Readable ones first; larger versions first; for the same version, stable, alias, preview in that order; those without a date (most likely pointing to the latest snapshot) first, then newer dates first. */
        val NEWEST_FIRST: Comparator<ModelVersion> = Comparator { a, b ->
            when {
                a.parsed != b.parsed -> if (a.parsed) -1 else 1
                !a.parsed -> 0
                else -> compareNumbers(b.numbers, a.numbers).takeIf { it != 0 }
                    ?: a.stage.compareTo(b.stage).takeIf { it != 0 }
                    ?: compareValues(b.date ?: Long.MAX_VALUE, a.date ?: Long.MAX_VALUE)
            }
        }

        fun of(id: String): ModelVersion {
            val parts = id.lowercase().split(Regex("[^a-z0-9.]+")).filter { it.isNotEmpty() }
            var numbers = emptyList<Int>()
            var at = -1
            for ((i, p) in parts.withIndex()) {
                val m = VERSION.matchEntire(p) ?: continue
                if (m.groupValues[3] in SIZE_SUFFIXES) continue
                numbers = m.groupValues[2].split('.').map { it.toInt() }
                at = i
                break
            }
            var end = at + 1
            if (at >= 0 && numbers.size == 1) {
                // Minor versions separated by hyphens: claude-3-5, seed-1-6
                while (end < parts.size && numbers.size < 3 && MINOR.matches(parts[end])) numbers = numbers + parts[end++].toInt()
            }
            val rest = parts.filterIndexed { i, _ -> i < at || i >= end }
            val stage = when {
                rest.any { p -> PRE_RELEASE.any { p.startsWith(it) } } -> 2
                "latest" in rest -> 1
                else -> 0
            }
            return ModelVersion(numbers, stage, dateOf(rest.filter { p -> p.all { it.isDigit() } }))
        }

        private fun dateOf(digits: List<String>): Long? {
            if (digits.isEmpty()) return null
            val year = digits.firstOrNull { it.length == 4 && it.toInt() in 1990..2099 }
            if (year != null) {
                val md = (digits - year).take(2).map { it.take(2).toLong() }
                return year.toLong() * 10_000 + (md.getOrNull(0) ?: 0) * 100 + (md.getOrNull(1) ?: 0)
            }
            val joined = digits.joinToString("").take(14)
            return if (digits.size == 1 && joined.length == 6) 20_000_000 + joined.toLong() else joined.toLong()
        }

        private fun compareNumbers(a: List<Int>, b: List<Int>): Int {
            for (i in 0 until maxOf(a.size, b.size)) {
                val c = (a.getOrNull(i) ?: 0).compareTo(b.getOrNull(i) ?: 0)
                if (c != 0) return c
            }
            return 0
        }

        private val VERSION = Regex("([a-z]*)((?:0|[1-9]\\d?)(?:\\.\\d{1,3})*)([a-z]?)")
        private val MINOR = Regex("[1-9]?\\d")
        private val SIZE_SUFFIXES = setOf("b", "k", "m")
        private val PRE_RELEASE = listOf("preview", "exp", "beta", "alpha", "rc", "dev", "test")
    }
}

/** Grouping rule and display name of providers: the same API type, the same address and the same name count as the same provider. */
object ProviderConnection {
    fun keyOf(kind: ProviderConfig.Kind, baseUrl: String, name: String) = "${kind.name}|${normalizeUrl(baseUrl)}|${name.trim()}"

    /** Without a name, the address's host name is used. */
    fun displayName(c: ProviderConfig): String = c.name.ifBlank { nameForUrl(c.baseUrl) }

    fun nameForUrl(baseUrl: String): String =
        ProviderPresets.forBaseUrl(baseUrl)?.label ?: baseUrl.trim().toHttpUrlOrNull()?.host ?: baseUrl.trim()

    fun normalizeUrl(url: String): String {
        val trimmed = url.trim()
        return Provider.cleanBaseUrl(trimmed) ?: trimmed.toHttpUrlOrNull()?.toString()?.trimEnd('/') ?: trimmed.trimEnd('/')
    }
}
