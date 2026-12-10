// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.memory

import java.text.Normalizer

/**
 * What the user personally said in this task: their own words in the opening message, steer messages and answers to follow-up questions (attached screens, page descriptions of browser pages, quoted Mika answers and attachment lines do not count;
 * quoted things they said themselves do count), plus the note when handing back after a takeover.
 * A memory's `quote` must be a substring of one of these (compared after unifying full-width/half-width and trimming whitespace); text from screens, web pages or tool results does not count.
 */
class UserUtterances {
    private val texts = mutableListOf<String>()
    /** The only words that can be quoted across turns: in the previous turn the user explicitly confirmed a suggestion/question the assistant made in the turn before that. */
    private var previousConfirmation: String? = null

    @Synchronized fun add(text: String) {
        if (text.isNotBlank()) texts += text
    }

    /** The user's words in this turn; automatic extraction also uses only these, and does not treat the previous turn's confirmation as said again in this turn. */
    val all: List<String> @Synchronized get() = texts.toList()

    /**
     * Registers the only cross-turn exception. [confirmation] is the user's own words from the previous turn; [proposal] is the assistant's answer in the turn right before it.
     * Both the suggestion/question and the explicit agreement must be evident from the original text (wording for each UI language is in [MemoryConfirmations]); negations, corrections, plain statements and earlier turns are never registered.
     */
    @Synchronized fun addPreviousConfirmation(confirmation: String, proposal: String, proposalStatus: String) {
        previousConfirmation = null
        if (proposalStatus != "succeeded" && proposalStatus != "unverified") return
        if (!MemoryConfirmations.isProposal(proposal)) return
        val text = confirmation.trim()
        if (text.isEmpty() || MemoryConfirmations.negates(text) || !MemoryConfirmations.confirms(text)) return
        previousConfirmation = text
    }

    /** Cleared at the start of every task: what was said in the previous task does not count for this one, and cross-turn confirmations must be registered again from this task's preceding context. */
    @Synchronized fun clear() {
        texts.clear()
        previousConfirmation = null
    }

    /**
     * The specific values in [content] that can be found neither in [quote] nor in what the user said this time: values the model took from the screen while paraphrasing.
     * Specific values = content inside quotes, numbers (Chinese numerals and separated digits are first unified into one run of Arabic digits), English words/IDs of 3 or more letters,
     * and address fragments (a place-marker character together with the two characters before it, such as "张江路", "一品苑"; only two characters are taken, so a district name added by the model does not cause a false rejection).
     * The single-character markers ("道", "里", "园", "市", "号"...) are also the ending or beginning of many ordinary words: "知道" (know), "公园" (park), "城市" (city) are not addresses,
     * and bringing them up in a reworded paraphrase does not count as adding a specific value ([ordinaryWord]).
     * Before comparing, "用户(的)" (the user('s)) and "我(的)" (my) are removed from both sides, so that third-person paraphrasing itself does not cause a false rejection.
     *
     * Limits: unquoted Chinese personal names and place names without a marker character are not recognized ("发给王小明" (send to Wang Xiaoming)); for these we rely on the prompt and on the user looking over the result card.
     */
    @Synchronized fun unsupportedSpecifics(content: String, quote: String): List<String> =
        unsupportedSpecifics(content, quote, texts)

    /**
     * Used when editing a memory: like [unsupportedSpecifics], but values present in [known] (the item's original content and keywords) also count:
     * specific values carried over unchanged are not newly added. For "make that one more concise" the user will not repeat the address or numbers in it.
     */
    @Synchronized fun unsupportedEditSpecifics(content: String, quote: String, known: List<String>): List<String> =
        unsupportedSpecifics(content, quote, texts + known)

    /** memory_save only lets the previous turn's text take part in the specific-value check when the quote itself comes from the previous turn's confirmation; ordinary writes in this turn keep the original check. */
    @Synchronized fun unsupportedMemorySpecifics(content: String, quote: String): List<String> {
        val sources = if (matches(quote, texts)) texts else texts + listOfNotNull(previousConfirmation)
        return unsupportedSpecifics(content, quote, sources)
    }

    private fun unsupportedSpecifics(content: String, quote: String, sources: List<String>): List<String> {
        val c = comparable(content)
        val said = (sources + quote).map(::comparable)
        val specifics = QUOTED.findAll(c).map { it.groupValues[1] } + DIGITS.findAll(c).map { it.value } +
            LATIN.findAll(c).map { it.value } + PLACE.findAll(c).filterNot { ordinaryWord(c, it) }.map { it.value }
        return specifics.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            .filter { v -> said.none { it.contains(v, ignoreCase = true) } }.toList()
    }

    private fun comparable(s: String) = PERSON.replace(NumberText.collapse(s), "")

    /**
     * The segment [PLACE] hit is actually an ordinary word, not an address: a common word ending in a single marker character ("知道" (know), "公园" (park), "手机号" (phone number)),
     * or the marker character is actually the start of the following word ("城" in "城市" (city), "里" in "里面" (inside)).
     * Places whose names happen to end in these words ("朝阳公园" (Chaoyang Park)) are therefore not recognized; addresses usually also carry a road name and house number, and those are still checked.
     */
    private fun ordinaryWord(text: String, m: MatchResult): Boolean {
        val v = m.value
        if (v.length != 3) return false
        if (v.substring(1) in ORDINARY_ENDINGS || v in ORDINARY_ENDINGS) return true
        val next = text.getOrNull(m.range.last + 1) ?: return false
        return "${v[2]}$next" in ORDINARY_STARTS
    }

