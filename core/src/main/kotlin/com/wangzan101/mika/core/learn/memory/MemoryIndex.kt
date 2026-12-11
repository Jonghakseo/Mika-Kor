// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.memory

import java.util.Locale
import kotlin.math.ln
import kotlin.math.max

/**
 * Local lexical tokenization: Chinese characters are taken as adjacent pairs (a lone Chinese character that forms a word is kept as a single character); other scripts (Latin, Cyrillic, Arabic,
 * scripts with combining diacritics, etc.) and digits are split into words and lowercased. Chinese characters do not go through the word branch, so in mixed text they are not merged into a neighbouring word.
 * [withUnigrams] additionally gives each Chinese character as a single-character term (for queries, so that single-character keywords such as "辣" (spicy) can match).
 *
 * 한글도 한자처럼 이웃한 두 음절로 자른다. 띄어쓰기 단위(어절)로 자르면 조사가 붙은 「카카오톡에서」와 「카카오톡」이
 * 서로 다른 말이 되어 기억을 찾지 못한다. 두 음절로 자르면 「카카」「카오」「오톡」을 함께 가진다.
 * 「에서」「한테」「으로」처럼 두 음절이 넘는 조사는 떼고 자른다. 한 음절 조사(은·는·이·가)는 떼지 않는다.
 * 「지도」의 「도」나 「고양이」의 「이」를 조사로 잘못 떼면 같은 말이 서로 다르게 잘린다.
 * 「이랑」「이라고」는 앞 음절에 받침이 없으면 「이」를 남긴다(아이+랑). 로마자·숫자 바로 뒤에 붙은 조사(KTX에서)는 낱말로 세지 않는다.
 */
object Tokenize {
    // 汉字由上面的 han 分支处理;这里排除 Han,免得「用DiDi打车」这种混排被整段当成一个词。한글 음절도 따로 처리하므로 뺀다
    private val WORD = Regex("[\\p{L}\\p{M}\\p{N}&&[^\\p{IsHan}가-힣]]+")
    /** 어절 끝에서 떼는 조사(긴 것부터). 뗀 뒤에 한 음절 이상 남을 때만 뗀다. */
    private val KO_PARTICLES = listOf(
        "에서는", "에서도", "에서만", "으로는", "으로도", "에게는", "에게도", "한테는", "한테도", "까지는", "까지도", "부터는",
        "이라고", "이라는", "에서", "에게", "한테", "으로", "부터", "까지", "처럼", "보다", "이랑", "하고", "에는", "에도", "에만",
    )
    /** 「이」로 시작하는 조사: 앞 음절에 받침이 없으면 그 「이」는 낱말의 끝이라서(아이+랑, 오이+라고) 「이」를 남기고 뗀다. */
    private val KO_I_PARTICLES = setOf("이라고", "이라는", "이랑")
    /** 로마자·숫자 바로 뒤에 붙어 있으면 낱말이 아니라 조사인 것(KTX에서, iPhone으로, KTX는). */
    private val KO_ATTACHED_PARTICLES = KO_PARTICLES.toSet() + setOf("은", "는", "이", "가", "을", "를", "에", "의", "로", "도", "만", "와", "과", "랑")

