// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * The text of the "Main model for this chat" panel (`chat_model_*`), the "Model groups" page (`models_group*`) and the fallback models (`main_fallback_*`)
 * must be translated in every non-English language: when the entry count and placeholders match but the content is the English original, [StringResourcesTest] cannot catch it,
 * and the Turkish and Persian folders once kept whole blocks in English. Entries spelled the same as English anyway are listed in [sameSpelling].
 */
class ModelPickerTranslationTest {
    private val prefixes = listOf("chat_model_", "models_group", "main_fallback_")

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

    /** Language folder/entry name: the spelling in this language is the same as English anyway. */
    private val sameSpelling = setOf(
        "values-in/models_group_edit",
    )

    private val en = ResFileTexts.english

    @Test
    fun modelPickerTextsAreTranslatedEverywhere() {
        val names = en.strings.keys.filter { name -> prefixes.any { name.startsWith(it) } }
        assertTrue(names.size > 40)
        val leftInEnglish = others.flatMap { (folder, locale) ->
            val texts = ResFileTexts(folder, locale)
            names.filter { name -> "$folder/$name" !in sameSpelling && texts.strings[name] == en.strings[name] }
                .map { name -> "$folder/$name" }
        }
        assertEquals(emptyList<String>(), leftInEnglish)
    }
}
