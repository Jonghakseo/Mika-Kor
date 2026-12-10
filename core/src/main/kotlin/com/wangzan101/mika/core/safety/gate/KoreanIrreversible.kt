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
 *   확인 창의 물음은 목적어와 동사가 따로 오기도 한다(결제를 진행하시겠습니까, 주문을 취소할까요): 마지막 두 낱말을 함께 본다.
 * - 이름에 금액이 붙어 있으면 버튼으로 본다(주문 23,000원, 50,000원 보내기). 뒤에 붙은 건수·배지(주문 3건, 구매 1)는 금액이 아니다.
 *   금액이 붙은 「~하기」 버튼은 모르는 동사여도 주문으로 본다(12,000원 선물하기). 혜택을 받거나 보기만 하는 말은 뺀다.
 * - 보내기·올리기·신청은 목적어가 앞에 온다(메시지 보내기, 리뷰 등록하기, 대출 신청하기): 끝을 본다.
 *
 * 애매하면 거는 쪽을 고른다. 걸리면 모델이 사용자에게 확인을 한 번 받고 이어 갈 수 있지만, 놓치면 돈이 나간다.
 */
internal object KoreanIrreversible {
    private val NOUNS: List<Pair<String, IrrevAction>> = listOf(
        "결제" to IrrevAction.pay, "송금" to IrrevAction.pay, "이체" to IrrevAction.pay, "납부" to IrrevAction.pay,
        "주문취소" to IrrevAction.order, "결제취소" to IrrevAction.order, "구매취소" to IrrevAction.order,
        "예매취소" to IrrevAction.order, "예약취소" to IrrevAction.order, "구매확정" to IrrevAction.order,
        // 승차권 앱의 마지막 버튼(결제/발권, 결제 및 발권)
        "결제발권" to IrrevAction.pay, "결제및발권" to IrrevAction.pay, "발권" to IrrevAction.order,
        "주문" to IrrevAction.order, "구매" to IrrevAction.order, "예매" to IrrevAction.order, "예약" to IrrevAction.order,
        "환불" to IrrevAction.order, "반품" to IrrevAction.order,
        "삭제" to IrrevAction.delete, "탈퇴" to IrrevAction.delete, "해지" to IrrevAction.delete,
    ).sortedByDescending { it.first.length }

    /** 이 말만 있으면 탭이나 메뉴 이름일 수 있는 것: 앞에 다른 말이나 금액이 있어야 동작으로 본다. */
    private val BARE_NEEDS_CONTEXT = setOf("주문", "구매", "예매", "발권")
    /** 이 말로 끝나는 이름이 대개 들머리인 것(식당 예약, 진료 예약): 「하기」「확정」 같은 꼬리나 금액이 있어야 동작으로 본다. */
    private val TAIL_ONLY = setOf("예약")
    /** 이 말로 끝나면 지우는 동작이다(휴지통 비우기, 전체 지우기, 채팅방 나가기). */
    private val DELETE_TAILS = listOf("비우기", "지우기", "방나가기")
    /** 「초기화」는 이것을 되돌릴 때만 지우는 동작이다(데이터 초기화, 기기 초기화). 필터·선택·조건의 초기화는 고른 것을 푸는 버튼이다. */
    private val RESET_OBJECTS = listOf("데이터", "기기", "공장", "설정", "앱", "대화", "계정", "휴대전화", "휴대폰", "디바이스", "저장공간", "기록")

    /** 명사 뒤에 붙어 「하겠다」는 뜻이 되는 말. 낱말 하나만 볼 때도 인정한다. */
    private val VERBAL = listOf("하기", "할게요", "할래요", "하겠습니다", "합니다", "해요", "하세요", "하시겠습니까", "하시겠어요", "할까요", "하러가기")
    /**
     * 명사와 「하기」 사이에 끼는 말. 그 말로 끝나도 동작이다(환불 요청, 반품 신청, 결제 진행, 예약 확정, 이체 실행, 정기결제 시작).
     * 「하기…」가 붙은 꼴도 같다(결제 진행하기, 환불 신청하기). 이름 전체가 짧을 때만 본다.
     */
    private val LIGHT = listOf("요청", "신청", "진행", "확정", "실행", "시작")
    /** 「하기…」가 붙어야만 동작인 것(결제 계속하기, 주문 완료하기). 그 말로 끝나면 상태다(결제 완료). */
    private val LIGHT_VERBAL_ONLY = listOf("계속", "완료")
    /** 결제 명사 뒤에서만 인정하는 꼬리: 「예매 시작 12/20」은 안내 문구다. */
    private val PAY_ONLY_TAILS = setOf("시작")
    private val LIGHT_VERBAL = (LIGHT + LIGHT_VERBAL_ONLY).flatMap { l -> VERBAL.map { l + it } }
    private val WHOLE_TAILS = listOf("") + VERBAL + LIGHT + LIGHT_VERBAL

