package com.wangzan101.mika.task

import com.wangzan101.mika.R
import com.wangzan101.mika.core.safety.verify.VerifyText
import com.wangzan101.mika.i18n.ErrorReason
import com.wangzan101.mika.i18n.tr

/**
 * 한국향 포크(Jonghakseo/Mika-Kor)에서 더한 파일. 답을 확인하는 단계의 문구([VerifyText])를 화면 언어의 글자로 바꾼다.
 * 앱이 시작할 때 core의 VerifyTexts에 넣는다(작업 실패 문구의 [failureText]와 같은 방식).
 * 간체 중국어의 문구는 core의 원래 글자와 한 글자도 다르지 않다.
 */
internal fun verifyText(t: VerifyText): String = when (t) {
    VerifyText.Checking -> tr(R.string.task_verifying)
    is VerifyText.Unconfirmed -> tr(R.string.task_unconfirmed_note, t.items.joinToString(tr(R.string.list_sep)))
    VerifyText.Protected -> tr(R.string.verify_why_protected)
    VerifyText.TimedOut -> tr(R.string.verify_why_timed_out)
    VerifyText.Unparsed -> tr(R.string.verify_why_unparsed)
    // 오류가 모델 오류면 그 글자(중국어뿐이다)도 화면 언어의 사유로 바뀐다
    is VerifyText.Error -> tr(R.string.verify_why_error, ErrorReason.text(t.error))
    VerifyText.NotEveryCriterion -> tr(R.string.verify_why_not_every_criterion)
    VerifyText.FailWithoutReason -> tr(R.string.verify_why_fail_without_reason)
    VerifyText.FollowUpUnclear -> tr(R.string.verify_why_follow_up_unclear)
    VerifyText.NotInReads -> tr(R.string.verify_why_not_in_reads)
    VerifyText.Truncated -> tr(R.string.verify_why_truncated)
}
