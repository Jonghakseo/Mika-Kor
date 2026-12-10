// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * The text of the audio card generated in this chat turn (`chat_audio`, `chat_audio_play`, `chat_audio_stop`) and of the stop button for preview / test in progress on the voice page
 * (reusing `chat_audio_stop`) must be translated in every non-English language: when the entry count and placeholders match but the content is the English original,
 * [StringResourcesTest] cannot catch it, and 9 language folders once kept Audio / Play / Stop. Entries that are spelled the same as English anyway are listed in [sameSpelling].
 */
class ChatAudioCardTranslationTest {
    private val names = listOf("chat_audio", "chat_audio_play", "chat_audio_stop")

    private val others = listOf(
        "values-zh" to Locale.SIMPLIFIED_CHINESE,
        "values-b+zh+Hant" to Locale.TRADITIONAL_CHINESE,
        "values-ja" to Locale.JAPANESE,
        "values-ko" to Locale.KOREAN,
        "values-es" to Locale.forLanguageTag("es"),
        "values-pt" to Locale.forLanguageTag("pt"),
        "values-ru" to Locale.forLanguageTag("ru"),
        "values-tr" to Locale.forLanguageTag("tr"),
        "values-ar" to Locale.forLanguageTag("ar"),
        "values-fa" to Locale.forLanguageTag("fa"),
        // The Indonesian resource folder keeps Android's old language code in
        "values-in" to Locale.forLanguageTag("id"),
        "values-vi" to Locale.forLanguageTag("vi"),
    )

    /** Language folder/entry name: the spelling in this language is the same as English anyway (Audio in Spanish and Indonesian). */
    private val sameSpelling = setOf(
        "values-es/chat_audio",
        "values-in/chat_audio",
    )

    private val en = ResFileTexts.english

    @Test
    fun chatAudioCardTextsAreTranslatedEverywhere() {
        assertTrue(names.all { it in en.strings })
        val leftInEnglish = others.flatMap { (folder, locale) ->
            val texts = ResFileTexts(folder, locale)
            names.filter { name -> "$folder/$name" !in sameSpelling && texts.strings[name] == en.strings[name] }
                .map { name -> "$folder/$name" }
        }
        assertEquals(emptyList<String>(), leftInEnglish)
    }
}
