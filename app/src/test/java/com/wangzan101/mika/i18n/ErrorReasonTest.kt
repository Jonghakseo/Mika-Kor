package com.wangzan101.mika.i18n

import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.net.ProxyFailure
import com.wangzan101.mika.settings.ui.models.providerSaid
import com.wangzan101.mika.voice.SpeechFailure
import com.wangzan101.mika.voice.model.VoiceModelError
import com.wangzan101.mika.voice.ui.VoiceCopy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Locale

/**
 * 오류를 화면의 한 줄에 넣는 사유([ErrorReason]). 모델 오류가 가진 글자는 중국어뿐이라,
 * 중국어 화면이 아니면 화면 언어의 문구로 바뀌어야 한다.
 */
class ErrorReasonTest {
    private val han = Regex("[\\u4e00-\\u9fff]")
    private val hangul = Regex("[가-힣]")

    /** 모델 오류의 종류마다 하나씩. 서버가 한 말이나 이름이 들어가는 자리에는 알아볼 수 있는 글자를 넣어, 문구에 들어가는지 본다. */
    private val samples: List<Pair<ModelError, List<String>>> = listOf(
        ModelError.Auth() to emptyList(),
        ModelError.IllegalHeader("Authorization") to emptyList(),
        ModelError.QuotaExceeded() to emptyList(),
        ModelError.TaskBudgetExceeded(9001, 9100) to listOf("9001"),
        ModelError.DailyBudgetExceeded("ProvZ", 7777, 8000) to listOf("ProvZ", "7777"),
        ModelError.ProactiveBudgetExceeded(10, 10) to emptyList(),
        ModelError.RateLimited(null) to emptyList(),
        ModelError.ContextTooLong() to emptyList(),
        ModelError.ModelNotFound("modelQ", "saidW") to listOf("modelQ", "saidW"),
        ModelError.ModelNotAvailable("modelQ", "saidW", 403) to listOf("modelQ"),
        ModelError.ToolsUnsupported("modelQ") to listOf("modelQ"),
        ModelError.Network() to emptyList(),
        ModelError.Proxy(ProxyFailure.Unreachable) to emptyList(),
        ModelError.Proxy(ProxyFailure.AuthFailed) to emptyList(),
        ModelError.StreamCut() to emptyList(),
        ModelError.Server(503) to listOf("503"),
        ModelError.Server(400, "saidW") to listOf("400", "saidW"),
        ModelError.ContentRefused() to emptyList(),
        ModelError.ReasoningEffortRejected("saidW") to listOf("saidW"),
        ModelError.ServiceTierRejected("saidW") to listOf("saidW"),
        ModelError.ChatGptLimitReached() to emptyList(),
        ModelError.ChatGptNotEligible("saidW") to listOf("saidW"),
        ModelError.SignInExpired("AcctX") to listOf("AcctX"),
        ModelError.AccountPlanNotAllowed("AcctX", "saidW") to listOf("AcctX", "saidW"),
        ModelError.BadResponse("saidW") to listOf("saidW"),
        ModelError.BadResponse("saidW", inStream = true) to listOf("saidW"),
        ModelError.ChainFailed(
            ModelError.Network(), listOf("mainM" to ModelError.Network(), "backB" to ModelError.Server(503)),
        ) to listOf("mainM", "backB"),
        ModelError.GroupUnavailable("grpG", "saidW") to listOf("grpG", "saidW"),
        ModelError.GroupExhausted("grpG", "saidW") to listOf("grpG", "saidW"),
    )

    /** 원본이 모델 오류의 종류를 더하면 위 목록에도 더해야 한다는 것을 알려 준다. */
    @Test fun theSamplesCoverEveryKindOfModelError() {
        val kinds = ModelError::class.java.declaredClasses.filter { ModelError::class.java.isAssignableFrom(it) }.map { it.simpleName }.toSet()
        assertEquals(kinds, samples.map { it.first.javaClass.simpleName }.toSet())
    }

