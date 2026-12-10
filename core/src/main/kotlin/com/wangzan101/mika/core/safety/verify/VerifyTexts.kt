package com.wangzan101.mika.core.safety.verify

/**
 * 한국향 포크(Jonghakseo/Mika-Kor)에서 더한 파일.
 *
 * 답을 확인하는 단계에서 core가 스스로 만들어(모델이 쓴 말이 아니다) 사용자에게 보이는 문구.
 * 원본은 이것들을 중국어 글자로 바로 넣어서, 다른 언어의 화면에도 「正在核实结果」, 「核查超时」가 그대로 나왔다.
 * 작업 실패 문구(FailureCode, FailureTexts)와 같은 방식으로, 무엇을 말할지는 여기서 정하고 글자는 앱이 화면 언어로 고른다.
 */
sealed interface VerifyText {
    /** 답을 내놓기 전에 확인하는 동안, 진행 표시에 쓰는 말. */
    data object Checking : VerifyText

    /** 답은 내놓았지만 [items]는 읽은 자료에서 찾지 못했다. 작업 결과에 붙는 설명이다. */
    data class Unconfirmed(val items: List<String>) : VerifyText

    // 아래는 확인하지 못했을 때 core가 붙이는 사유다. 확인 모델이 직접 쓴 사유는 여기에 없다.

    /** 결과 화면이 캡처 방지로 가려져 있고, 그 전에 읽어 둔 것도 없다. */
    data object Protected : VerifyText

    /** 자료를 줄여 다시 물어도 확인 모델이 시간 안에 답하지 않았다. */
    data object TimedOut : VerifyText

    /** 확인 모델의 답을 정해진 꼴로 읽을 수 없다. */
    data object Unparsed : VerifyText

    /** 확인 모델을 부르다 오류가 났다. */
    data class Error(val error: Throwable) : VerifyText

    /** 확인 모델이 통과라고 했지만 기준을 하나하나 대조하지 않았다. */
    data object NotEveryCriterion : VerifyText

    /** 확인 모델이 안 됐다고 했지만 어느 기준인지 말하지 않았다. */
    data object FailWithoutReason : VerifyText

    /** 앞의 말에 이어진 물음이라 기준을 세우지 못했고, 그 상태의 불합격 판정은 믿기 어렵다. */
    data object FollowUpUnclear : VerifyText

    /** 답의 근거가 읽은 화면, 웹 페이지, 명령 출력 어디에도 없다. */
    data object NotInReads : VerifyText

    /** 답이 화면에서 잘린 글자(…으로 끝남)에 기대고 있다. */
    data object Truncated : VerifyText
}

/** [VerifyText] → 글자. 앱이 시작할 때 [localized]를 넣는다. 넣지 않았으면(단위 테스트, 평가 도구) 원본의 중국어 [fallback]이다. */
object VerifyTexts {
    /** 확인 중 표시의 원본 문구. */
    const val CHECKING = "正在核实结果"

    /** 확인하지 못한 곳을 늘어놓는 설명의 원본 머리말. */
    const val UNCONFIRMED = "未确认:"

    @Volatile var localized: ((VerifyText) -> String)? = null

    fun text(t: VerifyText): String = localized?.invoke(t) ?: fallback(t)

    fun fallback(t: VerifyText): String = when (t) {
        VerifyText.Checking -> CHECKING
        is VerifyText.Unconfirmed -> UNCONFIRMED + t.items.joinToString("、")
        VerifyText.Protected -> "结果页受系统防截屏保护,看不到画面,没法核实"
        VerifyText.TimedOut -> "核查超时"
        VerifyText.Unparsed -> "核查器的回复无法解析"
        is VerifyText.Error -> "核查器出错:${t.error.message ?: t.error::class.simpleName}"
        VerifyText.NotEveryCriterion -> Verifier.NOT_EVERY_CRITERION
        VerifyText.FailWithoutReason -> Verifier.FAIL_WITHOUT_REASON
        VerifyText.FollowUpUnclear -> Verifier.FOLLOW_UP_UNCLEAR
        VerifyText.NotInReads -> Verifier.NOT_IN_READS
        VerifyText.Truncated -> Verifier.TRUNCATED
    }
}
