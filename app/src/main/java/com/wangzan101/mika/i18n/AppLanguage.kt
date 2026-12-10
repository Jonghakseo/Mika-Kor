// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.i18n

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.icu.util.ULocale
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * Language of the app UI: follow the system, or one of the languages below. English is the default in resources (`values/`), Simplified Chinese is in `values-zh/`, Traditional Chinese in `values-b+zh+Hant/`,
 * Arabic in `values-ar/`, and every other language in `values-<language>/` (Indonesian keeps Android's old code, `values-in/`). Android picks resources by language and script,
 * so with "Follow system", the system language is shown if it has a translation, otherwise English; any string a language is missing is also shown in English.
 *
 * From Android 13 the system's "App languages" setting handles it (LocaleManager): the system remembers the choice, applies it to the whole process and recreates the UI;
 * "App languages" in system settings and the switch here are the same value. Android 11 and 12 don't have it, so it is stored locally here,
 * applied to the UI Context through [wrap] and to text lookups outside the UI through [resources], and the current screen is recreated after a change.
 */
enum class AppLanguage(val tag: String?, val speechTag: String?) {
    System(null, null),
    SimplifiedChinese("zh-Hans", "zh-CN"),
    TraditionalChinese("zh-Hant", "zh-TW"),
    Arabic("ar", "ar-MA"),
    Persian("fa", "fa-IR"),
    English("en", "en-US"),
    Japanese("ja", "ja-JP"),
    Korean("ko", "ko-KR"),
    Spanish("es", "es-ES"),
    Portuguese("pt", "pt-BR"),
    Russian("ru", "ru-RU"),
    Indonesian("id", "id-ID"),
    Turkish("tr", "tr-TR"),
    Vietnamese("vi", "vi-VN");

    /** Language code (without script or region); null when following the system. */
    val language: String? get() = tag?.let { Locale.forLanguageTag(it).language.let(::modernCode) }

    companion object {
        private const val PREFS = "app_language"
        private const val KEY_TAG = "tag"
        private const val KEY_PROMPTED = "language_prompted"

        /** Whether the first-run/update language choice prompt has already been shown to the user. */
        fun hasPrompted(context: Context): Boolean =
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_PROMPTED, false)

        /** Marks it as prompted or set, so the question no longer pops up on its own. */
        fun markPrompted(context: Context) {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_PROMPTED, true).apply()
        }

        /** The language chosen on Android 12 and earlier; null means follow the system. Read once per process, updated on change. */
        @Volatile
        private var legacyTag: String? = null
        @Volatile
        private var legacyLoaded = false

        /** Resources built for the chosen language on Android 12 and earlier; they change along with the language. */
        @Volatile
        private var cached: Pair<String, Resources>? = null

        private val systemManaged get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

        fun current(context: Context): AppLanguage = fromTag(
            if (systemManaged) {
                context.getSystemService(LocaleManager::class.java).applicationLocales.takeUnless { it.isEmpty }?.get(0)?.toLanguageTag()
            } else {
                legacy(context)
            },
        )

        /**
         * The language actually in effect: a chosen language is returned directly; when following the system, the system's current language is mapped to one of the supported ones
         * (Chinese split into Simplified/Traditional by script, unsupported ones fall back to English). For places that need a definite language tag, such as writing standing notes in the UI or language instructions,
         * but cannot get an explicit choice from the user, so that "Follow system" is not taken to mean Chinese.
         */
        fun resolved(context: Context): AppLanguage {
            val cur = current(context)
            if (cur != System) return cur
            return fromTag(Locale.getDefault().toLanguageTag())
        }

        /** Which entry a language tag maps to: see [fromTag]; when the tag has no script, it is filled in with ICU's usual one. */
        fun fromTag(tag: String?): AppLanguage = fromTag(tag) { ULocale.addLikelySubtags(ULocale.forLanguageTag(it)).script }

        /**
         * Chinese is split by script: Hant, written or filled in by [likelyScript], is Traditional Chinese, any other Chinese is Simplified Chinese;
         * other languages match an entry by language code (region ignored), and those that match none are English. zh-Hans stored when "Chinese" was chosen in the past is still Simplified Chinese.
         */
        internal fun fromTag(tag: String?, likelyScript: (String) -> String): AppLanguage {
            if (tag.isNullOrEmpty()) return System
            val l = Locale.forLanguageTag(tag)
            val code = modernCode(l.language)
            if (code == "zh") return if (l.script.ifEmpty { likelyScript(tag) } == "Hant") TraditionalChinese else SimplifiedChinese
            return entries.firstOrNull { it.tag != null && it.language == code } ?: English
        }

        /** On Android, java.util.Locale still gives a few languages their old codes (Indonesian is in, Hebrew is iw...); normalize to the current codes before comparing. */
        internal fun modernCode(language: String): String = when (language) {
            "in" -> "id"
            "iw" -> "he"
            "ji" -> "yi"
            else -> language
        }

        /** Changes the language and recreates the UI. From Android 13 it is handed to the system (which recreates on its own); before that it is stored locally and the screen of [context] is recreated. */
        fun set(context: Context, language: AppLanguage) {
            markPrompted(context)
            if (systemManaged) {
                context.getSystemService(LocaleManager::class.java).applicationLocales =
                    language.tag?.let(LocaleList::forLanguageTags) ?: LocaleList.getEmptyLocaleList()
                return
            }
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_TAG, language.tag).commit()
            legacyTag = language.tag
            legacyLoaded = true
            cached = null
            applyDefaultLocale(context)
            context.activity()?.recreate()
        }

        /** When restoring a backup, writes the backup's language tag back to the system (Android 13+), or clears the in-memory cache so the old setting is read again on the next launch. */
        fun restoreTag(context: Context, tag: String?) {
            if (systemManaged) {
                context.getSystemService(LocaleManager::class.java).applicationLocales =
                    tag?.let(LocaleList::forLanguageTags) ?: LocaleList.getEmptyLocaleList()
                return
            }
            legacyLoaded = false
            cached = null
        }

        /** Called at app startup: on Android 12 and earlier, when a language is chosen, also switches the process's default Locale (date and number formats) to it. */
        fun applyDefaultLocale(context: Context) {
            if (systemManaged) return
            val locales = legacyLocales(context) ?: Resources.getSystem().configuration.locales
            Locale.setDefault(locales[0])
        }

        /** A Context with the app language applied: used in an Activity's attachBaseContext and in places that build UI outside an Activity. Returned as is from Android 13. */
        fun wrap(base: Context): Context {
            val locales = legacyLocales(base) ?: return base
            return base.createConfigurationContext(Configuration().apply { setLocales(locales) })
        }

        /**
         * Resources for text lookups outside the UI: they follow the app language. From Android 13 a separate copy is also built from the app language the system remembers,
         * rather than using the Application's resources directly: when the process was not started normally by the system for the app (such as a test launch), those resources are still in the system language.
         */
        fun resources(app: Context): Resources {
            val tag = if (systemManaged) {
                app.getSystemService(LocaleManager::class.java).applicationLocales.takeUnless { it.isEmpty }?.toLanguageTags()
            } else {
                legacy(app)
            }
            if (tag == null) return app.resources
            cached?.takeIf { it.first == tag }?.let { return it.second }
            val r = app.createConfigurationContext(Configuration().apply { setLocales(LocaleList.forLanguageTags(tag)) }).resources
            cached = tag to r
            return r
        }

        private fun legacyLocales(context: Context): LocaleList? =
            if (systemManaged) null else legacy(context)?.let(LocaleList::forLanguageTags)

        private fun legacy(context: Context): String? {
            if (!legacyLoaded) {
                legacyTag = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_TAG, null)
                legacyLoaded = true
            }
            return legacyTag
        }

        private fun Context.activity(): Activity? {
            var c: Context? = this
            while (c is ContextWrapper) {
                if (c is Activity) return c
                c = c.baseContext
            }
            return null
        }
    }
}