    @Test fun koreanScreensShowKoreanReasons() = withTexts(ResFileTexts.korean) {
        for ((error, said) in samples) {
            val text = ErrorReason.ofModel(error)
            val name = error.javaClass.simpleName
            assertTrue("$name: $text", hangul.containsMatchIn(text))
            assertFalse("$name: $text", han.containsMatchIn(text))
            assertFalse("$name: $text", Regex("""%\d*\$?[sd]""").containsMatchIn(text))
            said.forEach { assertTrue("$name lacks $it: $text", text.contains(it)) }
        }
        assertEquals("API 키가 유효하지 않거나 권한이 없어요", ErrorReason.ofModel(ModelError.Auth()))
        assertEquals("모델 서비스에서 오류가 발생했습니다(HTTP 400: saidW). 잠시 후 다시 시도하세요.", ErrorReason.ofModel(ModelError.Server(400, "saidW")))
    }

    /**
     * 사유가 쓰이는 곳(모델·음성·이미지 테스트, 음성 인식, 읽어 주기)은 한 번 해 본 호출이다.
     * 작업이 실패했을 때의 문구 가운데 「재시도해도 마찬가지」라고 하는 것은 거기에 맞지 않아, 재시도를 말하지 않는 문구를 쓴다.
     */
    @Test fun aSingleCallIsNotDescribedAsRetried() = withTexts(ResFileTexts.korean) {
        val ko = ResFileTexts.korean.strings
        assertEquals(ko.getValue("model_list_fail_network"), ErrorReason.ofModel(ModelError.Network()))
        assertEquals(ko.getValue("model_list_fail_rate_limited"), ErrorReason.ofModel(ModelError.RateLimited(1_000)))
        assertEquals(ko.getValue("model_list_fail_quota"), ErrorReason.ofModel(ModelError.QuotaExceeded()))
        assertEquals(ko.getValue("net_proxy_unreachable"), ErrorReason.ofModel(ModelError.Proxy(ProxyFailure.Unreachable)))
        assertEquals(ko.getValue("net_proxy_auth_failed"), ErrorReason.ofModel(ModelError.Proxy(ProxyFailure.AuthFailed)))
        val retried = Regex("재시도해도|다시 시도한 후에도")
        listOf(
            ModelError.Network(), ModelError.RateLimited(null), ModelError.Proxy(ProxyFailure.Unreachable),
            ModelError.BadResponse("saidW", inStream = true), ModelError.BadResponse(),
        ).forEach { e ->
            val text = ErrorReason.ofModel(e)
            assertFalse("${e.javaClass.simpleName}: $text", retried.containsMatchIn(text))
        }
    }

    /** 중국어 화면(간체·번체)은 원본과 같다: 오류가 가진 글자 그대로다. */
    @Test fun chineseScreensKeepTheOriginalWording() {
        for (texts in listOf(ResFileTexts.chinese, ResFileTexts.traditional)) {
            withTexts(texts) {
                samples.forEach { (error, _) -> assertEquals(error.javaClass.simpleName, error.message, ErrorReason.ofModel(error)) }
                assertEquals(ModelError.Auth().message, ErrorReason.of(VoiceModelError.from(ModelError.Auth())))
            }
        }
    }

    /** 그 밖의 언어도 같은 문제를 겪으므로 같이 바뀐다. 일본어는 한자를 쓰니 원문과 다른지만 본다. */
    @Test fun otherLanguagesShowTheirOwnWording() {
        val folders = listOf(
            "values" to "en", "values-ja" to "ja", "values-es" to "es", "values-pt" to "pt", "values-ru" to "ru",
            "values-ar" to "ar", "values-fa" to "fa", "values-tr" to "tr", "values-in" to "id", "values-vi" to "vi",
        )
        for ((folder, tag) in folders) {
            withTexts(ResFileTexts(folder, Locale.forLanguageTag(tag))) {
                for ((error, _) in samples) {
                    val text = ErrorReason.ofModel(error)
                    val name = "$folder ${error.javaClass.simpleName}"
                    assertTrue(name, text.isNotBlank())
                    assertFalse("$name: $text", text == error.message)
                    if (folder != "values-ja") assertFalse("$name: $text", han.containsMatchIn(text))
                }
            }
        }
    }

