// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.calls

import org.junit.Assert.*
import org.junit.Test

class CallPolicyTest {
    @Test fun blocksControlCodesAndNeverStripsDialingSyntax() {
        listOf("112", "911", "*#06#", "**21*123456789#", "123456789,22", "123456789;22", "tel:123456789",
            "123456789p1", "%2a123456789", "+1+5551234567").forEach {
            assertNull(it, CallPolicy.outgoingNumber(it))
        }
        assertEquals("+15551234567", CallPolicy.outgoingNumber(" +1 (555) 123-4567 "))
    }

    @Test fun allowlistFailsClosedAndOnlyExplicitAllAllowsHiddenCallers() {
        val config = CallConfig(enabled = true, autoAnswer = true, credentialsConfigured = true, audioVerified = true)
        assertFalse(CallPolicy.callerAllowed(config, "15551234567"))
        assertFalse(CallPolicy.callerAllowed(config, null))
        val restricted = config.copy(allowedIncomingNumbers = setOf("+15551234567"))
        assertTrue(CallPolicy.callerAllowed(restricted, "+1 (555) 123-4567"))
        assertFalse(CallPolicy.callerAllowed(restricted, "5551234567"))
        val all = config.copy(incomingScope = IncomingScope.ALL)
        assertTrue(CallPolicy.callerAllowed(all, null))
        assertFalse(CallPolicy.callerAllowed(all.copy(autoAnswer = false), null))
        assertFalse(CallPolicy.callerAllowed(all.copy(credentialsConfigured = false), null))
        assertFalse(CallPolicy.callerAllowed(all.copy(audioVerified = false), null))
    }

    @Test fun requiresExplicitSelectionOnMultiSimDevices() {
        val sim1 = CallSim("1", "SIM 1", true)
        val sim2 = CallSim("2", "SIM 2", false)
        assertEquals(sim1, CallPolicy.chooseSim(listOf(sim1), null))
        assertNull(CallPolicy.chooseSim(listOf(sim1, sim2), null))
        assertEquals(sim1, CallPolicy.chooseSim(listOf(sim1, sim2), "default"))
        assertEquals(sim2, CallPolicy.chooseSim(listOf(sim1, sim2), "2"))
        assertNull(CallPolicy.chooseSim(listOf(sim1.copy(isDefault = false), sim2), "default"))
        assertNull(CallPolicy.chooseSim(listOf(sim1), "missing"))
    }

    @Test fun mainlandMobileAllowlistAcceptsOnlyCompleteEquivalentNumbers() {
        val local = "13800138000"
        val enabled = CallConfig(enabled = true, autoAnswer = true, credentialsConfigured = true, audioVerified = true)
        for (allowed in listOf(local, "+8613800138000", "008613800138000")) {
            val config = enabled.copy(allowedIncomingNumbers = setOf(allowed))
            assertTrue(CallPolicy.callerAllowed(config, local))
            assertTrue(CallPolicy.callerAllowed(config, "+86 138 0013 8000"))
            assertTrue(CallPolicy.callerAllowed(config, "0086-138-0013-8000"))
            assertFalse(CallPolicy.callerAllowed(config, "800138000"))
            assertFalse(CallPolicy.callerAllowed(config, "8613800138000"))
            assertFalse(CallPolicy.callerAllowed(config, "+113800138000"))
            assertFalse(CallPolicy.callerAllowed(config, "13800138001"))
        }
        val all = enabled.copy(incomingScope = IncomingScope.ALL)
        assertFalse(CallPolicy.callerAllowed(all, "*#06#"))
        assertFalse(CallPolicy.callerAllowed(all, "13800138000;22"))
    }

