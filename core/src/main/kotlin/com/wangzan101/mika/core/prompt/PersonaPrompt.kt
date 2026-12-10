// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.prompt

import com.wangzan101.mika.core.model.TokenEstimate

/**
 * The persona prompt layer: fixed sentences for the UI options ([PersonaStyle]) plus a body the user wrote, placed after identity, guidelines and general rules, and before the capability descriptions.
 * The fixed header and footer are in `prompts/persona/layer.md`: it says what a persona can and cannot change, and makes clear that the persona is not a user message
 * and cannot authorize any action. Tag-like text in the body is escaped, control characters and bidi controls are removed, and the length has a token cap.
 * Zero-width joiners are kept (Persian script and combined emoji need them), so tag detection allows such invisible characters between letters.
 *
 * When no persona is chosen, or all of its options are at default and the body is empty, [layer] returns null and the system prompt is byte-for-byte the same as without this feature.
 */
object PersonaPrompt {
    const val MAX_NAME = 40
    /** The assistant's default name for itself. */
    const val DEFAULT_NICKNAME = "Mika"
    /** Maximum number of characters in the name (by code point). */
    const val MAX_NICKNAME = 16
    const val MAX_PROMPT_CHARS = 4_000
    /** Hard cap on the body that goes into the prompt; the storage layer limits it again by characters, this guards against bypassing that. */
    const val MAX_PROMPT_TOKENS = 3_000

    private val NEWLINES = Regex("[\\r\\n]+")
    /** The seven letters of `persona`, with format characters allowed between any two adjacent ones (zero-width space, zero-width joiner, soft hyphen ...). */
    private const val SPLIT_WORD = """p\p{Cf}*e\p{Cf}*r\p{Cf}*s\p{Cf}*o\p{Cf}*n\p{Cf}*a"""
    /** Tag-like text: half-width or full-width angle brackets, whitespace allowed before and after the slash, and the word may be split by invisible characters. */
    private val TAG_LIKE = Regex("""(?i)[<\uFF1C]\s*/?[\s\p{Cf}]*$SPLIT_WORD(?![\p{L}\p{N}_])[^>\uFF1E]*[>\uFF1E]""")
    /** Controls that change display direction: ALM, LRM, RLM, embeddings/overrides (U+202A–202E), isolates (U+2066–2069). */
    private val BIDI = Regex("[\\u061C\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]")

    /** Fixed sentences for the options: key → text (`prompts/persona/style.md`, same format as the feedback files). */
    private val styleText: Map<String, String> by lazy { Feedback.parse(Prompts.read("persona/style.md")).toMap() }

    /**
     * The assembled layer. Option sentences come first (one per line, prefixed with "- "), the user's body after, with a blank line between;
     * with only a body it is byte-for-byte the same as before options were added. When all options are default and the body is empty there is nothing to assemble and it returns null.
     */
    fun layer(
        name: String, body: String, style: PersonaStyle = PersonaStyle.DEFAULT, assistant: String = DEFAULT_NICKNAME,
    ): String? {
        val n = escapeName(name)
        val own = content(body, style)
        if (own.isBlank()) return null
        return Prompts.fill(Prompts.read("persona/layer.md"), mapOf("name" to n, "body" to own, "assistant" to nickname(assistant)))
    }

    /**
     * The part of the persona block that belongs to this persona: option sentences plus the user's body (cleaned), exactly as placed in [layer].
     * The UI preview uses it to color this part separately from the fixed header and footer. Empty string when there is neither.
     */
    fun content(body: String, style: PersonaStyle = PersonaStyle.DEFAULT): String =
        listOf(styleLines(style), cleanBody(body)).filter { it.isNotBlank() }.joinToString("\n\n")

    /**
     * Name: the assistant's name for itself, which goes into the fixed identity sentence (outside the persona block's fence), so only characters that belong in a name are kept:
     * letters of any script, digits, combining marks, spaces, plus hyphens, middle dots and the zero-width non-joiner Persian needs; everything else is removed.
     * Runs of whitespace collapse to one space, at most [MAX_NICKNAME] characters; if it is empty after cleaning, [DEFAULT_NICKNAME] is used.
     */
    fun nickname(raw: String?): String {
        val kept = StringBuilder()
        var i = 0
        val text = raw.orEmpty()
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            when {
                Character.isLetterOrDigit(cp) || cp in NICKNAME_MARKS -> kept.appendCodePoint(cp)
                Character.getType(cp).toByte() in COMBINING -> kept.appendCodePoint(cp)
                Character.isWhitespace(cp) -> kept.append(' ')
            }
        }
        val collapsed = kept.toString().replace(Regex(" +"), " ").trim()
        val clipped = if (collapsed.codePointCount(0, collapsed.length) <= MAX_NICKNAME) collapsed
        else collapsed.substring(0, collapsed.offsetByCodePoints(0, MAX_NICKNAME)).trim()
        return clipped.ifEmpty { DEFAULT_NICKNAME }
    }

    /** Whether the name the user typed can be used as is: blank is fine (it means the default), otherwise it must be the same before and after cleaning (no characters removed or cut off). The UI shows a hint based on this. */
    fun nicknameAccepted(raw: String): Boolean = raw.isBlank() || nickname(raw) == raw.trim().replace(Regex("\\s+"), " ")

    private val NICKNAME_MARKS = setOf('-'.code, '·'.code, '・'.code, 0x200C)
    private val COMBINING = setOf(Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK)

    /** The lines for the options; empty string when all are default. The sentences are the code's own and are not cleaned. */
    internal fun styleLines(style: PersonaStyle): String =
        style.keys().joinToString("\n") { key -> "- " + checkNotNull(styleText[key]) { "missing persona style $key" } }

    /** All keys in style.md (for tests to check: every option value has a sentence, and there are no extra ones). */
    internal val styleKeys: Set<String> get() = styleText.keys

    /** The name goes into the `name="…"` attribute: first remove newlines, control characters and bidi controls, limit the length, then escape, so that no truncated entity is left in the attribute. */
    internal fun escapeName(name: String): String = name.trim()
        .replace(NEWLINES, " ")
        .filterNot { it.isISOControl() }
        .replace(BIDI, "")
        .take(MAX_NAME)
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    /** Body: remove control characters and bidi controls, escape tag-like text, then truncate safely by tokens. */
    internal fun cleanBody(body: String): String {
        val text = body.trim()
            .filterNot { it.isISOControl() && it != '\n' && it != '\t' }
            .replace(BIDI, "")
            .replace(TAG_LIKE) { m -> m.value.replace(Regex("[<\uFF1C]"), "&lt;").replace(Regex("[>\uFF1E]"), "&gt;") }
        return TokenEstimate.clip(text, MAX_PROMPT_TOKENS)
    }
}
