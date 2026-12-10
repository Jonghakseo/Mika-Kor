// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.shell

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wangzan101.mika.cap.phone.a11y.DeviceSupport
import com.wangzan101.mika.core.screen.uistate.ActionResult
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real device: when another usable user exists (app clone, work profile), open an app installed there on Mika's screen; the top task belongs to that user, and the main screen does not change.
 * Which one to test is set by an argument: `-Pandroid.testInstrumentationRunnerArguments.copyPackage=<package name>` (copyUser=<user ID> can also be given);
 * without it the first listed one is used. When the system first asks which one to open, the open step itself taps the option and picks the right copy.
 * Skipped when there is no other user, or the app is not there. Only opens; does nothing inside the app.
 */
@RunWith(AndroidJUnit4::class)
class AppCopyDeviceTest {
    private val agent = DeviceSupport.newAgent()

    @After
    fun tearDown() = agent.release()

    @Test
    fun launchesTheCopyInItsUserOnMikasDisplay() = runBlocking<Unit> {
        val shell = DeviceSupport.shell()
        val users = shell.appCopyUsers()?.getIntArray(ShellService.KEY_COPY_USERS)
        assumeTrue("no usable other user on this device: ${shell.appCopyUsers()?.getString(ShellService.KEY_COPY_SUMMARY)}", users != null && users.isNotEmpty())
        val args = InstrumentationRegistry.getArguments()
        val wantPackage = args.getString("copyPackage")
        val wantUser = args.getString("copyUser")?.toIntOrNull()
        val copies = agent.screen.appCopies()
        val copy = copies.firstOrNull { (wantPackage == null || it.packageName == wantPackage) && (wantUser == null || it.userId == wantUser) }
        assumeTrue("no such copy (asked for ${wantPackage ?: "any"} in user ${wantUser ?: "any"}); listed: $copies", copy != null)
        copy!!
        val main = DeviceSupport.mainScreenState(shell)
        val r = agent.screen.openAppCopy(copy.packageName, copy.userId)
        assertTrue("open ${copy.packageName} in user ${copy.userId}: $r", r is ActionResult.Ok)
        r as ActionResult.Ok
        assertEquals("result must say which copy is showing: $r", copy.userId, r.profileUser)
        val top = shell.topTaskId(agent.display.displayId)
        assertEquals(copy.packageName, shell.packageOfTask(top))
        assertEquals(copy.userId, shell.userOfTask(top))
        assertEquals(copy.userId, agent.screen.target.value?.userId)
        assertEquals("main screen changed", main, DeviceSupport.mainScreenState(shell))
        // Users not in the usable list are never started
        assertEquals(ShellService.START_USER_NOT_ALLOWED, shell.startAppInUser(agent.display.displayId, copy.packageName, 99_999, false))
    }
}
