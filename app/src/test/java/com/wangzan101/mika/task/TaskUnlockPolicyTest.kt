// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.telegram.TelegramChannel
import com.wangzan101.mika.wechat.WechatChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskUnlockPolicyTest {
    private val peer = ChannelPeer(WechatChannel.ID, "owner", "thread")

    /** Only channels in [unlocking] declare they can unlock, with the decision left to [check]; every other channel gives null. */
    private fun channels(vararg unlocking: String, check: (ChannelPeer) -> Boolean): (String) -> ((ChannelPeer) -> Boolean)? =
        { id -> check.takeIf { id in unlocking } }

    private val noChannel: (String) -> ((ChannelPeer) -> Boolean)? = { error("must not ask any channel") }

    @Test fun scheduledTasksKeepUnlockWithoutResolvingAnyChannel() {
        val authorized = taskUnlockAuthorization(RunOrigin.Trigger, null, channelUnlock = noChannel)
        assertTrue(requireNotNull(authorized).invoke())
    }

    @Test fun otherTaskOriginsCannotUseChannelPermission() {
        for (origin in listOf(RunOrigin.Ui, RunOrigin.Mcp, RunOrigin.Child)) {
            assertNull(taskUnlockAuthorization(origin, peer, channelUnlock = noChannel))
        }
    }

    @Test fun channelsThatDoNotDeclareUnlockNeverReadPermission() {
        val canUnlock = channels(WechatChannel.ID) { error("only the declaring channel may be asked") }
        for (candidate in listOf(null, peer.copy(channelId = "local"), peer.copy(channelId = "mcp"), peer.copy(channelId = "other"))) {
            assertNull(taskUnlockAuthorization(RunOrigin.Channel, candidate, channelUnlock = canUnlock))
        }
    }

    /** Whether a channel can unlock depends on its own declaration, not on whether its id is one of a few hard-coded values: any channel that declares it follows its own authorization. */
    @Test fun anyDeclaringChannelAuthorizesByItsOwnPermission() {
        for (id in listOf(WechatChannel.ID, TelegramChannel.ID, "future-channel")) {
            val channelPeer = ChannelPeer(id, "owner", "thread")
            val checked = mutableListOf<ChannelPeer>()
            val authorized = taskUnlockAuthorization(RunOrigin.Channel, channelPeer,
                channelUnlock = channels(id) { checked += it; true })
            assertTrue(requireNotNull(authorized).invoke())
            assertEquals(listOf(channelPeer, channelPeer), checked)
        }
    }

    @Test fun grantingPermissionLaterDoesNotChangeAManualWaitIntoAnUnlockAttempt() {
        var allowed = false
        var checks = 0
        val canUnlock = channels(WechatChannel.ID) { checks++; allowed }
        val waitingTask = taskUnlockAuthorization(RunOrigin.Channel, peer, channelUnlock = canUnlock)
        assertNull(waitingTask)
        assertEquals(1, checks)

        allowed = true
        assertNull(waitingTask)
        assertEquals(1, checks)
        val nextTask = taskUnlockAuthorization(RunOrigin.Channel, peer, channelUnlock = canUnlock)
        assertTrue(requireNotNull(nextTask).invoke())
    }

    /** Ui tasks follow the local switch: the decision lambda re-checks on every call instead of caching the value from when the run started. */
    @Test fun uiTasksFollowTheLocalUnlockSwitchInRealTime() {
        var on = true
        var checks = 0
        val authorized = requireNotNull(taskUnlockAuthorization(RunOrigin.Ui, null, localUnlockEnabled = {
            checks++
            on
        }, channelUnlock = noChannel))
        assertTrue(authorized())
        on = false
        assertFalse(authorized())
        on = true
        assertTrue(authorized())
        assertEquals(4, checks)
    }

    /** Mcp tasks follow only the remote switch: the local switch being on doesn't count; while the remote switch is on, the decision re-checks every time. */
    @Test fun mcpTasksFollowTheRemoteUnlockSwitch() {
        assertNull(taskUnlockAuthorization(RunOrigin.Mcp, null, localUnlockEnabled = { true },
            remoteUnlockEnabled = { false }, channelUnlock = noChannel))
        var on = true
        val authorized = requireNotNull(taskUnlockAuthorization(RunOrigin.Mcp, null,
            remoteUnlockEnabled = { on }, channelUnlock = noChannel))
        assertTrue(authorized())
        on = false
        assertFalse(authorized())
    }

    @Test fun childTasksStayUnauthorizedWhateverTheSwitchesSay() {
        assertNull(taskUnlockAuthorization(RunOrigin.Child, null, localUnlockEnabled = { true },
            remoteUnlockEnabled = { true }, channelUnlock = noChannel))
    }

    @Test fun authorizedChannelTaskRechecksItsPeerAfterPermissionIsRevoked() {
        for (channelPeer in listOf(peer, ChannelPeer(TelegramChannel.ID, "12345", "12345"))) {
            var allowed = true
            val checkedPeers = mutableListOf<ChannelPeer?>()
            val authorized = requireNotNull(taskUnlockAuthorization(RunOrigin.Channel, channelPeer,
                channelUnlock = channels(channelPeer.channelId) { checkedPeers += it; allowed }))
            assertEquals(listOf(channelPeer), checkedPeers)
            assertTrue(authorized())

            allowed = false
            assertFalse(authorized())
            assertEquals(listOf(channelPeer, channelPeer, channelPeer), checkedPeers)
        }
    }
}
