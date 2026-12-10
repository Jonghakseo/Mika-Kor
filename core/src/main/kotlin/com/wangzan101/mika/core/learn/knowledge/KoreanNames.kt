package com.wangzan101.mika.core.learn.knowledge

/**
 * 다른 뜻으로도 흔히 쓰이는 한국 서비스 이름을 과제 문장에서 가려 거는 규칙.
 * 과제 문장에 지식을 붙이는 [KnowledgeStore.matchTask]와 시작할 때 주는 색인([GuideCatalog.find]의 sentence)이 함께 쓴다.
 * 이름을 그대로 주고 찾는 것([KnowledgeStore.packageFor], 모델의 knowledge_search)에는 쓰지 않는다.
 */
internal object KoreanNames {
    /**
     * 다른 뜻으로 더 흔한 이름(「다음 주」의 다음, 채소 당근) → 바로 뒤에 붙으면 서비스를 가리키는 것이 분명한 말.
     * 「다음 앱으로 넘어가 줘」는 다음 차례의 앱이라서 다음에는 「앱」을 넣지 않는다.
     */
    private val HOMONYM = mapOf(
        "다음" to listOf("에서"),
        "당근" to listOf("에서", " 앱", "앱", " 어플", "어플", "에 "),
    )

    /** 더 긴 낱말의 일부이기도 한 이름(「토스트」「프로토스」의 토스, 「피에타」의 에타): 앞뒤가 낱말의 경계일 때만 건다. */
    private val STEM = setOf("토스", "에타")

    /** 이름 바로 뒤에 붙어도 되는 조사와 말. */
    private val PARTICLES = listOf(
        "은", "는", "이", "가", "을", "를", "에", "의", "로", "도", "만", "랑", "와", "과", "하고", "한테", "부터", "까지", "앱", "어플",
    )

    /** 이 규칙으로 가려야 하는 이름이다. */
    fun special(term: String): Boolean = term in HOMONYM || term in STEM

    /** 문장에서 따로 떨어진 낱말이 [HOMONYM]의 이름 그대로다(뒤에 서비스를 가리키는 말이 붙지 않았다). */
    fun bareHomonym(word: String): Boolean = word in HOMONYM

    /**
     * [text](소문자)에 [term]이 서비스 이름으로 쓰인 곳이 있다. [special]인 이름에만 쓴다.
     * 앞 글자가 한글이면 다른 낱말이다(그다음, 프로토스). 뒤는 [HOMONYM]이면 정해 둔 말이, [STEM]이면 한글이 아니거나 조사가 와야 한다.
     */
    fun named(text: String, term: String): Boolean {
        val suffixes = HOMONYM[term]
        var i = text.indexOf(term)
        while (i >= 0) {
            val end = i + term.length
            val before = text.getOrNull(i - 1)
            val after = text.getOrNull(end)
            val leftOk = before == null || !hangul(before)
            val rightOk = if (suffixes != null) suffixes.any { text.startsWith(it, end) }
            else after == null || !hangul(after) || PARTICLES.any { text.startsWith(it, end) }
            if (leftOk && rightOk) return true
            i = text.indexOf(term, i + 1)
        }
        return false
    }

    fun hangul(c: Char): Boolean = c in '\uAC00'..'\uD7A3'
}
