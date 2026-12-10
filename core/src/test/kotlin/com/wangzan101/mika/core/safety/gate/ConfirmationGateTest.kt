// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.safety.gate

import com.wangzan101.mika.core.safety.gate.IrrevAction
import com.wangzan101.mika.core.screen.uistate.ScreenSnapshot
import com.wangzan101.mika.core.screen.uistate.UiElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.wangzan101.mika.core.testing.verb

/** In Ask mode only the step that spends money needs approval: every page below has an amount due of ¥25, and every declaration carries it. */
class ConfirmationGateTest {
    private fun req(action: IrrevAction, app: String, target: String = "张三", content: String = "明天见") =
        ConfirmationRequest(action, target, content, "¥25", app)
    private fun hit(action: IrrevAction) = Irreversible(action, "x")
    private fun el(name: String, editable: Boolean = false, top: Int = 0) =
        UiElement("@e1", "v", name, 0, 0, listOf(0, top, 999, top + 60), null, true, editable, false)
    /** The chat page with [peer]: the title at the top, [typed] in the input field. */
    private fun chat(app: String = "com.a", typed: String = "明天见", peer: String = "张三", vararg more: UiElement) =
        ScreenSnapshot("s", app, listOf(el(peer, top = 30), el("¥25", top = 800), el(typed, editable = true, top = 900), el("发送", top = 900)) + more, 1080, 2400)

    private fun approved(r: ConfirmationRequest, step: Int = 1) = ConfirmationGate().apply {
        assertEquals(DeclareResult.Pending, declare(r, r.app)); decide(true, step)
    }

    @Test fun approvalIsSingleUseAndScoped() {
        val g = approved(req(IrrevAction.send, "com.a"))
        assertEquals(Permit.Allowed, g.permits(hit(IrrevAction.send), chat(), 2))
        assertEquals(Permit.NoGrant, g.permits(hit(IrrevAction.send), chat(), 2))
        // Another action, another app: no match, and the approval is voided along with it
        val kind = approved(req(IrrevAction.send, "com.a"))
        assertTrue(kind.permits(hit(IrrevAction.delete), chat(), 2) is Permit.Mismatch)
        assertEquals(Permit.NoGrant, kind.permits(hit(IrrevAction.send), chat(), 2))
        assertTrue(approved(req(IrrevAction.send, "com.a")).permits(hit(IrrevAction.send), chat(app = "com.b"), 2) is Permit.Mismatch)
        assertTrue(approved(req(IrrevAction.send, "com.a")).permits(hit(IrrevAction.send), null, 2) is Permit.Mismatch)
    }

    @Test fun nonPayableAmountsDoNotCauseApprovalMismatchLoops() {
        val page = ScreenSnapshot("s", "com.a", listOf(
            el("示例对象", top = 200), el("150-200元/天", top = 280), el("提交", top = 900),
        ), 1080, 2400)
        fun request(amount: String?) = ConfirmationRequest(IrrevAction.submit, "示例对象", "提交申请", amount, "com.a")
        val hit = Irreversible(IrrevAction.submit, "提交")
        // A range, declaring only one end, and no amount are not mismatches; the approval still lets through only once and leaves no standing authorization that would cause repeated checks
        for (amount in listOf("150-200元/天", "150", "200元", null)) {
            val gate = approved(request(amount))
            assertEquals(amount ?: "none", Permit.Allowed, gate.permits(hit, page, 2))
            assertEquals(amount ?: "none", Permit.NoGrant, gate.permits(hit, page, 2))
        }
        // An amount-due context does not skip the amount just because the action is called "提交" (submit): no amount or a wrong amount is still not let through
        val due = page.copy(elements = page.elements + el("合计 ¥25", top = 800))
        assertTrue(approved(request(null)).permits(hit, due, 2) is Permit.Mismatch)
        assertTrue(approved(request("150-200元/天")).permits(hit, due, 2) is Permit.Mismatch)
        assertEquals(Permit.Allowed, approved(request("¥25")).permits(hit, due, 2))
    }

    // Buttons that contact someone or send an application are checked as submissions: the target (job, company) may be anywhere on screen, and there is no input-field text to check
    @Test fun contactButtonApprovalChecksTargetOnScreen() {
        val page = ScreenSnapshot("s", "www.jobs.example", listOf(el("产品经理 · 某公司", top = 400), el("¥25", top = 430), el("立即沟通", top = 460)), 1080, 2400)
        val r = req(IrrevAction.submit, "www.jobs.example", target = "产品经理", content = "点立即沟通,发出预设的招呼语")
        assertEquals(Permit.Allowed, approved(r).permits(hit(IrrevAction.submit), page, 2))
        assertTrue(approved(r.copy(target = "运营专员")).permits(hit(IrrevAction.submit), page, 2) is Permit.Mismatch)
    }

