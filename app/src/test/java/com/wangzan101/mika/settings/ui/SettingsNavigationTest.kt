// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The parent of each settings subpage: the top bar back button and the system back key share the single [parent] table.
 * Each used to have its own version, and plugins, checklists and workflows skipped the parent on back, going straight to the settings home.
 */
class SettingsNavigationTest {
    @Test
    fun subPagesReturnToThePageTheyCameFrom() {
        assertEquals(SettingsPage.Home, SettingsPage.Home.parent())

        for (page in listOf(
            SettingsPage.Advanced, SettingsPage.AppAccess, SettingsPage.SmsLogin, SettingsPage.PhoneOps,
            SettingsPage.Calls, SettingsPage.MessagingChannels, SettingsPage.DuringWork, SettingsPage.Capsule,
            SettingsPage.Language, SettingsPage.Notifications, SettingsPage.Recommendations,
            SettingsPage.Proactive, SettingsPage.Backup, SettingsPage.Pause,
        )) assertEquals("$page 应返回设置首页", SettingsPage.Home, page.parent())

        for (page in listOf(
            SettingsPage.Wechat, SettingsPage.Telegram, SettingsPage.Discord, SettingsPage.Slack,
        )) assertEquals("$page 应返回消息渠道", SettingsPage.MessagingChannels, page.parent())

        assertEquals(SettingsPage.DuringWork, SettingsPage.AppPace.parent())
        assertEquals(SettingsPage.Capsule, SettingsPage.CapsuleEntries.parent())
        assertEquals(SettingsPage.Recommendations, SettingsPage.Checklists.parent())
        assertEquals(SettingsPage.Recommendations, SettingsPage.Workflows.parent())

        for (page in listOf(
            SettingsPage.Sandbox, SettingsPage.Plugins, SettingsPage.EnvVars, SettingsPage.Recovery,
            SettingsPage.ComputerAccess, SettingsPage.McpServers, SettingsPage.Root, SettingsPage.Developer,
        )) assertEquals("$page 应返回高级与其他", SettingsPage.Advanced, page.parent())

        assertEquals(SettingsPage.Recovery, SettingsPage.SelfCheck.parent())
        assertEquals(SettingsPage.Developer, SettingsPage.DeviceDirectories.parent())
        assertEquals(SettingsPage.Developer, SettingsPage.RunStats.parent())
    }

    /** Every page reaches the settings home by following parents, with no cycles and no getting stuck midway. */
    @Test
    fun everyPageReachesHomeWithoutCycles() {
        for (page in SettingsPage.entries) {
            var current = page
            val seen = mutableSetOf<SettingsPage>()
            while (current != SettingsPage.Home) {
                assertTrue("$page 的返回链有环:$seen", seen.add(current))
                current = current.parent()
            }
        }
    }
}