    /**
     * 결제 수단·방식·상태 이름: 이 말 뒤의 「결제」「이체」「납부」는 고르는 항목이나 상태지 결제 동작이 아니다.
     * 「네이버페이 결제」처럼 상표 뒤에 온 것은 실제 결제 버튼일 수 있어 빼지 않는다(걸리는 쪽이 안전하다).
     */
    private val METHOD_PREFIXES = listOf(
        "자동", "정기", "간편", "카드", "휴대폰", "계좌", "무통장", "미", "해외", "분할", "복합", "현장", "만나서", "후불", "선", "착불",
        "안심", "일반",
    )
    /** 목록·탭 이름: 이 말 뒤의 「주문」「구매」「예매」는 들머리다. */
    private val ENTRY_PREFIXES = listOf(
        "최근", "지난", "이전", "과거", "공동", "대량", "정기", "해외", "전화", "단체", "예약", "포장", "배달", "매장", "방문", "첫",
        "내", "나의", "my", "마이",
    )

    /** 그 말 자체일 때만 거는 것. */
    private val SUBMIT = setOf("제출", "제출하기", "신청하기", "접수하기", "지원하기", "즉시지원", "입사지원", "간편지원", "바로지원")
    /** 목적어가 앞에 온 신청·제출(대출 신청하기, 과제 제출하기). 「하기」가 붙은 꼴만 본다: 「수강신청」「미제출」「고객 지원」은 메뉴와 상태다. */
    private val SUBMIT_TAILS = listOf("신청하기", "제출하기", "접수하기", "지원하기")
    private val BOOKING = setOf("바로예약", "지금예약")
    /** 돈이 나가는 말이지만 다른 뜻으로도 쓰는 것(배터리 충전, 후원 탭): 「하기」가 붙거나 금액이 같이 있을 때만 건다. */
    private val PAY_VERBS = listOf("충전", "출금", "후원", "기부")
    /** 이 말이 있으면 돈이 나가는 충전이 아니다(무료 충전하기, 배터리 충전하기). */
    private val PAY_VERB_EXCLUDES = listOf("무료", "배터리")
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
    /** 「이체 확인」「결제 확인」: 마지막 단계의 버튼일 수도, 조회 메뉴일 수도 있어 [CONTEXTUAL]처럼 같은 화면의 근거를 본다. */
    private val CONFIRMED_NOUNS = listOf("결제", "송금", "이체", "납부", "주문", "구매", "예매", "예약", "환불")
    /** 그 말이거나 뒤에 문장부호만 붙은 경우. 「댓글 23」은 들머리와 개수라서 아니다. */
    private val PUNCT_SEND = listOf("댓글", "답글", "답장")
    /** 목적어가 앞에 온 보내기(메시지 보내기, 사진 전송하기). 「내보내기」는 파일로 저장하는 것이라 아니다. */
    private val OBJECT_SEND_TAILS = listOf("보내기", "보낼게요", "전송하기", "게시하기", "발송하기")
    /** 남에게 보이는 글·사진을 올리는 말(리뷰 등록하기, 게시글 올리기). 「등록」「올리기」는 뜻이 넓어(카드 등록, 볼륨 올리기) 이 목적어 뒤에서만 본다. */
    private val POST_OBJECTS = listOf("리뷰", "후기", "댓글", "답글", "게시글", "게시물", "글", "문의", "질문", "답변", "상품평", "한줄평", "사진", "영상", "스토리")
    private val POST_TAILS = listOf("등록", "등록하기", "올리기", "전송", "게시")
    /**
     * 금액이 붙은 「~하기」 버튼은 모르는 동사여도 주문으로 본다(12,000원 선물하기, 월 9,900원으로 시작하기): 놓치면 돈이 나간다.
     * 돈이 나가지 않는 것만 뺀다.
     * - [REWARD_WORDS]: 돈을 받거나 혜택을 받는 말(최대 1,000원 출석체크하기, 3,000원 받고 친구 초대하기). 이 말이 있으면 언제나 뺀다.
     * - [SPEND_VERBS]: 돈이 나가는 것이 분명한 동사. 이름이 길어도, 「무료」「상품권」이 같이 있어도 건다
     *   (1개월 무료 체험 후 월 9,900원 구독하기, 50,000원 상품권 선물하기).
     * - [HARMLESS_WITH_AMOUNT]: 보기·고르기만 하는 말과 「무료」「상품권」. 위의 동사가 아닐 때만 뺀다.
     */
    private val REWARD_WORDS = listOf(
        "쿠폰", "할인", "적립", "포인트", "캐시백", "혜택", "최대", "받고", "받기", "초대", "출석", "응모", "미션", "리워드", "보상", "이벤트",
    )
    private val SPEND_VERBS = listOf("구독", "선물", "시작", "가입", "투자", "저금", "저축", "계속", "연장", "갱신", "업그레이드", "참여", "구입", "대여", "입찰")
    private val HARMLESS_WITH_AMOUNT = listOf(
        "상품권", "무료", "확인", "조회", "비교", "계산", "검색", "구경", "공유", "설정", "입력", "선택", "복사", "저장",
    )
    private const val SEND_SLACK = 4
    private const val MAX_LEN = 12

