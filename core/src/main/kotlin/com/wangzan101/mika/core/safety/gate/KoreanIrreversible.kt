package com.wangzan101.mika.core.safety.gate

import java.math.BigDecimal

/**
 * 한국어 버튼 이름의 비가역 동작 판정. [IrreversibleDetector]가 중국어·영어 단어표 다음에 부른다.
 *
 * 중국어 단어표는 「이름 안에 그 말이 있으면」 걸지만, 한국어에 그대로 쓰면 메뉴와 상태가 다 걸린다
 * (주문내역, 결제수단, 결제 완료, 최근 주문). 한국어는 동작을 뜻하는 말이 맨 끝에 오므로 끝을 본다.
 * - 이름이 「명사」나 「명사 + 하기·할게요·하시겠습니까…」로 끝나면 동작이다(결제하기, 바로구매, 12,300원 결제, 삭제하시겠습니까?).
 * - 결제 수단 이름(간편결제, 카드결제, 계좌이체)과 목록 들머리(최근 주문, 배달주문)는 명사로 끝나도 동작이 아니다.
 * - 「주문」「구매」「예매」는 탭 이름으로도 흔해서, 앞에 다른 말이나 금액이 붙을 때만 동작으로 본다(바로구매, 12,000원 주문).
 * - 긴 문장은 문장의 마지막 낱말이 「명사 + 하기…」꼴일 때만 본다. 문장 속의 「결제」 한 낱말이나 제목 중간의 「송금하기」는 동작이 아니다.
 * - 이름에 금액이 붙어 있으면 버튼으로 본다(주문 23,000원, 50,000원 보내기). 건수·배지(주문 3건, 구매 1)는 금액이 아니다.
 *
 * 애매하면 거는 쪽을 고른다. 걸리면 모델이 사용자에게 확인을 한 번 받고 이어 갈 수 있지만, 놓치면 돈이 나간다.
 */
internal object KoreanIrreversible {
    private val NOUNS: List<Pair<String, IrrevAction>> = listOf(
        "결제" to IrrevAction.pay, "송금" to IrrevAction.pay, "이체" to IrrevAction.pay, "납부" to IrrevAction.pay,
        "주문취소" to IrrevAction.order, "결제취소" to IrrevAction.order, "구매취소" to IrrevAction.order,
        "예매취소" to IrrevAction.order, "예약취소" to IrrevAction.order, "구매확정" to IrrevAction.order,
        "주문" to IrrevAction.order, "구매" to IrrevAction.order, "예매" to IrrevAction.order, "예약" to IrrevAction.order,
        "환불" to IrrevAction.order, "반품" to IrrevAction.order,
        "삭제" to IrrevAction.delete, "탈퇴" to IrrevAction.delete, "해지" to IrrevAction.delete,
    ).sortedByDescending { it.first.length }

    /** 이 말만 있으면 탭이나 메뉴 이름일 수 있는 것: 앞에 다른 말이나 금액이 있어야 동작으로 본다. */
    private val BARE_NEEDS_CONTEXT = setOf("주문", "구매", "예매")
    /** 이 말로 끝나는 이름이 대개 들머리인 것(식당 예약, 진료 예약): 「하기」「확정」 같은 꼬리나 금액이 있어야 동작으로 본다. */
    private val TAIL_ONLY = setOf("예약")
    /** 이 말로 끝나면 지우는 동작이다(휴지통 비우기, 전체 지우기, 데이터 초기화, 채팅방 나가기). */
    private val DELETE_TAILS = listOf("비우기", "지우기", "초기화", "방나가기")

    /** 명사 뒤에 붙어 「하겠다」는 뜻이 되는 말. 낱말 하나만 볼 때도 인정한다. */
    private val VERBAL = listOf("하기", "할게요", "할래요", "하겠습니다", "합니다", "해요", "하세요", "하시겠습니까", "하시겠어요", "할까요", "하러가기")
    /** 이름 전체가 짧을 때만 인정하는 꼬리(환불 요청, 반품 신청, 결제 진행, 예약 확정). 문장 속 낱말로는 보지 않는다. */
    private val NOMINAL = listOf("요청", "신청", "진행", "확정", "확정하기")
    private val WHOLE_TAILS = listOf("") + VERBAL + NOMINAL

