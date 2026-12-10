// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.cap.phone.shell.AppAudioKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mute rules: mute before launch, mute a new app that pops up mid-task once, mute another copy separately, restore everything at the end, and record truthfully when muting failed. */
class AppMuterTest {
    /** A fake shell that records every write of PLAY_AUDIO; keys are [AppAudioKey]. */
    private class FakeAudio : AudioPort {
        val modes = mutableMapOf<String, String>()
        val mutes = mutableListOf<String>()
        val failing = mutableSetOf<String>()
        override fun mode(packageName: String) = if (packageName in failing) null else modes[packageName] ?: "default"
        override fun mute(packageName: String): Boolean {
            if (packageName in failing) return false
            mutes += packageName
            modes[packageName] = "ignore"
            return true
        }
        override fun setMode(packageName: String, mode: String): Boolean {
            if (packageName in failing) return false
            modes[packageName] = mode
            return true
        }
        val silenced = mutableListOf<String>()
        var canSilence = true
        override fun silence(packageName: String): Boolean {
            silenced += packageName
            return canSilence
        }
    }

    private val audio = FakeAudio()
    private val store = MemoryMarker()
    private val record = AudioMute(audio, store)
    private var enabled = true
    private val onMain = mutableSetOf<String>()
    private val failed = mutableListOf<String>()
    private val muter = AppMuter(
        record,
        enabled = { enabled },
        mutable = { it != "mika.self" && it != "system.ui" },
        onMainScreen = { pkg, user -> AppAudioKey.of(pkg, user) in onMain },
        failed = { failed += it },
        audible = { _, _ -> heard },
    )
    /** Keys the system reports as making sound at this moment; null means it can't tell. */
    private var heard: Set<String>? = emptySet()

    @Test fun mutesBeforeLaunchAndDoesNotMuteAgainOnceOpened() {
        muter.beforeOpen("video.app", null)
        // The launch hasn't been sent yet, and it is already muted
        assertEquals(listOf("video.app"), audio.mutes)
        muter.opened("video.app", null)
        assertEquals(listOf("video.app"), audio.mutes)
        assertTrue(failed.isEmpty())
    }

    @Test fun refusedLaunchRestoresTheEarlyMute() {
        audio.modes["video.app"] = "allow"
        muter.beforeOpen("video.app", null)
        muter.notOpened("video.app", null)
        assertEquals("allow", audio.modes["video.app"])
        assertNull(store.saved)
        // One that has already opened is not restored when the launch is refused (it is still on screen)
        muter.beforeOpen("music.app", null)
        muter.opened("music.app", null)
        muter.notOpened("music.app", null)
        assertEquals("ignore", audio.modes["music.app"])
    }

    @Test fun earlyMuteFailureIsReportedOnlyWhenTheAppOpens() {
        audio.failing += "video.app"
        muter.beforeOpen("video.app", null)
        assertTrue(failed.isEmpty())
        muter.opened("video.app", null)
        assertEquals(listOf("video.app"), failed)
    }

    @Test fun newPackageMidTaskIsMutedOnce() {
        muter.beforeOpen("feed.app", null)
        muter.opened("feed.app", null)
        // Another app opened from inside the target app: mute it the first time it is seen, don't repeat on later sightings
        muter.opened("player.app", null)
        muter.opened("player.app", null)
        muter.opened("feed.app", null)
        assertEquals(listOf("feed.app", "player.app"), audio.mutes)
    }

    @Test fun copyInAnotherUserIsMutedSeparately() {
        muter.beforeOpen("chat.app", 10)
        muter.opened("chat.app", 10)
        assertEquals(listOf("chat.app@10"), audio.mutes)
        assertFalse("chat.app" in audio.modes)
        // When the original copy pops up, mute it once more separately
        muter.opened("chat.app", null)
        assertEquals(listOf("chat.app@10", "chat.app"), audio.mutes)
    }