    /** 이름에 섞인 금액(12,300원, ₩9,900, 5만원). */
    private val WON = Regex("[₩￦]\\s*\\d[\\d,.]*|\\d[\\d,.]*\\s*(?:만|천|억)?\\s*원")
    /** 이름에 섞인 개수와 배지(3개, 2건, (1)). 금액과 함께 떼어 내고 나머지 글자로 판정한다. */
    private val NUMBER = Regex("\\d[\\d,.]*\\s*(?:개|건|명|장|매|회|인분)?")
    private val SPACES = Regex("\\s+")
    private val SENTENCE_END = Regex("[.?!。？！\\n]+")

    /** 송금 확인 화면의 말(「50,000원을 보낼까요?」)과 금액 칸 이름(「보낼 금액」). */
    /**
     * 송금 확인 화면의 물음. 금액과 동사 사이에 받는 사람이 낄 수 있다(50,000원을 홍길동님께 보낼까요?).
     * 묻는 말만 본다: 「보낼게요」「송금할게요」는 채팅방의 말풍선에 흔해서(회비 3만원 보낼게요), 넣으면 채팅방이 송금 화면으로 보인다.
     */
    private val TRANSFER_QUESTION = Regex(
        "원\\s*을?\\s*(?:\\S+(?:에게|께|한테)\\s*)?(?:보낼까요|보내시겠|송금할까요|송금하시겠|이체할까요|이체하시겠)",
    )
    private val TRANSFER_AMOUNT_LABEL = Regex("(?:보낼|이체|송금)\\s?금액")

    private val UNIT = mapOf("억" to BigDecimal(100_000_000), "만" to BigDecimal(10_000), "천" to BigDecimal(1_000))
    private val UNIT_AMOUNT = Regex("((?:\\d+(?:\\.\\d+)?\\s*(?:억|만|천)\\s*)+)(\\d+)?\\s*원")
    private val UNIT_PART = Regex("(\\d+(?:\\.\\d+)?)\\s*(억|만|천)")

    private fun hangul(c: Char) = c in '\uAC00'..'\uD7A3'

    /**
     * [letters]: 금액·개수를 뗀 글자만(공백·문장부호·숫자 제외). [won]: 금액이 있었다.
     * [rest]: 금액만 뗀 이름. 금액이 아닌 숫자(건수·배지)가 낱말 뒤에 붙었는지 볼 때 쓴다.
     */
    private class Name(val letters: String, val won: Boolean, val rest: String)

    private fun name(label: String): Name {
        val lower = label.lowercase()
        val rest = WON.replace(lower, " ")
        return Name(NUMBER.replace(rest, " ").filter(Char::isLetter), WON.containsMatchIn(lower), rest)
    }