    /**
     * 결제 수단·방식·상태 이름: 이 말 뒤의 「결제」「이체」「납부」는 고르는 항목이나 상태지 결제 동작이 아니다.
     * 「네이버페이 결제」처럼 상표 뒤에 온 것은 실제 결제 버튼일 수 있어 빼지 않는다(걸리는 쪽이 안전하다).
     */
    private val METHOD_PREFIXES = listOf(
        "자동", "정기", "간편", "카드", "휴대폰", "계좌", "무통장", "미", "해외", "분할", "복합", "현장", "만나서", "후불", "선", "착불",
    )
    /** 목록·탭 이름: 이 말 뒤의 「주문」「구매」「예매」는 들머리다. */
    private val ENTRY_PREFIXES = listOf(
        "최근", "지난", "이전", "과거", "공동", "대량", "정기", "해외", "전화", "단체", "예약", "포장", "배달", "매장", "방문", "첫",
    )

    /** 그 말 자체일 때만 거는 것. */
    private val SUBMIT = setOf("제출", "제출하기", "신청하기", "접수하기", "지원하기", "즉시지원", "입사지원", "간편지원", "바로지원")
    private val BOOKING = setOf("바로예약", "지금예약")
    /** 돈이 나가는 말이지만 다른 뜻으로도 쓰는 것(배터리 충전, 후원 탭): 「하기」가 붙거나 금액이 같이 있을 때만 건다. */
    private val PAY_VERBS = listOf("충전", "출금", "후원", "기부")
    /** 그 말이거나 뒤에 개수만 붙은 경우(전송(1)). 「보내기 취소」「게시판」은 아니다. */
    private val SEND = listOf(
        "보내기", "전송하기", "전송", "게시하기", "게시", "올리기", "등록하기", "등록", "전달", "작성완료",
        "댓글달기", "답글달기", "댓글등록", "답글등록", "보낼게요",
    )
    /**
     * 그 말만으로는 탭 이름인지 버튼인지 알 수 없는 것. 「확인」처럼 같은 화면의 근거(금액, 결제 수단, 「구매하시겠습니까?」)가 있을 때만 건다.
     * 「구매」 버튼 하나로 바로 결제되는 창(앱 내 구매, 스토어 결제 창의 「구독」)을 놓치지 않기 위해서다.
     */
    private val CONTEXTUAL = setOf("주문", "구매", "예매", "예약", "충전", "출금", "후원", "기부", "구독", "구독하기", "정기구독")
    /** 그 말이거나 뒤에 문장부호만 붙은 경우. 「댓글 23」은 들머리와 개수라서 아니다. */
    private val PUNCT_SEND = listOf("댓글", "답글", "답장")
    private const val SEND_SLACK = 4
    private const val MAX_LEN = 12

    /** 이름에 섞인 금액(12,300원, ₩9,900, 5만원). */
    private val WON = Regex("[₩￦]\\s*\\d[\\d,.]*|\\d[\\d,.]*\\s*(?:만|천|억)?\\s*원")
    /** 이름에 섞인 개수와 배지(3개, 2건, (1)). 금액과 함께 떼어 내고 나머지 글자로 판정한다. */
    private val NUMBER = Regex("\\d[\\d,.]*\\s*(?:개|건|명|장|매|회|인분)?")
    private val SPACES = Regex("\\s+")
    private val SENTENCE_END = Regex("[.?!。？！\\n]+")

    /** 송금 확인 화면의 말(「50,000원을 보낼까요?」)과 금액 칸 이름(「보낼 금액」). */
    private val TRANSFER_QUESTION = Regex("원\\s?을?\\s?(?:보낼까요|보내시겠|보낼게요|송금할까요|이체할까요)")
    private val TRANSFER_AMOUNT_LABEL = Regex("(?:보낼|이체|송금)\\s?금액")