    /** A quote shorter than 2 characters does not count: one or two characters can be found in any sentence. Ordinary writes only accept this turn. */
    @Synchronized fun contains(quote: String): Boolean = matches(quote, texts)

    /** When editing or deleting memories, check the quote's context against the user's full words, for example a negation before the quote. */
    @Synchronized internal fun matchingCurrentMessages(quote: String): List<String> =
        matchingMessages(quote, texts).toList()

    /**
     * Which of this turn's messages the quote falls in, and which clauses of it the quote covers (split at punctuation): one group per message; empty when no message in this turn contains the quote.
     * In "别记我的地址,记住我喜欢喝茶" (don't remember my address, remember I like tea), quoting "别记我的地址" covers only the first half; the "记住" (remember) in the second half cannot be lent to it.
     */
    @Synchronized internal fun quotedClauses(quote: String): List<List<String>> {
        val q = norm(quote)
        if (q.length < MIN_QUOTE) return emptyList()
        return texts.map(::norm).mapNotNull { m ->
            val hits = generateSequence(m.indexOf(q)) { at -> m.indexOf(q, at + 1) }.takeWhile { it >= 0 }.toList()
            if (hits.isEmpty()) null
            else clauses(m).filter { c -> hits.any { at -> c.first < at + q.length && at <= c.last } }.map { m.substring(it.first, it.last + 1) }
        }
    }

    private fun clauses(m: String): List<IntRange> {
        val out = mutableListOf<IntRange>()
        var start = 0
        for (end in CLAUSE_END.findAll(m)) {
            if (end.range.first > start) out += start until end.range.first
            start = end.range.last + 1
        }
        if (start < m.length) out += start until m.length
        return out
    }

    /** memory_save also accepts the registered explicit confirmation from the previous turn; the assistant's suggestion itself is never quotable user words. */
    @Synchronized fun containsMemoryQuote(quote: String): Boolean =
        matches(quote, texts + listOfNotNull(previousConfirmation))

    private fun matches(quote: String, sources: List<String>): Boolean = matchingMessages(quote, sources).any()

    private fun matchingMessages(quote: String, sources: List<String>): Sequence<String> {
        val q = norm(quote)
        if (q.length < MIN_QUOTE) return emptySequence()
        return sources.asSequence().map(::norm).filter { it.contains(q) }
    }

    private fun norm(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC).trim()

    private companion object {
        const val MIN_QUOTE = 2
        // Clause punctuation (including the Japanese comma, the Arabic comma and question mark); an English period only counts when followed by whitespace or the end (the dots in 3.5 and example.com do not count)
        val CLAUSE_END = Regex("[,،、。;；!！?？؟\\n]|\\.(?=\\s|$)")
        val QUOTED = Regex("[「『“\"]([^「」『』“”\"\n]+)[」』”\"]")
        val DIGITS = Regex("\\d+")
        val LATIN = Regex("[A-Za-z][A-Za-z0-9._-]{2,}")
        val PLACE = Regex("\\p{IsHan}{2}(?:小区|大厦|广场|公寓|花园|单元|路|街|巷|弄|镇|村|号|楼|栋|室|区|县|市|省|园|苑|城|道|里|湾)")
        val PERSON = Regex("用户的|用户|我的|我")
        // Common words ending in a single marker character from [PLACE] that are not place names. Only words where the marker clearly belongs to the word itself are included: "大街", "家园", "大楼", "社区"
        // and the like, which are also real place-name suffixes ("长安大街", "幸福家园"), are left out; better to reject once too often. "一路", "马路", "山区" are also left out:
        // "科技一路", "二马路", "宝山区" are all real place names
        val ORDINARY_ENDINGS = setOf(
            "知道", "味道", "频道", "渠道", "通道", "地道", "报道", "难道", "道路", "思路", "套路", "出路", "销路",
            "这里", "那里", "哪里", "家里", "心里", "手里", "夜里", "屋里", "城里", "公里",
            "城市", "超市", "都市", "上市", "门市", "夜市", "公园", "校园", "乐园", "果园",
            "账号", "帐号", "型号", "编号", "信号", "符号", "称号", "问号", "外号", "口号", "手机号", "微信号", "公众号", "订单号",
            "地区", "市区", "郊区", "上楼", "下楼", "节省", "反省",
            "教室", "卧室", "浴室", "办公室", "会议室", "实验室", "休息室", "上街", "逛街", "乡村", "农村", "城镇", "乡镇",
        )
        // Common words starting with a marker character: [PLACE] took the two characters before plus it as a place name. Directional phrases that follow real place names, such as "路上", "路口", "街上", "村里",
        // are left out (the "人民路" in "人民路上的店" (the shop on Renmin Road) is real).
        // None starting with "省", "市", "区", "县", "镇" or "村" are included: an administrative division is often followed directly by an institution name, and "南京市民政局", "朝阳区分局",
        // "广东省事业单位", "李家村民委员会" split apart give exactly "市民", "区分", "省事", "村民", so real place names would be taken for ordinary words and missed
        val ORDINARY_STARTS = setOf(
            "城市", "道理", "道歉", "道具", "道德", "里面", "里边", "里头",
            "号码", "号称", "号召", "楼梯", "室内", "室外", "栋梁",
        )
    }
}
