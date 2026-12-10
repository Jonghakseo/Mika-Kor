// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.safety.verify

/**
 * Code catch-all: after the verifier passes, check the textual evidence again with a rule independent of the model. The code only checks what it can check accurately, whether it is literally there,
 * and doesn't judge whether a value belongs to the thing the answer talks about (that is the verifier model's job, see the verifier prompt). In the answer body (before "依据:" (basis:)):
 * - the original text in quotes (`「…」` `『…』` `“…”` `"…"` `‘…’`, except what is already in the goal) must be found in some piece of material;
 *   a letter in quotes standing for a number the answer itself wrote ("今日 +N" referring to "今日 +2,271" (today +2,271) in the body) talks about the answer's own wording, not text on screen;
 * - numbers with a unit, currency, percent sign or magnitude ("万"/"亿"/"千"), decimals, integers of three or more digits, and IDs embedded in letters must be found as whole words in some material;
 * - dates and times ("10月23日", 2026-10-23, 14:05) must likewise be found.
 * In "依据:" only quotations are checked: every quotation must be found in some material (a … inside a quotation splits it into pieces, and all pieces must be in the same place);
 * the rest of the text in the basis (sources, URLs, read times, counts in the narration) are not facts to check; a match can help locate, and a mismatch doesn't veto.
 * Integers of up to two digits without a unit are never required, wherever they are. Numbers and text in the goal count as known.
 * Two other sources also count as known, each proving only what it can prove: when the goal or evidence says "明天" (tomorrow) or "周二" (Tuesday), the day computed from the runtime clock;
 * the result of a calculation spelled out in the answer (a operator b = c, with a and b both matched in the evidence), and rounding explicitly marked as approximate ("约", ≈).
 * Before comparing, both sides are normalized: full-width/half-width (NFKC), zero-width characters, citation refs and footnotes, thousands separators, "万"/"亿" conversion, punctuation and whitespace; both sides are compared line by line,
 * a line of the answer is not joined with the next one (list numbers at the start of a line are removed per line), and material is not joined into one long string; the "当前 App:" (current app) line doesn't count as screen text.
 * Boundaries of citation refs use explicit lookbehind/lookahead, not \b: Java's \b treats Chinese characters as word characters, so the 46 in "@e46显示" (@e46 shows) would be taken as a number in the answer.
 *
 * 한국어도 같은 규칙으로 본다. 수량 단위 만·억·천, 단위 원·킬로미터·시간·분·도 같은 말, 날짜 「12월 10일」「2026년 12월 10일」,
 * 상대 날짜 오늘·내일·모레·어제·X요일, 어림 「약」「대략」「정도」「쯤」을 중국어 표와 같은 자리에 넣었다.
 * 두 단위 이상을 이어 쓴 금액(「3만 5천원」「1억 2천만」)과 「오전·오후 N시 M분」은 비교 전에 두 쪽 모두 숫자(35000, 15:30)로 바꾼다.
 * 세는 말(개·명·건)은 중국어의 条·个처럼 확인 대상이 아니다.
 */
internal object Grounding {
    private val QUOTED = Regex("「([^」]*)」|『([^』]*)』|“([^”]*)”|\"([^\"]*)\"|‘([^’]*)’")
    private val EVIDENCE = Regex("依据\\**\\s*[:：]")
    /**
     * "亿"/"万"/"千" after a number is a magnitude (only whitespace may be in between; apps often lay it out as "1561 万热度" (15.61 million heat); with punctuation in between it is not);
     * the "千" in "千米" (km), "千克" (kg) and "千瓦" (kW) is part of the unit, not a magnitude. Ordinals at the start of a line or a quotation ("5 千与千寻" (5 Spirited Away)) are removed first by [ORDINAL].
     */
    private val NUMBER = Regex("(?<!\\d)(?<!\\d[.,])\\d+(?:[.,]\\d+)*(?!\\d)([ \\t]*(?:[亿万억만]|千(?![米克瓦卡帕焦])|천))?")
    private val THOUSANDS = Regex("^\\d{1,3}(?:,\\d{3})+(?:\\.\\d+)?$")
    private val DIGITS = Regex("\\d+")
    /** Words right after a number that say it is a quantity (an ordinal is never followed by them): units, magnitudes, measure words. */
    private const val UNIT_WORDS = "公里|千米|米|厘米|毫米|公斤|千克|斤|克|吨|元|块|角|小时|分钟|秒|岁|度|分|人|次|个|条|件|万|亿|千[米克瓦卡帕焦]|[A-Za-z%℃°]"