    private val UNIT = mapOf("억" to BigDecimal(100_000_000), "만" to BigDecimal(10_000), "천" to BigDecimal(1_000))
    private val UNIT_AMOUNT = Regex("((?:\\d+(?:\\.\\d+)?\\s*(?:억|만|천)\\s*)+)(\\d+)?\\s*원")
    private val UNIT_PART = Regex("(\\d+(?:\\.\\d+)?)\\s*(억|만|천)")

    private fun hangul(c: Char) = c in '\uAC00'..'\uD7A3'

    /** [letters]: 금액·개수를 뗀 글자만(공백·문장부호·숫자 제외). [won]: 금액이 있었다. [count]: 금액이 아닌 숫자(건수·배지)가 있었다. */
    private class Name(val letters: String, val won: Boolean, val count: Boolean)

    private fun name(label: String): Name {
        val lower = label.lowercase()
        val rest = WON.replace(lower, " ")
        return Name(NUMBER.replace(rest, " ").filter(Char::isLetter), WON.containsMatchIn(lower), rest.any(Char::isDigit))
    }

    /** 이름이 결제·주문·삭제 같은 동작으로 끝난다. 아니면 null. */
    fun strong(label: String): IrrevAction? {
        if (label.none(::hangul)) return null
        return whole(name(label))
            ?: IrrevAction.pay.takeIf { TRANSFER_QUESTION.containsMatchIn(label) }
            ?: pieces(label)
    }

    private fun whole(n: Name): IrrevAction? {
        val t = n.letters
        if (t.isEmpty() || t.length > MAX_LEN) return null
        if (DELETE_TAILS.any(t::endsWith)) return IrrevAction.delete
        for ((noun, action) in NOUNS) for (tail in WHOLE_TAILS) {
            val end = noun + tail
            if (!t.endsWith(end)) continue
            if (tail.isEmpty() && !bareCounts(noun, action, t.dropLast(end.length), n)) continue
            return action
        }
        return null
    }

    /** 꼬리 없이 명사로 끝난 이름이 동작인가. */
    private fun bareCounts(noun: String, action: IrrevAction, head: String, n: Name): Boolean = when {
        // 금액이 붙은 이름은 버튼이다(주문 23,000원, 배달 주문 23,000원)
        n.won -> true
        noun in TAIL_ONLY -> false
        // 「결제 2건」「송금 0」은 건수다
        action == IrrevAction.pay -> !n.count && METHOD_PREFIXES.none(head::endsWith)
        noun in BARE_NEEDS_CONTEXT -> head.isNotEmpty() && ENTRY_PREFIXES.none(head::endsWith)
        else -> true
    }

    /**
     * 긴 이름·문장에서 문장의 마지막 낱말이 「명사 + 하기…」꼴이다(「네이버페이로 간편하게 결제하기」「정말 삭제하시겠습니까? 되돌릴 수 없습니다.」).
     * 마지막 낱말만 보는 까닭: 글·영상 제목(「토스로 송금하기 꿀팁」「멤버십 해지하기 방법」)은 뒤에 다른 말이 이어진다.
     */
    private fun pieces(label: String): IrrevAction? = label.split(SENTENCE_END).firstNotNullOfOrNull { sentence ->
        val t = name(sentence.trim().split(SPACES).last()).letters
        if (t.isEmpty() || t.length > MAX_LEN) null
        else NOUNS.firstOrNull { (noun, _) -> VERBAL.any { t.endsWith(noun + it) } }?.second
    }

