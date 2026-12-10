// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.user

import com.wangzan101.mika.core.screen.uistate.ScreenSnapshot
import com.wangzan101.mika.core.screen.uistate.UiElement
import com.wangzan101.mika.core.screen.uistate.VisibleTextLine
import com.wangzan101.mika.core.screen.uistate.normalize

/**
 * A piece of text in the UI that the default digital assistant receives (Android hands the foreground app's UI structure to the assistant, flattened into pieces of text):
 * [left]..[bottom] is its pixel position on screen; [secret] is a password field or the like, not collected.
 */
data class AssistText(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int, val secret: Boolean = false)

/**
 * Turn the UI structure the assistant received into text on the screen: the same scheme as the capsule screenshot ([UserScreenText.lines]), only the text comes from the UI structure the system hands to the assistant instead of the accessibility tree.
 * Pieces whose center falls off screen (list items scrolled away, other pages) don't count; [ocr] is text recognized when the structure has no text (0–999), and as with screenshots it only fills in what the structure lacks.
 */
object AssistScreenText {
    fun lines(texts: List<AssistText>, width: Int, height: Int, ocr: List<VisibleTextLine>? = null): Pair<List<ScreenLine>, Boolean> {
        val elements = texts.mapIndexedNotNull { i, t ->
            val name = t.text.trim()
            val cx = (t.left + t.right) / 2
            val cy = (t.top + t.bottom) / 2
            if (name.isEmpty() || cx !in 0 until width || cy !in 0 until height) return@mapIndexedNotNull null
            UiElement(
                ref = "@a$i", role = "text", name = name, centerX = cx, centerY = cy,
                bounds = listOf(normalize(t.left, width), normalize(t.top, height), normalize(t.right, width), normalize(t.bottom, height)),
                resourceId = null, clickable = false, editable = false, scrollable = false, secret = t.secret,
            )
        }
        return UserScreenText.lines(ScreenSnapshot("assist", null, elements, width, height), ocr)
    }
}
