// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.memory

import java.text.Normalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryIndexTest {
    @Test fun tokenizeBigramsSingleHanAndWords() {
        assertEquals(listOf("不要", "要香", "香菜"), Tokenize.terms("不要香菜"))
        assertEquals(listOf("香"), Tokenize.terms("香"))
        assertEquals(listOf("用", "didi", "打车", "100"), Tokenize.terms("用 DiDi 打车,100"))
        assertEquals(listOf("香菜", "香", "菜", "辣"), Tokenize.terms("香菜 辣", withUnigrams = true))
    }

    @Test fun singleSharedTermHitsWithOneItemAndWith499Distractors() {
        val target = mem("外卖不要香菜", keywords = listOf("外卖"))
        assertEquals(target, MemoryIndex(listOf(target)).search("点外卖", 8).single().first)
        val big = MemoryIndex(distractors(499) + target).search("点外卖", 8)
        assertEquals(target, big.single().first)
        assertTrue(big.single().second >= MemoryContext.MIN_SCORE)
    }

    @Test fun singleRareTermWithoutKeywordNoHit() {
        // Only this one item has "以后" (later), but it is not a search term: does not count as relevant
        val index = MemoryIndex(distractors(20) + mem("用户以后都用支付宝付款", keywords = listOf("支付宝", "付款")))
        assertTrue(index.search("以后再说吧", 8).isEmpty())
        assertTrue(MemoryIndex(listOf(mem("外卖不要香菜"))).search("点外卖", 8).isEmpty())
    }

    @Test fun stopTermOnlyNoHit() {
        val index = MemoryIndex(distractors(499) + mem("外卖不要香菜"))
        assertTrue(index.search("不要放葱", 8).isEmpty())
    }

    @Test fun commonSingleTermNotRelevant() {
        val many = (1..60).map { mem("外卖第${it}单送到了") }
        assertTrue(MemoryIndex(many).search("外卖", 8).isEmpty())
    }

    @Test fun singleCharKeywordMatches() {
        val target = mem("订餐口味清淡", keywords = listOf("辣"))
        assertEquals(target, MemoryIndex(distractors(10) + target).search("不要辣的", 8).single().first)
    }

    @Test fun chineseBigramMatches() {
        val target = mem("不要香菜", keywords = listOf("香菜"))
        val hits = MemoryIndex(distractors(10) + target).search("外卖香菜", limit = 3)
        assertEquals(target, hits.first().first)
        assertEquals(1, hits.size)
    }

    @Test fun keywordsBridgeSynonyms() {
        val target = mem("订餐不要辣", keywords = listOf("外卖", "口味"))
        val hits = MemoryIndex(distractors(10) + target).search("点外卖", limit = 3)
        assertEquals(target, hits.single().first)
    }

    @Test fun pendingExcludedByDefault() {
        val pending = mem("点外卖先比价", kind = MemoryKind.procedure, status = MemoryStatus.pending, keywords = listOf("外卖"))
        val index = MemoryIndex(distractors(5) + pending)
        assertTrue(index.search("外卖", limit = 8).isEmpty())
        assertEquals(pending, index.search("外卖", limit = 8, includePending = true).single().first)
    }

    @Test fun englishCaseInsensitive() {
        val target = mem("Use DiDi for rides", keywords = listOf("didi"))
        val hits = MemoryIndex(distractors(5) + target).search("didi", limit = 8)
        assertEquals(target, hits.single().first)
    }

    @Test fun tokenizeNonLatinWords() {
        assertEquals(listOf("не", "добавляй", "кинзу", "в", "суп"), Tokenize.terms("Не добавляй кинзу в суп"))
        // Vietnamese written in NFD: combining diacritics must stay inside the word and must not be treated as word boundaries
        val nfd = Normalizer.normalize("rau mùi", Normalizer.Form.NFD)
        assertEquals(listOf("rau", nfd.substringAfter(' ')), Tokenize.terms(nfd))
        // Chinese characters still go through two-character segmentation and are not merged into the adjacent Latin word
        assertEquals(listOf("用", "didi", "打车"), Tokenize.terms("用DiDi打车"))
    }

    @Test fun russianQueryMatches() {
        val target = mem("Не добавляй кинзу в суп", keywords = listOf("кинза"))
        val index = MemoryIndex(distractors(10) + target)
        assertEquals(target, index.search("кинзу в суп", limit = 8).single().first)
        assertTrue(index.search("москва погода", limit = 8).isEmpty())
    }

    @Test fun arabicQueryMatches() {
        val target = mem("لا تضف الكزبرة إلى الشوربة", keywords = listOf("كزبرة"))
        val index = MemoryIndex(distractors(10) + target)
        assertEquals(target, index.search("الكزبرة الشوربة", limit = 8).single().first)
        assertTrue(index.search("الطقس في القاهرة", limit = 8).isEmpty())
    }

    @Test fun koreanQueryMatches() {
        val target = mem("김치찌개에 고수를 넣지 마", keywords = listOf("고수"))
        val index = MemoryIndex(distractors(10) + target)
        assertEquals(target, index.search("고수를 넣지", limit = 8).single().first)
        assertTrue(index.search("서울 날씨", limit = 8).isEmpty())
    }

    @Test fun vietnameseDiacriticsQueryMatches() {
        val target = mem("Đừng cho rau mùi vào phở", keywords = listOf("rau mùi"))
        val index = MemoryIndex(distractors(10) + target)
        assertEquals(target, index.search("rau mùi", limit = 8).single().first)
        assertTrue(index.search("thời tiết hôm nay", limit = 8).isEmpty())
    }

    @Test fun rankedByScoreAndLimited() {
        val strong = mem("外卖不要香菜不要葱")
        val weak = mem("外卖常点面条")
        val hits = MemoryIndex(distractors(10) + weak + strong).search("外卖不要香菜", limit = 1)
        assertEquals(listOf(strong), hits.map { it.first })
    }

    @Test fun tokenizeHangulBySyllablePairs() {
        // 두 음절이 넘는 조사는 떼고, 남은 말을 이웃한 두 음절로 자른다
        assertEquals(listOf("카카", "카오", "오톡"), Tokenize.terms("카카오톡에서"))
        assertEquals(listOf("카카", "카오", "오톡"), Tokenize.terms("카카오톡"))
        assertEquals(listOf("엄마"), Tokenize.terms("엄마한테는"))
        // 한 음절 조사는 떼지 않는다:「지도」의 「도」를 떼면 같은 말이 다르게 잘린다
        assertEquals(listOf("지도"), Tokenize.terms("지도"))
        assertEquals(listOf("지도", "도를"), Tokenize.terms("지도를"))
        // 한 음절 말은 그대로, 영문·숫자와 붙어 있으면 따로 자른다
        assertEquals(listOf("집"), Tokenize.terms("집"))
        assertEquals(listOf("ktx", "표", "예매"), Tokenize.terms("KTX표 예매"))
        // 조사만 있는 어절은 떼지 않는다
        assertEquals(listOf("보다"), Tokenize.terms("보다"))
    }

    /** 조사가 달라도, 검색어(키워드)가 없어도 같은 말을 가진 기억을 찾는다. */
    @Test fun koreanMatchesAcrossParticles() {
        val target = mem("카카오톡 알림은 밤 10시 이후에는 끈다")
        val index = MemoryIndex(distractors(10) + target)
        assertEquals(target, index.search("카카오톡에서 알림을 꺼 줘", limit = 8).single().first)
        assertEquals(target, index.search("카카오톡이랑 문자 알림", limit = 8).single().first)
        assertTrue(index.search("서울 날씨 알려 줘", limit = 8).isEmpty())
    }

    /** 공손한 말끝이나 「해줘」만 겹치는 기억은 관련이 없다. */
    @Test fun koreanSharedEndingsAreNotRelevant() {
        val index = MemoryIndex(distractors(10) + mem("답장은 존댓말로 보내주세요") + mem("회의록은 요약해줘"))
        assertTrue(index.search("내일 날씨 알려주세요", limit = 8).isEmpty())
        assertTrue(index.search("사진 정리해줘", limit = 8).isEmpty())
    }

    /** 로마자·숫자 바로 뒤에 붙은 조사는 낱말이 아니다: 「KTX에서」와 「Slack에서」가 「에서」로 이어지면 안 된다(2차 리뷰). */
    @Test fun particlesAfterLatinWordsAreNotTerms() {
        assertEquals(listOf("ktx"), Tokenize.terms("KTX에서"))
        assertEquals(listOf("iphone"), Tokenize.terms("iPhone으로"))
        assertEquals(listOf("ktx"), Tokenize.terms("KTX는"))
        assertEquals(listOf("ktx", "표", "예매"), Tokenize.terms("KTX표 예매"))
        assertEquals(listOf("a4", "용지"), Tokenize.terms("A4용지"))
        // 따로 떨어진 말은 그대로다
        assertEquals(listOf("보다"), Tokenize.terms("보다"))
        val index = MemoryIndex(distractors(10) + mem("Slack에서 Zoom으로 회의 링크 보내기"))
        assertTrue(index.search("KTX에서 iPhone으로 예매한 거 보여 줘", limit = 8).isEmpty())
    }

    /** 「이랑·이라고·이라는」: 앞 음절에 받침이 없으면 「이」는 낱말의 끝이다(아이+랑, 오이+라고). */
    @Test fun iParticlesKeepTheNounsOwnI() {
        assertEquals(listOf("아이"), Tokenize.terms("아이랑"))
        assertEquals(listOf("오이"), Tokenize.terms("오이라고"))
        assertEquals(listOf("사진"), Tokenize.terms("사진이랑"))
        assertEquals(listOf("사랑"), Tokenize.terms("사랑"))
        val target = mem("아이 하원 시간은 오후 4시다")
        val index = MemoryIndex(distractors(10) + target)
        assertEquals(target, index.search("아이랑 놀이터 갈 시간 알려 줘", limit = 8).firstOrNull()?.first)
    }

    // The user looking things up: when the same word is in several items, all of them must be listed (recall by relevance only accepts a word one item has alone; the settings page search cannot work that way)
    @Test fun lookupFindsEveryItemContainingTheSharedWord() {
        val home = mem("用户住在上海")
        val food = mem("用户喜欢上海菜")
        val index = MemoryIndex(listOf(home, food))
        assertTrue(index.search("上海", 8).isEmpty())
        assertEquals(setOf(home, food), index.lookup("上海", 8).map { it.first }.toSet())
    }

    @Test fun lookupMatchesKeywordsAndKeepsPendingOutByDefault() {
        val keyworded = mem("用户喜欢本帮菜", keywords = listOf("上海"))
        val pending = mem("点上海菜先看评价", kind = MemoryKind.procedure, status = MemoryStatus.pending)
        val index = MemoryIndex(distractors(10) + keyworded + pending)
        assertEquals(listOf(keyworded), index.lookup("上海", 8).map { it.first })
        assertEquals(setOf(keyworded, pending), index.lookup("上海", 8, includePending = true).map { it.first }.toSet())
    }

    @Test fun lookupNeedsEveryQueryWordAndKeepsCaseInsensitive() {
        val target = mem("用户住在上海,不吃香菜")
        val index = MemoryIndex(listOf(target) + distractors(10))
        assertEquals(listOf(target), index.lookup("上海 香菜", 8).map { it.first })
        assertTrue(index.lookup("上海 葱", 8).isEmpty())
        val ride = mem("Use DiDi for rides")
        assertEquals(listOf(ride), MemoryIndex(listOf(ride)).lookup("didi", 8).map { it.first })
    }

    /** 사용자가 직접 찾을 때(설정 화면 검색, 고치거나 지울 기억 찾기): 같은 말이 여러 기억에 있어도 모두 보여 준다. */
    @Test fun koreanLookupFindsEveryItemContainingTheSharedWord() {
        val home = mem("사용자는 부산에 산다")
        val food = mem("사용자는 부산 돼지국밥을 좋아한다")
        val index = MemoryIndex(listOf(home, food) + distractors(10))
        assertTrue(index.search("부산", 8).isEmpty())
        assertEquals(setOf(home, food), index.lookup("부산", 8).map { it.first }.toSet())
        assertEquals(listOf(food), index.lookup("부산 국밥", 8).map { it.first })
    }
}
