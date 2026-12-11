// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.ChineseTexts
import com.wangzan101.mika.i18n.tr
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class UnlockFailureLineTest {
    @get:Rule val texts = ChineseTexts()

    /** Automatic unlock on this branch is paused: append where to save the credential again after the original line; local and remote (computer, channel, scheduled via remote) each point to their own settings entry. */
    @Test
    fun pausedAppendsHowToResumeForEachRoute() {
        val local = tr(R.string.device_local_unlock_failed)
        assertEquals(local + " " + tr(R.string.device_local_unlock_paused), unlockFailureLine(local, paused = true, local = true))
        val remote = tr(R.string.trigger_unlock_failed)
        assertEquals(remote + " " + tr(R.string.device_remote_unlock_paused), unlockFailureLine(remote, paused = true, local = false))
    }

    /** When not paused (no marker set, or already cleared) keep the original line, so the user is not misled into saving the credential again. */
    @Test
    fun notPausedKeepsTheOriginalLine() {
        val original = tr(R.string.device_local_unlock_failed)
        assertEquals(original, unlockFailureLine(original, paused = false, local = true))
        assertEquals(original, unlockFailureLine(original, paused = false, local = false))
    }
}