    @Test fun delayedStartupCannotAuthorizeAnExistingCallOrBroadenItsPolicy() {
        val number = "13800138000"
        val ready = CallConfig(enabled = true, autoAnswer = true, credentialsConfigured = true,
            audioVerified = true, allowedIncomingNumbers = setOf("+8613800138000"))
        assertTrue(CallPolicy.canStartAutoAnswer(ready, ready, number, CallPolicy.AUTO_START_WINDOW_MS))
        assertFalse(CallPolicy.canStartAutoAnswer(ready, ready, number, CallPolicy.AUTO_START_WINDOW_MS + 1))
        assertFalse(CallPolicy.canStartAutoAnswer(ready.copy(autoAnswer = false), ready, number, 100L))
        assertFalse(CallPolicy.canStartAutoAnswer(ready.copy(allowedIncomingNumbers = emptySet()), ready, number, 100L))
        assertFalse(CallPolicy.canStartAutoAnswer(ready, ready.copy(allowedIncomingNumbers = emptySet()), number, 100L))
        assertFalse(CallPolicy.canStartAutoAnswer(ready, ready.copy(audioMode = CallAudioMode.REDIRECT), number, 100L))
    }

    @Test fun bypassWinsOverBothAllowAllAndExplicitAllowlist() {
        val ready = CallConfig(enabled = true, autoAnswer = true, credentialsConfigured = true, audioVerified = true,
            allowedIncomingNumbers = setOf("13800138000", "028-8123-4567"),
            bypassIncomingNumbers = setOf("+86 138 0013 8000", "0086 28 8123 4567"))
        for (scope in listOf(IncomingScope.LIST, IncomingScope.ALL)) {
            val config = ready.copy(incomingScope = scope)
            for (number in listOf("13800138000", "008613800138000", "+8613800138000", "02881234567", "+862881234567")) {
                assertTrue(CallPolicy.isBypassed(config, number))
                assertFalse(CallPolicy.callerAllowed(config, number))
            }
        }
        for (number in listOf(null, "800138000", "81234567", "+113800138000", "13800138001")) {
            assertFalse(CallPolicy.isBypassed(ready, number))
        }
        assertTrue(CallPolicy.callerAllowed(ready.copy(incomingScope = IncomingScope.ALL), "13800138001"))
    }

    @Test fun pauseExpiresForNewCallsWithoutAnsweringCallsThatArrivedDuringIt() {
        val deadline = 100_000L
        val paused = CallConfig(enabled = true, autoAnswer = true, credentialsConfigured = true, audioVerified = true,
            incomingScope = IncomingScope.ALL, autoAnswerPausedUntilMs = deadline)
        val resumed = paused.copy(autoAnswerPausedUntilMs = null)
        assertEquals(1L, CallPolicy.autoAnswerPauseRemainingMs(paused, deadline - 1L))
        assertEquals(0L, CallPolicy.autoAnswerPauseRemainingMs(paused, deadline))
        assertFalse(CallPolicy.callerAllowed(paused, null, deadline - 1L))
        assertTrue(CallPolicy.callerAllowed(paused, null, deadline))
        assertFalse(CallPolicy.canStartAutoAnswer(paused, resumed, null, 1L, nowMs = deadline))
        assertFalse(CallPolicy.canStartAutoAnswer(resumed, paused, null, 1L, nowMs = deadline - 1L))
        assertTrue(CallPolicy.canStartAutoAnswer(paused, paused, null, 1L, nowMs = deadline + 1L))
    }

    @Test fun ownerRulesArePassedAsAnExplicitSectionOfTheBoundedCallPrompt() {
        val ownerRules = "仅在来电者说包裹到了时，请对方留下取件地点。"
        val prompt = CallPolicy.prompt("确认对方称呼。", CallDirection.INCOMING, ownerRules)
        assertTrue(prompt.indexOf("不得索取或透露密码") in 0 until prompt.indexOf(ownerRules))
        assertTrue(prompt.contains("机主明确保存的通话规则"))
        assertTrue(prompt.contains("确认对方称呼。"))
        assertFalse(CallPolicy.prompt("", CallDirection.INCOMING).contains("机主明确保存的通话规则"))
    }

    @Test fun legacyGreetingMigratesOnlyTheExactOldDefault() {
        val legacyDefault = "您好，我是 Mika 的 AI 电话助手。请问有什么需要我转告？"
        val customWithOldName = "您好，我是 Mika 的 AI 电话助手。请留下可回拨的时间。"
        val currentDefault = "您好，我是 Mika AI 电话助手。请问有什么需要我转告？"
        assertEquals(currentDefault, CallConfig().greeting)
        assertEquals(currentDefault, CallPolicy.migrateDefaultGreeting(legacyDefault))
        assertEquals(currentDefault, CallPolicy.spokenGreeting(legacyDefault, hasTask = false))
        assertEquals(customWithOldName, CallPolicy.migrateDefaultGreeting(customWithOldName))
        assertEquals(customWithOldName, CallPolicy.spokenGreeting(customWithOldName, hasTask = false))
        assertEquals("您好，我是 Mika AI 电话助手。请问现在方便通话吗？",
            CallPolicy.spokenGreeting(currentDefault, hasTask = true))
    }