    @Test fun restoreAllAtEndCoversEarlyAndMidTaskMutes() {
        audio.modes["feed.app"] = "allow"
        audio.modes["chat.app@10"] = "deny"
        muter.beforeOpen("feed.app", null)
        muter.opened("feed.app", null)
        muter.opened("player.app", null)
        muter.opened("chat.app", 10)
        assertTrue(record.restoreAll())
        assertEquals("allow", audio.modes["feed.app"])
        assertEquals("default", audio.modes["player.app"])
        assertEquals("deny", audio.modes["chat.app@10"])
        assertNull(store.saved)
    }

    @Test fun neverTouchesOwnOrSystemOrMainScreenApps() {
        muter.opened("mika.self", null)
        muter.opened("system.ui", null)
        onMain += "maps.app"
        muter.beforeOpen("maps.app", null)
        assertTrue(audio.mutes.isEmpty())
        // Visible to the user on the main screen: don't mute, and record truthfully that it may make sound
        muter.opened("maps.app", null)
        assertTrue(audio.mutes.isEmpty())
        assertEquals(listOf("maps.app"), failed)
    }

    @Test fun switchedOffMeansNothingIsMuted() {
        enabled = false
        muter.beforeOpen("video.app", null)
        muter.opened("video.app", null)
        assertTrue(audio.mutes.isEmpty())
        assertTrue(failed.isEmpty())
    }

    @Test fun midTaskFailureIsNoted() {
        audio.failing += "player.app"
        muter.opened("player.app", null)
        assertEquals(listOf("player.app"), failed)
    }

    @Test fun releaseForTakeoverThenMuteAgain() {
        audio.modes["video.app"] = "allow"
        muter.opened("video.app", null)
        assertTrue(muter.release("video.app", null))
        assertEquals("allow", audio.modes["video.app"])
        muter.opened("video.app", null)
        assertEquals("ignore", audio.modes["video.app"])
        assertTrue(record.restoreAll())
        assertEquals("allow", audio.modes["video.app"])
    }

    @Test fun manualUnmuteKeepsSoundUntilTaskEnd() {
        audio.modes["video.app"] = "allow"
        muter.opened("video.app", null)
        assertTrue(muter.unmute("video.app", null))
        assertEquals("allow", audio.modes["video.app"])
        // The user explicitly wants sound: reopening, popping up again and early muting must not change it back
        muter.opened("video.app", null)
        muter.beforeOpen("video.app", null)
        assertEquals(listOf("video.app"), audio.mutes)
        assertNull(store.saved)
        // With no mute left to restore, finishing the task does not undo the user's choice either
        assertTrue(record.restoreAll())
        assertEquals("allow", audio.modes["video.app"])
    }

    @Test fun manualMuteAgainRestoresAutomaticMutingAndTaskEndRestore() {
        audio.modes["video.app"] = "allow"
        muter.opened("video.app", null)
        assertTrue(muter.unmute("video.app", null))
        assertTrue(muter.muteAgain("video.app", null))
        assertEquals("ignore", audio.modes["video.app"])
        // Back to automatic management: popping up again does not mute it a second time
        muter.opened("video.app", null)
        assertEquals(listOf("video.app", "video.app"), audio.mutes)
        // Muting again still goes through the ledger, and finishing puts the original mode back
        assertTrue(record.restoreAll())
        assertEquals("allow", audio.modes["video.app"])
        assertNull(store.saved)
    }

    @Test fun manualMuteAgainMutesEvenWhenVisibleOnMainScreen() {
        audio.modes["maps.app"] = "allow"
        onMain += "maps.app"
        muter.opened("maps.app", null)
        assertTrue(failed.isNotEmpty())
        assertTrue(muter.unmute("maps.app", null))
        // An explicit mute-again by the user is not blocked by the main-screen visibility judgment, symmetric with unmute's explicit priority
        assertTrue(muter.muteAgain("maps.app", null))
        assertEquals("ignore", audio.modes["maps.app"])
    }

