// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

data class Capabilities(
    val toolCalls: Boolean,
    val vision: Boolean,
    val contextTokens: Int,
    val reasoning: Boolean,
    /**
     * The accuracy of visual grounding (boxing elements on a screenshot) has been verified. For a model that isn't verified, find_visually needs separate corroboration before handing over the point it boxes.
     */
    val groundingVerified: Boolean = false,
    /** How the server reuses an identical prompt beginning (cheaper, faster); the adapter uses it to decide whether requests carry cache marks. */
    val promptCaching: PromptCaching = PromptCaching.Implicit,
    /** The per-request image limit the provider has explicitly published; not guessed when unknown. */
    val maxImages: Int = Int.MAX_VALUE,
    /** Optional local compaction trigger point, counted in tokens of the whole request. */
    val compactionTriggerTokens: Int? = null,
    /** Trigger compaction by round trips: fold when live tool round trips exceed keepRecent + this value (null = not by rounds, only by size). */
    val compactionEveryRounds: Int? = null,
    /**
     * The most tokens this model gives in one reply (`limit.output` in the built-in model facts, see [ModelFacts]); null means unknown.
     * Adapters and the context reserve get it through [OutputLimit] and don't read it directly.
     */
    val maxOutputTokens: Int? = null,
)

/**
 * [Implicit]: the server reuses identical beginnings automatically, no marks needed in the request. [Explicit]: messages must be marked with where to cache up to (cache_control),
 * otherwise nothing is reused. [None]: no reuse.
 */
enum class PromptCaching(val wire: String) {
    Implicit("implicit"), Explicit("explicit"), None("none");

    companion object {
        fun of(wire: String?): PromptCaching = entries.firstOrNull { it.wire == wire } ?: Implicit
    }
}

enum class ModelRole { Main, Vision, Light }