    @Test fun declineGrantsNothing() {
        val g = ConfirmationGate()
        g.declare(req(IrrevAction.send, "com.a"), "com.a")
        g.decide(false)
        assertEquals(Permit.NoGrant, g.permits(hit(IrrevAction.send), chat(), 1))
        g.decide(true)
        assertEquals(Permit.NoGrant, g.permits(hit(IrrevAction.send), chat(), 1))
    }

    @Test fun mismatchWhenForegroundDiffers() {
        val g = ConfirmationGate()
        assertEquals(DeclareResult.Mismatch, g.declare(req(IrrevAction.send, "com.a"), "com.b"))
        assertEquals(DeclareResult.Mismatch, g.declare(req(IrrevAction.send, "com.a"), null))
        g.decide(true)
        assertEquals(Permit.NoGrant, g.permits(hit(IrrevAction.send), chat(), 1))
    }

    @Test fun resetDropsUnusedApprovals() {
        val g = approved(req(IrrevAction.send, "com.a"))
        g.reset()
        assertEquals(Permit.NoGrant, g.permits(hit(IrrevAction.send), chat(), 2))
    }

    // C3: approval is bound to the declared content
    @Test fun approvalMustMatchTargetAndContent() {
        assertTrue(approved(req(IrrevAction.send, "com.a", target = "李四")).permits(hit(IrrevAction.send), chat(), 2) is Permit.Mismatch)
        assertTrue(approved(req(IrrevAction.send, "com.a")).permits(hit(IrrevAction.send), chat(typed = "后天见"), 2) is Permit.Mismatch)
        // Scenario B: the chat has a message "明天见" (see you tomorrow), but the input field holds something else
        val bubble = chat(typed = "后天见", more = arrayOf(el("明天见", top = 500)))
        assertTrue(approved(req(IrrevAction.send, "com.a")).permits(hit(IrrevAction.send), bubble, 2) is Permit.Mismatch)
        // Scenario A: "明天见" was approved, but what was typed is "明天见" + a link
        assertTrue(approved(req(IrrevAction.send, "com.a")).permits(hit(IrrevAction.send), chat(typed = "明天见 http://x.example"), 2) is Permit.Mismatch)
        assertTrue(approved(req(IrrevAction.send, "com.a")).permits(hit(IrrevAction.send), chat(typed = ""), 2, typing = "明天见 http://x.example") is Permit.Mismatch)
        // When the declared content was shortened (ending with …), the prefix is compared
        val long = "很长的一段话".repeat(40)
        val capped = long.take(199) + "…"
        assertEquals(Permit.Allowed, approved(req(IrrevAction.send, "com.a", content = capped)).permits(hit(IrrevAction.send), chat(typed = long), 2))
        // phone_type_text with Enter: what is compared is the text this step will type
        val empty = chat(typed = "")
        assertEquals(Permit.Allowed, approved(req(IrrevAction.send, "com.a")).permits(hit(IrrevAction.send), empty, 2, typing = "明天见"))
        assertTrue(approved(req(IrrevAction.send, "com.a")).permits(hit(IrrevAction.send), empty, 2, typing = "别的话") is Permit.Mismatch)
        // Delete doesn't compare content; the target may be anywhere on screen that isn't editable
        val del = ScreenSnapshot("s", "com.a", listOf(el("张三", top = 500), el("¥25", top = 550), el("删除", top = 600)), 1080, 2400)
        assertEquals(Permit.Allowed, approved(req(IrrevAction.delete, "com.a", content = "整个会话")).permits(hit(IrrevAction.delete), del, 2))
    }

    // Round two, 2: the target must be in the title bar (for send), not only in the input field, and at least two characters long
    @Test fun targetBindingIsStrict() {
        // Typed "张三说明天见" (Zhang San says see you tomorrow) in the chat with "李四" (Li Si)
        val other = chat(peer = "李四", typed = "张三说明天见")
        assertTrue(approved(req(IrrevAction.send, "com.a", content = "张三说明天见")).permits(hit(IrrevAction.send), other, 2) is Permit.Mismatch)
        // "张三" appearing only in the chat body (not at the top) doesn't count either
        val body = chat(peer = "李四", more = arrayOf(el("张三", top = 500)))
        assertTrue(approved(req(IrrevAction.send, "com.a")).permits(hit(IrrevAction.send), body, 2) is Permit.Mismatch)
        assertTrue(approved(req(IrrevAction.send, "com.a", target = "张")).permits(hit(IrrevAction.send), chat(peer = "张"), 2) is Permit.Mismatch)
    }