    @Test fun failedManualMuteAgainKeepsRestoreStateForRetry() {
        audio.modes["video.app"] = "allow"
        muter.opened("video.app", null)
        assertTrue(muter.unmute("video.app", null))
        audio.failing += "video.app"
        assertFalse(muter.muteAgain("video.app", null))
        assertTrue("video.app" in muter.userUnmuted.value)
        audio.failing -= "video.app"
        assertTrue(muter.muteAgain("video.app", null))
        assertTrue(muter.userUnmuted.value.isEmpty())
    }

    @Test fun userUnmutedFlowTracksManualToggles() {
        audio.modes["video.app"] = "allow"
        muter.opened("video.app", null)
        assertTrue(muter.userUnmuted.value.isEmpty())
        assertTrue(muter.unmute("video.app", null))
        assertEquals(setOf("video.app"), muter.userUnmuted.value)
        assertTrue(muter.muteAgain("video.app", null))
        assertTrue(muter.userUnmuted.value.isEmpty())
    }

    @Test fun manualUnmuteSurvivesTakeoverCycles() {
        audio.modes["video.app"] = "allow"
        muter.opened("video.app", null)
        assertTrue(muter.unmute("video.app", null))
        // A later takeover hand-back still calls opened; the user's choice for this task stays in effect
        assertTrue(muter.release("video.app", null))
        muter.opened("video.app", null)
        assertTrue(muter.release("video.app", null))
        muter.opened("video.app", null)
        assertEquals(listOf("video.app"), audio.mutes)
        assertEquals("allow", audio.modes["video.app"])
    }

    @Test fun manualUnmuteWithoutLedgerAlsoSkipsFutureAutomaticMute() {
        assertTrue(muter.unmute("video.app", 10))
        muter.beforeOpen("video.app", 10)
        muter.opened("video.app", 10)
        assertTrue(audio.mutes.isEmpty())
        assertTrue(failed.isEmpty())
    }

    @Test fun failedManualUnmuteKeepsLedgerAndRepeatedClickRetries() {
        audio.modes["video.app"] = "allow"
        muter.beforeOpen("video.app", null)
        audio.failing += "video.app"
        assertFalse(muter.unmute("video.app", null))
        assertEquals("ignore", audio.modes["video.app"])
        assertEquals(mapOf("video.app" to "allow"), store.saved)
        // A refused launch can still be retried from the early record; a second tap by the user restores it just the same
        audio.failing -= "video.app"
        assertTrue(muter.unmute("video.app", null))
        assertEquals("allow", audio.modes["video.app"])
        assertNull(store.saved)
    }

    @Test fun failedManualUnmuteRemainsCoveredByTaskEndRestore() {
        audio.modes["video.app"] = "allow"
        muter.opened("video.app", null)
        audio.failing += "video.app"
        assertFalse(muter.unmute("video.app", null))
        audio.failing -= "video.app"
        assertTrue(record.restoreAll())
        assertEquals("allow", audio.modes["video.app"])
        assertNull(store.saved)
    }

    // #1049: a muted app gets its sound back however it ends up on the user's main screen (opened by the user, moved there, task paused); it is muted again once back on Mika's display
    @Test fun mutedAppsShownOnMainGetSoundBackAndAreMutedAgainWhenBack() {
        audio.modes["qq.app"] = "allow"
        audio.modes["video.app@10"] = "allow"
        muter.opened("qq.app", null)
        muter.opened("video.app", 10)
        onMain += "qq.app"
        onMain += "video.app@10"
        muter.releaseShownOnMain()
        assertEquals("allow", audio.modes["qq.app"])
        assertEquals("allow", audio.modes["video.app@10"])
        assertNull(store.saved)
        onMain.clear()
        muter.opened("qq.app", null)
        assertEquals("ignore", audio.modes["qq.app"])
    }

    // One the user explicitly muted again in the small view is not restored even when visible on the main screen
    @Test fun explicitMuteAgainStaysMutedOnMain() {
        audio.modes["qq.app"] = "allow"
        muter.opened("qq.app", null)
        assertTrue(muter.unmute("qq.app", null))
        assertTrue(muter.muteAgain("qq.app", null))
        onMain += "qq.app"
        muter.releaseShownOnMain()
        assertEquals("ignore", audio.modes["qq.app"])
    }