    @Test fun explicitGreetingIsUsedExactlyAndBlankMeansSilence() {
        for (hasTask in listOf(false, true)) {
            assertEquals("你好", CallPolicy.spokenGreeting("你好", hasTask))
            assertEquals("", CallPolicy.spokenGreeting("", hasTask))
            assertEquals("", CallPolicy.spokenGreeting(" \n\t", hasTask))
        }
    }

    @Test fun dialogueDoesNotDemandAnotherIntroductionAfterTheConfiguredGreeting() {
        for (direction in CallDirection.entries) {
            val prompt = CallPolicy.prompt("你好", direction)
            assertTrue(prompt.contains("你好"))
            assertFalse(prompt.contains("通话开始时明确说明自己是 AI"))
            assertFalse(prompt.contains("Flash phone"))
            assertTrue(prompt.contains("只有对方直接问接话者的身份"))
            assertTrue(prompt.contains("‘喂，能听到吗’，只答‘能听到，您说’"))
            assertFalse(prompt.contains("你是 AI 电话助手"))
        }
    }

    @Test fun explicitSimOverridesPreferenceAndMissingPreferenceNeverFallsBack() {
        val first = CallSim("sim-1", "SIM 1", true)
        val second = CallSim("sim-2", "SIM 2", false)
        val both = listOf(first, second)
        assertEquals(second, CallPolicy.chooseOutgoingSim(both, null, second.id))
        assertEquals(first, CallPolicy.chooseOutgoingSim(both, first.id, second.id))
        assertEquals(first, CallPolicy.chooseOutgoingSim(both, "default", second.id))
        assertEquals(first, CallPolicy.chooseOutgoingSim(both, "default", "sim-404"))
        assertNull(CallPolicy.chooseOutgoingSim(listOf(first), null, second.id))
        assertNull(CallPolicy.chooseOutgoingSim(both, "sim-404", second.id))
        assertNull(CallPolicy.chooseOutgoingSim(both, null, null))
    }

    @Test fun capturesAppOpBaselineWithoutGuessingOnUnknownOutput() {
        assertEquals("default", CallPolicy.previousAppOpMode("No operations.\n"))
        assertEquals("default", CallPolicy.previousAppOpMode("No operations.\nDefault mode: default\n"))
        assertNull(CallPolicy.previousAppOpMode("No operations.\nDefault mode: allow"))
        assertNull(CallPolicy.previousAppOpMode("No operations.\nPermission denial"))
        assertEquals("allow", CallPolicy.previousAppOpMode("MANAGE_ONGOING_CALLS: allow; time=1s"))
        assertEquals("ignore", CallPolicy.previousAppOpMode("Uid mode: MANAGE_ONGOING_CALLS: ignore"))
        assertNull(CallPolicy.previousAppOpMode("Permission denial"))
        assertNull(CallPolicy.previousAppOpMode("Uid mode: MANAGE_ONGOING_CALLS: deny\nMANAGE_ONGOING_CALLS: allow"))
    }

    @Test fun callSecondsClampKeepsZeroAsUnlimited() {
        assertEquals(0, CallPolicy.clampCallSeconds(0))
        assertEquals(0, CallPolicy.clampCallSeconds(-5))
        assertEquals(15, CallPolicy.clampCallSeconds(5))
        assertEquals(120, CallPolicy.clampCallSeconds(120))
        assertEquals(CallPolicy.MAX_SECONDS, CallPolicy.clampCallSeconds(9999))
    }

    @Test fun defaultCallSecondsIsTenMinutes() {
        assertEquals(600, CallPolicy.DEFAULT_SECONDS)
        assertEquals(600, CallConfig().maxCallSeconds)
    }