    // Round two, 3: an order must carry an amount, and the amount must be on screen
    @Test fun orderAmountMustBeOnScreen() {
        fun order(amount: String?) = ConfirmationRequest(IrrevAction.order, "耳机", "买一副耳机", amount, "com.a")
        val page = ScreenSnapshot("s", "com.a", listOf(el("耳机", top = 300), el("¥25.00", top = 400), el("立即购买", top = 900)), 1080, 2400)
        assertEquals(Permit.Allowed, approved(order("25元")).permits(hit(IrrevAction.order), page, 2))
        assertTrue(approved(order("¥39")).permits(hit(IrrevAction.order), page, 2) is Permit.Mismatch)
        assertTrue(approved(order(null)).permits(hit(IrrevAction.order), page, 2) is Permit.Mismatch)
    }

    @Test fun dollarAndTraditionalTotalsBindTheAmount() {
        fun order(amount: String) = ConfirmationRequest(IrrevAction.order, "耳機", "買一副耳機", amount, "com.a")
        val page = ScreenSnapshot("s", "com.a", listOf(el("耳機", top = 300), el("運費 NT$60", top = 350), el("總計 NT$1,290", top = 400), el("結帳", top = 900)), 1080, 2400)
        assertEquals(Permit.Allowed, approved(order("NT$1290")).permits(hit(IrrevAction.order), page, 2))
        assertTrue(approved(order("NT$60")).permits(hit(IrrevAction.order), page, 2) is Permit.Mismatch)
    }

    // C3: only for the very next step
    @Test fun approvalExpiresOnOtherWritesAndAfterThreeSteps() {
        for (t in listOf("phone_tap", "phone_swipe", "phone_scroll", "phone_back", "phone_launch_app", "phone_press_key")) {
            val g = approved(req(IrrevAction.send, "com.a"))
            g.noteWrite(verb(t))
            assertEquals(t, Permit.NoGrant, g.permits(hit(IrrevAction.send), chat(), 2))
        }
        val typing = approved(req(IrrevAction.send, "com.a"))
        typing.noteWrite(verb("phone_clear_text")); typing.noteWrite(verb("phone_type_text"))
        assertEquals(Permit.Allowed, typing.permits(hit(IrrevAction.send), chat(), 2))
        assertEquals(Permit.Allowed, approved(req(IrrevAction.send, "com.a"), step = 1).permits(hit(IrrevAction.send), chat(), 4))
        assertTrue(approved(req(IrrevAction.send, "com.a"), step = 1).permits(hit(IrrevAction.send), chat(), 5) is Permit.Mismatch)
    }

    // I1 / M2
    @Test fun paymentNeverApprovedAndDeclinedKindNotAskedAgain() {
        val g = ConfirmationGate()
        assertEquals(DeclareResult.Unsupported, g.declare(req(IrrevAction.pay, "com.a"), "com.a"))
        assertEquals(DeclareResult.Pending, g.declare(req(IrrevAction.send, "com.a"), "com.a"))
        g.decide(false)
        assertEquals(DeclareResult.Declined, g.declare(req(IrrevAction.send, "com.a", target = "李四"), "com.a"))
        assertEquals(DeclareResult.Pending, g.declare(req(IrrevAction.delete, "com.a"), "com.a"))
        g.reset()
        assertEquals(DeclareResult.Pending, g.declare(req(IrrevAction.send, "com.a"), "com.a"))
        // Even with another approval, payment is not let through
        g.decide(true)
        assertTrue(g.permits(hit(IrrevAction.pay), chat(), 1) is Permit.Mismatch)
    }

