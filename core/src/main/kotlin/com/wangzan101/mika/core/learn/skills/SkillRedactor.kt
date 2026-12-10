// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.skills

import com.wangzan101.mika.core.learn.memory.NumberText
import com.wangzan101.mika.core.miniapp.PageValues

/**
 * Removes this time's specific values when distilling a skill: content inside quotes in the goal and the answer, digit runs of 2 or more, amounts;
 * when drafting, the screen text quoted by the check and the text typed this time are also treated as specific values. Chinese personal names are not recognized; we rely on quotes and the user looking it over.
 * All text is first normalized (NFKC; Chinese numerals and separated digits are merged into one run of Arabic digits), and comparison and replacement use the same rules.
 */
object SkillRedactor {
    const val PLACEHOLDER = "<参数>"

    private val QUOTED = listOf("「", "」", "『", "』", "“", "”", "\"", "\"", "‘", "’", "《", "》")
        .chunked(2).map { (open, close) -> Regex(Regex.escape(open) + "([^" + Regex.escape(close) + "\\n]+)" + Regex.escape(close)) } +
        // 한국향 포크: 한국어에서 흔한 작은따옴표('내일 갈게'). 한글이 든 말만 보고, 여는 따옴표 앞이 글자나 숫자면
        // 아포스트로피(Tom's)로 보아 건너뛴다
        Regex("(?<![\\p{L}\\p{N}])'([^'\\n]*[가-힣][^'\\n]*)'")
    /** 한국어 금액의 단위 한 마디: 만·억과 그 앞에 붙는 십·백·천(천만, 백억), 또는 십·백·천 혼자. */
    private const val KO_UNIT = "(?:[십백천]?[만억]|[십백천])"
    private val AMOUNT = Regex(
        "[¥$]\\s*\\d+(?:\\.\\d+)?|\\d+(?:\\.\\d+)?\\s*(?:元|块钱|块|万元|万|美元)" +
            // 한국향 포크: 한국어 금액. 숫자가 한 자리여도(5만원), 단위를 이어 써도(3만 5천원), 큰 단위를 겹쳐 써도(1천만원, 5백만 원),
            // 원 없이 큰 단위만 써도(2만) 값이다. 숫자와 단위는 붙여 쓴 것만 본다(「3 만화」의 만은 단위가 아니다).
            // 「3원색」, 「3원칙」, 「2만큼」은 금액이 아니다
            "|[₩￦]\\s*\\d+(?:\\.\\d+)?" +
            "|\\d+(?:\\.\\d+)?(?:" + KO_UNIT + "(?:\\s*\\d+" + KO_UNIT + ")*(?:\\s*\\d+(?=\\s*원))?(?:\\s*원(?![색칙]))?(?![만억큼])|\\s*원(?![색칙]))" +
            // 한글로만 쓴 금액(오만 원, 이십만 원, 만원). 앞이 한글이면 다른 낱말의 일부다(다만 원하는, 몇만 원). 「사원」, 「구원」처럼
            // 단위(십백천만억) 없이 수 한 글자만 있는 것, 「원하는」, 「원래」로 이어지는 것은 금액이 아니다
            "|(?<![가-힣])(?:[일이삼사오육칠팔구]?[십백천만억]\\s*)+원(?![하한할함해했래])",
    )
    private val DIGITS = Regex("\\d{2,}")
    private val ONLY_DIGITS = Regex("\\d+")
    private val PIECE_SPLIT = Regex("[\\s,.:;!?、。·]+")
    /** These lines of the draft header are identifiers, not scanned for digits (run ID, package name); exempt only inside the header. */
    private val KEEP_LINES = Regex("^(?:name|apps|packages|domains|learned_from|source):")

    /**
     * Key used for comparison: on the plain text (mini app page-value markers removed, see [PageValues]), so a value in quotes and the copy the model took are recognized as the same.
     * Only used to compute keys; the text returned by [redact] and [scrubNumbers] (the drafting request goes to the model) keeps the markers, and page values are still wrapped as data on the way out.
     */
    fun norm(s: String): String = PageValues.plain(NumberText.collapse(s))

    fun literals(goal: String, criteria: List<String>): Set<String> {
        val out = LinkedHashSet<String>()
        fun quoted(t: String) = QUOTED.forEach { re -> re.findAll(t).forEach { out += it.groupValues[1].trim() } }
        val g = norm(goal)
        quoted(g)
        out += numbers(g)
        criteria.map(::norm).forEach(::quoted)
        return keep(out)
    }

    /**
     * The whole text (screen text quoted by the check, typed text), along with its numbers and amounts, and each piece split at whitespace and punctuation, all count as specific values
     * (the name in "王小明:明天见" (Wang Xiaoming: see you tomorrow) must also be replaced when it appears on its own).
     */
    fun textLiterals(texts: List<String>): Set<String> =
        keep(texts.map(::norm).flatMap { t -> listOf(t.trim()) + numbers(t) + t.split(PIECE_SPLIT) })

    /**
     * Longer ones are replaced first, so a short value does not split a long one; pure numbers only replace whole digit runs ("12" leaves "12306" alone).
     * Search in the plain text, replace in the marked text ([PageValues.replace]): the placeholder is Mika's own text, and other page values stay marked.
     */
    fun redact(md: String, literals: Set<String>): String {
        var out = NumberText.collapse(md)
        for (lit in keep(literals.map(::norm)).sortedByDescending { it.length }) {
            val re = if (ONLY_DIGITS.matches(lit)) Regex("(?<!\\d)" + lit + "(?!\\d)") else Regex(Regex.escape(lit))
            out = PageValues.replace(out, re, ours = true) { PLACEHOLDER }
        }
        return out
    }

    /**
     * One more scan over the whole draft: remaining amounts and digit runs of 2 or more are always replaced (order numbers, phone numbers and prices are mostly values of this time);
     * [keepDigits] are digits that are part of app names (appearing in built-in skill names and aliases), and are kept.
     */
    fun scrubNumbers(md: String, keepDigits: Set<String>): String {
        // Recognize lines and find digits on the plain text, replace in the marked text (see [redact])
        val lines = NumberText.collapse(md).lines()
        val words = lines.map(PageValues::plain)
        val frontEnd = if (words.firstOrNull()?.trimEnd() == "---") (1 until words.size).firstOrNull { words[it].trimEnd() == "---" } ?: -1 else -1
        return lines.mapIndexed { i, line ->
            if (i in 1 until frontEnd && KEEP_LINES.containsMatchIn(words[i])) line
            else PageValues.replace(PageValues.replace(line, AMOUNT, ours = true) { m -> if (m.value.filter(Char::isDigit) in keepDigits) m.value else PLACEHOLDER }, DIGITS, ours = true) { m ->
                if (m.value in keepDigits) m.value else PLACEHOLDER
            }
        }.joinToString("\n")
    }

    private fun numbers(t: String) = AMOUNT.findAll(t).map { it.value.trim() } + DIGITS.findAll(t).map { it.value }

    // Replacing a one-character value would scramble the body ("妈" (mom), "号" (number)); pure numbers are exempt from this
    private fun keep(values: Iterable<String>) =
        values.map { it.trim() }.filter { it.isNotEmpty() && (it.length >= 2 || ONLY_DIGITS.matches(it)) }.toSet()
}
