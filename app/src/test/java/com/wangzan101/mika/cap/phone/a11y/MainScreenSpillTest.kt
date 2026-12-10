// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.a11y

import android.view.accessibility.AccessibilityEvent
import com.wangzan101.mika.cap.phone.a11y.MainScreenSpill.InUse
import com.wangzan101.mika.cap.phone.a11y.MainScreenSpill.PullBack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MainScreenSpillTest {
    private val since = 10_000L
    private val window = 6_000L
    private val launchers = setOf("com.home")
    private val home = launchers + "com.wangzan101.mika"

    private fun arrival(
        task: Int = 7, pkg: String? = "com.chat", at: Long = since + 500, from: Int = MainScreenSpill.NEW,
        sameTask: Boolean = false, standard: Boolean = true, now: Int = MainScreenSpill.MAIN, user: Int = 0,
    ) = MainScreenSpill.Arrival(task, pkg, user, at, from, sameTask, standard, now)

    private fun decide(
        vararg a: MainScreenSpill.Arrival,
        topBefore: Int = 3,
        taps: List<MainScreenSpill.Tap> = emptyList(),
        userActiveBefore: Boolean = false,
    ) = MainScreenSpill.decide(a.toList(), since, window, topBefore, home, taps, launchers, userActiveBefore)

    @Test fun newTaskOnTheMainScreenRightAfterTheActionIsPulledBack() {
        assertEquals(listOf(PullBack(arrival())), decide(arrival()))
    }

    @Test fun backgroundTaskOnTheMainScreenBroughtToFrontIsPulledBackToo() {
        // The system brings that app's existing background task to the foreground instead of creating a new task
        val a = arrival(from = MainScreenSpill.MAIN)
        assertEquals(listOf(PullBack(a)), decide(a))
    }

    @Test fun outsideTheWindowIsNotThisAction() {
        assertTrue(decide(arrival(at = since - 1)).isEmpty())
        assertTrue(decide(arrival(at = since + window + 1)).isEmpty())
    }

    @Test fun launcherMikaAndNonStandardPagesAreNotSpills() {
        assertTrue(decide(arrival(pkg = "com.home")).isEmpty())
        assertTrue(decide(arrival(pkg = "com.wangzan101.mika")).isEmpty())
        assertTrue(decide(arrival(standard = false)).isEmpty())
        assertTrue(decide(arrival(pkg = null)).isEmpty())
    }

    @Test fun taskMovedFromAnotherDisplayIsATakeoverNotASpill() {
        // A takeover (by this task or another task) moves the task from Mika's display to the main screen
        assertTrue(decide(arrival(from = 5)).isEmpty())
    }

    @Test fun taskNoLongerOnTheMainScreenIsLeftAlone() {
        assertTrue(decide(arrival(now = 5)).isEmpty())
        assertTrue(decide(arrival(now = -1)).isEmpty())
    }

    @Test fun userTappingTheMainScreenMeansTheUserOpenedIt() {
        val other = MainScreenSpill.Tap(since + 400, "com.other")
        assertTrue(decide(arrival(at = since + 900), taps = listOf(other)).isEmpty())
    }

    @Test fun userActivityJustBeforeTheActionIsConservative() {
        // The user had just interacted with the main screen before the action started (tapped between two actions; only a count, no exact time): ownership is unclear, so do not pull it back; report it as in use by the user
        val a = arrival(at = since + 900)
        assertEquals(listOf(InUse(a)), decide(a, userActiveBefore = true))
        // No interaction before the action: pull back as usual
        assertEquals(listOf(PullBack(a)), decide(a, userActiveBefore = false))
    }

    @Test fun systemTouchWithoutASemanticClickKeepsTheUsersAppOnTheMainScreen() {
        // If the system delivers touch events, they are extra evidence besides control clicks
        assertTrue(MainScreenSpill.isUserTap(AccessibilityEvent.TYPE_TOUCH_INTERACTION_START))
        assertFalse(MainScreenSpill.isUserTap(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED))
        val touch = MainScreenSpill.Tap(since + 400, null)
        assertTrue(decide(arrival(at = since + 900), taps = listOf(touch)).isEmpty())
    }

    @Test fun returningHomeBeforeOpeningAnAppKeepsTheUsersAppOnTheMainScreen() {
        val desktop = arrival(task = 2, pkg = "com.home", at = since + 200, from = MainScreenSpill.MAIN)
        val opened = arrival(at = since + 900)
        // When home screen and notification shade entry points send no control click, a preceding main-screen navigation back to the home screen is enough to prove a user entry
        assertTrue(decide(desktop, opened).isEmpty())
        // Mika's own main-screen page is not the home screen; the agent's real spill must not be taken for a user action
        val mika = arrival(task = 2, pkg = "com.wangzan101.mika", at = since + 200, from = MainScreenSpill.MAIN)
        assertEquals(listOf(PullBack(opened)), decide(mika, opened))
    }

    @Test fun switchingViaRecentsOrNonStandardNavKeepsTheUsersAppOnTheMainScreen() {
        // When Recents is hosted by a separate system component (not in homePackages), standard=false likewise proves the user switched apps on the main screen
        val recents = arrival(task = 2, pkg = "com.android.systemui", at = since + 200, from = MainScreenSpill.MAIN, standard = false)
        val opened = arrival(at = since + 900)
        assertTrue(decide(recents, opened).isEmpty())
        // A non-standard page moved over from a virtual display does not count as the user navigating on the main screen
        val fromVirtual = arrival(task = 2, pkg = "com.android.systemui", at = since + 200, from = 5, standard = false)
        assertEquals(listOf(PullBack(opened)), decide(fromVirtual, opened))
    }

    @Test fun typingInTheArrivedAppKeepsItOnTheMainScreen() {
        assertTrue(MainScreenSpill.isUserTap(AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED))
        val a = arrival(pkg = "com.tencent.mm", at = since + 900)
        val typing = MainScreenSpill.Tap(since + 1_200, "com.tencent.mm")
        assertEquals(listOf(InUse(a)), decide(a, taps = listOf(typing)))
    }

    @Test fun userActiveDetectsMainScreenInteractionsAfterArming() {
        // No baseline (-1) and not active before the action: no false positive
        assertFalse(MainScreenSpill.userActive(userActiveBefore = false, baselineInteractions = -1L, currentInteractions = 5L))
        // Count unchanged: stays inactive
        assertFalse(MainScreenSpill.userActive(userActiveBefore = false, baselineInteractions = 5L, currentInteractions = 5L))
        // Main-screen interaction count rose during lateSpill: treat the user as active right away, to be safe, instead of keeping the frozen false
        assertTrue(MainScreenSpill.userActive(userActiveBefore = false, baselineInteractions = 5L, currentInteractions = 6L))
        // If already active, always stays true
        assertTrue(MainScreenSpill.userActive(userActiveBefore = true, baselineInteractions = 5L, currentInteractions = 5L))
    }

    @Test fun userTappingThePopupItselfLeavesItThere() {
        // The user tapped on the popup right after it appeared (tapped confirm on the screen): the user is using it, do not move it
        val a = arrival(at = since + 900)
        assertEquals(listOf(InUse(a)), decide(a, taps = listOf(MainScreenSpill.Tap(since + 1_500, "com.chat"))))
        // The tap was on another app's window: unclear, move it back as usual
        assertEquals(1, decide(a, taps = listOf(MainScreenSpill.Tap(since + 1_500, "com.other"))).size)
    }

    @Test fun previousTopComingBackIsNotASpill() {
        // After the one that opened is moved away, the one that was on top before shows again
        assertTrue(decide(arrival(task = 3, from = MainScreenSpill.MAIN), topBefore = 3).isEmpty())
    }

    @Test fun newPageInTheAppTheUserIsUsingIsReportedNotMoved() {
        val a = arrival(task = 3, sameTask = true, from = MainScreenSpill.MAIN)
        assertEquals(listOf(InUse(a)), decide(a, topBefore = 3))
    }

    @Test fun systemQuestionIsLeftForTheUserAndNothingElseIs() {
        val leave = MainScreenSpill.Handling.LeaveForUser
        val move = MainScreenSpill.Handling.Move
        // The system chooser, or a system package window whose options match an app installed twice: left for the user to choose, never moved, never reopened
        assertEquals(leave, MainScreenSpill.handling(systemPackage = true, systemPicker = true, optionsMatch = false))
        assertEquals(leave, MainScreenSpill.handling(systemPackage = true, systemPicker = false, optionsMatch = true))
        // Ordinary system pages such as Settings, and ordinary apps: move back
        assertEquals(move, MainScreenSpill.handling(systemPackage = true, systemPicker = false, optionsMatch = false))
        assertEquals(move, MainScreenSpill.handling(systemPackage = false, systemPicker = false, optionsMatch = true))
    }

    @Test fun appPickedByTheUserIsWhatCameUpAfterTheQuestionClosed() {
        val gone = since + 20_000
        val chooser = arrival(task = 8, pkg = "android", at = since + 300)
        val picked = arrival(task = 9, at = gone - 200)
        val pick = { list: List<MainScreenSpill.Arrival> -> MainScreenSpill.picked(list, 8, gone, 1_000, 3_000, 3, home) }
        assertEquals(picked, pick(listOf(chooser, picked)))
        // It also counts if the user just tapped an option (that tap is the choice)
        assertEquals(picked, MainScreenSpill.picked(listOf(picked), 8, gone, 1_000, 3_000, 3, home))
        // The original one that shows after the chooser closes does not count: the user dismissed the question
        assertEquals(null, pick(listOf(chooser, arrival(task = 3, at = gone, from = MainScreenSpill.MAIN))))
        // One that popped up long before the chooser closed was not chosen
        assertEquals(null, pick(listOf(arrival(task = 9, at = gone - 5_000))))
        // The app that was already in the background on the main screen is brought to the front: that is the chosen copy
        val existing = arrival(task = 12, at = gone + 400, from = MainScreenSpill.MAIN, user = 128)
        assertEquals(existing, pick(listOf(chooser, existing)))
    }

    @Test fun pickedAppNeedsTheUserForAPasswordOrASecureUnreadablePage() {
        assertTrue(MainScreenSpill.needsUser(passwordField = true, readable = true, secureWindow = false))
        assertTrue(MainScreenSpill.needsUser(passwordField = false, readable = false, secureWindow = true))
        // An app whose tree never reads anything does not count as needing the user; move it back as usual
        assertEquals(false, MainScreenSpill.needsUser(passwordField = false, readable = false, secureWindow = false))
        assertEquals(false, MainScreenSpill.needsUser(passwordField = false, readable = true, secureWindow = false))
    }

    @Test fun accountServiceWithoutLauncherIsAUserStep() {
        val auth = setOf("com.example.accounts", "com.example.chat")
        // The system account sign-in service: it registers an authenticator and has no home screen icon; its add-account and verification-code pages that spill onto the main screen fill the screen and are left to the user even without a password field
        assertTrue(MainScreenSpill.authenticatorUi("com.example.accounts", auth, hasLauncher = false))
    }

    @Test fun authenticatorAppWithLauncherIsMovedBackAsBefore() {
        val auth = setOf("com.example.accounts", "com.example.chat")
        // A chat app registered an authenticator to sync contacts, but it has a home screen icon: its conversation and share pages that spill onto the main screen are moved back as usual, not kept because of the authenticator
        assertFalse(MainScreenSpill.authenticatorUi("com.example.chat", auth, hasLauncher = true))
        // A package that is not an authenticator does not count, even without a home screen icon
        assertFalse(MainScreenSpill.authenticatorUi("com.example.helper", auth, hasLauncher = false))
    }

    @Test fun oneVerdictPerTaskInOrder() {
        val chooser = arrival(task = 8, pkg = "android", at = since + 300)
        val first = arrival(task = 7, at = since + 200)
        val again = arrival(task = 7, at = since + 600, sameTask = true, from = MainScreenSpill.MAIN)
        assertEquals(listOf(PullBack(chooser), PullBack(again)), decide(again, first, chooser))
    }

    private fun starter(pkg: String, from: String) = """
ACTIVITY MANAGER STARTER (dumpsys activity starter)
mLastHomeActivityStartRecord:
  packageName=com.home processName=com.home
  launchedFromUid=0 launchedFromPackage=null launchedFromFeature=null userId=0
mLastStarter:
  mCurrentUser=0
  mStartActivity:
    packageName=$pkg processName=$pkg
    launchedFromUid=10100 launchedFromPackage=$from launchedFromFeature=null userId=0
    Intent { act=android.intent.action.MAIN cat=[android.intent.category.LAUNCHER] cmp=$pkg/.Main bnds=[10,20][30,40] }
"""

    @Test
    fun appTheUserOpenedFromALaunchSurfaceIsNotPulledBack() {
        val surfaces = launchers + "com.android.systemui"
        assertTrue(MainScreenSpill.userLaunched("com.chat", MainScreenSpill.lastStart(starter("com.chat", "com.home")), surfaces))
        assertTrue(MainScreenSpill.userLaunched("com.chat", MainScreenSpill.lastStart(starter("com.chat", "com.android.systemui")), surfaces))
        // Started by a task (the helper, another app), last start was not it, or unreadable: counted as opened by the action, as before
        assertFalse(MainScreenSpill.userLaunched("com.chat", MainScreenSpill.lastStart(starter("com.chat", "com.android.shell")), surfaces))
        assertFalse(MainScreenSpill.userLaunched("com.chat", MainScreenSpill.lastStart(starter("com.mail", "com.home")), surfaces))
        assertFalse(MainScreenSpill.userLaunched("com.chat", MainScreenSpill.lastStart("no starter"), surfaces))
    }
}