    /** 모델 오류가 아닌 오류는 전과 같이 자기 글자를 보인다. 모델 오류의 글자를 물려받은 오류만 바뀐다. */
    @Test fun otherErrorsKeepTheirOwnWords() = withTexts(ResFileTexts.korean) {
        assertEquals("connection reset", ErrorReason.of(IOException("connection reset")))
        assertNull(ErrorReason.of(IOException()))
        assertEquals("IOException", ErrorReason.text(IOException()))
        assertEquals("connection reset", ErrorReason.text(IOException("connection reset")))
        // 음성 쪽은 모델 오류를 감싸면서 그 글자를 자기 글자로 쓴다
        val wrapped = VoiceModelError.from(ModelError.Auth())
        assertEquals(ModelError.Auth().message, wrapped.detail)
        assertEquals("API 키가 유효하지 않거나 권한이 없어요", ErrorReason.of(wrapped))
        assertEquals("API 키가 유효하지 않거나 권한이 없어요", ErrorReason.text(ModelError.Auth()))
        // 자기 글자가 따로 있는 오류는 원인이 모델 오류여도 자기 글자다
        assertEquals("Voice account is incomplete", ErrorReason.of(VoiceModelError.IncompleteConfig("Voice account is incomplete")))
        assertEquals("own words", ErrorReason.of(IllegalStateException("own words", ModelError.Auth())))
    }

    /** 눌러서 말하기에서 서비스 쪽 오류로 글자로 바꾸지 못했을 때 입력칸 위에 뜨는 한 줄. */
    @Test fun voiceInputFailureIsExplainedInKorean() = withTexts(ResFileTexts.korean) {
        assertEquals(
            "텍스트로 바꾸지 못했어요: API 키가 유효하지 않거나 권한이 없어요",
            VoiceCopy.failure(SpeechFailure.Provider(ModelError.Auth())),
        )
        assertEquals("텍스트로 바꾸지 못했어요: boom", VoiceCopy.failure(SpeechFailure.Provider(IllegalStateException("boom"))))
        assertEquals("텍스트로 바꾸지 못했어요: ", VoiceCopy.failure(SpeechFailure.Provider(IllegalStateException())))
    }

    /**
     * 5차 리뷰 반영: 모델 테스트의 「제공업체 응답: …」 자리. 서버가 한 말이 없을 때 Mika의 문장을 넣으면
     * 제공업체가 한 말처럼 보이므로 HTTP 상태를 적는다.
     */
    @Test fun theProviderSaidSlotNeverHoldsMikasOwnSentence() {
        val said = ModelError.ModelNotAvailable("modelQ", "saidW", 403)
        val silent = ModelError.ModelNotAvailable("modelQ", "", 403)
        val unknown = ModelError.ModelNotAvailable("modelQ")
        withTexts(ResFileTexts.korean) {
            assertEquals("saidW", providerSaid(said))
            assertEquals("HTTP 403", providerSaid(silent))
            assertEquals(ErrorReason.ofModel(unknown), providerSaid(unknown))
            assertFalse(han.containsMatchIn(providerSaid(unknown)))
        }
        // 중국어 화면은 원본과 같다: 서버가 한 말, 없으면 오류가 가진 글자
        withTexts(ResFileTexts.chinese) {
            assertEquals("saidW", providerSaid(said))
            assertEquals(silent.message, providerSaid(silent))
            assertEquals(unknown.message, providerSaid(unknown))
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