    /** Ordinals are not numbers to check: "第N条/步/名…" (Nth item/step/place...), "前N个/条…" (top N...), Top N, No.N, #N, list numbers at the start of a line (`1.` `2、` `3)`). "第2026届" (the 2026th edition) is a value and doesn't count. */
    private val ORDINAL = Regex(
        "第[ \\t]*\\d+[ \\t]*(?=[条个集页项张篇步名位行章节轮次题])|前[ \\t]*\\d+[ \\t]*(?=[个条名位项篇张])|(?i:top)[ \\t]*\\d+|(?i:no)\\.[ \\t]*\\d+|#\\d+" +
            "|(?m)^[ \\t]*\\d+[ \\t]*[.、)）](?!\\d)" +
            // 한국어 순번: N번째, N위(N위안은 금액)
            "|\\d+[ \\t]*(?=번째|위(?!안))" +
            // An ordinal at the start of a line or a quotation followed by a space is a name ("5 千与千寻…" (5 Spirited Away...)): not a value
            "|(?m)(?:^|(?<=[「『“\"‘]))[ \\t]*\\d{1,3}[ \\t]*[.、](?!\\d)|(?m)(?:^|(?<=[「『“\"‘]))[ \\t]*\\d{1,3}[ \\t]+(?=\\p{L})(?!$UNIT_WORDS)",
    )
    /** Dates and times; with . as separator only the three-part year.month.day is accepted, so 1561.5 is not taken as a date. */
    private val DATE = Regex(
        "(?<!\\d)(?:\\d{4}\\s*[-/年년]\\s*\\d{1,2}(?:\\s*[-/月월]\\s*\\d{1,2}\\s*[日号일]?)?|\\d{4}\\.\\d{1,2}\\.\\d{1,2}" +
            "|\\d{1,2}\\s*[月월]\\s*\\d{1,2}\\s*[日号일]?|\\d{1,2}\\s*:\\s*\\d{2}(?:\\s*:\\s*\\d{2})?)(?!\\d)",
    )
    /** Units right after a number that say it is a measured value (measure words used for counting, such as "条" and "个", don't count: those are counts the answer made itself). */
    private val UNIT_AFTER = Regex(
        "^\\s*(?:%|‰|元|块|角|美元|欧元|日元|港元|英镑|℃|°|度|公里|千米|米|厘米|毫米|公斤|千克|斤|克|吨|小时|分钟|秒|毫秒|岁|英寸|寸|折|星" +
            "|(?:km|cm|mm|kg|mAh|GB|MB|KB|TB|Hz|ms|[kKwWmgGM])(?![A-Za-z])" +
            // 한국어 단위. 분기·분의(3분의 1)의 분은 시간이 아니다
            "|원|달러|유로|엔|위안|파운드|도|킬로미터|킬로그램|킬로|센티미터|센티|밀리미터|미터|그램|톤|시간|분(?![기의])|밀리초|초|살|세|인치|퍼센트)",
    )
    private val CURRENCY_BEFORE = Regex("[¥$€£]\\s*$")
    private val ZERO_WIDTH = Regex("[\\u200B\\u200C\\u200D\\uFEFF\\u2060]")
    /** Emphasis and code marks in the answer (**bold**, __bold__, ~~strikethrough~~, `码`) are only formatting, not content; a single * may be a multiplication sign and is left alone. */
    private val MARKUP = Regex("\\*\\*|__|~~|`")
    private val FRAGMENT_BREAK = Regex("[^\\p{L}]+")
    private val PIECE_BREAK = Regex("[^\\p{L}\\p{N}]+")
    /**
     * How different models write citations: element refs (@e16, @v2, possibly wrapped in brackets), bracketed footnotes ([1], [^2], `【3】`).
     * They are not part of the answer and are removed before comparing. Boundaries use lookbehind/lookahead: a Chinese character right after it ("@e46显示" (@e46 shows)) must still be recognized.
     */
    private val REF_CITATION = Regex(
        "[(\\[【]\\s*@[ev]\\d+(?:\\s*[,、]\\s*@[ev]\\d+)*\\s*[)\\]】]|(?<![A-Za-z0-9_])@[ev]\\d+(?!\\d)",
    )
    private val FOOTNOTE = Regex("\\[\\^?\\d{1,3}]|【\\d{1,3}】")
    private val MAGNITUDE = mapOf("亿" to 8, "万" to 4, "千" to 3, "억" to 8, "만" to 4, "천" to 3)

    /** 두 단위 이상 이어 쓴 한국어 금액(3만 5천원, 1억 2천만, 3만 5000원)과 2천만. 한 단위만 쓴 것(3만, 1.2억)은 [NUMBER]가 맡는다. */
    private val KO_AMOUNT = Regex("(?<![\\d.,])(?:\\d+(?:\\.\\d+)?[ \\t]*(?:천[ \\t]*만|억|만|천)[ \\t]*)+(?:\\d{1,4}(?=[ \\t]*원))?")
    private val KO_AMOUNT_PART = Regex("(\\d+(?:\\.\\d+)?)[ \\t]*(천[ \\t]*만|억|만|천)?")
    private val KO_POWER = mapOf("억" to 8, "천만" to 7, "만" to 4, "천" to 3)
    private const val KO_TEN_MILLION = 7

    /** [KO_AMOUNT]를 숫자로 바꾼다. 단위가 큰 것부터 차례로 내려가지 않으면 그대로 둔다. */
    private fun koreanAmounts(s: String): String = KO_AMOUNT.replace(s) { m ->
        val parts = KO_AMOUNT_PART.findAll(m.value).toList()
        val powers = parts.map { p -> KO_POWER[p.groupValues[2].filterNot(Char::isWhitespace)] ?: 0 }
        val single = parts.size == 1 && powers.single() != KO_TEN_MILLION
        if (single || powers.zipWithNext().any { (a, b) -> b >= a }) return@replace m.value
        parts.zip(powers).fold(java.math.BigDecimal.ZERO) { sum, (p, e) -> sum + p.groupValues[1].toBigDecimal().movePointRight(e) }
            .stripTrailingZeros().toPlainString()
    }

    /** 오전·오후가 붙은 한국어 시각(오후 3시 30분, 오전 9시 반, 오후 3:30). 오전·오후가 없는 「3시」는 오전인지 오후인지 몰라 바꾸지 않는다. */
    private val KO_TIME = Regex("(오전|오후|새벽)[ \\t]*(\\d{1,2})(?:[ \\t]*시(?:[ \\t]*(\\d{1,2})[ \\t]*분|[ \\t]*(반))?|:(\\d{2})(?!\\d))")
    private const val NOON = 12
    private const val HOUR_MINUTES = 60

