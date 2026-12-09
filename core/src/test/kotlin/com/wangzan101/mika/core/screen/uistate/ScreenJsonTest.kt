package com.wangzan101.mika.core.screen.uistate

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScreenJsonTest {
    private val box = UiElement("@e1", "checkbox", "记住我", 100, 100, listOf(0, 0, 100, 100), null, true, false, false,
        focused = true, states = setOf(UiStates.DISABLED, UiStates.CHECKED))
    private val field = UiElement("@e2", "textbox", "", 100, 300, listOf(0, 200, 100, 400), null, false, true, false, secret = true)
    private val link = UiElement("@e3", "link", "详情", 100, 500, listOf(0, 450, 100, 550), null, true, false, false, href = "/item/9")
    private val list = UiElement("@e4", "list", "", 100, 800, listOf(0, 600, 999, 999), null, false, false, true)

    private fun shot(windows: List<UiWindowTree>) =
        ScreenSnapshot("s1", null, listOf(box, field, link, list), 1000, 1000, windows = windows)

    private fun JsonObject.flag(k: String) = this[k]?.jsonPrimitive?.content

    @Test fun withoutTreeElementsCarryTheirOwnState() {
        val (els, _) = ScreenJson.elements(shot(emptyList()), 10)
        val (b, f, l, s) = els.map { it as JsonObject }
        // 状态按固定先后,不按集合里的顺序
        assertEquals(JsonArray(listOf(JsonPrimitive("checked"), JsonPrimitive("disabled"))), b["states"])
        assertEquals("true", b.flag("focused"))
        assertEquals("true", f.flag("editable")); assertEquals("true", f.flag("secret"))
        assertNull(f["states"])
        assertEquals("/item/9", l.flag("href"))
        assertEquals("true", s.flag("scrollable"))
    }

    @Test fun withTreeStateStaysInTheTree() {
        val tree = listOf(UiWindowTree(1, "application", 0, null, "com.x", true, true, emptyList()))
        val (els, _) = ScreenJson.elements(shot(tree), 10)
        for (e in els.map { it as JsonObject }) {
            for (k in listOf("states", "editable", "scrollable", "focused", "secret")) assertNull("${e["ref"]} $k", e[k])
        }
        assertEquals("/item/9", (els[2] as JsonObject).flag("href"))
    }
}