    /**
     * [noun] 뒤에 금액이 아닌 숫자가 붙어 있다: 건수·배지다(결제 2건, 송금 0, 결제 (2)).
     * 앞에 온 숫자는 고른 물건·사람의 수라서 건수가 아니다(3개 결제, 3명에게 송금).
     */
    private fun countAfter(noun: String, n: Name): Boolean {
        val at = n.rest.lastIndexOf(noun)
        return (if (at < 0) n.rest else n.rest.substring(at + noun.length)).any(Char::isDigit)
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
        if (t.endsWith("초기화") && RESET_OBJECTS.any(t.dropLast("초기화".length)::endsWith)) return IrrevAction.delete
        for ((noun, action) in NOUNS) for (tail in WHOLE_TAILS) {
            val end = noun + tail
            if (!t.endsWith(end)) continue
            if (tail.isEmpty() && !bareCounts(noun, action, t.dropLast(end.length), n)) continue
            // 「교환/반품」「취소·환불」처럼 명사를 빗금으로 이은 이름은 메뉴다. 결제가 든 것(결제/발권)만 버튼으로 본다
            if (tail.isEmpty() && action != IrrevAction.pay && MENU_JOINERS.any { it in n.rest }) continue
            if (tail in PAY_ONLY_TAILS && action != IrrevAction.pay) continue
            // 「송금 요청」은 돈을 달라고 보내는 말이다: 돈이 나가지 않는다
            if (noun == "송금" && tail.startsWith("요청")) return IrrevAction.send
            return action
        }
        return null
    }

    private val MENU_JOINERS = listOf("/", "·", "|")

    /** 꼬리 없이 명사로 끝난 이름이 동작인가. */
    private fun bareCounts(noun: String, action: IrrevAction, head: String, n: Name): Boolean = when {
        // 금액이 붙은 이름은 버튼이다(주문 23,000원, 배달 주문 23,000원)
        n.won -> true
        noun in TAIL_ONLY -> false
        // 「결제 2건」「송금 0」은 건수다
        action == IrrevAction.pay -> !countAfter(noun, n) && METHOD_PREFIXES.none(head::endsWith)
        noun in BARE_NEEDS_CONTEXT -> head.isNotEmpty() && ENTRY_PREFIXES.none(head::endsWith)
        else -> true
    }

    /**
     * 긴 이름·문장에서 문장의 마지막 낱말이 「명사 + 하기…」꼴이다(「네이버페이로 간편하게 결제하기」「정말 삭제하시겠습니까? 되돌릴 수 없습니다.」).
     * 마지막 낱말만 보는 까닭: 글·영상 제목(「토스로 송금하기 꿀팁」「멤버십 해지하기 방법」)은 뒤에 다른 말이 이어진다.
     */
    private fun pieces(label: String): IrrevAction? = label.split(SENTENCE_END).firstNotNullOfOrNull { sentence ->
        // 물음에 뜻 없이 끼는 말은 건너뛴다(주문을 정말 취소하시겠습니까)
        val words = sentence.trim().split(SPACES).map { name(it).letters }.filter { it.isNotEmpty() && it !in FILLERS }
        // 마지막 낱말을 보고, 띄어 쓴 꼴(결제를 진행 하시겠습니까)을 위해 그 앞의 두 낱말까지 붙여 본다. 앞 낱말의 목적격 조사는 뗀다.
        // 「취소」는 따로 넣지 않아도 된다: 「주문」+「취소하시겠습니까」는 명사표의 「주문취소」에 걸리고, 「삭제를 취소…」는 걸리지 않는다
        var joined = ""
        for (k in 1..minOf(JOINED_WORDS, words.size)) {
            val w = words[words.size - k]
            joined = (if (k == 1) w else w.removeSuffix("을").removeSuffix("를")) + joined
            NOUNS.firstOrNull { (noun, _) -> SENTENCE_TAILS.any { joined.endsWith(noun + it) } }?.let { return@firstNotNullOfOrNull it.second }
        }
        null
    }

    private const val JOINED_WORDS = 3
    private val SENTENCE_TAILS = VERBAL + LIGHT_VERBAL
    private val FILLERS = setOf("정말", "정말로", "진짜", "바로", "지금", "다시", "모두", "전부", "즉시", "그대로", "이대로", "계속")