    @Test fun closingLineIsRecognizedAsAnAssistantClosing() {
        assertTrue(CallFarewellPolicy.isAssistantClosing(CallPolicy.CLOSING_LINE))
    }

    @Test fun closingDelayOnlyWhenItFitsBeforeTheCap() {
        assertNull(CallPolicy.closingDelayMs(null))
        assertNull(CallPolicy.closingDelayMs(10_000))
        assertEquals(5_000L, CallPolicy.closingDelayMs(CallPolicy.CLOSING_LEAD_MS + 5_000L))
    }

    @Test fun promptUsesUserLanguageWhenNonChinese() {
        val enPrompt = CallPolicy.prompt("", CallDirection.OUTGOING, languageTag = "en")
        assertTrue(enPrompt.contains("Default spoken language for this call is English"))
        assertFalse(enPrompt.contains("使用简短、自然的中文"))

        val zhPrompt = CallPolicy.prompt("", CallDirection.OUTGOING, languageTag = "zh-CN")
        assertTrue(zhPrompt.contains("使用简短、自然的中文"))
    }

    @Test fun koreanCallsAddKoreanPhoneEtiquetteOnlyForKorean() {
        val marker = "Korean phone etiquette"
        CallDirection.entries.forEach { direction ->
            listOf("ko", "ko-KR").forEach { tag ->
                val prompt = CallPolicy.prompt("", direction, languageTag = tag)
                assertTrue("$tag $direction", prompt.contains(marker))
                assertTrue(prompt.contains("Default spoken language for this call is Korean"))
                listOf("존댓말", "반말", "여보세요", "삼만 오천 원", "네, 알겠습니다. 안녕히 계세요.").forEach {
                    assertTrue(it, prompt.contains(it))
                }
                // "여보세요"만 들렸을 때: 받은 전화는 말씀하시라고 받고, 건 전화는 짧게 인사하고 바로 용건을 말한다.
                // 건 전화에서 "말씀하세요"라고 하면 원본 지침의 "상대에게 용건을 되묻지 말 것"과 어긋난다
                if (direction == CallDirection.OUTGOING) {
                    assertTrue("$tag $direction", prompt.contains("네, 안녕하세요"))
                    assertTrue("$tag $direction", prompt.contains("go straight on to why you are calling"))
                    assertFalse("$tag $direction", prompt.contains("네, 말씀하세요"))
                } else {
                    assertTrue("$tag $direction", prompt.contains("네, 말씀하세요"))
                    assertFalse("$tag $direction", prompt.contains("네, 안녕하세요"))
                }
            }
            // 다른 언어 지침에는 붙지 않는다
            listOf(null, "zh-CN", "zh-Hant", "en", "ja", "es").forEach { tag ->
                val prompt = CallPolicy.prompt("", direction, languageTag = tag)
                assertFalse("$tag $direction", prompt.contains(marker))
                assertFalse("$tag $direction", prompt.contains("여보세요"))
            }
        }
    }

    @Test fun spokenGreetingUsesEnglishFallbackForNonChineseLocale() {
        val enGreeting = CallPolicy.spokenGreeting(CallPolicy.DEFAULT_GREETING, hasTask = true, languageTag = "en")
        assertTrue(enGreeting.contains("Hello, I'm Mika"))
        val zhGreeting = CallPolicy.spokenGreeting(CallPolicy.DEFAULT_GREETING, hasTask = true, languageTag = "zh-CN")
        assertEquals(CallPolicy.TASK_GREETING, zhGreeting)
    }

    @Test fun nonChinesePromptHasNoChineseOutsideUserText() {
        val cjk = Regex("[\\u3000-\\u30ff\\u3400-\\u9fff\\uff00-\\uffef]")
        val task = CallTaskBrief(goal = "预约周五晚上七点", questions = listOf("有没有包间"), context = "两位", constraints = "不付定金")
        val userText = listOf(task.goal, task.questions.single(), task.context, task.constraints, "确认对方称呼。", "保存的规则")
        listOf("en", "ja", "ko", "es", "pt", "ru", "ar", "fa", "id", "tr", "vi").forEach { tag ->
            CallDirection.entries.forEach { direction ->
                listOf(null, task).forEach { brief ->
                    var prompt = CallPolicy.prompt("确认对方称呼。", direction, "保存的规则", brief, languageTag = tag) +
                        CallRuntime.phoneDtmfPrompt(tag)
                    userText.forEach { prompt = prompt.replace(it, "") }
                    assertNull("$tag $direction ${brief != null}: $prompt", cjk.find(prompt))
                }
            }
            assertNull(tag, cjk.find(VolcRealtimeProtocol.phoneTools(tag).toString()))
        }
    }