    @Test fun audioKeyRoundTrips() {
        assertEquals("a.app", AppAudioKey.of("a.app", null))
        assertEquals("a.app@999", AppAudioKey.of("a.app", 999))
        assertEquals("a.app" to null, AppAudioKey.parse("a.app"))
        assertEquals("a.app" to 999, AppAudioKey.parse("a.app@999"))
        assertNull(AppAudioKey.parse("a app; rm"))
    }

    // #1211: a successful mute command does not mean there is no sound. Muted, yet two checks in a row hear sound: try the second path first, warn only if there is still sound, and the small view shows the real state
    @Test fun mutedButStillAudibleTriesSecondPathThenWarns() {
        muter.opened("shop.app", null)
        assertEquals(setOf("shop.app"), muter.silenced.value)
        heard = setOf("shop.app")
        // Hearing it the first time doesn't count (the system may not have recorded the mute reason yet)
        muter.check(1)
        assertEquals(setOf("shop.app"), muter.silenced.value)
        assertTrue(audio.silenced.isEmpty())
        // Second time in a row: PLAY_AUDIO didn't stop it, so apply the mute curve, switch the small view to sound on, and don't warn yet
        muter.check(1)
        assertEquals(listOf("shop.app"), audio.silenced)
        assertTrue(muter.silenced.value.isEmpty())
        assertTrue(failed.isEmpty())
        // Still making sound after applying it: warn truthfully, once
        muter.check(1)
        muter.check(1)
        assertEquals(listOf("shop.app"), failed)
        assertTrue(muter.silenced.value.isEmpty())
        // Silent now: back to muted
        heard = emptySet()
        muter.check(1)
        assertEquals(setOf("shop.app"), muter.silenced.value)
    }

    @Test fun secondPathThatWorksIsNotReported() {
        muter.opened("shop.app", null)
        heard = setOf("shop.app")
        muter.check(1)
        muter.check(1)
        heard = emptySet()
        muter.check(1)
        assertTrue(failed.isEmpty())
        assertEquals(setOf("shop.app"), muter.silenced.value)
        // A player opened later makes sound: apply it right away too; hearing it once doesn't warn
        heard = setOf("shop.app")
        muter.check(1)
        assertEquals(listOf("shop.app", "shop.app"), audio.silenced)
        assertTrue(failed.isEmpty())
    }

    @Test fun secondPathUnavailableWarnsRightAway() {
        audio.canSilence = false
        muter.opened("shop.app", 10)
        heard = setOf("shop.app@10")
        muter.check(1)
        muter.check(1)
        assertEquals(listOf("shop.app"), failed)
        assertFalse("shop.app@10" in muter.silenced.value)
    }

    @Test fun unknownPlaybackChangesNothing() {
        muter.opened("shop.app", null)
        heard = null
        repeat(3) { muter.check(1) }
        assertEquals(setOf("shop.app"), muter.silenced.value)
        assertTrue(audio.silenced.isEmpty())
        assertTrue(failed.isEmpty())
    }

    @Test fun audibleAppOnScreenThatWasNeverMutedGetsMuted() {
        heard = setOf("player.app")
        muter.check(1)
        assertEquals(listOf("player.app"), audio.mutes)
        // System UI and the like are left alone
        heard = setOf("system.ui")
        muter.check(1)
        assertEquals(listOf("player.app"), audio.mutes)
    }

    @Test fun pipShowsSoundUnlessReallyMuted() {
        // Not muted successfully, restored by the user, handed to the user: none of these count as muted
        audio.failing += "a.app"
        muter.opened("a.app", null)
        muter.opened("b.app", null)
        muter.opened("c.app", null)
        assertTrue(muter.unmute("b.app", null))
        assertEquals(setOf("c.app"), muter.silenced.value)
        assertTrue(muter.release("c.app", null))
        assertTrue(muter.silenced.value.isEmpty())
        assertTrue(muter.muteAgain("c.app", null))
        assertEquals(setOf("c.app"), muter.silenced.value)
    }
}