    // 0b-2: the amount is compared only with numbers carrying a currency; with a total, against the total, otherwise against the largest one outside scroll areas
    @Test fun orderAmountComparedWithCurrencyAmountsAndTotal() {
        fun order(amount: String) = ConfirmationRequest(IrrevAction.order, "耳机", "买一副耳机", amount, "com.a")
        val page = ScreenSnapshot("s", "com.a", listOf(
            el("耳机", top = 100), el("已售25件", top = 200), el("满25减3", top = 300), el("¥2,599", top = 400), el("提交订单", top = 900),
        ), 1080, 2400)
        assertTrue(approved(order("25")).permits(hit(IrrevAction.order), page, 2) is Permit.Mismatch)
        assertTrue(approved(order("3元")).permits(hit(IrrevAction.order), page, 2) is Permit.Mismatch)
        assertEquals(Permit.Allowed, approved(order("2599元")).permits(hit(IrrevAction.order), page, 2))
        // With a total, only the total counts (label and amount in the same element, or the one right after the label)
        val total = ScreenSnapshot("s", "com.a", listOf(
            el("耳机", top = 100), el("¥2599", top = 200), el("运费 ¥10", top = 300), el("合计:", top = 900), el("¥2609", top = 900), el("提交订单", top = 900),
        ), 1080, 2400)
        assertTrue(approved(order("2599")).permits(hit(IrrevAction.order), total, 2) is Permit.Mismatch)
        assertEquals(Permit.Allowed, approved(order("¥2609.00")).permits(hit(IrrevAction.order), total, 2))
        val inline = ScreenSnapshot("s", "com.a", listOf(el("耳机", top = 100), el("实付 ¥88", top = 900)), 1080, 2400)
        assertEquals(Permit.Allowed, approved(order("88元")).permits(hit(IrrevAction.order), inline, 2))
        // Prices inside a scroll area don't count
        val scrolled = ScreenSnapshot("s", "com.a", listOf(
            UiElement("@e9", "v", "", 0, 0, listOf(0, 0, 999, 800), null, false, false, true),
            el("耳机", top = 100), el("¥2599", top = 200), el("¥19", top = 850),
        ), 1080, 2400)
        assertTrue(approved(order("2599")).permits(hit(IrrevAction.order), scrolled, 2) is Permit.Mismatch)
        assertEquals(Permit.Allowed, approved(order("19")).permits(hit(IrrevAction.order), scrolled, 2))
    }

    private fun at(name: String, l: Int, t: Int, r: Int, b: Int, editable: Boolean = false, scrollable: Boolean = false, hint: Boolean = false) =
        UiElement("@e", "v", name, 0, 0, listOf(l, t, r, b), null, true, editable, scrollable, hint = hint)
    private fun order(amount: String) = ConfirmationRequest(IrrevAction.order, "耳机", "买一副耳机", amount, "com.a")
    private fun page(vararg e: UiElement) = ScreenSnapshot("s", "com.a", listOf(at("耳机", 0, 100, 999, 160)) + e, 1080, 2400)

    // Fix 1 I1(a): the total split into several pieces
    @Test fun splitTotalIsJoined() {
        val p = page(at("合计:", 0, 900, 150, 960), at("¥", 160, 900, 190, 960), at("1299", 200, 900, 300, 960), at(".00", 300, 900, 350, 960),
            at("提交订单", 700, 900, 999, 960))
        assertEquals(Permit.Allowed, approved(order("1299元")).permits(Irreversible(IrrevAction.order, "提交订单"), p, 2))
        assertTrue(approved(order("1299.5")).permits(Irreversible(IrrevAction.order, "提交订单"), p, 2) is Permit.Mismatch)
        // A total label but no readable amount: not let through
        val unreadable = page(at("合计:", 0, 900, 150, 960), at("¥2599", 0, 300, 999, 360), at("提交订单", 700, 900, 999, 960))
        assertTrue(approved(order("2599")).permits(Irreversible(IrrevAction.order, "提交订单"), unreadable, 2) is Permit.Mismatch)
    }

    // Fix 1 I1(b): a "合计¥1" (total ¥1) typed into a notes field and per-shop totals in a list don't count; discount-type amounts don't count
    @Test fun typedAndPerShopTotalsIgnored() {
        val p = page(
            at("", 0, 0, 999, 800, scrollable = true),
            at("店铺小计 合计 ¥30", 0, 200, 999, 260),
            at("合计¥1", 0, 400, 999, 460, editable = true),
            at("已优惠 ¥5", 0, 850, 400, 900),
            at("合计 ¥95", 0, 900, 600, 960), at("提交订单", 700, 900, 999, 960),
        )
        assertEquals(Permit.Allowed, approved(order("95")).permits(Irreversible(IrrevAction.order, "提交订单"), p, 2))
        for (a in listOf("1", "30", "5")) assertTrue(a, approved(order(a)).permits(Irreversible(IrrevAction.order, "提交订单"), p, 2) is Permit.Mismatch)
        // Without a total: discounts and shipping fees don't count as the largest amount
        val noTotal = page(at("¥99", 0, 300, 999, 360), at("运费 ¥120", 0, 400, 999, 460), at("满200减150", 0, 500, 999, 560), at("立即购买", 0, 900, 999, 960))
        assertEquals(Permit.Allowed, approved(order("99")).permits(Irreversible(IrrevAction.order, "立即购买"), noTotal, 2))
    }

