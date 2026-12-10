// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LeakedToolCallTest {
    // Like the real tool list, tool names that are also common words, such as wait and find, come first
    private val tools = listOf("wait", "find", "ask_user", "web_read_page", "phone_observe")

    /** An XML-style call that the server didn't parse ended up verbatim in the body text. */
    @Test fun xmlStyleCallIsFound() {
        val text = "<tool_call>\n<function=ask_user>\n<parameter=question>\n想先确认一下:是要开户,还是了解集合竞价?\n</parameter>\n</function>\n</tool_call>"
        assertEquals("ask_user", LeakedToolCall.find(text, tools))
    }

    @Test fun jsonStyleCallIsFound() {
        val text = "<tool_call>\n{\"name\": \"web_read_page\", \"arguments\": {}}\n</tool_call>"
        assertEquals("web_read_page", LeakedToolCall.find(text, tools))
    }

    @Test fun otherMarkersAreFound() {
        assertEquals("phone_observe", LeakedToolCall.find("[TOOL_CALLS][{\"name\": \"phone_observe\", \"arguments\": {}}]", tools))
        assertEquals("phone_observe", LeakedToolCall.find("<｜tool▁calls▁begin｜><｜tool▁call▁begin｜>function<｜tool▁sep｜>phone_observe", tools))
    }

    /** The user asked about exactly these formats: the answer mentions the markup but none of this run's tools, so it is a normal answer. */
    @Test fun markupWithoutAKnownToolIsNotALeak() {
        assertNull(LeakedToolCall.find("有的模型写工具调用时用 `<tool_call>` 包起来,里面是 `<function=名字>`。", tools))
    }

    /** The answer mentions a tool name (for example explaining what it did) without call markup; that doesn't count either. */
    @Test fun toolNameWithoutMarkupIsNotALeak() {
        assertNull(LeakedToolCall.find("我用 phone_observe 看过屏幕,安卓版本是 14。", tools))
    }

    /** Common words sharing a tool's name (wait, find) in the text before the marker don't count: what is reported is the tool actually called after the marker. */
    @Test fun toolNameIsTakenAfterTheMarker() {
        val text = "Wait, let me find the page first.\n<tool_call>\n<function=web_read_page>\n</function>\n</tool_call>"
        assertEquals("web_read_page", LeakedToolCall.find(text, tools))
    }

    /** When a tool name is only part of another word, the tool doesn't count as mentioned. */
    @Test fun toolNameMustBeAWholeWord() {
        assertNull(LeakedToolCall.find("<tool_call>{\"name\": \"ask_user_later\"}</tool_call>", tools))
        assertNull(LeakedToolCall.find("<tool_call>{\"name\": \"my_ask_user\"}</tool_call>", tools))
    }
}
