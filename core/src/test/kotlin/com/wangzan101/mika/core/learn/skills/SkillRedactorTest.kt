// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.skills

import com.wangzan101.mika.core.miniapp.PageValues
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.wangzan101.mika.core.testing.TOOLS
import com.wangzan101.mika.core.tool.Verb

class SkillRedactorTest {
    @Test fun literalsFromQuotesDigitsAmountsAndCriteria() {
        val lits = SkillRedactor.literals(
            "给『老妈』发「明天回家吃饭」,顺便转 5元,订单 2024 号",
            listOf("聊天里出现“明天回家吃饭”", "备注为《家人群》"),
        )
        assertEquals(setOf("老妈", "明天回家吃饭", "5元", "2024", "家人群"), lits)
        assertTrue(SkillRedactor.literals("打开微信看看", emptyList()).isEmpty())
        assertFalse("5" in SkillRedactor.literals("买 5 个", emptyList())) // A single digit doesn't count
        assertEquals(setOf("老妈"), SkillRedactor.literals("给「妈」和「老妈」各发一条", emptyList())) // Single-character ones are not replaced
        assertEquals("给<参数>发", SkillRedactor.redact("给老妈发", setOf("老妈", "妈")))
    }

    @Test fun nfkcAndNumberScrub() {
        assertEquals("单号<参数>,价格<参数>,打开铁路12306", SkillRedactor.scrubNumbers("单号２０２４１０２３，价格35元，打开铁路12306", setOf("12306")))
        val front = "---\napps: [com.a1b2]\nlearned_from: run-2024\n---\nlearned_from: 2024"
        assertEquals("---\napps: [com.a1b2]\nlearned_from: run-2024\n---\nlearned_from: <参数>", SkillRedactor.scrubNumbers(front, emptySet()))
        assertEquals("共<参数>,电话 <参数>,编号<参数>", SkillRedactor.scrubNumbers("共1,234元,电话 138 0013 8000,编号一三八零零一三八零零零", emptySet()))
        assertEquals(setOf("王小明:明天见", "王小明", "明天见", "2024"), SkillRedactor.textLiterals(listOf(" 王小明:明天见 ", "2024")))
    }

    /**
     * 한국향 포크: 한국어로 쓴 금액도 이번 작업의 값으로 본다. 숫자가 한 자리뿐인 「5만원」, 한글로만 쓴 「오만 원」은
     * 두 자리 이상 숫자를 찾는 규칙에 걸리지 않아, 배운 스킬에 금액이 그대로 남았다.
     */
    @Test fun koreanAmountsAreThisRunsValues() {
        assertEquals(setOf("5만원", "용돈"), SkillRedactor.literals("엄마한테 5만원 보내고 메모는 「용돈」으로", emptyList()))
        assertEquals(setOf("3천 원"), SkillRedactor.literals("커피값 3천 원 보내 줘", emptyList()))
        assertEquals(setOf("오만 원"), SkillRedactor.literals("오만 원 보내 줘", emptyList()))
        assertEquals("<参数> 송금하기", SkillRedactor.scrubNumbers("5만원 송금하기", emptySet()))
        assertEquals("<参数>을 보낸다", SkillRedactor.scrubNumbers("3만 5천원을 보낸다", emptySet()))
        assertEquals("합계 <参数>, 배송비 <参数>", SkillRedactor.scrubNumbers("합계 59,800원, 배송비 3천원", emptySet()))
        assertEquals("<参数>짜리 쿠폰", SkillRedactor.scrubNumbers("만원짜리 쿠폰", emptySet()))
        assertEquals("<参数> 넘게", SkillRedactor.scrubNumbers("이십만 원 넘게", emptySet()))
        assertEquals("<参数> 결제", SkillRedactor.scrubNumbers("₩5,000 결제", emptySet()))
        assertEquals("<参数> 명 넘게", SkillRedactor.scrubNumbers("2만 명 넘게", emptySet()))
        // 5차 리뷰 반영: 큰 단위를 겹쳐 쓴 금액(천만, 백만)도 통째로 값이다
        assertEquals("보증금 <参数>", SkillRedactor.scrubNumbers("보증금 1천만원", emptySet()))
        assertEquals("<参数>을 보낸다", SkillRedactor.scrubNumbers("2천만 원을 보낸다", emptySet()))
        assertEquals("매매가 <参数>, 계약금 <参数>", SkillRedactor.scrubNumbers("매매가 1억 2천만원, 계약금 5백만 원", emptySet()))
        assertEquals(setOf("1천만원"), SkillRedactor.literals("보증금 1천만원 보내 줘", emptyList()))
    }