    // Fix 1 I1(c): the total is only inside a scroll area and there is a coupon outside: take the total closest to the button
    @Test fun totalInsideScrollWithCouponOutside() {
        val p = page(
            at("", 0, 0, 999, 800, scrollable = true),
            at("合计 ¥10", 0, 100, 999, 160),
            at("合计 ¥88", 0, 700, 999, 760),
            at("优惠券 -¥10", 0, 820, 999, 880),
            at("提交订单", 700, 900, 999, 960),
        )
        assertEquals(Permit.Allowed, approved(order("88")).permits(Irreversible(IrrevAction.order, "提交订单"), p, 2))
        assertTrue(approved(order("10")).permits(Irreversible(IrrevAction.order, "提交订单"), p, 2) is Permit.Mismatch)
    }

    // 원화: 신청한 금액이 화면의 결제금액과 같아야 한다. 「5만원」과 「50,000원」은 같은 금액이고, 할인·배송비 옆의 금액은 세지 않는다
    @Test fun koreanWonAmountsBindTheApproval() {
        fun order(amount: String?) = ConfirmationRequest(IrrevAction.order, "무선 이어폰", "주문", amount, "com.shop")
        val hit = Irreversible(IrrevAction.order, "주문하기")
        val sheet = ScreenSnapshot("s", "com.shop", listOf(
            el("무선 이어폰", top = 200), el("상품금액 55,000원", top = 300), el("쿠폰 할인 -5,000원", top = 360),
            el("총 결제금액 50,000원", top = 420), el("주문하기", top = 900),
        ), 1080, 2400)
        for (amount in listOf("50,000원", "50000원", "5만원", "5만 원", "₩50,000")) {
            assertEquals(amount, Permit.Allowed, approved(order(amount)).permits(hit, sheet, 2))
        }
        // 할인 전 금액, 할인액, 금액 없음은 화면의 결제금액과 맞지 않는다
        for (amount in listOf("55,000원", "5,000원", "5만 5천원", null)) {
            assertTrue(amount ?: "none", approved(order(amount)).permits(hit, sheet, 2) is Permit.Mismatch)
        }
        // 결제금액 표시가 없는 화면: 할인·배송비가 아닌 가장 큰 금액과 같아야 한다
        val product = ScreenSnapshot("s", "com.shop", listOf(
            el("무선 이어폰", top = 200), el("₩39,900", top = 300), el("배송비 3,000원", top = 360), el("구매하기", top = 900),
        ), 1080, 2400)
        assertEquals(Permit.Allowed, approved(order("39,900원")).permits(Irreversible(IrrevAction.order, "구매하기"), product, 2))
        assertTrue(approved(order("3,000원")).permits(Irreversible(IrrevAction.order, "구매하기"), product, 2) is Permit.Mismatch)
    }

    // 혜택·조건 문구의 「결제금액」은 합계 이름표가 아니다: 승인한 주문이 그 때문에 막히면 안 된다
    @Test fun koreanBenefitCopyIsNotATotalLabel() {
        fun order(amount: String?) = ConfirmationRequest(IrrevAction.order, "무선 이어폰", "주문", amount, "com.shop")
        val hit = Irreversible(IrrevAction.order, "주문하기")
        val sheet = ScreenSnapshot("s", "com.shop", listOf(
            el("무선 이어폰", top = 200), el("N페이 결제금액의 1% 적립", top = 260), el("결제금액 5만원 이상 무료배송", top = 320),
            el("총 결제금액 39,900원", top = 420), el("주문하기", top = 900),
        ), 1080, 2400)
        assertEquals(Permit.Allowed, approved(order("39,900원")).permits(hit, sheet, 2))
        assertTrue(approved(order("5만원")).permits(hit, sheet, 2) is Permit.Mismatch)
        // 이름표와 금액이 따로 있는 줄, 괄호 설명이 붙은 이름표
        val split = ScreenSnapshot("s", "com.shop", listOf(
            el("무선 이어폰", top = 200), el("상품금액 45,000원", top = 300), el("최종 결제 금액 (부가세 포함) 39,900원", top = 420), el("주문하기", top = 900),
        ), 1080, 2400)
        assertEquals(Permit.Allowed, approved(order("39,900원")).permits(hit, split, 2))
        assertTrue(approved(order("45,000원")).permits(hit, split, 2) is Permit.Mismatch)
    }
}
