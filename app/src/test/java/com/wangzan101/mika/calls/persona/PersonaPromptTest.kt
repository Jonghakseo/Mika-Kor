// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.calls.persona

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonaPromptTest {
    private val cfg = CallPersonaConfig(enabled = true, ownerName = "김 대표님",
        owner = listOf(OwnerItem("휴대전화", "01012345678", true), OwnerItem("자주 쓰는 주소", "어느로 1", false), OwnerItem("차량 번호", "", true)))

    @Test
    fun blockCarriesPersonaRulesAndOnlyTheDetailsThatAreOn() {
        val block = PersonaPrompt.systemBlock(cfg, standard = true, outgoing = true)
        assertTrue("김 대표님의 AI 비서" in block)
        assertFalse(PersonaDefaults.OWNER in block)
        assertTrue("- 휴대전화: 01012345678" in block)
        assertFalse("어느로" in block)
        assertFalse("차량 번호" in block)
        assertTrue(PersonaPrompt.FOCUS_RULE in block)
        assertTrue("[무시]" in PersonaPrompt.FOCUS_RULE)
    }

    @Test
    fun rulesFollowKoreanCallEtiquette() {
        val block = PersonaPrompt.systemBlock(cfg, standard = true, outgoing = true)
        listOf("존댓말", "삼만 오천 원", "한 자리씩", "안녕히 계세요").forEach { assertTrue(it, it in block) }
        assertFalse(Regex("[\\u4e00-\\u9fff]").containsMatchIn(block))
    }

    @Test
    fun focusRuleStaysOutOfRealtimeCallsAndWhenOff() {
        assertFalse(PersonaPrompt.FOCUS_RULE in PersonaPrompt.systemBlock(cfg, standard = false, outgoing = true))
        assertFalse(PersonaPrompt.FOCUS_RULE in PersonaPrompt.systemBlock(cfg.copy(focus = false), standard = true, outgoing = true))
    }

    @Test
    fun unnamedOwnerIsCalledThePersonWhoAskedInThePromptButNotOutLoud() {
        val unnamed = cfg.copy(ownerName = "")
        assertTrue("이 번호 주인분의 AI 비서" in PersonaPrompt.systemBlock(unnamed, standard = true, outgoing = true))
        assertNull(PersonaPrompt.spoken("저는 ${PersonaDefaults.OWNER}의 AI 비서예요.", unnamed))
        assertEquals("네, 알겠습니다.", PersonaPrompt.spoken("네, 알겠습니다.", unnamed))
        assertNull(PersonaPrompt.spoken("  ", cfg))
    }

    @Test
    fun incomingCallsGetThePersonaButNotTheOwnerDetails() {
        val block = PersonaPrompt.systemBlock(cfg, standard = true, outgoing = false)
        assertTrue("김 대표님의 AI 비서" in block)
        assertFalse("01012345678" in block)
        assertFalse(PersonaPrompt.profileHead(cfg) in block)
        assertTrue(PersonaPrompt.profileHead(cfg) in PersonaPrompt.systemBlock(cfg, standard = true, outgoing = true))
    }

    @Test
    fun emptyProfileSaysSo() {
        assertEquals("(없음)", PersonaPrompt.profile(cfg.copy(owner = emptyList())))
    }

    @Test
    fun ignoreMarksAcceptKoreanAndUpstreamForms() {
        assertEquals("[무시]", PersonaPrompt.IGNORE_MARKS.first())
        assertTrue("[忽略]" in PersonaPrompt.IGNORE_MARKS)
    }

    @Test
    fun defaultsAreKoreanAndNameNoRealPeopleOrPlaces() {
        val text = PersonaDefaults.cards.joinToString { "${it.who}${it.examples}${it.whoami}" }
        listOf("김", "010", "식당").forEach { assertFalse(it, it in text) }
        val all = PersonaDefaults.cards.joinToString { listOf(it.name, it.who, it.examples, it.hear, it.wait, it.whoami, it.thinking, it.okay).joinToString() } +
            PersonaDefaults.owner.joinToString { it.key }
        assertFalse(Regex("[\\u4e00-\\u9fff]").containsMatchIn(all))
        PersonaDefaults.cards.forEach { card ->
            listOf(card.hear, card.wait, card.whoami, card.thinking, card.okay).forEach { assertTrue(it, it.length <= CallPersonaStore.MAX_LINE_CHARS) }
        }
    }

    @Test
    fun personaIsOnlyUsedOnKoreanCalls() {
        listOf("ko", "ko-KR", "KO-kr").forEach { assertTrue(it, PersonaCalls.appliesTo(it)) }
        listOf("zh", "zh-CN", "zh-Hant-TW", "en", "en-US", "ja-JP", "", null).forEach { assertFalse("$it", PersonaCalls.appliesTo(it)) }
    }

    /** The owner's name can end in a vowel or a consonant: no particle that depends on it may follow the name. */
    @Test
    fun noParticleThatDependsOnTheNameFollowsIt() {
        val name = "@@"
        val bad = Regex("""@@["”]?(이|가|은|는|을|를|과|와|라고|이라고|로|으로)(?![가-힣])""")
        val named = cfg.copy(ownerName = name)
        for (text in listOf(PersonaPrompt.systemBlock(named, standard = true, outgoing = true),
            PersonaPrompt.fill(PersonaPrompt.PLAN, named), PersonaPrompt.fill(PersonaPrompt.FAQ, named), PersonaPrompt.fill(PersonaPrompt.NEXT, named))) {
            assertTrue(name in text)
            assertFalse(bad.find(text)?.value ?: "", bad.containsMatchIn(text))
        }
    }
}
