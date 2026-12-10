// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class IdeaLibraryTest {
    @Test fun chineseUiUsesTheDomesticSetInItsScript() {
        assertEquals("zh" to "zh-Hans", IdeaLibrary.setFor(Locale.forLanguageTag("zh-Hans")))
        assertEquals("zh" to "zh-Hans", IdeaLibrary.setFor(Locale.forLanguageTag("zh-CN")))
        assertEquals("zh" to "zh-Hant", IdeaLibrary.setFor(Locale.forLanguageTag("zh-Hant")))
        assertEquals("zh" to "zh-Hant", IdeaLibrary.setFor(Locale.forLanguageTag("zh-TW")))
    }

    @Test fun otherLanguagesUseTheOverseasSetInTheirOwnLanguage() {
        assertEquals("intl" to "en", IdeaLibrary.setFor(Locale.forLanguageTag("en-US")))
        assertEquals("intl" to "ja", IdeaLibrary.setFor(Locale.JAPAN))
        assertEquals("intl" to "id", IdeaLibrary.setFor(Locale("in", "ID")))
    }

    @Test fun koreanUiUsesTheKoreanSetThenTheOverseasSetInKorean() {
        assertEquals(listOf("ko" to "ko", "intl" to "ko"), IdeaLibrary.setsFor(Locale.KOREA))
        assertEquals(listOf("ko" to "ko", "intl" to "ko"), IdeaLibrary.setsFor(Locale.forLanguageTag("ko")))
        // 다른 언어는 전과 같이 세트 하나다
        assertEquals(listOf("intl" to "en"), IdeaLibrary.setsFor(Locale.US))
        assertEquals(listOf("zh" to "zh-Hans"), IdeaLibrary.setsFor(Locale.forLanguageTag("zh-CN")))
    }

    /** 자산 파일의 한국 앱 세트: 항목마다 장면·패키지·한국어 문구가 있고, 해외 앱 세트의 항목에도 한국어 문구가 있다. */
    @Test fun koreanSetInTheAssetIsWellFormed() {
        val root = Json.parseToJsonElement(java.io.File("src/main/assets/chat/empty_ideas.json").readText()).jsonObject
        val scenes = setOf("food", "shop", "go", "fun", "life", "social", "perk")
        val ko = root.getValue("ko").jsonArray.map { it.jsonObject }
        val seen = HashSet<String>()
        ko.forEachIndexed { i, e ->
            assertTrue("scene of #$i", e.getValue("scene").jsonPrimitive.content in scenes)
            val packages = e.getValue("packages").jsonArray.map { it.jsonPrimitive.content }
            assertTrue("packages of #$i", packages.isNotEmpty())
            for (pkg in packages) {
                assertTrue("package name $pkg", Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+").matches(pkg))
                assertTrue("$pkg appears once", seen.add(pkg))
            }
            assertTrue("korean text of #$i", e.getValue("text").jsonObject.getValue("ko").jsonPrimitive.content.any { it in '\uAC00'..'\uD7A3' })
        }
        assertTrue(ko.size >= 20)
        root.getValue("intl").jsonArray.forEachIndexed { i, e ->
            assertTrue("intl #$i has korean text", e.jsonObject.getValue("text").jsonObject["ko"]?.jsonPrimitive?.content.orEmpty().isNotEmpty())
        }
        assertTrue("ko" in root.getValue("background").jsonObject)
    }
}
