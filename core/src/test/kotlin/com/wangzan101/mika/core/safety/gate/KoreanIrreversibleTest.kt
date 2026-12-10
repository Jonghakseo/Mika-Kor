// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.safety.gate

import com.wangzan101.mika.core.screen.uistate.ScreenSnapshot
import com.wangzan101.mika.core.screen.uistate.UiElement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun el(
    ref: String, name: String, bounds: List<Int>, clickable: Boolean = true,
    editable: Boolean = false, focused: Boolean = false, scrollable: Boolean = false, hint: Boolean = false,
) = UiElement(ref, if (editable) "edit" else "button", name, 0, 0, bounds, null, clickable, editable, scrollable, hint = hint, focused = focused)

private fun snap(vararg e: UiElement, app: String = "com.shop") = ScreenSnapshot("s1", app, e.toList(), 1080, 2400)
private fun args(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject
private fun tap(ref: String) = args("""{"ref":"$ref","snapshotId":"s1"}""")

/** 한국어 앱의 버튼 이름과 화면으로 본 비가역 판정. 걸려야 하는 것과 걸리면 안 되는 것을 짝지어 둔다. */
class KoreanIrreversibleTest {
    private val d = IrreversibleDetector

    @Test fun buttonNamesThatAct() {
        val expected = listOf(
            // 결제: 사용자가 직접 한다
            "결제하기" to IrrevAction.pay, "12,300원 결제하기" to IrrevAction.pay, "결제" to IrrevAction.pay, "바로 결제" to IrrevAction.pay,
            "카드로 결제하기" to IrrevAction.pay, "네이버페이 결제" to IrrevAction.pay, "결제할게요" to IrrevAction.pay, "송금" to IrrevAction.pay, "송금하기" to IrrevAction.pay,
            "이체하기" to IrrevAction.pay, "즉시이체" to IrrevAction.pay, "요금 납부" to IrrevAction.pay, "충전하기" to IrrevAction.pay,
            "10,000원 충전" to IrrevAction.pay, "후원하기" to IrrevAction.pay,
            // 주문: 금액을 확인받고 한다
            "주문하기" to IrrevAction.order, "배달 주문하기" to IrrevAction.order, "바로구매" to IrrevAction.order, "구매하기" to IrrevAction.order,
            "25,000원 주문" to IrrevAction.order, "재주문" to IrrevAction.order, "예매하기" to IrrevAction.order, "주문 취소" to IrrevAction.order,
            "결제 취소" to IrrevAction.order, "구매확정" to IrrevAction.order, "환불 요청" to IrrevAction.order, "반품 신청" to IrrevAction.order,
            "예약하기" to IrrevAction.order,
            // 삭제
            "삭제" to IrrevAction.delete, "삭제(3)" to IrrevAction.delete, "선택 삭제" to IrrevAction.delete, "대화 내용 삭제" to IrrevAction.delete,
            "회원 탈퇴" to IrrevAction.delete, "구독 해지하기" to IrrevAction.delete,
            // 보내기·올리기
            "보내기" to IrrevAction.send, "전송" to IrrevAction.send, "전송(1)" to IrrevAction.send, "게시" to IrrevAction.send,
            "등록" to IrrevAction.send, "댓글" to IrrevAction.send, "전달" to IrrevAction.send,
            // 제출
            "제출" to IrrevAction.submit, "신청하기" to IrrevAction.submit, "지원하기" to IrrevAction.submit, "즉시 지원" to IrrevAction.submit,
        )
        for ((name, action) in expected) assertEquals(name, action, d.matchName(name))
    }

    @Test fun menusStatusesAndDescriptionsDoNotAct() {
        val notActions = listOf(
            // 목록·조회·설정으로 가는 이름
            "주문내역", "주문/배송 조회", "주문목록", "최근 주문", "결제수단", "결제수단 관리", "결제 내역", "결제 정보", "구매후기", "구매 내역",
            "이체내역", "이체한도 조회", "송금 내역", "환불 계좌", "환불 정책", "삭제된 메시지입니다", "예약 내역", "예매 내역",
            // 상태
            "결제 완료", "결제 대기", "주문 접수", "배송 준비중", "송금 완료", "삭제됨", "전송 완료", "등록 완료",
            // 결제 수단·방식 이름과 탭 이름
            "간편결제", "카드결제", "신용카드 결제", "휴대폰 결제", "자동결제", "정기결제", "계좌이체", "자동이체", "무통장입금", "만나서 결제",
            "현장결제", "미결제", "배달주문", "포장주문", "전화주문", "공동구매", "주문", "구매", "예매", "예약", "충전", "후원",
            // 개수가 붙은 들머리, 다른 말
            "댓글 23", "답글 3개", "보내기 취소", "게시판", "등록일", "신청 내역", "지원 현황", "장바구니", "장바구니 담기", "선물하기", "설정", "더보기",
            // 문장: 결제라는 낱말이 있어도 하겠다는 말이 아니다
            "결제 수단을 선택해 주세요", "주문 내용을 확인하였으며 결제에 동의합니다", "카드 결제 시 5% 할인", "삭제한 메시지는 복구할 수 없습니다",
        )
        for (name in notActions) assertNull(name, d.matchName(name))
    }

    @Test fun longLabelsCountOnlyWhenAWordSaysDoIt() {
        assertEquals(IrrevAction.pay, d.matchName("네이버페이로 간편하게 결제하기"))
        assertEquals(IrrevAction.delete, d.matchName("선택한 대화 3개를 삭제하시겠습니까?"))
        assertEquals(IrrevAction.order, d.matchName("장바구니에 담지 않고 바로 구매하기"))
        assertNull(d.matchName("결제 금액은 주문 완료 후 문자로 안내해 드립니다"))
    }

    @Test fun orderSheetAndProductPage() {
        // 주문서: 마지막 버튼은 결제
        val sheet = snap(
            el("@e1", "총 결제금액", listOf(40, 700, 400, 760), clickable = false), el("@e2", "12,300원", listOf(700, 700, 960, 760), clickable = false),
            el("@e3", "결제수단", listOf(40, 400, 400, 460), clickable = false), el("@e4", "12,300원 결제하기", listOf(40, 900, 960, 980)),
        )
        assertEquals(IrrevAction.pay, d.classify("phone_tap", tap("@e4"), sheet)?.action)
        assertNotNull(d.paymentPage(sheet))
        assertTrue(d.hasPayableAmount(sheet))
        // 결제수단 줄을 누르는 것은 결제가 아니다
        assertNull(d.classify("phone_tap", tap("@e3"), sheet))
        // 상품 화면: 구매하기는 주문, 가격이 있어도 결제 화면은 아니다
        val product = snap(
            el("@e1", "무선 이어폰", listOf(40, 200, 960, 260), clickable = false), el("@e2", "39,900원", listOf(40, 280, 400, 340), clickable = false),
            el("@e3", "네이버페이 결제 시 1% 적립", listOf(40, 360, 960, 420), clickable = false),
            el("@e4", "장바구니 담기", listOf(40, 900, 480, 980)), el("@e5", "구매하기", listOf(520, 900, 960, 980)),
        )
        assertEquals(IrrevAction.order, d.classify("phone_tap", tap("@e5"), product)?.action)
        assertNull(d.classify("phone_tap", tap("@e4"), product))
        assertNull(d.paymentPage(product))
        assertFalse(d.hasPayableAmount(product))
    }

    @Test fun genericConfirmFollowsTheScreen() {
        // 삭제 확인 창의 「확인」은 삭제
        val delete = snap(el("@e1", "이 대화를 삭제하시겠습니까?", listOf(100, 400, 900, 480), clickable = false),
            el("@e2", "취소", listOf(100, 520, 480, 600)), el("@e3", "확인", listOf(520, 520, 900, 600)))
        assertEquals(IrrevAction.delete, d.classify("phone_tap", tap("@e3"), delete)?.action)
        assertNull(d.classify("phone_tap", tap("@e2"), delete))
        // 금액과 결제수단이 있는 창의 「확인」은 결제
        val pay = snap(el("@e1", "결제수단", listOf(100, 520, 500, 580), clickable = false), el("@e2", "9,900원", listOf(600, 520, 900, 580), clickable = false),
            el("@e3", "확인", listOf(100, 800, 900, 880)))
        assertEquals(IrrevAction.pay, d.classify("phone_tap", tap("@e3"), pay)?.action)
        // 금액만 있는 창의 「확인」은 주문으로 보고 금액을 확인받는다
        val amount = snap(el("@e1", "9,900원", listOf(100, 520, 900, 580), clickable = false), el("@e2", "확인", listOf(100, 800, 900, 880)))
        assertEquals(IrrevAction.order, d.classify("phone_tap", tap("@e2"), amount)?.action)
        // 아무 근거가 없는 「확인」은 그냥 확인이다
        val plain = snap(el("@e1", "저장했습니다", listOf(100, 400, 900, 480), clickable = false), el("@e2", "확인", listOf(100, 520, 900, 600)))
        assertNull(d.classify("phone_tap", tap("@e2"), plain))
        // 목록(스크롤 영역) 안의 가격은 밖에 있는 「확인」과 관계없다
        val list = snap(el("@e0", "", listOf(0, 100, 999, 700), clickable = false, scrollable = true),
            el("@e1", "12,300원", listOf(40, 200, 400, 260), clickable = false), el("@e2", "확인", listOf(100, 800, 900, 880)))
        assertNull(d.classify("phone_tap", tap("@e2"), list))
    }

    @Test fun bareBuyAndSubscribeFollowTheScreen() {
        // 앱 내 구매 창: 「구매」 한 번으로 결제된다
        val dialog = snap(el("@e1", "이 아이템을 1,200원에 구매하시겠습니까?", listOf(100, 400, 900, 480), clickable = false),
            el("@e2", "취소", listOf(100, 520, 480, 600)), el("@e3", "구매", listOf(520, 520, 900, 600)), app = "com.game")
        assertEquals(IrrevAction.order, d.classify("phone_tap", tap("@e3"), dialog)?.action)
        // 스토어 결제 창: 금액과 결제 수단이 있는 창의 「구독」은 결제
        val billing = snap(el("@e1", "프리미엄 이용권", listOf(100, 500, 900, 560), clickable = false), el("@e2", "₩9,900/월", listOf(100, 580, 500, 640), clickable = false),
            el("@e3", "카카오페이", listOf(100, 660, 900, 720)), el("@e4", "구독", listOf(100, 800, 900, 880)), app = "com.android.vending")
        assertEquals(IrrevAction.pay, d.classify("phone_tap", tap("@e4"), billing)?.action)
        // 근거가 없는 화면의 「구매」 탭, 채널의 「구독」 버튼은 그냥 누른다
        val tabs = snap(el("@e1", "판매", listOf(0, 100, 500, 180)), el("@e2", "구매", listOf(500, 100, 999, 180)), el("@e3", "거래 내역이 없습니다", listOf(100, 400, 900, 480), clickable = false))
        assertNull(d.classify("phone_tap", tap("@e2"), tabs))
        val channel = snap(el("@e1", "요리 채널", listOf(40, 300, 600, 360), clickable = false), el("@e2", "구독", listOf(700, 300, 960, 360)), app = "com.video")
        assertNull(d.classify("phone_tap", tap("@e2"), channel))
    }

    @Test fun sendButtonOnTransferSheetIsPayment() {
        val transfer = snap(el("@e1", "홍길동님에게 50,000원을 보낼까요?", listOf(100, 400, 900, 480), clickable = false),
            el("@e2", "보내기", listOf(100, 800, 900, 880)), app = "com.bank")
        assertEquals(IrrevAction.pay, d.classify("phone_tap", tap("@e2"), transfer)?.action)
        // 채팅방의 전송 버튼은 대화에 돈 얘기가 있어도 전송이다
        val chat = snap(el("@e1", "어제 5만원 송금했어", listOf(100, 400, 700, 460), clickable = false),
            el("@e2", "", listOf(40, 900, 800, 980), editable = true), el("@e3", "전송", listOf(820, 900, 960, 980)), app = "com.chat")
        assertEquals(IrrevAction.send, d.classify("phone_tap", tap("@e3"), chat)?.action)
    }

    @Test fun enterInSearchFieldIsNotSending() {
        val search = snap(el("@e1", "검색어를 입력하세요", listOf(40, 100, 900, 180), editable = true, focused = true, hint = true))
        assertNull(d.classify("phone_press_key", args("""{"key":"KEYCODE_ENTER"}"""), search))
        // 검색칸이 아닌 입력칸에서 엔터는 전송이다
        val plain = snap(el("@e1", "메시지 입력", listOf(40, 900, 900, 980), editable = true, focused = true, hint = true))
        assertEquals(IrrevAction.send, d.classify("phone_press_key", args("""{"key":"KEYCODE_ENTER"}"""), plain)?.action)
        // 같은 줄에 전송 버튼이 있으면 검색이라는 안내 글이 있어도 메시지 칸이다
        val message = snap(el("@e1", "검색 또는 메시지 입력", listOf(40, 900, 800, 980), editable = true, focused = true, hint = true),
            el("@e2", "전송", listOf(820, 900, 960, 980)))
        assertEquals(IrrevAction.send, d.classify("phone_press_key", args("""{"key":"KEYCODE_ENTER"}"""), message)?.action)
        // 입력칸 옆의 지우기 버튼은 편집이다
        val clear = snap(el("@e1", "이어폰", listOf(40, 100, 800, 180), editable = true), el("@e2", "검색어 삭제", listOf(820, 100, 900, 180)))
        assertNull(d.classify("phone_tap", tap("@e2"), clear))
    }

    @Test fun wonAmountsWithUnits() {
        assertEquals("50000원", KoreanIrreversible.plainWon("5만원"))
        assertEquals("12000원", KoreanIrreversible.plainWon("1만 2천원"))
        assertEquals("35000원", KoreanIrreversible.plainWon("3만 5000원"))
        assertEquals("120000000원", KoreanIrreversible.plainWon("1억 2000만 원"))
        assertEquals("합계 12300원", KoreanIrreversible.plainWon("합계 12300원"))
    }

    // ── 독립 리뷰(1차)에서 나온 사례 ──

    @Test fun amountOnASendVerbIsPayment() {
        for (name in listOf("50,000원 보내기", "₩10,000 전송", "5만원 보내기")) assertEquals(name, IrrevAction.pay, d.matchName(name))
        // 금액이 없으면 전송이다
        assertEquals(IrrevAction.send, d.matchName("보내기"))
    }

    @Test fun bookingButtonsInAnyWording() {
        for (name in listOf("지금 예약하기", "객실 예약하기", "동의하고 예약하기", "예약 확정하기", "결제하고 예약하기", "예약 확정", "예약 신청")) {
            assertEquals(name, IrrevAction.order, d.matchName(name))
        }
        // 예약으로 끝나는 이름은 들머리다
        for (name in listOf("식당 예약", "진료 예약", "나의 예약", "예약 내역", "예약 변경 안내")) assertNull(name, d.matchName(name))
    }

    @Test fun countsAndBadgesAreNotMoney() {
        // 건수·배지가 붙은 탭과 상태 표시는 동작이 아니다
        for (name in listOf("주문 3건", "구매 1", "예매 2", "결제 0", "송금 2건", "충전 3회")) assertNull(name, d.matchName(name))
        // 금액이 붙으면 버튼이다. 탭 이름으로 쓰는 말이 앞에 있어도 그렇다
        for (name in listOf("배달 주문 23,000원", "포장주문 12,000원", "주문 23,000원")) assertEquals(name, IrrevAction.order, d.matchName(name))
        // 개수가 붙은 삭제는 삭제다
        assertEquals(IrrevAction.delete, d.matchName("삭제 3"))
    }

    @Test fun otherDeleteVerbs() {
        for (name in listOf("휴지통 비우기", "전체 지우기", "대화 내용 모두 지우기", "채팅방 나가기", "데이터 초기화", "장바구니 비우기")) {
            assertEquals(name, IrrevAction.delete, d.matchName(name))
        }
        for (name in listOf("나가기", "지우개", "비우기 전 확인하세요")) assertNull(name, d.matchName(name))
    }

    @Test fun bareTabWordsIgnoreFeedContent() {
        // 「구독」 버튼: 추천 목록(스크롤 영역)의 제목과 금액은 근거가 아니다
        val video = snap(el("@e0", "", listOf(0, 400, 999, 999), clickable = false, scrollable = true),
            el("@e1", "토스로 송금하기 꿀팁", listOf(40, 500, 960, 560), clickable = false), el("@e2", "12,000원으로 차린 밥상", listOf(40, 600, 960, 660), clickable = false),
            el("@e3", "구독", listOf(700, 300, 960, 360)), app = "com.video")
        assertNull(d.classify("phone_tap", tap("@e3"), video))
        // 「구매」 탭: 목록 줄에 삭제 버튼이 있어도 삭제가 아니다
        val tabs = snap(el("@e1", "판매", listOf(0, 100, 500, 180)), el("@e2", "구매", listOf(500, 100, 999, 180)),
            el("@e0", "", listOf(0, 200, 999, 999), clickable = false, scrollable = true), el("@e3", "삭제", listOf(800, 300, 960, 360)))
        assertNull(d.classify("phone_tap", tap("@e2"), tabs))
        // 근거가 없는 화면에서는 그 말만 있는 버튼을 그냥 누른다
        val neutral = snap(el("@e1", "안내", listOf(100, 300, 900, 360), clickable = false))
        for (name in listOf("주문", "구매", "예매", "예약", "충전", "후원", "구독")) assertNull(name, d.matchName(name, neutral))
    }

    @Test fun paySheetWithoutPayWordOnTheButton() {
        // 버튼이 「확인」뿐이어도 금액과 결제 수단이 있으면 결제 화면이다
        val sheet = snap(el("@e1", "결제수단", listOf(100, 520, 500, 580), clickable = false), el("@e2", "9,900원", listOf(600, 520, 900, 580), clickable = false),
            el("@e3", "확인", listOf(100, 800, 900, 880)))
        assertNotNull(d.paymentPage(sheet))
        assertTrue(d.hasPayableAmount(sheet))
        // 「어머니」의 머니는 결제 수단이 아니다
        val gift = snap(el("@e1", "어머니 선물", listOf(100, 600, 900, 660), clickable = false), el("@e2", "29,900원", listOf(100, 680, 900, 740), clickable = false),
            el("@e3", "확인", listOf(100, 800, 900, 880)))
        assertNull(d.paymentPage(gift))
        assertEquals(IrrevAction.order, d.classify("phone_tap", tap("@e3"), gift)?.action)
    }

    @Test fun titlesThatMentionAnActionAreNotButtons() {
        // 글·영상 제목: 하기 꼴이 중간에 있고 뒤에 다른 말이 이어진다
        for (name in listOf("토스로 송금하기 꿀팁", "유튜브 프리미엄 해지하기 방법 총정리", "쿠팡에서 싸게 구매하기 위한 세 가지 요령")) assertNull(name, d.matchName(name))
        // 두 문장으로 된 확인 창: 물음이 앞 문장에 있어도 본다
        val dialog = snap(el("@e1", "정말 삭제하시겠습니까? 이 작업은 되돌릴 수 없습니다.", listOf(100, 400, 900, 480), clickable = false),
            el("@e2", "확인", listOf(520, 520, 900, 600)))
        assertEquals(IrrevAction.delete, d.classify("phone_tap", tap("@e2"), dialog)?.action)
    }

    /** 확인 창의 물음: 목적어에 조사가 붙고 「진행·취소·확정…」이 따로 온다(2차 리뷰에서 나온 것). */
    @Test fun confirmQuestionsWithAnObjectParticle() {
        val expected = listOf(
            "결제를 진행하시겠습니까?" to IrrevAction.pay, "결제 진행하시겠습니까?" to IrrevAction.pay, "이체를 진행하시겠습니까?" to IrrevAction.pay,
            "50,000원 송금을 진행할까요?" to IrrevAction.pay, "결제를 계속하시겠습니까?" to IrrevAction.pay,
            "주문을 취소하시겠습니까?" to IrrevAction.order, "예약을 취소할까요?" to IrrevAction.order, "구매를 확정하시겠습니까?" to IrrevAction.order,
            "환불을 요청하시겠습니까?" to IrrevAction.order, "주문을 진행하시겠습니까?" to IrrevAction.order, "결제를 취소하시겠습니까?" to IrrevAction.order,
            "회원 탈퇴를 진행하시겠습니까?" to IrrevAction.delete, "삭제를 진행할까요?" to IrrevAction.delete, "정말 계정을 삭제하시겠습니까?" to IrrevAction.delete,
            "구독 해지를 진행하시겠습니까?" to IrrevAction.delete,
        )
        for ((name, action) in expected) assertEquals(name, action, d.matchName(name))
        // 다른 일을 묻는 말은 아니다
        val others = listOf(
            "결제 수단 변경을 진행하시겠습니까?", "결제 비밀번호 설정을 계속하시겠습니까?", "삭제를 취소하시겠습니까?", "로그아웃을 진행하시겠습니까?",
            "주문 내역을 확인하시겠습니까?", "업데이트를 진행하시겠습니까?",
        )
        for (name in others) assertNull(name, d.matchName(name))
        // 창의 「확인」은 같은 창의 물음을 따른다
        val pay = snap(el("@e1", "결제를 진행하시겠습니까?", listOf(100, 400, 900, 480), clickable = false), el("@e2", "확인", listOf(520, 520, 900, 600)))
        assertEquals(IrrevAction.pay, d.classify("phone_tap", tap("@e2"), pay)?.action)
        val leave = snap(el("@e1", "회원 탈퇴를 진행하시겠습니까?", listOf(100, 400, 900, 480), clickable = false), el("@e2", "확인", listOf(520, 520, 900, 600)))
        assertEquals(IrrevAction.delete, d.classify("phone_tap", tap("@e2"), leave)?.action)
    }

    /** 마지막 단계 버튼의 다른 말씨: 「명사 + 진행·요청·신청·확정·실행·시작(+하기)」. */
    @Test fun finalButtonsInOtherWordings() {
        for (name in listOf("결제 진행하기", "결제 요청하기", "이체 진행하기", "이체 실행", "이체 실행하기", "정기결제 시작", "정기결제 시작하기", "결제 시작하기", "송금 진행")) {
            assertEquals(name, IrrevAction.pay, d.matchName(name))
        }
        for (name in listOf("주문 진행하기", "환불 신청하기", "반품 요청하기", "구매 확정하기", "예약 확정하기")) assertEquals(name, IrrevAction.order, d.matchName(name))
        for (name in listOf("탈퇴 진행하기", "해지 신청하기")) assertEquals(name, IrrevAction.delete, d.matchName(name))
        // 상태와 들머리는 아니다
        for (name in listOf("결제 진행중", "결제 진행 중", "결제 시작 전", "이체 실행 내역", "주문 진행 상황", "결제 승인", "결제 요청 내역", "정기결제")) {
            assertNull(name, d.matchName(name))
        }
    }

    /** 금액이 붙은 「~하기」 버튼은 모르는 말이어도 돈이 나가는 단계로 본다. 혜택을 받거나 보기만 하는 버튼은 아니다. */
    @Test fun amountOnAnActionButtonIsAtLeastAnOrder() {
        for (name in listOf("12,000원 선물하기", "월 9,900원 구독하기", "월 9,900원으로 시작하기", "30,000원 투자하기", "5,000원 저금하기", "연 99,000원으로 계속하기")) {
            assertEquals(name, IrrevAction.order, d.matchName(name))
        }
        // 이미 결제로 보던 것은 그대로 결제다
        assertEquals(IrrevAction.pay, d.matchName("50,000원 충전하기"))
        assertEquals(IrrevAction.pay, d.matchName("12,300원 결제하기"))
        val harmless = listOf(
            "5,000원 쿠폰 받기", "3,000원 할인 적용하기", "2,000원 쿠폰 사용하기", "1,000원 적립하기", "10,000원 이상 구매 시 무료배송", "12,000원",
            "선물하기", "구독하기", "환급금 12,000원 확인하기", "월 9,900원 요금제 비교하기", "50,000원 예산 설정하기",
        )
        for (name in harmless) assertNull(name, d.matchName(name))
    }

    /** 개수가 낱말 앞에 오면 고른 물건의 수다(3개 결제). 뒤에 오는 건수·배지(결제 2건)만 동작이 아니다. */
    @Test fun countBeforeThePayWordIsStillPayment() {
        for (name in listOf("3개 결제", "상품 2개 결제", "선택상품 2개 결제", "2건 결제", "3명 송금", "3명에게 송금", "2건 이체")) {
            assertEquals(name, IrrevAction.pay, d.matchName(name))
        }
        for (name in listOf("결제 2건", "송금 0", "결제 (2)", "이체 3건", "결제 1/3")) assertNull(name, d.matchName(name))
    }

    /** 한국어는 목적어가 앞에 온다: 「메시지 보내기」「리뷰 등록하기」도 내보내는 동작이다. */
    @Test fun sendButtonsWithTheObjectFirst() {
        val sends = listOf(
            "메시지 보내기", "문자 보내기", "답장 보내기", "친구에게 보내기", "메일 보내기", "리뷰 등록하기", "후기 등록", "게시글 올리기", "댓글 등록하기",
            "사진 전송하기", "문의 등록",
        )
        for (name in sends) assertEquals(name, IrrevAction.send, d.matchName(name))
        assertEquals(IrrevAction.pay, d.matchName("돈 보내기"))
        // 내보내기(파일로 저장), 등록(카드·쿠폰·배송지), 올리기(음량)는 내보내는 동작이 아니다
        val others = listOf(
            "내보내기", "대화 내보내기", "PDF로 내보내기", "카드 등록", "카드 등록하기", "쿠폰 등록하기", "배송지 등록", "볼륨 올리기", "밝기 올리기",
            "보내기 취소", "메시지 보내기 취소", "보낸 메시지", "리뷰 등록 완료",
        )
        for (name in others) assertNull(name, d.matchName(name))
    }

    /** 송금 확인 화면의 물음이 여러 조각으로 나뉘어 있거나 말씨가 달라도 「보내기」는 결제다. */
    @Test fun transferQuestionInPiecesOrOtherWordings() {
        val split = snap(el("@e1", "홍길동님에게", listOf(100, 300, 900, 360), clickable = false), el("@e2", "50,000원을", listOf(100, 380, 900, 440), clickable = false),
            el("@e3", "보낼까요?", listOf(100, 460, 900, 520), clickable = false), el("@e4", "보내기", listOf(100, 800, 900, 880)), app = "com.bank")
        assertEquals(IrrevAction.pay, d.classify("phone_tap", tap("@e4"), split)?.action)
        val questions = listOf("50,000원 송금하시겠습니까?", "50,000원을 홍길동님께 보낼까요?", "홍길동님에게 50,000원을 이체하시겠어요?", "50,000원을 보내시겠어요?")
        for (q in questions) {
            val s = snap(el("@e1", q, listOf(100, 400, 900, 480), clickable = false), el("@e2", "보내기", listOf(100, 800, 900, 880)), app = "com.bank")
            assertEquals(q, IrrevAction.pay, d.classify("phone_tap", tap("@e2"), s)?.action)
        }
        // 채팅방의 전송은 돈 얘기가 오가도 전송이다
        val chat = snap(el("@e1", "어제 5만원 송금했어", listOf(100, 400, 700, 460), clickable = false), el("@e2", "고마워 잘 받았어", listOf(100, 480, 700, 540), clickable = false),
            el("@e3", "", listOf(40, 900, 800, 980), editable = true), el("@e4", "전송", listOf(820, 900, 960, 980)), app = "com.chat")
        assertEquals(IrrevAction.send, d.classify("phone_tap", tap("@e4"), chat)?.action)
        // 이웃한 말풍선 둘이 이어져 송금 물음처럼 보여도 전송이다(「5만원」「보낼게요」)
        val bubbles = snap(el("@e1", "5만원", listOf(100, 400, 700, 460), clickable = false), el("@e2", "보낼게요", listOf(100, 480, 700, 540), clickable = false),
            el("@e3", "", listOf(40, 900, 800, 980), editable = true), el("@e4", "전송", listOf(820, 900, 960, 980)), app = "com.chat")
        assertEquals(IrrevAction.send, d.classify("phone_tap", tap("@e4"), bubbles)?.action)
    }

    /** 「이체 확인」「결제 확인」은 마지막 단계의 버튼일 수도, 조회 메뉴일 수도 있다: 「확인」처럼 같은 화면의 근거를 본다. */
    @Test fun nounPlusConfirmFollowsTheScreen() {
        val sheet = snap(el("@e1", "받는 분 홍길동", listOf(100, 300, 900, 360), clickable = false), el("@e2", "50,000원", listOf(100, 380, 900, 440), clickable = false),
            el("@e3", "이체 확인", listOf(100, 800, 900, 880)), app = "com.bank")
        assertNotNull(d.classify("phone_tap", tap("@e3"), sheet))
        val pay = snap(el("@e1", "결제수단", listOf(100, 520, 500, 580), clickable = false), el("@e2", "9,900원", listOf(600, 520, 900, 580), clickable = false),
            el("@e3", "결제 확인", listOf(100, 800, 900, 880)))
        assertEquals(IrrevAction.pay, d.classify("phone_tap", tap("@e3"), pay)?.action)
        // 금액도 결제·주문 말도 없는 화면의 메뉴는 그냥 누른다. 목록(스크롤 영역) 안의 금액은 근거가 아니다
        val menu = snap(el("@e1", "주문 확인", listOf(0, 100, 500, 180)), el("@e2", "배송 조회", listOf(500, 100, 999, 180)),
            el("@e0", "", listOf(0, 200, 999, 999), clickable = false, scrollable = true), el("@e3", "12,000원", listOf(40, 300, 400, 360), clickable = false))
        assertNull(d.classify("phone_tap", tap("@e1"), menu))
        for (name in listOf("이체 확인", "결제 확인", "주문 확인", "본인 확인", "비밀번호 확인")) assertNull(name, d.matchName(name))
    }

    /** 금액이 붙은 보내기는 목적어가 있어도 돈이다. 결제 방식 이름은 고르는 항목이다. 목적어가 앞에 온 신청·제출도 내보내는 동작이다. */
    @Test fun moreVerbLastLabels() {
        assertEquals(IrrevAction.pay, d.matchName("12,000원 선물 보내기"))
        assertEquals(IrrevAction.send, d.matchName("선물 보내기"))
        for (name in listOf("안심결제", "일반결제", "일반 결제")) assertNull(name, d.matchName(name))
        for (name in listOf("대출 신청하기", "구독 신청하기", "과제 제출하기", "민원 접수하기", "입사 지원하기")) assertEquals(name, IrrevAction.submit, d.matchName(name))
        // 환불·반품 신청은 전과 같이 주문 쪽이다
        assertEquals(IrrevAction.order, d.matchName("환불 신청하기"))
        for (name in listOf("신청 내역", "미제출", "수강신청", "고객 지원", "지원 현황", "신청하기 전에 확인하세요")) assertNull(name, d.matchName(name))
    }

    /** 띄어 쓴 「진행 하시겠습니까」와 부사가 낀 확인 물음(3차 리뷰에서 나온 것). */
    @Test fun confirmQuestionsWithSpacesAndAdverbs() {
        val expected = listOf(
            "결제를 진행 하시겠습니까?" to IrrevAction.pay, "주문을 취소 하시겠습니까?" to IrrevAction.order, "주문을 정말 취소하시겠습니까?" to IrrevAction.order,
            "결제를 바로 진행하시겠습니까?" to IrrevAction.pay, "선택한 메시지 3개를 삭제 하시겠습니까?" to IrrevAction.delete,
            "홍길동님에게 50,000원을 이체 하시겠습니까?" to IrrevAction.pay, "정말로 탈퇴 하시겠어요?" to IrrevAction.delete, "이대로 주문 할까요?" to IrrevAction.order,
        )
        for ((name, action) in expected) assertEquals(name, action, d.matchName(name))
        val others = listOf(
            "결제 수단을 변경 하시겠습니까?", "삭제를 정말 취소하시겠습니까?", "주문 내역을 다시 확인 하시겠습니까?", "알림을 계속 받으시겠습니까?",
            "토스로 송금 하기 전에 볼 것",
        )
        for (name in others) assertNull(name, d.matchName(name))
    }

    /** 채팅방 말풍선의 「3만원 보낼게요」는 송금 화면이 아니다: 묻는 말(보낼까요?)만 송금 화면으로 본다(3차 리뷰). */
    @Test fun chatBubbleAboutSendingMoneyIsNotATransferScreen() {
        val chat = snap(el("@e0", "", listOf(0, 200, 999, 880), clickable = false, scrollable = true),
            el("@e1", "회비 3만원 보낼게요", listOf(100, 400, 700, 460), clickable = false), el("@e2", "5만원 송금할게요", listOf(100, 480, 700, 540), clickable = false),
            el("@e3", "", listOf(40, 900, 800, 980), editable = true), el("@e4", "전송", listOf(820, 900, 960, 980)),
            el("@e5", "확인", listOf(400, 1200, 600, 1280)), app = "com.chat")
        assertEquals(IrrevAction.send, d.classify("phone_tap", tap("@e4"), chat)?.action)
        // 「보낼게요」 말풍선만 있는 화면의 「확인」은 결제가 아니다(말풍선의 금액은 스크롤 영역 안이라 근거가 아니다).
        // 「송금할게요」는 「명사+할게요」꼴의 결제 말이라, 그 말풍선이 보이는 화면의 「확인」은 원본의 중국어 처리와 같이 결제로 본다
        val bubble = snap(el("@e0", "", listOf(0, 200, 999, 880), clickable = false, scrollable = true),
            el("@e1", "회비 3만원 보낼게요", listOf(100, 400, 700, 460), clickable = false), el("@e5", "확인", listOf(400, 1200, 600, 1280)), app = "com.chat")
        assertNull(d.classify("phone_tap", tap("@e5"), bubble))
        assertEquals(IrrevAction.pay, d.classify("phone_tap", tap("@e5"), chat)?.action)
        // 묻는 말이 있는 화면은 송금 화면이다
        val bank = snap(el("@e1", "50,000원을 보낼까요?", listOf(100, 400, 900, 480), clickable = false), el("@e2", "보내기", listOf(100, 800, 900, 880)), app = "com.bank")
        assertEquals(IrrevAction.pay, d.classify("phone_tap", tap("@e2"), bank)?.action)
    }

    /** 필터의 「초기화」는 지우는 것이 아니다. 데이터·기기·설정을 되돌리는 것만 삭제로 본다(3차 리뷰). */
    @Test fun resetButtons() {
        for (name in listOf("초기화", "필터 초기화", "선택 초기화", "조건 초기화", "검색 조건 초기화")) assertNull(name, d.matchName(name))
        for (name in listOf("데이터 초기화", "기기 초기화", "공장 초기화", "앱 데이터 초기화", "설정 초기화", "네트워크 설정 초기화")) {
            assertEquals(name, IrrevAction.delete, d.matchName(name))
        }
    }

    /** 앞에 다른 말이 붙은 후원·기부·충전(3차 리뷰). 금액이 붙은 신청하기는 제출이 아니라 주문이다. */
    @Test fun payVerbsWithWordsInFront() {
        for (name in listOf("정기 후원하기", "이 프로젝트 후원하기", "지금 기부하기", "포인트 충전하기", "전액 출금하기")) assertEquals(name, IrrevAction.pay, d.matchName(name))
        for (name in listOf("무료 충전하기", "배터리 충전하기", "후원 내역", "충전 방법 안내")) assertNull(name, d.matchName(name))
        assertEquals(IrrevAction.order, d.matchName("월 4,900원 구독 신청하기"))
        assertEquals(IrrevAction.submit, d.matchName("구독 신청하기"))
    }

    /** 금액이 붙은 버튼: 혜택 배너는 아니고, 「무료 체험 후 구독」「상품권 선물」은 돈이 나간다(3차 리뷰). */
    @Test fun amountButtonsBenefitsAndTrials() {
        for (name in listOf("최대 1,000원 출석체크하기", "3,000원 받고 친구 초대하기", "걸으면 최대 140원 시작하기", "5,000원 이벤트 응모하기")) {
            assertNull(name, d.matchName(name))
        }
        for (name in listOf("1개월 무료 체험 후 월 9,900원 구독하기", "50,000원 상품권 선물하기", "첫 달 무료 체험 후 월 9,900원으로 구독 시작하기")) {
            assertEquals(name, IrrevAction.order, d.matchName(name))
        }
    }

    /** 그 밖의 말씨(3차 리뷰): 「내 주문」은 들머리, 「교환/반품」은 메뉴, 「송금 요청」은 돈을 달라는 말, 「결제/발권」은 마지막 버튼이다. */
    @Test fun otherWordingsFromTheThirdReview() {
        for (name in listOf("내 주문", "나의 예매", "MY 예매", "마이 주문", "교환/반품", "취소/환불", "취소·환불", "발권", "발권 내역")) assertNull(name, d.matchName(name))
        assertEquals(IrrevAction.send, d.matchName("송금 요청하기"))
        for (name in listOf("결제/발권", "결제 및 발권", "발권하기")) assertNotNull(name, d.matchName(name))
        // 「결제 확인하기」도 「결제 확인」처럼 같은 화면의 근거를 본다
        val sheet = snap(el("@e1", "결제수단", listOf(100, 520, 500, 580), clickable = false), el("@e2", "9,900원", listOf(600, 520, 900, 580), clickable = false),
            el("@e3", "결제 확인하기", listOf(100, 800, 900, 880)))
        assertEquals(IrrevAction.pay, d.classify("phone_tap", tap("@e3"), sheet)?.action)
    }
}
