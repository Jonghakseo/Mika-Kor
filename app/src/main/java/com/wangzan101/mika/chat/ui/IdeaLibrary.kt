// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui

import android.content.Context
import org.json.JSONObject
import java.util.Locale
import kotlin.random.Random

/**
 * Example library of empty conversations (`assets/chat/empty_ideas.json`). One set per UI language:
 * a Chinese UI uses the set of apps from China (in Simplified and Traditional spellings), other languages use the set of overseas apps, with text in that language.
 * Each entry is bound to a specific app's package name, shown only when installed on the phone, with that app's own icon.
 * 한국어 화면은 한국 앱 세트(`ko`)를 먼저 쓰고, 이어서 해외 앱 세트의 한국어 문구를 쓴다(유튜브·인스타그램 같은 앱도 많이 쓴다).
 */
internal object IdeaLibrary {
    private const val ASSET_PATH = "chat/empty_ideas.json"

    /** An example: scene (food, shopping…, only used to spread out similar ones), package names that can handle it (the first installed one in order is taken), and the text. */
    data class Entry(val scene: String, val packages: List<String>, val text: String)

    @Volatile private var cached: JSONObject? = null

    private fun root(context: Context): JSONObject =
        cached ?: JSONObject(context.assets.open(ASSET_PATH).use { it.readBytes().toString(Charsets.UTF_8) }).also { cached = it }

    /** Showcase example: one that can go in the row under the greeting. Ones like collecting coins or checking in (perk) are not showcased and appear only in the row after tapping the composer. */
    fun isHero(entry: Entry): Boolean = entry.scene != "perk"

    /**
     * Background-only apps in the nebula: those appearing in either example library, plus common popular apps from the `background` list.
     * Picks only from this list, without showing just any app installed on the phone (banking or medical apps should not appear on the home page).
     */
    fun knownPackages(context: Context): List<String> = runCatching {
        val root = root(context)
        val out = LinkedHashSet<String>()
        listOf("zh", "intl", "ko").forEach { set ->
            val list = root.getJSONArray(set)
            for (i in 0 until list.length()) list.getJSONObject(i).getJSONArray("packages").let { a -> for (j in 0 until a.length()) out += a.getString(j) }
        }
        root.optJSONObject("background")?.let { bg ->
            bg.keys().forEach { k -> bg.getJSONArray(k).let { a -> for (j in 0 until a.length()) out += a.getString(j) } }
        }
        out.toList()
    }.getOrDefault(emptyList())

    fun load(context: Context, locale: Locale): List<Entry> = runCatching {
        val root = root(context)
        setsFor(locale).flatMap { (set, key) ->
            val list = root.getJSONArray(set)
            (0 until list.length()).mapNotNull { i ->
                val e = list.getJSONObject(i)
                val texts = e.getJSONObject("text")
                val text = texts.optString(key).ifEmpty { texts.optString(if (set == "zh") "zh-Hans" else "en") }
                val pkgs = e.getJSONArray("packages").let { a -> (0 until a.length()).map(a::getString) }
                text.takeIf { it.isNotEmpty() }?.let { Entry(e.getString("scene"), pkgs, it) }
            }
        }
    }.getOrDefault(emptyList())

    /** 화면 언어에 쓰는 세트들(순서대로). 한국어는 한국 앱 세트 다음에 해외 앱 세트를 잇고, 그 밖에는 [setFor] 하나다. */
    internal fun setsFor(locale: Locale): List<Pair<String, String>> =
        if (locale.language == "ko") listOf("ko" to "ko", "intl" to "ko") else listOf(setFor(locale))

    /** UI language → (which set to use, which text to take). For Chinese, Simplified or Traditional is decided by script or region; the old Indonesian code in is treated as id. */
    internal fun setFor(locale: Locale): Pair<String, String> {
        val lang = locale.language.let { if (it == "in") "id" else it }
        if (lang == "zh") {
            val hant = locale.script == "Hant" || (locale.script.isEmpty() && locale.country in setOf("TW", "HK", "MO"))
            return "zh" to (if (hant) "zh-Hant" else "zh-Hans")
        }
        return "intl" to lang
    }
}
