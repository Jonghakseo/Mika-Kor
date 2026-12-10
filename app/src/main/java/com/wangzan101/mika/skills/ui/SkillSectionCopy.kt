package com.wangzan101.mika.skills.ui

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.i18n.uiLocale

/**
 * 한국향 포크(Jonghakseo/Mika-Kor)에서 더한 파일. 스킬 문서의 다섯 섹션 제목을 화면에 낼 이름으로 바꾼다.
 *
 * 스킬 문서에는 제목이 중국어로 고정돼 있다. 초안을 쓰는 지시문이 「제목은 그대로 옮기고 번역하지 말라」고 하고,
 * 저장할 때의 검사(SkillDrafter.SECTIONS)와 읽기 화면의 아이콘도 그 글자를 본다. 본문은 사용자의 언어로 쓰이므로
 * 한국어 본문 위에 「入口」, 「步骤」가 제목으로 보였다. 문서는 그대로 두고 읽기 화면에서만 이름을 바꾼다.
 * 이름은 섹션이 빠졌을 때의 안내 문구가 쓰는 것과 같다. 중국어 화면에서는 저장된 그대로 그린다.
 */
internal object SkillSectionCopy {
    private val NAMES: List<Pair<String, Int>> = listOf(
        "入口" to R.string.skill_section_entry,
        "步骤" to R.string.skill_section_steps,
        "容易出错的地方" to R.string.skill_section_pitfalls,
        "怎样算办成" to R.string.skill_section_done,
        "什么时候停下交给用户" to R.string.skill_section_handover,
    )

    /** 지시문의 틀에서 「怎样算办成」 뒤에 붙는 말. 바꾼 이름에 뜻이 들어 있어 화면에는 내지 않는다. */
    private const val DONE_NOTE = "(核实证据)"

    /** 화면에 낼 제목. 정해진 다섯 제목이 아니거나 중국어 화면이면 null이고, 그때는 저장된 그대로 그린다. */
    fun label(stored: String): String? {
        if (uiLocale().language == "zh") return null
        val (prefix, name) = NAMES.firstOrNull { stored.startsWith(it.first) } ?: return null
        val rest = stored.removePrefix(prefix).takeUnless { it.trim() == DONE_NOTE }.orEmpty()
        return tr(name) + rest
    }
}