    private fun koreanTimes(s: String): String = KO_TIME.replace(s) { m ->
        val (half, h, mm, halfWord, colon) = m.destructured
        val hour = h.toInt()
        val minute = mm.toIntOrNull() ?: colon.toIntOrNull() ?: if (halfWord.isNotEmpty()) HOUR_MINUTES / 2 else 0
        if (hour > NOON || minute >= HOUR_MINUTES) return@replace m.value
        val h24 = if (half == "오후") (if (hour < NOON) hour + NOON else hour) else (if (hour == NOON) 0 else hour)
        "$h24:" + minute.toString().padStart(2, '0')
    }
    const val APP_HEADER = "当前 App:"
    /** Text fragments in the basis that are too short would match any screen by chance ("屏上" (on screen), "设置" (Settings)), so they don't count. */
    private const val MIN_FRAGMENT = 4
    /** When a line on screen appears in the basis, the minimum number of characters that line must have. */
    private const val MIN_LINE_IN_BASIS = 2

    private data class Num(val value: String, val magnitude: String) {
        /** The value after unit conversion ("5.3万" is the same as 53000); null if it can't be computed. */
        val scaled: String? = value.toBigDecimalOrNull()?.let { v ->
            (MAGNITUDE[magnitude]?.let { v.movePointRight(it) } ?: v).stripTrailingZeros().toPlainString()
        }
        fun matches(screen: Num) = (value == screen.value && (magnitude.isEmpty() || magnitude == screen.magnitude)) ||
            (scaled != null && scaled == screen.scaled)
    }

    /** [Token]: an ID embedded in letters (G7541, a3f899c), compared as one whole word, not as a number. [Quote] includes quotations in the basis. */
    enum class Kind { Quote, Number, Date, Token }

    /** One concrete fact in the answer. Numbers and dates are values that can be written as text; only quotations without digits may exist only in the image (such as the checked state of a radio button). */
    data class Claim(val kind: Kind, val text: String) {
        val visualOnly: Boolean get() = kind == Kind.Quote && text.none(Char::isDigit)
    }

    /**
     * The catch-all result. [unmatched] are facts not found in any evidence source; [anchored] means at least one fact, or one spot in the basis, matched.
     * [found]: true if it matches, false if not, null if the answer has nothing to check (or only numbers matched, with no quotation or basis to locate it).
     * [items] is the number of items in the answer that can be traced to evidence (used by the evaluation's answer_grounded, see [check]).
     */
    class Result(
        val found: Boolean?, val claims: List<Claim>, val unmatched: List<Claim>, val anchored: Boolean, val located: Boolean = false, val items: Int = 0,
    )

    /** After NFKC, … is already .... */
    private const val CUT = "..."
    /** The text in the answer right before ... (only compared when it has at least a few characters). */
    private val BEFORE_CUT = Regex("([^\\n.「」『』“”\"]{2,20})\\.\\.\\.")

    private fun isCut(line: String) = line.trimEnd().endsWith(CUT)

    /**
     * Whether the answer is built on truncated text: the text in the answer right before ..., or quoted original text (with leading and trailing ... removed), appears on screen only in truncated lines,
     * and runs right up to the truncation point. Truncated text is only part of a value and can't be verified as the complete value.
     * Only whether the text on screen is truncated matters: when the answer itself uses ... to omit the second half of a quotation and that line on screen is complete, it is not truncation.
     */
    fun builtOnTruncated(answer: String, screens: List<String>): Boolean {
        val a = canon(answer)
        val raw = screens.flatMap { canon(it).lines() }.filter { it.isNotBlank() && !it.startsWith(APP_HEADER) }
        fun onlyOnCutLines(piece: String): Boolean {
            val p = norm(piece)
            if (p.length < 2) return false
            val hits = raw.filter { p in norm(it) }
            return hits.isNotEmpty() && hits.all { l -> isCut(l) && norm(l.trimEnd().removeSuffix(CUT)).endsWith(p) }
        }
        // The quotation starts with ... (the first part of that line on screen was cut off): this text appears only in lines that start with ...
        fun onlyOnHeadCutLines(piece: String): Boolean {
            val p = norm(piece)
            if (p.length < 2) return false
            val hits = raw.filter { p in norm(it) }
            return hits.isNotEmpty() && hits.all { l -> l.trimStart().startsWith(CUT) && norm(l.trimStart().removePrefix(CUT)).startsWith(p) }
        }
        val quoted = quotes(a).map(String::trim)
        if (quoted.any { q -> q.endsWith(CUT) && onlyOnCutLines(q.removeSuffix(CUT)) }) return true
        if (quoted.any { q -> q.startsWith(CUT) && onlyOnHeadCutLines(q.removePrefix(CUT).removeSuffix(CUT)) }) return true
        if (quoted.any(::onlyOnCutLines)) return true
        // The text right before ... may be joined to the answer's own words ("要求 Kotlin + Jetpack..." (requires Kotlin + Jetpack...)): compare the longest tail that appeared on screen
        return BEFORE_CUT.findAll(a).any { m ->
            val cap = m.groupValues[1]
            val tail = cap.indices.map { cap.substring(it) }.firstOrNull { t -> norm(t).length >= 2 && raw.any { norm(t) in norm(it) } }
            tail != null && onlyOnCutLines(tail)
        }
    }

    /** Removes citation refs and footnotes (they are not part of the answer). */
    fun stripRefs(s: String): String = s.replace(REF_CITATION, " ").replace(FOOTNOTE, " ")

