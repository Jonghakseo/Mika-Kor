// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice.ondevice

import com.wangzan101.mika.i18n.AppLanguage
import java.util.Locale

/** Mapping between speech recognition language tags and offline model language codes, and voice pack recommendation by UI language. */
object OnDeviceLanguage {

    /** Some models (Whisper) still use old codes: Hebrew iw, Javanese jw. */
    private val modelAliases = mapOf("he" to "iw", "jv" to "jw")

    /** The language part of a language tag (script and region removed), old codes replaced with current ones: `zh-Hans-CN` → `zh`, `in-ID` → `id`. */
    fun languagePart(speechTag: String?): String? {
        if (speechTag.isNullOrBlank()) return null
        return Locale.forLanguageTag(speechTag).language.takeIf { it.isNotEmpty() }?.let(AppLanguage::modernCode)
    }

    /** Language code for the model; returns null when the model doesn't support the language or no language is given, meaning the model decides itself. */
    fun pick(speechTag: String?, languages: List<String>): String? {
        val code = languagePart(speechTag) ?: return null
        if (code in languages) return code
        return modelAliases[code]?.takeIf { it in languages }
    }

    /** Voice pack recommended for the UI language; when following the system, [system] is converted to one of the supported UI languages (unsupported ones fall back to English). */
    fun recommended(catalog: VoicePackCatalog, app: AppLanguage, system: Locale = Locale.getDefault()): VoicePackEntry? {
        val tag = (if (app == AppLanguage.System) appLanguageFor(system) else app).tag ?: return null
        return catalog.packs.firstOrNull { tag in it.recommendedFor }
    }

    /**
     * UI language for [system], matching what [AppLanguage.resolved] gives when following the system, but needing no Context and no ICU:
     * Chinese without a script is Traditional for Taiwan, Hong Kong and Macau, Simplified otherwise.
     */
    internal fun appLanguageFor(system: Locale): AppLanguage =
        AppLanguage.fromTag(system.toLanguageTag()) { tag ->
            if (Locale.forLanguageTag(tag).country in setOf("TW", "HK", "MO")) "Hant" else "Hans"
        }
}
