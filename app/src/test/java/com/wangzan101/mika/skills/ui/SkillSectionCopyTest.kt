package com.wangzan101.mika.skills.ui

import com.wangzan101.mika.core.learn.skills.SkillDrafter
import com.wangzan101.mika.i18n.ResFileTexts
import com.wangzan101.mika.i18n.UiText
import com.wangzan101.mika.i18n.UiTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * 스킬 문서의 다섯 섹션 제목([SkillSectionCopy]). 문서에는 제목이 중국어로 고정돼 있고(지시문과 검사가 그렇게 요구한다),
 * 읽기 화면에서만 화면 언어의 이름으로 바꿔 보여 준다.
 */
class SkillSectionCopyTest {
    private val han = Regex("[\\u4e00-\\u9fff]")
    private val folders = listOf(
        "values" to "en", "values-ja" to "ja", "values-ko" to "ko", "values-es" to "es", "values-pt" to "pt", "values-ru" to "ru",
        "values-ar" to "ar", "values-fa" to "fa", "values-tr" to "tr", "values-in" to "id", "values-vi" to "vi",
    )

    @Test fun koreanScreenShowsKoreanSectionNames() = withTexts(ResFileTexts.korean) {
        assertEquals("시작", SkillSectionCopy.label("入口"))
        assertEquals("단계", SkillSectionCopy.label("步骤"))
        assertEquals("자주 하는 실수", SkillSectionCopy.label("容易出错的地方"))
        // 지시문의 틀에는 이 제목에 「(核实证据)」가 붙어 있다. 이름에 뜻이 들어 있어 따로 보이지 않는다
        assertEquals("완료 기준", SkillSectionCopy.label("怎样算办成(核实证据)"))
        assertEquals("완료 기준", SkillSectionCopy.label("怎样算办成"))
        assertEquals("멈추고 넘겨야 할 때", SkillSectionCopy.label("什么时候停下交给用户"))
        // 제목 뒤에 다른 말이 붙어 있으면 그 말은 남긴다
        assertEquals("단계 (3)", SkillSectionCopy.label("步骤 (3)"))
    }

    /** 정해진 다섯 제목이 아니면 저장된 그대로 그린다. 중국어 화면(간체·번체)도 그대로다. */
    @Test fun otherHeadingsAndChineseScreensAreLeftAsStored() {
        withTexts(ResFileTexts.korean) {
            assertNull(SkillSectionCopy.label("준비물"))
            assertNull(SkillSectionCopy.label("Notes"))
            assertNull(SkillSectionCopy.label(""))
        }
        for (texts in listOf(ResFileTexts.chinese, ResFileTexts.traditional)) {
            withTexts(texts) { SkillDrafter.SECTIONS.forEach { assertNull(it, SkillSectionCopy.label(it)) } }
        }
    }

    /** 검사가 요구하는 다섯 제목(core) 모두에 이름이 있고, 한자가 남지 않는다(일본어는 한자를 쓰니 바뀌었는지만 본다). */
    @Test fun everyRequiredSectionHasANameInEveryLanguage() {
        assertEquals(5, SkillDrafter.SECTIONS.size)
        for ((folder, tag) in folders) {
            withTexts(ResFileTexts(folder, Locale.forLanguageTag(tag))) {
                for (section in SkillDrafter.SECTIONS) {
                    val shown = SkillSectionCopy.label(section)
                    assertTrue("$folder $section", !shown.isNullOrBlank())
                    if (folder != "values-ja") assertFalse("$folder $section: $shown", han.containsMatchIn(shown!!))
                }
                assertEquals(folder, 5, SkillDrafter.SECTIONS.map { SkillSectionCopy.label(it) }.toSet().size)
            }
        }
    }

    /**
     * 이름은 원본의 번역에서 가져왔다: 섹션이 빠졌을 때의 안내 문구가 다섯 섹션을 그 언어로 부른다.
     * 읽기 화면의 이름이 그 안내 문구의 이름과 같은지 본다(대소문자는 무시).
     */
    @Test fun namesMatchTheOnesTheMissingSectionMessageUses() {
        for ((folder, tag) in folders + ("values-zh" to "zh") + ("values-b+zh+Hant" to "zh-Hant")) {
            val texts = ResFileTexts(folder, Locale.forLanguageTag(tag))
            val message = texts.strings.getValue("skill_missing_section").lowercase(Locale.ROOT)
            for (key in listOf("skill_section_entry", "skill_section_steps", "skill_section_pitfalls", "skill_section_done", "skill_section_handover")) {
                val name = texts.strings.getValue(key)
                assertTrue("$folder $key: $name / $message", message.contains(name.lowercase(Locale.ROOT)))
            }
        }
    }

    private fun withTexts(texts: UiTexts, block: () -> Unit) {
        val previous = UiText.source
        UiText.source = texts
        try {
            block()
        } finally {
            UiText.source = previous
        }
    }
}
