// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class NoticeShapesTest {
    private fun rec(pkg: String, title: String, text: String) = NoticeRecord("k", pkg, 1, title, text)
    private fun shaped(pkg: String, title: String, text: String) = NoticeShapes.apply(rec(pkg, title, text))

    // A QQ group notification seen on a real device: title "群名(13条新消息)" (group name (13 new messages)), body "某人: 那句话" (someone: the message)
    @Test fun qqGroup() {
        for (title in listOf("三年2班家长群(13条新消息)", "三年2班家长群", "三年2班家长群 (99条以上新消息)")) {
            val r = shaped("com.tencent.mobileqq", title, "王老师: 明天下午三点开家长会")
            assertEquals("三年2班家长群", r.title)
            assertEquals("王老师", r.sender)
            assertEquals("明天下午三点开家长会", r.text)
            assertEquals(true, r.group)
            assertEquals("王老师: 明天下午三点开家长会", r.said)
        }
        assertEquals("王老师", shaped("com.tencent.tim", "家长群(2条新消息)", "王老师: 好的").sender)
    }

    // QQ private chat: the body has no "某人: " (someone: ), and the title is the other person
    @Test fun qqPrivate() {
        val r = shaped("com.tencent.mobileqq", "张三(2条新消息)", "明天来吗")
        assertEquals("张三", r.title)
        assertNull(r.sender)
        assertEquals("明天来吗", r.text)
        assertEquals(false, r.group)
        assertEquals("明天来吗", r.said)
        // When the name carried in the body is the title's, it is also a private chat
        val same = shaped("com.tencent.mobileqq", "张三", "张三: 明天来吗")
        assertNull(same.sender)
        assertEquals("明天来吗", same.text)
        assertEquals(false, same.group)
    }

    // WeChat: body "[3条]某人: 那句话" ([3 messages]someone: the message); if someone is the title it is a private chat, otherwise a group
    @Test fun wechat() {
        val private = shaped("com.tencent.mm", "张三", "[3条]张三: 明天来吗")
        assertEquals("张三", private.title)
        assertNull(private.sender)
        assertEquals("明天来吗", private.text)
        assertEquals(false, private.group)
        val group = shaped("com.tencent.mm", "家长群", "[12条]王老师: 明天开会")
        assertEquals("王老师", group.sender)
        assertEquals("明天开会", group.text)
        assertEquals(true, group.group)
        // The first message without a count, or one without "某人: " (can't tell whether it is a group): only the count is removed, nothing else changes
        assertEquals("王老师", shaped("com.tencent.mm", "家长群", "王老师: 明天开会").sender)
        val plain = shaped("com.tencent.mm", "微信支付", "[2条]你有一笔新的收款")
        assertEquals("你有一笔新的收款", plain.text)
        assertNull(plain.sender)
        assertNull(plain.group)
    }

    // When it can't be split it stays as is: name too long, colon in the name, no space after the colon, nothing after the colon
    @Test fun textThatIsNotSomeoneSayingSomethingIsLeftAlone() {
        val pkg = "com.tencent.mobileqq"
        for (text in listOf("x".repeat(41) + ": 你好", "网址 http://a.b: 看看", "时间:明天", "王老师: ", "只有一句话")) {
            val r = shaped(pkg, "家长群", text)
            assertEquals(text, text.trim(), r.text.trim())
            assertNull(text, r.sender)
        }
    }

    // Other apps' notifications are untouched; conversation style without a conversation name (private chat) is also untouched
    @Test fun otherAppsAndMessagingStyleAreUntouched() {
        val other = rec("com.shop", "订单(2条新消息)", "客服: 已发货")
        assertSame(other, NoticeShapes.apply(other))
        val styled = NoticeRecord("k", "com.tencent.mobileqq", 1, "群(2条新消息)", "甲: 乙", listOf(NoticeMessage("甲", "乙", 1)), conversation = true)
        assertSame(styled, NoticeShapes.apply(styled))
    }

    // Conversation-style group chats (any app): the system writes the title as "conversation name: speaker" and gives the conversation name separately. The title is replaced with the conversation name; otherwise each person speaking in the same group would become another conversation
    @Test fun messagingStyleGroupsUseTheSystemsConversationName() {
        fun styled(title: String, conv: String?, group: Boolean?, sender: String) = NoticeShapes.apply(NoticeFilter.sanitize(NoticeRecord(
            "k", "org.chat.any", 1, title, "那句话", listOf(NoticeMessage(sender, "那句话", 1)), conversation = true, group = group, conversationTitle = conv)))
        val a = styled("周末爬山群: 张三", "周末爬山群", true, "张三")
        val b = styled("周末爬山群：李四", "周末爬山群", true, "李四")
        assertEquals("周末爬山群", a.title)
        assertEquals(a.title, b.title)
        assertEquals(true, a.group)
        assertEquals("张三", a.messages.single().sender)
        // The system doesn't say whether it is a group: with a conversation name it is taken as a group
        assertEquals(true, styled("周末爬山群: 张三", "周末爬山群", null, "张三").group)
        // The speaker in the title is kept, and the line shown to people and the model includes them
        assertEquals("张三", a.sender)
        assertEquals("李四", b.sender)
        assertEquals("张三: 那句话", a.said)
        assertNull(styled("周末爬山群", "周末爬山群", true, "张三").sender)
        // The speaker is the conversation name (a private chat named after the other person): not recorded separately
        assertNull(styled("张三: 张三", "张三", false, "张三").sender)
        // The system says it is not a group yet there is a conversation name: can't tell (the old form sets only the conversation name without saying it is a group, and the new form can also name private chats), so it isn't forced to be a private chat
        val unsure = styled("备注名: 张三", "备注名", false, "张三")
        assertNull(unsure.group)
        assertEquals("备注名", unsure.title)
        assertEquals(false, unsure.titleIsSpeaker)
        // A group chat with no conversation name: the title is the speaker, the conversation can't be identified, so it is noted; the title is unchanged
        val nameless = styled("张三", null, true, "张三")
        assertEquals("张三", nameless.title)
        assertTrue(nameless.titleIsSpeaker)
        assertEquals(true, nameless.group)
        // Private chat: no conversation name, the title is the other person
        val p = styled("张三", null, false, "张三")
        assertEquals("张三", p.title)
        assertEquals(false, p.group)
        // A conversation name of only whitespace and control characters counts as absent
        assertEquals("周末爬山群: 张三", styled("周末爬山群: 张三", " \u200B ", true, "张三").title)
    }

    // Known misreading (written in the docs): in a QQ private chat, when the other person sends something like "时间: 明天" (time: tomorrow), it is taken as said by someone called "时间" (time) in a group; the conversation is still attributed to the other person
    @Test fun knownMisreadKeepsTheConversation() {
        val r = shaped("com.tencent.mobileqq", "张三", "时间: 明天")
        assertEquals("张三", r.title)
        assertEquals("时间", r.sender)
    }

    // What every consumer sees after splitting: triage input, hints, digest events, the successive segments in the inbox; group ones all carry who said them, and the title is the clean conversation name
    @Test fun shapedRecordIsWhatEveryConsumerSees() {
        val r = NoticeShapes.apply(NoticeRecord("k", "com.tencent.mobileqq", 10, "家长群(3条新消息)", "王老师: 明天开会"))
        val input = NoticeTriage.buildInput(listOf(TriageItem(r)), "English")
        assertTrue(input, "家长群" in input && "王老师: 明天开会" in input && "条新消息" !in input)
        // Group chat or private chat is written for the model, outside the untrusted block
        assertTrue(input, input.lines().contains("chat: group"))
        val hints = NoticeHints()
        hints.sync(listOf(r), mapOf("k" to TriageMark.Done(10, TriageVerdict(TriageDecision.Surface, "why"))), true)
        assertEquals("家长群" to "王老师: 明天开会", hints.state.value.list.single().let { it.title to it.text })
        val buffer = LearnBuffer()
        buffer.capture(r)
        val event = buffer.begin("com.tencent.mobileqq").single()
        assertEquals("家长群" to "王老师: 明天开会", event.title to event.text)
        assertEquals(true, event.group)
        assertTrue(NoticeLearn.buildInput("com.tencent.mobileqq", listOf(event), emptyList(), "English").lines().contains("chat: group"))
        val inbox = NoticeInbox()
        inbox.add(r)
        inbox.add(NoticeShapes.apply(NoticeRecord("k", "com.tencent.mobileqq", 20, "家长群(4条新消息)", "李老师: 收到")))
        assertEquals(listOf("王老师: 明天开会", "李老师: 收到"), inbox.snapshot().history.getValue("k").map { it.text })
        assertEquals(listOf("家长群", "家长群"), inbox.snapshot().history.getValue("k").map { it.title })
        // Titles of the same group with different counts give the same contact
        assertEquals(
            ContactIdentity.of("com.tencent.mobileqq", "k", "家长群(3条新消息)")!!.id,
            ContactIdentity.of(r.packageName, r.key, r.title)!!.id,
        )
    }
}