    @Test fun chineseCallsKeepChineseDtmfInstructions() {
        assertTrue(CallRuntime.phoneDtmfPrompt(null).contains("遇到电话语音菜单时"))
        assertTrue(CallRuntime.phoneDtmfPrompt("zh-Hans").contains("遇到电话语音菜单时"))
        assertTrue(VolcRealtimeProtocol.phoneTools("zh-Hant").toString().contains("发送真正的电话DTMF按键"))
        assertTrue(VolcRealtimeProtocol.phoneTools().toString().contains("按顺序发送的电话按键"))
        assertFalse(CallPolicy.prompt("", CallDirection.OUTGOING, languageTag = "zh-Hans").contains("CRITICAL LANGUAGE RULE"))
    }

    @Test fun koreanNumbersMatchAcrossNationalAndInternationalForms() {
        fun kr(number: String) = CallPolicy.incomingMatchKeyIn("KR", number)
        // 휴대전화: 국내 표기, +82, 0082, +82 뒤에 0을 남긴 표기가 모두 같은 번호다
        for (form in listOf("010-1234-5678", "01012345678", "+82 10-1234-5678", "0082 10 1234 5678", "+82 010-1234-5678")) {
            assertEquals(form, "+821012345678", kr(form))
        }
        // 유선·070·안심번호
        assertEquals(kr("+82 2-345-6789"), kr("02-345-6789"))
        assertEquals(kr("+82 31 234 5678"), kr("031-234-5678"))
        assertEquals(kr("+82 70-1234-5678"), kr("070-1234-5678"))
        assertEquals(kr("+82 507-1234-5678"), kr("0507-1234-5678"))
        // 다른 번호와는 같지 않다. 대표번호(1588)와 짧은 번호는 그대로 둔다
        assertNotEquals(kr("010-1234-5678"), kr("010-1234-5679"))
        assertEquals("15881234", kr("1588-1234"))
        assertEquals("114", kr("114"))
        // 국가번호가 붙은 중국 번호는 한국 지역에서도 중국 번호다
        assertEquals("+8613800138000", kr("+86 138 0013 8000"))
    }

    /** 0으로 시작하는 국내 번호는 지역이 한국일 때만 한국 번호로 본다. 국가번호가 붙으면 어디서든 한국 번호다. */
    @Test fun nationalNumbersFollowTheRegion() {
        // 「010-1234-5678」: 한국에서는 휴대전화, 중국에서는 베이징 유선
        assertEquals("+821012345678", CallPolicy.incomingMatchKeyIn("KR", "010-1234-5678"))
        assertEquals("+861012345678", CallPolicy.incomingMatchKeyIn("CN", "010-1234-5678"))
        assertEquals("+821012345678", CallPolicy.incomingMatchKeyIn("CN", "+82 10 1234 5678"))
        assertEquals("+821012345678", CallPolicy.incomingMatchKeyIn("US", "+82 010 1234 5678"))
        // 허용 목록 비교도 같은 지역 규칙을 탄다
        val saved = CallPolicy.region
        try {
            CallPolicy.region = { "KR" }
            val config = CallConfig(enabled = true, autoAnswer = true, credentialsConfigured = true, audioVerified = true,
                incomingScope = IncomingScope.LIST, allowedIncomingNumbers = setOf("010-1234-5678"), bypassIncomingNumbers = setOf("+82 2 345 6789"))
            assertTrue(CallPolicy.callerAllowed(config, "+821012345678"))
            assertFalse(CallPolicy.callerAllowed(config, "+821012345679"))
            assertTrue(CallPolicy.isBypassed(config, "023456789"))
        } finally {
            CallPolicy.region = saved
        }
    }
}