    fun terms(text: String, withUnigrams: Boolean = false): List<String> {
        val out = mutableListOf<String>()
        val han = StringBuilder()
        val hangul = StringBuilder()
        // 지금 모으는 한글이 로마자·숫자 낱말 바로 뒤에 붙어 시작했다(사이에 공백이 없다)
        var attached = false
        var wordEnd = -1
        fun flushHan() {
            if (han.length == 1) out += han.toString()
            else {
                for (i in 0 until han.length - 1) out += han.substring(i, i + 2)
                if (withUnigrams) han.forEach { out += it.toString() }
            }
            han.clear()
        }
        fun flushHangul() {
            if (hangul.isEmpty()) return
            val run = hangul.toString()
            hangul.clear()
            // 「KTX에서」의 「에서」: 조사만 남은 것은 낱말로 세지 않는다. 이것까지 세면 조사만 같은 두 문장이 이어진다
            if (attached && run in KO_ATTACHED_PARTICLES) return
            val particle = KO_PARTICLES.firstOrNull { run.length > it.length && run.endsWith(it) }
            val stem = when {
                particle == null -> run
                particle in KO_I_PARTICLES && !hasFinal(run[run.length - particle.length - 1]) -> run.dropLast(particle.length - 1)
                else -> run.dropLast(particle.length)
            }
            if (stem.length == 1) out += stem else for (i in 0 until stem.length - 1) out += stem.substring(i, i + 2)
        }
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (isHan(c)) {
                flushHangul(); han.append(c); i++; continue
            }
            if (isHangul(c)) {
                flushHan()
                if (hangul.isEmpty()) attached = i == wordEnd
                hangul.append(c); i++; continue
            }
            flushHan()
            flushHangul()
            val m = WORD.matchAt(text, i)
            if (m != null) { out += m.value.lowercase(Locale.ROOT); i = m.range.last + 1; wordEnd = i } else i++
        }
        flushHan()
        flushHangul()
        return out
    }

    internal fun isHan(c: Char) = Character.UnicodeScript.of(c.code) == Character.UnicodeScript.HAN

    private fun isHangul(c: Char) = c in '\uAC00'..'\uD7A3'

    /** 한글 음절에 받침이 있다. */
    private fun hasFinal(c: Char) = (c.code - 0xAC00) % 28 != 0

    /** 한 글자짜리 말(한자 한 자, 한글 한 음절): 점수에는 들어가지만 관련 판정에는 세지 않는다. */
    internal fun isUnigram(term: String) = term.length == 1 && (isHan(term[0]) || isHangul(term[0]))
}

/**
 * Builds an inverted index over content + keywords and scores with BM25 (k1=1.2, b=0.75; keyword tf counts double).
 * With few memories, IDF is smoothed as if there were at least [MIN_CORPUS] items; otherwise with one or two memories nothing passes the threshold.
 * [search] returns only "relevant" items: a keyword matched, or at least two distinct query terms (character pairs/words) hit,
 * or the only term hit appears in this item alone and is one of its keywords.
 * Single characters only contribute to the score; they do not count towards these three conditions.
 * [lookup] is the user looking things up: any item whose content or keywords contain the query words counts, and it is listed even when the same word is in several items.
 */
class MemoryIndex(private val items: List<MemoryItem>) {
    private val docs: List<Map<String, Int>> = items.map { item ->
        val counts = HashMap<String, Int>()
        Tokenize.terms(item.content).forEach { counts.merge(it, 1, Int::plus) }
        // A single-character keyword ("辣") is itself split into a single character; multi-character keywords are not also split into single characters, so that single-character noise does not drown out pair hits
        item.keywords.flatMap { Tokenize.terms(it) }.forEach { counts.merge(it, KEYWORD_TF, Int::plus) }
        counts
    }
    private val lengths = docs.map { d -> d.values.sum() }
    private val keywordTerms: List<Set<String>> = items.map { it.keywords.flatMap { k -> Tokenize.terms(k.lowercase(Locale.ROOT)) }.toSet() }

    /** Sorted by score, highest first. */
    fun search(query: String, limit: Int, includePending: Boolean = false): List<Pair<MemoryItem, Double>> =
        rank(query, limit, includePending, literal = false)

    /**
     * The user looking things up (the settings page's search box, finding the item to edit or delete from what the user said): on top of [search],
     * items whose content or keywords contain the query words are also returned; it does not matter that the same word is in several items, or that this item does not list it as a keyword.
     * The query is split on whitespace, and every word must match somewhere in the content or in one of the keywords.
     * Sorted by score, highest first; items that only contain the text but whose terms do not match (such as English inflections) score 0 and come last.
     */
    fun lookup(query: String, limit: Int, includePending: Boolean = false): List<Pair<MemoryItem, Double>> =
        rank(query, limit, includePending, literal = true)