    /** Normalizes both sides before comparing: full-width/half-width (NFKC), zero-width characters, formatting marks, citation refs and footnotes. */
    private fun canon(s: String): String =
        stripRefs(koreanAmounts(koreanTimes(java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC).replace(ZERO_WIDTH, "").replace(MARKUP, ""))))

    private fun norm(s: String) = s.filter { it.isLetterOrDigit() }

    // Empty quotes ("" in JSON, `「」`) have no original text to check: skip them, so they can't make the whole task abort with an exception
    private fun quotes(s: String) = QUOTED.findAll(s).mapNotNull { m -> m.groupValues.drop(1).firstOrNull { it.isNotEmpty() } }.toList()

    private fun num(m: MatchResult): Num {
        val raw = m.value.substring(0, m.value.length - m.groupValues[1].length)
        return Num(if (THOUSANDS.matches(raw)) raw.replace(",", "") else raw, m.groupValues[1].trim())
    }

    private fun numbers(s: String): List<Num> = NUMBER.findAll(s).map(::num).toList()

    /**
     * The numbers in [s] that count as facts: those with a magnitude, unit or currency symbol, decimals, and integers of three or more digits.
     * Integers of up to two digits without a unit are counts, ordinals or rankings and don't count.
     */
    private fun valueNumbers(s: String, known: Set<String>): List<Num> = NUMBER.findAll(s).mapNotNull { m ->
        val n = num(m)
        if (n.scaled != null && n.scaled in known) return@mapNotNull null
        val after = s.substring(m.range.last + 1, minOf(s.length, m.range.last + 9))
        val unit = n.magnitude.isNotEmpty() || UNIT_AFTER.containsMatchIn(after) || CURRENCY_BEFORE.containsMatchIn(s.substring(0, m.range.first))
        val decimal = '.' in n.value
        val long = n.value.substringBefore('.').substringBefore(',').length >= 3
        n.takeIf { unit || decimal || long }
    }.toList()

    private fun components(s: String) = DIGITS.findAll(s).map { it.value.trimStart('0').ifEmpty { "0" } }.toList()

    private fun Char.isAsciiLetter() = this in 'a'..'z' || this in 'A'..'Z'
    private fun Char.isAsciiAlnum() = isAsciiLetter() || this in '0'..'9'

    /**
     * Whether the number from [start] to [end] (exclusive) in the screen text [s] is a whole word: the preceding character must not be a Latin letter or digit; when a Latin letter follows right after,
     * it must be only a run of letters that ends there (a unit, such as 128GB), not followed by more digits. Digits in hashes, IDs in URLs, and ids like a3f899c don't count as numbers on screen.
     * Decimal points and thousands separators inside the number don't matter.
     */
    private fun wholeToken(s: String, start: Int, end: Int): Boolean {
        if (s.getOrNull(start - 1)?.isAsciiAlnum() == true) return false
        var i = end
        while (i < s.length && s[i].isAsciiLetter()) i++
        return i == end || i == s.length || s[i] !in '0'..'9'
    }

    /**
     * Which lines of [text] (by line number in [text]) matched facts in the answer: these lines are always kept when showing excerpts to the verifier model ([EvidenceLedger.excerpt]). Not a check rule.
     */
    fun hitLines(goal: String, answer: String, text: String, today: java.time.LocalDate? = null): Set<Int> {
        val r = check(goal, answer, listOf(text), today)
        val ok = r.claims.filter { it !in r.unmatched }
        if (ok.isEmpty()) return emptySet()
        val pieces = ok.filter { it.kind == Kind.Quote }.flatMap { q -> q.text.split(CUT).flatMap { it.split(PIECE_BREAK) } }.map(::norm).filter { it.length >= 2 }
        val raw = canon(text).lines()
        return raw.indices.filter { i ->
            val l = raw[i]
            if (l.isBlank() || l.startsWith(APP_HEADER)) return@filter false
            val line = lines(listOf(l)).single()
            pieces.any { it in line.text } || ok.any { c ->
                when (c.kind) {
                    Kind.Quote -> false
                    Kind.Number -> numbers(c.text).firstOrNull()?.let { n -> line.nums.any(n::matches) } == true
                    Kind.Date -> components(c.text).let { v -> v.isNotEmpty() && line.digits.windowed(v.size).any { it == v } } ||
                        components(c.text).drop(1).let { v -> v.size == 2 && line.digits.windowed(2).any { it == v } }
                    Kind.Token -> c.text.lowercase() in line.tokens
                }
            }
        }.toSet()
    }

    /** Whole numbers in one line on screen (see [wholeToken]). */
    private fun screenNumbers(s: String): List<Num> = NUMBER.findAll(s).mapNotNull { m ->
        val n = num(m)
        n.takeIf { wholeToken(s, m.range.first, m.range.first + m.value.length - m.groupValues[1].length) }
    }.toList()

    /** Whole digit strings in one line on screen (used for dates). */
    private fun screenComponents(s: String) = DIGITS.findAll(s).filter { wholeToken(s, it.range.first, it.range.last + 1) }
        .map { it.value.trimStart('0').ifEmpty { "0" } }.toList()

    private class Line(val text: String, val nums: List<Num>, val digits: List<String>, val tokens: Set<String>)

    private val ALNUM_RUN = Regex("[A-Za-z0-9]+")

    /** Alphanumeric runs in one line (for comparing IDs, case-insensitive). */
    private fun alnumRuns(s: String) = ALNUM_RUN.findAll(s).map { it.value.lowercase() }.toSet()

    /**
     * IDs embedded in letters in [s] (the number is not a whole word, see [wholeToken]), and the text with them replaced by blanks of the same length:
     * an ID is checked as one whole value, and the digits inside it are no longer treated as numbers.
     */
    private fun idTokens(s: String): Pair<List<String>, String> {
        val ids = NUMBER.findAll(s).filterNot { m -> wholeToken(s, m.range.first, m.range.first + m.value.length - m.groupValues[1].length) }
            .mapNotNull { m ->
                var a = m.range.first
                var b = m.range.last + 1
                while (a > 0 && s[a - 1].isAsciiAlnum()) a--
                while (b < s.length && s[b].isAsciiAlnum()) b++
                a until b
            }.distinct().toList()
        var t = s
        ids.forEach { r -> t = t.replaceRange(r, " ".repeat(r.last - r.first + 1)) }
        return ids.map { s.substring(it) } to t
    }

    private fun lines(screens: List<String>) = screens.flatMap { canon(it).lines() }
        .filter { it.isNotBlank() && !it.startsWith(APP_HEADER) }.map { Line(norm(it), screenNumbers(it), screenComponents(it), alnumRuns(it)) }

    /** At least one line of the quotation (which may span several lines) can be found in some line on screen. */
    fun quoteInReads(quote: String, screens: List<String>): Boolean {
        val ls = lines(screens)
        return canon(quote).lines().map(::norm).filter { it.length >= 2 }.any { q -> ls.any { q in it.text } }
    }

    /** Returns true if it matches, false if not; null when the answer has nothing to check. */
    fun found(goal: String, answer: String, screens: List<String>): Boolean? = check(goal, answer, screens).found

    /** 相对的日子:今天、明天、后天、昨天,周X / 星期X。한국어: 오늘, 내일, 모레, 어제, X요일. */
    private val RELATIVE_DAY = Regex("今天|今日|明天|明日|后天|昨天|昨日|(?:周|星期|礼拜)([一二三四五六日天])|오늘|내일|모레|어제|([월화수목금토일])요일")
    private val WEEKDAY_CHARS = "一二三四五六日"
    private val KO_WEEKDAY_CHARS = "월화수목금토일"
    /** The range looked at when converting "周X" (weekday X) to a concrete date: from yesterday to one week ahead. */
    private const val WEEK_AHEAD = 7L

    /** The dates [word] resolves to relative to [today] ("周X" (weekday X) may have two between yesterday and one week ahead). */
    private fun resolve(word: MatchResult, today: java.time.LocalDate): List<java.time.LocalDate> = when (word.value) {
        "今天", "今日", "오늘" -> listOf(today)
        "明天", "明日", "내일" -> listOf(today.plusDays(1))
        "后天", "모레" -> listOf(today.plusDays(2))
        "昨天", "昨日", "어제" -> listOf(today.minusDays(1))
        else -> {
            val ko = word.groupValues[2]
            val index = if (ko.isNotEmpty()) KO_WEEKDAY_CHARS.indexOf(ko) else WEEKDAY_CHARS.indexOf(word.groupValues[1].replace("天", "日"))
            val dow = java.time.DayOfWeek.of(index + 1)
            (-1L..WEEK_AHEAD).map(today::plusDays).filter { it.dayOfWeek == dow }
        }
    }

    /** The year, month and day of a date notation; null when it has only year and month, or is a time. */
    private fun dateParts(d: String): Triple<Int?, Int, Int>? {
        if (':' in d) return null
        val c = DIGITS.findAll(d).map { it.value.toInt() }.toList()
        return when {
            c.size == 3 && c[0] >= 1000 -> Triple(c[0], c[1], c[2])
            c.size == 2 && !Regex("^\\d{4}").containsMatchIn(d.trim()) -> Triple(null, c[0], c[1])
            else -> null
        }
    }

    /**
     * Dates the runtime clock can vouch for: when some line of the goal or evidence says something like "明天" (tomorrow) or "周二" (Tuesday), the day computed from [today];
     * when the answer body (outside quotations and "依据:" (basis:)) writes it as a concrete date, the clock vouches for it. A relative expression that appears only in the answer proves nothing; times, dates in quotations,
     * and dates in the basis (which the answer says were read from the page) are not vouched for by the clock.
     */
    private fun clockDates(body: String, basis: String, said: List<String>, today: java.time.LocalDate?): Set<String> {
        today ?: return emptySet()
        val meant = said.flatMap { t -> RELATIVE_DAY.findAll(t).flatMap { resolve(it, today) }.toList() }.toSet()
        if (meant.isEmpty()) return emptySet()
        val plain = QUOTED.replace(body) { " ".repeat(it.value.length) }
        val quotedOrRead = quotes(body).joinToString("\n") + "\n" + basis
        return plain.lines().flatMap { DATE.findAll(it).toList() }.mapNotNull { m ->
            val text = m.value.trim()
            val (y, mo, d) = dateParts(text) ?: return@mapNotNull null
            if (DATE.findAll(quotedOrRead).any { it.value.trim() == text }) return@mapNotNull null
            text.takeIf { meant.any { it.monthValue == mo && it.dayOfMonth == d && (y == null || it.year == y) } }
        }.toSet()
    }

    private const val NUM_TOKEN = "(\\d+(?:,\\d{3})*(?:\\.\\d+)?)"
    /** One operand: may carry a currency symbol, a unit right after it (letters, ℃, °, %), and a source written in brackets ("399(商品页)" (399 (product page))). */
    private const val OPERAND = "([¥$€£]?)\\s*$NUM_TOKEN\\s*([\\p{L}℃°%]{0,4})\\s*(?:[(（][^()（）\\n]{1,20}[)）])?\\s*"
    /**
     * One calculation step spelled out in the answer: a operator b = c (or ≈ c, = approx. c); the operator is + - − × * ÷ /. When c is followed by %, the result of ÷ and / is compared as a percentage.
     */
    private val EXPRESSION = Regex(
        OPERAND + "([+\\-−×*÷/])\\s*" + OPERAND + "(=|≈)\\s*(约|≈)?\\s*([¥$€£]?)\\s*$NUM_TOKEN(\\s*%)?\\s*([\\p{L}℃°]{0,4})",
    )

    /** A standard unit: the dimension and the factor to convert to the base unit. */
    private class Unit(val dimension: String, val factor: java.math.BigDecimal)

    /**
     * Synonyms and conversions of standard units (a closed table, no other guessing): "公里"/"千米"/km, "米"/m, "元"/"块"/¥/RMB/"人民币", "克"/g, "千克"/"公斤"/kg,
     * "小时"/h, "分钟"/min, %/"百分之". The longest notation is recognized first.
     */
    private val UNITS: List<Pair<String, Unit>> = listOf(
        "公里" to Unit("length", java.math.BigDecimal(1000)), "千米" to Unit("length", java.math.BigDecimal(1000)), "km" to Unit("length", java.math.BigDecimal(1000)),
        "米" to Unit("length", java.math.BigDecimal.ONE), "m" to Unit("length", java.math.BigDecimal.ONE),
        "킬로미터" to Unit("length", java.math.BigDecimal(1000)), "미터" to Unit("length", java.math.BigDecimal.ONE),
        "원" to Unit("krw", java.math.BigDecimal.ONE), "킬로그램" to Unit("mass", java.math.BigDecimal(1000)), "그램" to Unit("mass", java.math.BigDecimal.ONE),
        "시간" to Unit("time", java.math.BigDecimal(3600)), "분" to Unit("time", java.math.BigDecimal(60)), "퍼센트" to Unit("percent", java.math.BigDecimal.ONE),
        "人民币" to Unit("cny", java.math.BigDecimal.ONE), "RMB" to Unit("cny", java.math.BigDecimal.ONE), "元" to Unit("cny", java.math.BigDecimal.ONE),
        "块" to Unit("cny", java.math.BigDecimal.ONE), "¥" to Unit("cny", java.math.BigDecimal.ONE),
        "千克" to Unit("mass", java.math.BigDecimal(1000)), "公斤" to Unit("mass", java.math.BigDecimal(1000)), "kg" to Unit("mass", java.math.BigDecimal(1000)),
        "克" to Unit("mass", java.math.BigDecimal.ONE), "g" to Unit("mass", java.math.BigDecimal.ONE),
        "小时" to Unit("time", java.math.BigDecimal(3600)), "h" to Unit("time", java.math.BigDecimal(3600)),
        "分钟" to Unit("time", java.math.BigDecimal(60)), "min" to Unit("time", java.math.BigDecimal(60)),
        "百分之" to Unit("percent", java.math.BigDecimal.ONE), "%" to Unit("percent", java.math.BigDecimal.ONE),
    ).sortedByDescending { it.first.length }

    /** The standard unit recognized from the currency symbol and the text after the number; null if not recognized (treated as having no unit). */
    private fun unitOf(before: String, after: String): Unit? =
        UNITS.firstOrNull { (k, _) -> before == k }?.second ?: UNITS.firstOrNull { (k, _) -> after.startsWith(k, ignoreCase = k.all { it.isAsciiLetter() }) && !after.drop(k.length).take(1).any { it.isAsciiLetter() } }?.second

    /** The unit of an operand in a calculation: standard units from the table; one written but not in the table (dollar sign, miles...) counts as its own dimension, only compatible with itself. */
    private fun operandUnit(before: String, after: String): Unit? =
        unitOf(before, after) ?: (before + after.trim()).takeIf { it.isNotBlank() }?.let { Unit("other:" + it.lowercase(), java.math.BigDecimal.ONE) }
    /** A mark right before a number saying explicitly it is approximate. */
    private val APPROX_BEFORE = Regex("(?:约|≈|(?<![가-힣])(?:약|대략))\\s*[¥$€£]?\\s*$")
    /** 수 뒤에서 어림을 밝히는 한국어(3만원 정도, 5km쯤). 사이에는 단위 몇 글자만 올 수 있다. */
    private val APPROX_AFTER = Regex("^[ \\t]*[^\\s\\d]{0,4}?[ \\t]*(?:정도|쯤|가량|안팎|내외)")

    /**
     * [x] is [d] rounded: when not approximate, only rounding to the last digit as written in [x] counts (integers must be equal, decimals by decimal places);
     * when explicitly approximate ("约", ≈), trailing zeros also count as precision (900 is to the hundreds), and the relative error must not exceed [MAX_ROUND_ERROR].
     */
    private fun roundsTo(x: java.math.BigDecimal, d: java.math.BigDecimal, approx: Boolean): Boolean {
        val diff = (x - d).abs()
        if (diff.signum() == 0) return true
        val power = when {
            x.scale() > 0 -> -x.scale()
            approx -> minOf(-x.stripTrailingZeros().scale(), MAX_ROUND_POWER).coerceAtLeast(0)
            else -> 0
        }
        val half = java.math.BigDecimal.ONE.scaleByPowerOfTen(power).divide(java.math.BigDecimal(2))
        if (diff > half) return false
        return !approx || (d.signum() != 0 && diff.divide(d.abs(), java.math.MathContext.DECIMAL64) <= MAX_ROUND_ERROR)
    }

    private const val MAX_ROUND_POWER = 6
    private val MAX_ROUND_ERROR = java.math.BigDecimal("0.05")
    private val HUNDRED = java.math.BigDecimal(100)

    private fun plainValue(s: String) = s.replace(",", "").toBigDecimalOrNull()

    /**
     * Results of arithmetic written out in the answer whose two operands both match the evidence ("6363−5464=899"): returns how the result is written (the same as how the number is written in the answer).
     * [grounded] decides whether a number matches the evidence (numbers from the question excluded).
     */
    private fun computed(body: String, grounded: (String) -> Boolean): Set<String> = body.lines().flatMap { EXPRESSION.findAll(it).toList() }.mapNotNull { m ->
        val g = m.groupValues
        val (aCur, aRaw, aUnit, op) = listOf(g[1], g[2], g[3], g[4])
        val (bCur, bRaw, bUnit, eq) = listOf(g[5], g[6], g[7], g[8])
        val (approxWord, cCur, cRaw, pct) = listOf(g[9], g[10], g[11], g[12])
        val cUnitText = g[13]
        if (!grounded(aRaw) || !grounded(bRaw)) return@mapNotNull null
        var a = plainValue(aRaw) ?: return@mapNotNull null
        var b = plainValue(bRaw) ?: return@mapNotNull null
        var c = plainValue(cRaw) ?: return@mapNotNull null
        val mc = java.math.MathContext.DECIMAL64
        // Addition and subtraction need the same dimension: operands with a unit are converted to the standard unit ("公里" and "千米" are the same thing, "公里" and "米" differ by a factor of 1000); an expression with mixed dimensions does not count
        if (op in setOf("+", "-", "−")) {
            val ua = operandUnit(aCur, aUnit)
            val ub = operandUnit(bCur, bUnit)
            val uc = unitOf(cCur, if (pct.isNotBlank()) "%" else cUnitText)
            val units = listOfNotNull(ua, ub, uc)
            if (units.map { it.dimension }.distinct().size > 1) return@mapNotNull null
            val base = ua ?: ub ?: uc
            if (base != null) {
                a = a * (ua ?: base).factor; b = b * (ub ?: base).factor
                c = c * (uc ?: ua ?: base).factor
            }
        }
        val r = when (op) {
            "+" -> a + b
            "-", "−" -> a - b
            "×", "*" -> a * b
            else -> if (b.signum() == 0) return@mapNotNull null else a.divide(b, mc)
        }
        val result = if (pct.isNotBlank() && (op == "÷" || op == "/")) r * HUNDRED else r
        val approx = eq == "≈" || approxWord.isNotEmpty()
        cRaw.replace(",", "").takeIf { roundsTo(c, result, approx) }
    }.toSet()

    /** A letter standing in for a number in a quote (the N in "今日 +N"). */
    private val PLACEHOLDER = Regex("(?<![A-Za-z])[A-Za-z](?![A-Za-z])")

    /**
     * Quote [q] describes how the answer itself is written: it contains letters standing in for numbers, and with the letters replaced by numbers it is exactly a piece written in the answer body (outside quotes) ("今日 +N" (today +N) against "今日 +2,271").
     */
    private fun template(q: String, plain: String): Boolean {
        if (!PLACEHOLDER.containsMatchIn(q)) return false
        val pattern = q.trim().split(Regex("\\s+")).joinToString("\\s*") { w ->
            PLACEHOLDER.split(w).joinToString("\\d+(?:[.,]\\d+)*") { Regex.escape(it) }
        }
        return Regex(pattern).containsMatchIn(plain)
    }

    private val EMPHASIS = Regex("\\*\\*|__|`")
    /** List marker at the start of a line (`1.` `2、` `3)` `①` `-` `*` `•`). */
    private val LIST_MARK = Regex("^[ \\t]*(?:\\(?\\d{1,3}[.、)）:：]|（\\d{1,3}）|[①-⑳]|[-*•·])[ \\t]*")
    /** The value in a "label: value" list item. */
    private val LABEL_VALUE = Regex("^[^:：]{1,12}[:：]\\s*(.+)$")
    /** Minimum number of characters in an item (single characters and punctuation appear on every screen and cannot be used to pad the count). */
    private const val MIN_ITEM = 2

    fun check(goal: String, answer: String, screens: List<String>, today: java.time.LocalDate? = null): Result {
        val a = canon(answer)
        val entries = screens.map { lines(listOf(it)) }
        val ls = entries.flatten()
        val g = canon(goal)
        val goalNums = numbers(g).map { it.value }.toSet()
        // Numbers from the question are compared by value (1000.0 and 1000 are the same number)
        val goalValues = numbers(g).mapNotNull { it.scaled }.toSet()
        val goalText = norm(g)
        val at = EVIDENCE.find(a)
        val basis = at?.let { a.substring(it.range.last + 1) }.orEmpty()
        val body = at?.let { a.substring(0, it.range.first) } ?: a

        fun numOnScreen(n: Num) = ls.any { l -> l.nums.any(n::matches) }
        /** [q] is in the lines [where]: the whole of it is in one line, or each piece split at punctuation and whitespace is in some line (numbers in it compared as whole numbers). */
        fun textIn(q: String, where: List<Line>): Boolean {
            val t = norm(q)
            if (t.isEmpty() || where.any { t in it.text }) return true
            val pieces = q.split(PIECE_BREAK).map(::norm).filter(String::isNotEmpty)
            // A sequence number at the start of a line ("5 千与千寻") and digits embedded in letters (AQ3A) are not numbers and are not compared
            return pieces.size > 1 && pieces.all { p -> where.any { p in it.text } } &&
                screenNumbers(ORDINAL.replace(q.trim(), " ")).all { n -> where.any { l -> l.nums.any(n::matches) } }
        }
        /** The quote is in one place of the material: the pieces separated by ... each match, and in the same place. */
        fun quoteFound(q: String): Boolean {
            val parts = q.split(CUT).filter { norm(it).isNotEmpty() }.ifEmpty { listOf(q) }
            return entries.any { e -> parts.all { textIn(it, e) } }
        }
        fun dateOnScreen(d: String): Boolean {
            val c = components(d)
            val variants = listOfNotNull(c, c.takeIf { it.size == 3 && it[0].length == 4 }?.drop(1))
            return variants.any { v -> ls.any { l -> l.digits.windowed(v.size).any { it == v } } }
        }

        // Values are taken line by line: a line of the answer is not joined with the next one, and the list number at the start of a line is removed per line
        fun values(line: String): List<Claim> {
            val dates = DATE.findAll(line).map { it.value }.filter { d -> components(d).any { it !in goalNums } }.toList()
            val (ids, plain) = idTokens(ORDINAL.replace(DATE.replace(line, " "), " "))
            return dates.map { Claim(Kind.Date, it.trim()) } + ids.filter { norm(it) !in goalText }.map { Claim(Kind.Token, it) } +
                valueNumbers(plain, goalValues).map { Claim(Kind.Number, it.value + it.magnitude) }
        }
        val plainBody = QUOTED.replace(body, " ")
        val bodyQuotes = quotes(body).filter { norm(it).length >= 2 && norm(it) !in goalText && !template(it, plainBody) }
        val basisQuotes = quotes(basis).filter { norm(it).length >= 2 }
        val bodyLines = body.lines().map { it.replace(EMPHASIS, "") }
        val lineClaims = bodyLines.map(::values)
        val claims = (bodyQuotes.map { Claim(Kind.Quote, it) } + lineClaims.flatten() + basisQuotes.map { Claim(Kind.Quote, it) }).distinct()

        // Places where the evidence says "明天" (tomorrow) or "周二" (Tuesday): the question and every line of the evidence
        val byClock = clockDates(body, basis, listOf(g) + ls.map { it.text }, today)
        fun matched(c: Claim) = when (c.kind) {
            Kind.Quote -> quoteFound(c.text)
            Kind.Number -> numbers(c.text).firstOrNull()?.let(::numOnScreen) ?: false
            Kind.Date -> dateOnScreen(c.text) || c.text in byClock
            Kind.Token -> ls.any { c.text.lowercase() in it.tokens }
        }
        // Numbers that match the evidence (numbers from the question do not count: a result computed from numbers given in the question must still be read on screen)
        fun grounded(n: Num) = (n.scaled == null || n.scaled !in goalValues) && numOnScreen(n)
        fun groundedRaw(raw: String) = numbers(raw).firstOrNull()?.let(::grounded) == true
        val known = a.lines().flatMap { numbers(ORDINAL.replace(DATE.replace(it, " "), " ")) }.filter(::grounded).mapNotNull { it.scaled?.toBigDecimalOrNull() }
        // Results of written-out arithmetic, and numbers explicitly marked as approximate ("约", ≈) that, rounded to the written precision, equal a matched number
        val derivedNums = computed(body, ::groundedRaw) + body.lines().flatMap { line ->
            NUMBER.findAll(line).mapNotNull { m ->
                val n = num(m)
                val x = n.scaled?.toBigDecimalOrNull() ?: return@mapNotNull null
                val approx = APPROX_BEFORE.containsMatchIn(line.substring(0, m.range.first)) || APPROX_AFTER.containsMatchIn(line.substring(m.range.last + 1))
                if (!approx) return@mapNotNull null
                (n.value + n.magnitude).takeIf { known.any { roundsTo(x, it, approx = true) } }
            }.toList()
        }
        val unmatched = claims.filterNot { matched(it) || (it.kind == Kind.Number && it.text in derivedNums) }

        // Text in the basis outside quotes only helps locate (matching one place is enough); not matching does not veto
        val basisNorm = norm(basis)
        val fragments = QUOTED.replace(basis, " ").split(FRAGMENT_BREAK).map(::norm).filter { it.length >= MIN_FRAGMENT }
        val located = (basisQuotes.isNotEmpty() && basisQuotes.all(::quoteFound)) || fragments.any { f -> ls.any { f in it.text } } ||
            ls.any { it.text.length >= MIN_LINE_IN_BASIS && it.text in basisNorm }

        val quoteMatched = claims.any { it.kind == Kind.Quote && it !in unmatched }
        val found = when {
            unmatched.isNotEmpty() -> false
            quoteMatched || located -> true
            // No quote, and the basis did not locate anything either: only numbers match, and numbers may be on screen by chance, so they alone do not count as a match
            else -> null
        }

        // Verifiable items: lines in the answer with a matched fact (identical lines count once), and list items without a value whose whole text is in some line;
        // take the larger of this and the number of distinct matched facts
        val okClaims = claims.filter { it !in unmatched }.toSet()
        val rows = mutableSetOf<String>()
        val bare = mutableSetOf<String>()
        bodyLines.forEachIndexed { i, raw ->
            val key = norm(raw)
            if (key.isEmpty()) return@forEachIndexed
            val inLine = lineClaims[i] + quotes(raw).map { Claim(Kind.Quote, it) }
            if (inLine.any { it in okClaims }) { rows += key; return@forEachIndexed }
            if (inLine.isNotEmpty() || !LIST_MARK.containsMatchIn(raw)) return@forEachIndexed
            val item = raw.replace(LIST_MARK, "").trim().let { t -> LABEL_VALUE.find(t)?.groupValues?.get(1) ?: t }
            if (norm(item).length >= MIN_ITEM && norm(item) !in goalText && textIn(item, ls)) bare += norm(item)
        }
        val okInBody = (bodyQuotes.map { Claim(Kind.Quote, it) } + lineClaims.flatten()).filter { it in okClaims }.toSet()
        val items = maxOf(rows.size, okInBody.size) + bare.size
        return Result(found, claims, unmatched, anchored = located || claims.size > unmatched.size, located = located, items = items)
    }
}
