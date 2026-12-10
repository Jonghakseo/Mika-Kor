// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.prompt

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The part of a persona decided by UI options. Each option not at its default maps to a fixed sentence in `prompts/persona/style.md`,
 * placed in the persona block before the user's own instructions; when all are default, no sentence is added.
 *
 * The options are kept few on purpose: one base style sets the tone, and three three-level options cover the three things most often asked to change (emoji, answer length, detail of progress notes);
 * everything else goes into the instructions. They only touch what the fixed header allows a persona to change: tone, answer length, how progress notes are written, formatting preferences.
 * Things like "ask me less" or "skip the check" belong to the authorization and evidence rules and are not made into options.
 */
@Serializable
data class PersonaStyle(
    /** Base style and tone. */
    val base: Base = Base.Default,
    /** Emoji. */
    val emoji: Level = Level.Default,
    /** Answer length. */
    val length: Level = Level.Default,
    /** How detailed the progress notes are while working. */
    val progress: Level = Level.Default,
) {
    /** [wire] is how it is written on disk and in config files, and is also the second half of the key in style.md. */
    @Serializable
    enum class Base(val wire: String) {
        @SerialName("default") Default("default"),
        @SerialName("crisp") Crisp("crisp"),
        @SerialName("warm") Warm("warm"),
        @SerialName("playful") Playful("playful"),
    }

    @Serializable
    enum class Level(val wire: String) {
        @SerialName("less") Less("less"),
        @SerialName("default") Default("default"),
        @SerialName("more") More("more"),
    }

    val isDefault: Boolean get() = this == DEFAULT

    /** The style.md keys of the selected options, in a fixed order (the same set of options produces byte-for-byte the same text). */
    internal fun keys(): List<String> = buildList {
        if (base != Base.Default) add("base.${base.wire}")
        for ((name, level) in levels()) if (level != Level.Default) add("$name.${level.wire}")
    }

    /** The three-level options: name → value, in the order shown in the UI. */
    fun levels(): List<Pair<String, Level>> = listOf("emoji" to emoji, "length" to length, "progress" to progress)

    companion object {
        val DEFAULT = PersonaStyle()
    }
}
