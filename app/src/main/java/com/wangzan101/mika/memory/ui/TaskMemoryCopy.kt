package com.wangzan101.mika.memory.ui

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.i18n.uiLocale

/**
 * 한국향 포크(Jonghakseo/Mika-Kor)에서 더한 파일. 기억 화면의 작업 요약에 붙는 한 줄 결론을 화면에 낼 글자로 바꾼다.
 *
 * 결론은 「결과 낱말：내용」 꼴로 저장되고, 결과 낱말은 core의 TaskMemoryRecorder가 정해 둔 중국어 여덟 가지다.
 * 저장된 글자는 모델도 읽으므로(작업 기억 검색) 그대로 두고, 화면에 낼 때만 낱말을 화면 언어로 바꾼다.
 * 그래서 전에 저장된 요약도 같이 바뀐다. 중국어 화면에서는 저장된 그대로 보인다.
 */
internal object TaskMemoryCopy {
    /** 저장할 때 낱말과 내용 사이에 넣는 글자(전각 쌍점). */
    private const val STORED_SEP = "："

    /** 기록기가 쓰는 낱말 → 같은 뜻의 화면 문구. 문구는 진행 과정 화면이 쓰는 것을 같이 쓴다. */
    private val WORDS: Map<String, Int> = mapOf(
        "办成" to R.string.outcome_succeeded,
        "只办成一部分" to R.string.outcome_partial,
        "没办成" to R.string.outcome_not_possible,
        "完成" to R.string.outcome_succeeded,
        "完成(未核实)" to R.string.outcome_unverified,
        "失败" to R.string.outcome_failed,
        "已取消" to R.string.task_fail_cancelled,
        "出错" to R.string.outcome_failed,
    )

    fun conclusion(stored: String): String {
        if (uiLocale().language == "zh") return stored
        val word = WORDS[stored.substringBefore(STORED_SEP)] ?: return stored
        val rest = stored.substringAfter(STORED_SEP, "")
        return if (rest.isEmpty()) tr(word) else tr(word) + ": " + rest
    }
}