    /** 금액이 아닌 말은 그대로 둔다. */
    @Test fun koreanWordsThatOnlyLookLikeAmountsAreKept() {
        // 한 자리 숫자와 수량(원본의 「买 5 个」와 같다)
        assertEquals("상품 5개를 담는다", SkillRedactor.scrubNumbers("상품 5개를 담는다", emptySet()))
        // 「만 원」이 다른 낱말의 일부인 경우
        assertEquals("다만 원하는 색을 고른다", SkillRedactor.scrubNumbers("다만 원하는 색을 고른다", emptySet()))
        // 「원」으로 끝나지만 수가 아닌 낱말
        assertEquals("사원 번호와 회원 등급, 구원 투수, 조원 모집", SkillRedactor.scrubNumbers("사원 번호와 회원 등급, 구원 투수, 조원 모집", emptySet()))
        assertEquals("3원색과 원래 가격", SkillRedactor.scrubNumbers("3원색과 원래 가격", emptySet()))
        // 숫자 뒤에 띄어 쓴 말이 단위 글자로 시작하는 경우, 「만」이 조사인 경우, 어림으로 쓴 금액
        assertEquals("웹툰 3 만화책, 2 백화점 쿠폰", SkillRedactor.scrubNumbers("웹툰 3 만화책, 2 백화점 쿠폰", emptySet()))
        assertEquals("A만 원한다, 5개만 원해요", SkillRedactor.scrubNumbers("A만 원한다, 5개만 원해요", emptySet()))
        assertEquals("몇만 원쯤, 수억 원", SkillRedactor.scrubNumbers("몇만 원쯤, 수억 원", emptySet()))
        // 「2만큼」의 만큼은 단위가 아니다
        assertEquals("앞의 것 2만큼 더 담는다", SkillRedactor.scrubNumbers("앞의 것 2만큼 더 담는다", emptySet()))
        assertEquals("3천만큼은 아니다", SkillRedactor.scrubNumbers("3천만큼은 아니다", emptySet()))
        // 금액 뒤의 수량은 금액에 딸려 가지 않는다
        assertEquals("<参数> 5개", SkillRedactor.scrubNumbers("2만 5개", emptySet()))
        assertTrue(SkillRedactor.literals("카카오톡 열어서 회원 정보 보여 줘", emptyList()).isEmpty())
        // 중국어·영어 금액의 동작은 그대로다
        assertEquals("价格<参数>,共 <参数>", SkillRedactor.scrubNumbers("价格35元,共 $ 12.5", emptySet()))
    }

    /** 한국어에서 흔한 작은따옴표(')로 감싼 말도 이번 작업의 값이다. 영어의 아포스트로피는 건드리지 않는다. */
    @Test fun koreanTextInAsciiSingleQuotes() {
        assertEquals(setOf("내일 갈게", "엄마"), SkillRedactor.literals("'엄마'한테 '내일 갈게'라고 보내 줘", emptyList()))
        assertEquals(setOf("회의록"), SkillRedactor.literals("메모 제목을 '회의록'으로 바꿔 줘", emptyList()))
        // 한글이 없는 작은따옴표, 낱말 안의 아포스트로피는 전과 같다
        assertTrue(SkillRedactor.literals("open Tom's notes and say 'hello'", emptyList()).isEmpty())
        assertTrue(SkillRedactor.literals("Tom's 가방이랑 Jane's 가방 비교해 줘", emptyList()).isEmpty())
    }

    @Test fun redactLongestFirstAndWholeDigitRuns() {
        val md = "打开 12306,给老妈发 明天回家吃饭,第 12 个"
        val out = SkillRedactor.redact(md, setOf("12", "老妈", "明天回家", "明天回家吃饭"))
        assertEquals("打开 12306,给<参数>发 <参数>,第 <参数> 个", out)
    }
}

class SkillValidateTest {
    private val ok = "---\nname: a-b\ndescription: d\n---\n## 入口\nx\n## 步骤\n用 `phone_tap`\n## 容易出错的地方\nx\n## 怎样算办成\nx\n## 什么时候停下交给用户\nx"

    @Test fun sharedValidation() {
        assertEquals(null, SkillDrafter.validate(ok, setOf("phone_tap"), TOOLS.nameOf(Verb.RunBundledScript)))
        assertEquals("unknown_tool", SkillDrafter.validate(ok, emptySet(), TOOLS.nameOf(Verb.RunBundledScript)))
        assertEquals("invalid_name", SkillDrafter.validate(ok.replace("a-b", "A B"), setOf("phone_tap"), TOOLS.nameOf(Verb.RunBundledScript)))
        assertEquals("missing_description", SkillDrafter.validate(ok.replace("description: d", "description:"), setOf("phone_tap"), TOOLS.nameOf(Verb.RunBundledScript)))
        assertEquals("missing_section", SkillDrafter.validate(ok.replace("## 入口", "## 开头"), setOf("phone_tap"), TOOLS.nameOf(Verb.RunBundledScript)))
        assertEquals("sensitive", SkillDrafter.validate(ok.replace("用 `phone_tap`", "支付密码是123456"), setOf("phone_tap"), TOOLS.nameOf(Verb.RunBundledScript)))
        assertEquals("too_long", SkillDrafter.validate(ok + "很".repeat(4000), setOf("phone_tap"), TOOLS.nameOf(Verb.RunBundledScript)))
    }

    /** The value in quotes was filled in by a mini app page (carrying a pair of invisible markers): recognized by raw characters, and still replaced in the copy the model writes into the draft. */
    @Test fun quotedPageValueIsRedactedInTheModelsCopy() {
        val lits = SkillRedactor.literals("给「" + PageValues.mark("王小明") + "」发消息", emptyList())
        assertEquals(setOf("王小明"), lits)
        assertEquals("发给 ${SkillRedactor.PLACEHOLDER}", SkillRedactor.redact("发给 王小明", lits))
    }
}
