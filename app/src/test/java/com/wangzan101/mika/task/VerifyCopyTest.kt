package com.wangzan101.mika.task

import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.safety.verify.VerifyText
import com.wangzan101.mika.core.safety.verify.VerifyTexts
import com.wangzan101.mika.i18n.ResFileTexts
import com.wangzan101.mika.i18n.UiText
import com.wangzan101.mika.i18n.UiTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * 답을 확인하는 단계의 문구([verifyText]). core는 무엇을 말할지만 정하고, 글자는 화면 언어의 리소스에서 고른다.
 * 원본은 중국어 글자를 바로 넣어서 한국어 화면에도 「正在核实结果」가 나왔다.
 */
class VerifyCopyTest {
    private val folders = listOf(
        "values" to "en", "values-zh" to "zh", "values-b+zh+Hant" to "zh-Hant", "values-ja" to "ja", "values-ko" to "ko",
        "values-es" to "es", "values-pt" to "pt", "values-ru" to "ru", "values-ar" to "ar", "values-fa" to "fa",
        "values-tr" to "tr", "values-in" to "id", "values-vi" to "vi",
    )
    private val han = Regex("[\\u4e00-\\u9fff]")
    private val hangul = Regex("[가-힣]")

    /** 문구의 종류마다 하나씩. 끼워 넣는 글자는 알아볼 수 있는 것으로 두어, 문구에 들어가는지 본다. */
    private val samples: List<Pair<VerifyText, List<String>>> = listOf(
        VerifyText.Checking to emptyList(),
        VerifyText.Unconfirmed(listOf("itemA", "itemB")) to listOf("itemA", "itemB"),
        VerifyText.Protected to emptyList(),
        VerifyText.TimedOut to emptyList(),
        VerifyText.Unparsed to emptyList(),
        VerifyText.Error(IllegalStateException("saidW")) to listOf("saidW"),
        VerifyText.NotEveryCriterion to emptyList(),
        VerifyText.FailWithoutReason to emptyList(),
        VerifyText.FollowUpUnclear to emptyList(),
        VerifyText.NotInReads to emptyList(),
        VerifyText.Truncated to emptyList(),
    )

    /** 문구의 종류를 더하면 위 목록에도 더해야 한다는 것을 알려 준다. */
    @Test fun theSamplesCoverEveryKindOfText() {
        val kinds = VerifyText::class.java.declaredClasses.filter { VerifyText::class.java.isAssignableFrom(it) }.map { it.simpleName }.toSet()
        assertEquals(kinds, samples.map { it.first.javaClass.simpleName }.toSet())
    }

    @Test fun everyTextIsWordedInEveryLanguage() {
        for ((folder, tag) in folders) {
            withTexts(ResFileTexts(folder, Locale.forLanguageTag(tag))) {
                for ((text, said) in samples) {
                    val shown = verifyText(text)
                    assertTrue("$folder $text", shown.isNotBlank())
                    assertFalse("$folder $text: $shown", Regex("""%\d*\$?[sd]""").containsMatchIn(shown))
                    said.forEach { assertTrue("$folder $text lacks $it: $shown", shown.contains(it)) }
                }
            }
        }
    }

    /** 간체 중국어 화면은 원본과 한 글자도 다르지 않다. */
    @Test fun simplifiedChineseKeepsTheOriginalWording() = withTexts(ResFileTexts.chinese) {
        samples.forEach { (text, _) -> assertEquals(text.toString(), VerifyTexts.fallback(text), verifyText(text)) }
        assertEquals("未确认:89、屏上没有价格", verifyText(VerifyText.Unconfirmed(listOf("89", "屏上没有价格"))))
        val failing = ModelError.Server(500)
        assertEquals(VerifyTexts.fallback(VerifyText.Error(failing)), verifyText(VerifyText.Error(failing)))
    }

    @Test fun koreanScreensShowKorean() = withTexts(ResFileTexts.korean) {
        for ((text, _) in samples) {
            val shown = verifyText(text)
            assertTrue("$text: $shown", hangul.containsMatchIn(shown))
            assertFalse("$text: $shown", han.containsMatchIn(shown))
        }
        assertEquals("결과를 확인하는 중", verifyText(VerifyText.Checking))
        assertEquals("미확인: 59,800원, 09:30", verifyText(VerifyText.Unconfirmed(listOf("59,800원", "09:30"))))
        // 점검 모델을 부르다 난 모델 오류: 오류가 가진 글자는 중국어뿐이지만 화면에는 한국어로 나온다
        val shown = verifyText(VerifyText.Error(ModelError.Auth()))
        assertEquals("점검 모델에서 오류가 났어요: API 키가 유효하지 않거나 권한이 없어요", shown)
    }

    /** 중국어가 아닌 화면에는 한자가 나오지 않는다(이 문구들은 일본어 폴더에도 영어로 들어 있다). */
    @Test fun otherLanguagesShowNoChinese() {
        for ((folder, tag) in folders.filter { !it.first.contains("zh") }) {
            withTexts(ResFileTexts(folder, Locale.forLanguageTag(tag))) {
                samples.forEach { (text, _) ->
                    val shown = verifyText(text)
                    assertFalse("$folder $text: $shown", han.containsMatchIn(shown))
                }
            }
        }
    }

    /**
     * 앱이 시작할 때 넣는 것과 같은 통로를 넣고, core가 만든 문구가 알림까지 한국어로 가는지 본다.
     * 통로를 넣지 않았으면 원본처럼 중국어다.
     */
    @Test fun theNotificationOfATaskBeingCheckedFollowsTheScreenLanguage() = withTexts(ResFileTexts.korean) {
        fun checkingBody(): String {
            val checking = VerifyTexts.text(VerifyText.Checking)
            return TaskService.describe(TaskState.Running(3, checking, reason = checking)).second
        }
        fun doubtfulBody(): String {
            val note = VerifyTexts.text(VerifyText.Unconfirmed(listOf("59,800원", "09:30")))
            return TaskService.describe(TaskState.Succeeded("KTX 107, 59,800원이에요", verified = false, note = note, unconfirmed = listOf("59,800원", "09:30"))).second
        }
        assertEquals("3단계: 正在核实结果", checkingBody())
        try {
            VerifyTexts.localized = { verifyText(it) }
            assertEquals("3단계: 결과를 확인하는 중", checkingBody())
            assertEquals("이유: 미확인: 59,800원, 09:30\nKTX 107, 59,800원이에요", doubtfulBody())
        } finally {
            VerifyTexts.localized = null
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