    private fun rank(query: String, limit: Int, includePending: Boolean, literal: Boolean): List<Pair<MemoryItem, Double>> {
        val eligible = items.indices.filter { includePending || items[it].status == MemoryStatus.active }
        if (eligible.isEmpty() || limit <= 0) return emptyList()
        val q = query.lowercase(Locale.ROOT)
        val words = if (literal) q.split(SPACE).filter { it.isNotEmpty() }.distinct() else emptyList()
        val terms = Tokenize.terms(q, withUnigrams = true).distinct().filter { it !in STOP_TERMS }
        if (words.isEmpty() && terms.isEmpty()) return emptyList()
        val termSet = terms.toSet()
        val corpus = max(eligible.size, MIN_CORPUS).toDouble()
        val avgLen = eligible.sumOf { lengths[it] }.toDouble() / eligible.size
        val df = terms.associateWith { t -> eligible.count { t in docs[it] } }
        val idf = df.mapValues { (_, n) -> ln(1 + (corpus - n + 0.5) / (n + 0.5)) }

        return eligible.mapNotNull { i ->
            val item = items[i]
            val doc = docs[i]
            val matched = terms.filter { it in doc }
            val multi = matched.filterNot(Tokenize::isUnigram)
            val keywordHit = item.keywords.any { kw ->
                val k = kw.lowercase(Locale.ROOT)
                val kt = Tokenize.terms(k)
                q.contains(k) || (kt.isNotEmpty() && kt.all { it in termSet })
            }
            // Only one term hit: that term must appear in this item alone and be one of its keywords (a hit on a common word like "以后" (later) does not count)
            val relevant = keywordHit || multi.size >= 2 ||
                (multi.size == 1 && df.getValue(multi.single()) == 1 && multi.single() in keywordTerms[i])
            // When the user is looking things up, items whose content or keywords contain the searched words are also listed, however rare the word is and whether or not it is a keyword
            val contains = words.isNotEmpty() && words.all { w ->
                item.content.contains(w, ignoreCase = true) || item.keywords.any { it.contains(w, ignoreCase = true) }
            }
            if (!contains && !(matched.isNotEmpty() && relevant)) return@mapNotNull null
            val norm = K1 * (1 - B + B * lengths[i] / avgLen.coerceAtLeast(1.0))
            val score = matched.sumOf { t ->
                val tf = doc.getValue(t)
                idf.getValue(t) * tf * (K1 + 1) / (tf + norm)
            }
            item to score
        }.sortedByDescending { it.second }.take(limit)
    }

    private companion object {
        const val K1 = 1.2
        const val B = 0.75
        const val KEYWORD_TF = 2
        const val MIN_CORPUS = 50
        // The query is split on whitespace: the full-width space of Chinese input methods and a pasted NBSP also count as separators
        val SPACE = Regex("[\\s\\u3000\\u00A0]+")
        // Applies only to query terms: two-character spoken function-word combinations that appear in nearly every sentence; they alone cannot make an item relevant
        val STOP_TERMS = setOf(
            "帮我", "给我", "一下", "我的", "不要", "这个", "那个", "可以", "一个", "用户",
            "今天", "这次", "现在", "什么", "怎么", "我们", "一些", "看看",
            // 한국어: 어느 문장에나 나오는 어미·지시어의 두 음절. 이것만 겹쳐서는 관련 있다고 보지 않는다
            "해줘", "해주", "주세", "세요", "니다", "습니", "합니", "입니", "어요", "아요", "예요", "에요", "이야", "거야",
            "는데", "지만", "하는", "했어", "할게", "하게", "해요", "하면", "으면", "려고", "다고", "라고", "그리", "리고", "런데", "래서",
            "이거", "그거", "저거", "오늘", "지금", "이번", "우리", "사용", "용자", "어떻", "떻게", "무엇", "알려", "려줘", "보여", "여줘",
        )
    }
}
