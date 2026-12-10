// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.ui

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.UiText
import com.wangzan101.mika.i18n.UiTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import com.wangzan101.mika.chat.ui.StepRow
import com.wangzan101.mika.chat.ui.StepState

class StepRowLanguageTest {

    @Before
    fun setUp() {
        // Unit tests have no app process to install UiText.source; pin ui_locale to an English value so the default "is the UI Chinese" check is stable.
        UiText.source = object : UiTexts {
            override fun string(id: Int, args: Array<out Any?>): String =
                if (id == R.string.ui_locale) "en" else ""

            override fun plural(id: Int, count: Int, args: Array<out Any?>): String = ""
        }
    }

    @Test
    fun testShouldHideChineseReasonInNonChineseLocale() {
        assertTrue(StepRow.shouldHideRawReason("点击搜索按钮查找联系人 Ved", isChineseLocale = false))
        assertTrue(StepRow.shouldHideRawReason("在搜索框输入“ved”", isChineseLocale = false))
    }

    @Test
    fun testShouldKeepEnglishReasonInNonChineseLocale() {
        assertFalse(StepRow.shouldHideRawReason("Tap search button to find Ved", isChineseLocale = false))
        assertFalse(StepRow.shouldHideRawReason("Type \"ved\" in search box", isChineseLocale = false))
        assertFalse(StepRow.shouldHideRawReason("", isChineseLocale = false))
    }

    @Test
    fun testShouldKeepChineseReasonInChineseLocale() {
        assertFalse(StepRow.shouldHideRawReason("点击搜索按钮查找联系人 Ved", isChineseLocale = true))
    }

    @Test
    fun testShouldKeepJapaneseReasonInNonChineseLocale() {
        // Japanese intent the model wrote under a Japanese UI per the language instruction: it contains kanji and kana, is not Chinese, and must not be hidden.
        assertFalse(StepRow.shouldHideRawReason("検索ボタンをタップして連絡先を探す", isChineseLocale = false))
        assertFalse(StepRow.shouldHideRawReason("「微信」アプリを開く", isChineseLocale = false))
        // Under a Chinese UI, Japanese intent is shown as usual (a Chinese UI never hides it).
        assertFalse(StepRow.shouldHideRawReason("設定を開いてBluetoothを確認する", isChineseLocale = true))
    }

    @Test
    fun testShouldHideKanjiOnlyReasonInNonChineseLocale() {
        // Text of kanji only with no kana can't be told apart from Chinese, so a non-Chinese UI still falls back (a remaining limitation, asserted truthfully).
        assertTrue(StepRow.shouldHideRawReason("設定確認", isChineseLocale = false))
    }

    @Test
    fun testStepRowTextFallback() {
        // When the UI language is English (ui_locale=en installed above), Chinese intent output by the model falls back to the localized title.
        val rowFallback = StepRow(
            step = 1,
            title = "Tap · WeChat",
            subtitle = "",
            state = StepState.Ok,
            reason = "点击“微信”应用图标",
        )
        assertEquals("Tap · WeChat", rowFallback.text)

        // When the model writes its intent in English, it is always shown directly.
        val rowEnglish = StepRow(
            step = 1,
            title = "Tap · WeChat",
            subtitle = "",
            state = StepState.Ok,
            reason = "Tap \"WeChat\" icon to open app",
        )
        assertEquals("Tap \"WeChat\" icon to open app", rowEnglish.text)
    }

    @Test
    fun testStepRowTextShowsJapaneseReasonUnderJapaneseUi() {
        // Japanese UI (ui_locale=ja): the Japanese intent the model writes per the language instruction (including kanji) is shown directly, without falling back to the localized title.
        UiText.source = object : UiTexts {
            override fun string(id: Int, args: Array<out Any?>): String =
                if (id == R.string.ui_locale) "ja" else ""

            override fun plural(id: Int, count: Int, args: Array<out Any?>): String = ""
        }
        val row = StepRow(
            step = 1,
            title = "タップ · WeChat",
            subtitle = "",
            state = StepState.Ok,
            reason = "「微信」アプリを開く",
        )
        assertEquals("「微信」アプリを開く", row.text)
    }
}