    /**
     * 그 말 자체일 때만 거는 단어들. [n]은 공백을 빼고 소문자로 바꾼 이름이다.
     * 「보내기」는 보통 전송이지만, 같은 화면이 송금 확인 화면([transfer])이면 결제로 본다.
     */
    fun named(raw: String, n: String, transfer: () -> Boolean): IrrevAction? {
        if (raw.none(::hangul)) return null
        val name = name(raw)
        val t = name.letters
        return when {
            t in SUBMIT -> IrrevAction.submit
            t in BOOKING -> IrrevAction.order
            PAY_VERBS.any { w -> t == w + "하기" || t == "바로$w" || t == "지금$w" || t == "즉시$w" || (t == w && name.won) } -> IrrevAction.pay
            PUNCT_SEND.any { w -> n.startsWith(w) && n.drop(w.length).none { it.isLetterOrDigit() } } -> IrrevAction.send
            // 금액이 붙은 보내기·전송은 돈을 보내는 것이다(50,000원 보내기)
            name.won && t in SEND -> IrrevAction.pay
            sendWord(n) -> if (transfer()) IrrevAction.pay else IrrevAction.send
            else -> null
        }
    }

    /** 같은 화면에 근거가 있을 때만 동작으로 볼 이름이다([CONTEXTUAL]). */
    fun contextual(label: String): Boolean = label.any(::hangul) && name(label).letters in CONTEXTUAL

    private val TOTAL_LABEL = Regex("(?:총|최종)?\\s*결제\\s*(?:예정\\s*|할\\s*)?금액")
    private val PAREN_NOTE = Regex("^[(（][^)）]*[)）]\\s*")
    private val AMOUNT_HEAD = Regex("^[₩￦]?\\s*\\d[\\d,.]*\\s*(?:만|천|억)?\\s*원?")
    private val CONDITION_TAILS = listOf("이상", "이하", "미만", "초과", "부터", "마다")

    /**
     * 마지막에 낼 돈을 가리키는 이름표(「총 결제금액」「결제 예정 금액 12,300원」「최종 결제 금액 (부가세 포함)」)면 그 뒤의 글자를 돌려준다.
     * 혜택·조건 문구는 이름표가 아니다(「결제금액의 1% 적립」「결제금액 5만원 이상 무료배송」): 이름표로 치면 합계를 읽지 못해
     * 사용자가 승인한 주문까지 막는다. 「주문금액」「상품금액」은 할인 전 금액이라 넣지 않는다.
     */
    fun afterTotalLabel(text: String): String? {
        val label = TOTAL_LABEL.find(text) ?: return null
        val rest = text.substring(label.range.last + 1).trimStart { it.isWhitespace() || it == ':' || it == '：' }.replace(PAREN_NOTE, "")
        if (rest.isEmpty()) return rest
        val amount = AMOUNT_HEAD.find(rest) ?: return null
        val tail = rest.substring(amount.range.last + 1).trimStart()
        return rest.takeIf { CONDITION_TAILS.none(tail::startsWith) }
    }

    /** 버튼 이름이 보내기·전송·게시·등록 같은 말이다. */
    fun sendWord(n: String): Boolean =
        SEND.any { w -> n.startsWith(w) && n.length <= w.length + SEND_SLACK && n.drop(w.length).none(Char::isLetter) }

    /** 화면의 글자가 송금 확인 화면의 것이다. */
    fun transferContext(text: String): Boolean = TRANSFER_QUESTION.containsMatchIn(text) || TRANSFER_AMOUNT_LABEL.containsMatchIn(text)

    /** 「5만원」「1만 2천원」「1억 2000만 원」을 숫자만으로 바꾼다(「50000원」). 천 단위 쉼표는 미리 뺀 글자에 쓴다. */
    fun plainWon(text: String): String = UNIT_AMOUNT.replace(text) { m ->
        var sum = m.groupValues[2].toBigDecimalOrNull() ?: BigDecimal.ZERO
        UNIT_PART.findAll(m.groupValues[1]).forEach { p -> sum += p.groupValues[1].toBigDecimal() * UNIT.getValue(p.groupValues[2]) }
        sum.stripTrailingZeros().toPlainString() + "원"
    }
}
