// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.channel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelGroupMentionsTest {
    /** What is pasted with an @Mika in a group: code blocks carry meaning through indentation, and the leading whitespace of each stack trace line is part of the original text. */
    private val pasted = "为什么报错\n```\n    def foo():\n        return 1\n```\n    at com.foo.Bar(Bar.java:12)\n        at com.foo.Baz(Baz.java:34)"

    @Test
    fun `code blocks and indented lines keep their spaces`() {
        assertEquals(pasted, ChannelGroupMentions.extractUserIdMention("<@123> $pasted", "123"))
        assertEquals(pasted, ChannelGroupMentions.extractTelegramGroupText("@Mika_Bot $pasted", "mika_bot", isReplyToBot = false))
    }

    @Test
    fun `extra spaces inside a plain line still collapse`() {
        // Extra spaces typed in the body are still collapsed into one, the gaps around the mention are cleaned up, and leading and trailing whitespace is removed
        assertEquals("check battery", ChannelGroupMentions.extractUserIdMention("<@!123>   check   battery", "123"))
        assertEquals("check battery", ChannelGroupMentions.extractTelegramGroupText("@Mika_Bot   check   battery", "mika_bot", isReplyToBot = false))
        assertEquals("", ChannelGroupMentions.extractUserIdMention("<@123>   ", "123"))
        // Body text after the code block is handled as before
        assertEquals("```\n  a  b\n```\ncheck battery", ChannelGroupMentions.extractUserIdMention("<@123> ```\n  a  b\n```\ncheck   battery", "123"))
    }

    @Test
    fun `no mention means no message`() {
        assertNull(ChannelGroupMentions.extractUserIdMention("hello <@124>", "123"))
        assertNull(ChannelGroupMentions.extractUserIdMention("hello", null))
        assertNull(ChannelGroupMentions.extractTelegramGroupText("hello @mika_bot2", "mika_bot", isReplyToBot = false))
        // Replies to the bot's messages need no @
        assertEquals("hi there", ChannelGroupMentions.extractTelegramGroupText("hi there", "mika_bot", isReplyToBot = true))
    }

    @Test
    fun `a mention with nothing after it is bare, anything carried makes it a request`() {
        // Text from every channel goes through this after the @ is removed: only a bare @ is ignored; with text, attachments or a quote it is accepted as usual
        val bare = ChannelGroupMentions.extractUserIdMention("<@123>  ", "123")!!
        assertTrue(ChannelGroupMentions.isBareMention(bare, hasAttachments = false, quotesMessage = false))
        assertTrue(ChannelGroupMentions.isBareMention(
            ChannelGroupMentions.extractTelegramGroupText("@mika_bot", "mika_bot", isReplyToBot = false)!!,
            hasAttachments = false, quotesMessage = false))
        assertFalse(ChannelGroupMentions.isBareMention("check battery", hasAttachments = false, quotesMessage = false))
        assertFalse(ChannelGroupMentions.isBareMention(bare, hasAttachments = true, quotesMessage = false))
        assertFalse(ChannelGroupMentions.isBareMention(bare, hasAttachments = false, quotesMessage = true))
    }
}
