// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.frontdesk

import com.wangzan101.mika.core.agent.Conversation
import com.wangzan101.mika.core.agent.DeskTurn
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.model.Part
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * To the user there is only Mika: text the model can read (the prompts for replies, voice calls and phone calls, the per-turn background markers, tool descriptions, the earlier turns given to a task)
 * must not use wording about the internal layers, otherwise the model would repeat it and say "handed it to the back end". The only exception is the item in the prompt that explicitly says "don't say this".
 */
class OneMikaWordingTest {
    private val inside = listOf("front desk", "frontdesk", "backend", "back end", "background task", "前台", "后台")

    private fun assertNoInsideWords(where: String, text: String) {
        val lower = text.lowercase()
        for (word in inside) assertFalse("$where 里出现了「$word」", word in lower)
    }

    /** Removes the "don't mention how it works inside" item (it has to name these words), and checks the rest as usual. */
    private fun withoutTheDontSayRule(prompt: String): String {
        val start = prompt.indexOf("- Never mention how it works inside")
        assertTrue("提示词里缺「别提内部怎么做」那一条", start >= 0)
        val end = prompt.indexOf("\n- ", start + 1).takeIf { it > 0 } ?: prompt.length
        return prompt.removeRange(start, end)
    }

    @Test fun replyPromptsSpeakAsOneMika() {
        for (spoken in listOf(false, true)) {
            val prompt = DeskPrompt.user(spoken)
            assertTrue(prompt.startsWith(if (spoken) LlmBrain.SPOKEN_STYLE else "You are Mika"))
            assertNoInsideWords("回话提示词(spoken=$spoken)", withoutTheDontSayRule(prompt))
        }
    }

    @Test fun phonePromptSpeaksAsMika() {
        assertNoInsideWords("电话提示词", DeskPrompt.phone("goal: x", "policy"))
    }

    @Test fun markersAndToolDescriptionsCarryNoInsideWords() {
        assertNoInsideWords("背景标记", LlmBrain.BACKGROUND_PREFIX)
        for (set in DeskToolSet.entries) assertNoInsideWords("工具说明 $set", DeskTools.specs(set).joinToString("\n"))
    }

    @Test fun earlierTurnsShowOnlyMika() {
        val turns = listOf(
            Turn("帮我订明天的日料", "好,我去订。", DeskTurn.STATUS, deskTasks = listOf("c1")),
            Turn("顺便查汇率", "", DeskTurn.STATUS, deskTasks = listOf("c2")),
            Turn("", "日料订好了", DeskTurn.REPORT_STATUS, deskTasks = listOf("c1")),
        )
        val text = (Conversation.context(turns)!!.parts.single() as Part.Text).text
        assertNoInsideWords("之前几轮", text)
    }

    /** The summary folded when the start of the chat page history is trimmed (see `LlmBrain`): it too says only Mika. */
    @Test fun foldedEarlierTurnsShowOnlyMika() {
        assertNoInsideWords("历史开头被截掉的几轮", LlmBrain.FOLDED_HEADER)
    }
}