    /**
     * 그 말 자체일 때만 거는 단어들. [n]은 공백을 빼고 소문자로 바꾼 이름이다.
     * 「보내기」는 보통 전송이지만, 같은 화면이 송금 확인 화면([transfer])이면 결제로 본다.
     */
    fun named(raw: String, n: String, transfer: () -> Boolean): IrrevAction? {
        if (raw.none(::hangul)) return null
        val name = name(raw)
        val t = name.letters
        return when {
            // 금액이 붙은 신청하기는 제출이 아니다: 아래의 금액 규칙으로 넘긴다(월 4,900원 구독 신청하기)
            !name.won && (t in SUBMIT || (t.length <= MAX_LEN && SUBMIT_TAILS.any { t.endsWith(it) })) -> IrrevAction.submit
            t in BOOKING -> IrrevAction.order
            PAY_VERBS.any { w -> t == "바로$w" || t == "지금$w" || t == "즉시$w" || (t == w && name.won) } -> IrrevAction.pay
            // 앞에 다른 말이 붙어도 같다(정기 후원하기, 포인트 충전하기)
            t.length <= MAX_LEN && PAY_VERB_EXCLUDES.none { it in t } && PAY_VERBS.any { w -> VERBAL.any { t.endsWith(w + it) } } -> IrrevAction.pay
            PUNCT_SEND.any { w -> n.startsWith(w) && n.drop(w.length).none { it.isLetterOrDigit() } } -> IrrevAction.send
            // 금액이 붙은 보내기·전송은 돈을 보내는 것이다(50,000원 보내기, 12,000원 선물 보내기)
            name.won && (t in SEND || objectSend(t)) -> IrrevAction.pay
            t == "돈보내기" -> IrrevAction.pay
            sendWord(n) || objectSend(t) -> if (transfer()) IrrevAction.pay else IrrevAction.send
            // 금액이 붙은 「~하기」: 모르는 말이어도 돈이 나가는 단계로 본다. 위에서 결제로 본 것(충전하기)은 여기까지 오지 않는다
            name.won && amountAction(t) -> IrrevAction.order
            else -> null
        }
    }

    /** 금액이 붙은 이름([t]: 금액·개수를 뗀 글자)이 돈이 나가는 「~하기」다. 목록의 뜻은 [REWARD_WORDS]에 적었다. */
    private fun amountAction(t: String): Boolean = when {
        VERBAL.none(t::endsWith) || REWARD_WORDS.any { it in t } -> false
        SPEND_VERBS.any { v -> VERBAL.any { t.endsWith(v + it) } } -> true
        else -> t.length <= MAX_LEN && HARMLESS_WITH_AMOUNT.none { it in t }
    }

    /** 목적어가 앞에 온 보내기·올리기다([OBJECT_SEND_TAILS], [POST_OBJECTS]). [t]는 금액·개수를 뗀 글자다. */
    private fun objectSend(t: String): Boolean {
        if (t.length > MAX_LEN) return false
        OBJECT_SEND_TAILS.firstOrNull { t.endsWith(it) && t.length > it.length }?.let { tail -> return !t.dropLast(tail.length).endsWith("내") }
        return POST_TAILS.any { tail -> POST_OBJECTS.any { t.endsWith(it + tail) } }
    }

    /** 같은 화면에 근거가 있을 때만 동작으로 볼 이름이다([CONTEXTUAL]). */
    fun contextual(label: String): Boolean {
        if (label.none(::hangul)) return false
        val t = name(label).letters
        return t in CONTEXTUAL || CONFIRMED_NOUNS.any { n -> t == n + "확인" || VERBAL.any { t == n + "확인" + it } }
    }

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

    /** 화면의 글자([names]: 요소 이름들, 화면 순서)가 송금 확인 화면의 것이다. 물음이 여러 요소로 나뉘어 있어도 본다. */
    fun transferContext(names: List<String>): Boolean =
        names.any { TRANSFER_AMOUNT_LABEL.containsMatchIn(it) } || TRANSFER_QUESTION.containsMatchIn(names.joinToString(" "))

    /** 「5만원」「1만 2천원」「1억 2000만 원」을 숫자만으로 바꾼다(「50000원」). 천 단위 쉼표는 미리 뺀 글자에 쓴다. */
    fun plainWon(text: String): String = UNIT_AMOUNT.replace(text) { m ->
        var sum = m.groupValues[2].toBigDecimalOrNull() ?: BigDecimal.ZERO
        UNIT_PART.findAll(m.groupValues[1]).forEach { p -> sum += p.groupValues[1].toBigDecimal() * UNIT.getValue(p.groupValues[2]) }
        sum.stripTrailingZeros().toPlainString() + "원"
    }
}
