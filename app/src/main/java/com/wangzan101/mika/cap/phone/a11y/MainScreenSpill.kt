// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.a11y

import android.view.accessibility.AccessibilityEvent

/**
 * Decides whether one action of the Agent made an app open on the user's main screen. When an app opens another app not from its own page on Mika's screen but from the background
 * (a service, a notification's jump, the system chooser, a cross-user handoff), the system puts it on the main screen by default; nothing changes on Mika's screen,
 * and the model thinks the tap missed and taps again and again. Once recognized, it is moved back to Mika's screen (see AndroidScreen).
 *
 * Only looks at tasks that came to the top of the main screen within a short time after the action started (recorded by the built-in helper, see MainScreenLog). Not counted:
 * those outside this time; pages such as the home screen and recents, Mika itself, home screen apps ([excluded]); those moved over from another screen (takeover, another task's takeover);
 * those no longer on the main screen at this moment; cases where the user tapped something on the main screen during this time, or first went back to the home screen and opened it from the home screen/notification shade (treated as opened by the user);
 * the task that was on top of the main screen before the action coming back to the top (revealed after the one that opened was moved away).
 * When the page changed inside the task that was on top of the main screen before the action: the app the user is using was opened, right in front of the user; leave it alone ([InUse]).
 * When the user is already tapping in the task that popped up (the tapped window belongs to it): the user is using it too; do not move it.
 * Pure logic.
 */
internal object MainScreenSpill {
    const val MAIN = 0
    const val NEW = -1

    /** A task that popped up to the top of the main screen; [from] is the screen it was on when last seen ([NEW] if not seen before), [now] the screen it is on at this moment (-1 if gone). */
    data class Arrival(
        val taskId: Int,
        val packageName: String?,
        val userId: Int,
        val at: Long,
        val from: Int,
        val sameTask: Boolean,
        val standard: Boolean,
        val now: Int,
        val topActivity: String? = null,
    )

    /** The user tapped once on the main screen: at time [at]; [packageName] is the package where the tap landed (null if it can't be read). */
    data class Tap(val at: Long, val packageName: String?)

    sealed interface Verdict { val arrival: Arrival }
    /** Opened on the main screen by the action: move it back to Mika's screen. */
    data class PullBack(override val arrival: Arrival) : Verdict
    /** Opened inside the app the user is currently using on the main screen: leave it alone and tell the model. */
    data class InUse(override val arrival: Arrival) : Verdict

    /** This event on the main screen proves the user is operating by hand; system touch and text input events do not require the app to also send a view click event. */
    fun isUserTap(eventType: Int): Boolean = when (eventType) {
        AccessibilityEvent.TYPE_VIEW_CLICKED,
        AccessibilityEvent.TYPE_VIEW_LONG_CLICKED,
        AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
        AccessibilityEvent.TYPE_TOUCH_INTERACTION_START,
        -> true
        else -> false
    }

    /** The main screen interaction count changed before the action started or during the late spill check (lateSpill): ownership is unclear, so conservatively do not pull back. */
    fun userActive(userActiveBefore: Boolean, baselineInteractions: Long, currentInteractions: Long): Boolean =
        userActiveBefore || (baselineInteractions >= 0 && currentInteractions != baselineInteractions)

    /**
     * [since] is when the action started; anything that pops up after [windowMs] does not count for this action; [topBefore] is the task on top of the main screen when the action started;
     * [userTaps] are the times and packages of the user's taps on the main screen; [userActiveBefore]: the user had just touched the main screen before the action started (see the count baseline of ScreenSpill);
     * when ownership is unclear, do not pull back. Only one entry per task (the last one), in order of time.
     */
    fun decide(
        arrivals: List<Arrival>,
        since: Long,
        windowMs: Long,
        topBefore: Int,
        excluded: Set<String>,
        userTaps: List<Tap>,
        homePackages: Set<String> = emptySet(),
        userActiveBefore: Boolean = false,
    ): List<Verdict> {
        val ordered = arrivals.sortedBy { it.at }
        val navReturns = ordered
            .filter { (it.packageName in homePackages || !it.standard) && (it.from == NEW || it.from == MAIN) }
            .map { it.at }
        val out = LinkedHashMap<Int, Verdict>()
        for (a in ordered) {
            val v = verdict(a, since, windowMs, topBefore, excluded, userTaps, navReturns, userActiveBefore) ?: continue
            out.remove(a.taskId)
            out[a.taskId] = v
        }
        return out.values.toList()
    }

    enum class Handling {
        /** Move back to Mika's screen (only the task is moved; what opened it is still the original app). */
        Move,
        /** The system is asking the user which one to open: do not move; leave it to the user to choose on their own screen, and the task waits. */
        LeaveForUser,
    }

    /**
     * What to do with the one that opened on the main screen: if it is a window of a system package, and it is the system chooser or the options in the window match an app installed twice ([optionsMatch]),
     * it is asking which one to open, so leave it to the user; everything else is moved back. Mika never reopens it on behalf of another app.
     */
    fun handling(systemPackage: Boolean, systemPicker: Boolean, optionsMatch: Boolean): Handling =
        if (systemPackage && (systemPicker || optionsMatch)) Handling.LeaveForUser else Handling.Move

    /**
     * The one that opened after the user finished choosing in the chooser on the main screen (the chooser is already gone at [gone]): those that popped up on the main screen after the chooser (not counting the chooser itself [chooserTask]
     * or [topBefore], the top of the main screen before it appeared); the user has just tapped an option, so they are not excluded as "the user tapped". Whether the chooser has closed is checked every so often,
     * so those that popped up within [slackMs] before it closed also count. null if there is none.
     */
    fun picked(
        arrivals: List<Arrival>,
        chooserTask: Int,
        gone: Long,
        slackMs: Long,
        waitMs: Long,
        topBefore: Int,
        excluded: Set<String>,
        homePackages: Set<String> = emptySet(),
    ): Arrival? =
        decide(arrivals.filter { it.taskId != chooserTask }, gone - slackMs, waitMs + slackMs, topBefore, excluded, emptyList(), homePackages)
            .filterIsInstance<PullBack>().lastOrNull()?.arrival

    /**
     * The chosen app needs the user to handle it by hand: the window has a password field, or nothing can be read from the tree and the main screen screenshot reports a screenshot-protected window (common on payment and password entry pages).
     * A tree that merely can't be read (some apps have very sparse trees anyway) does not count.
     */
    fun needsUser(passwordField: Boolean, readable: Boolean, secureWindow: Boolean): Boolean = passwordField || (!readable && secureWindow)

    /**
     * Whether this package is a system account sign-in service: it is among the authenticators [authenticators] and has no home screen icon of its own ([hasLauncher] is false).
     * What such a package brings up on the main screen can only be pages for adding an account, signing in or verifying, which the user must do by hand; even full-screen and without a password field it must not be moved to Mika's screen.
     * Authenticator packages with a home screen icon (chat apps that sync contacts, email apps) only registered an account along the way; their pages go through the other criteria as usual. Pure logic.
     */
    fun authenticatorUi(pkg: String, authenticators: Set<String>, hasLauncher: Boolean): Boolean =
        pkg in authenticators && !hasLauncher

    /** The last start recorded by the system (mLastStarter in `dumpsys activity starter`): the package started and the package that started it. */
    data class LastStart(val packageName: String, val launchedFrom: String?)

    /** Reads the last start from the output of `dumpsys activity starter`; null if it can't be read. Pure logic. */
    fun lastStart(dump: String): LastStart? {
        val block = dump.substringAfter("mLastStarter:", "").substringAfter("mStartActivity:", "")
        if (block.isEmpty()) return null
        val pkg = Regex("""\bpackageName=(\S+)""").find(block)?.groupValues?.get(1) ?: return null
        val from = Regex("""\blaunchedFromPackage=(\S+)""").find(block)?.groupValues?.get(1)?.takeIf { it != "null" }
        return LastStart(pkg, from)
    }

    /**
     * Whether the app to be pulled back was opened by the user from a system entry point such as the home screen, notification shade or recents ([launchSurfaces]): the last start recorded by the system
     * is exactly that app, started by the entry point. If so, do not pull it back. This is positive evidence and does not depend on whether the entry point sent a click event (some home screens send none when an icon is tapped, #1049). Pure logic.
     */
    fun userLaunched(pkg: String, last: LastStart?, launchSurfaces: Set<String>): Boolean =
        last != null && last.packageName == pkg && last.launchedFrom in launchSurfaces

    private fun verdict(
        a: Arrival,
        since: Long,
        windowMs: Long,
        topBefore: Int,
        excluded: Set<String>,
        userTaps: List<Tap>,
        homeReturns: List<Long>,
        userActiveBefore: Boolean,
    ): Verdict? {
        if (a.at < since || a.at > since + windowMs) return null
        val pkg = a.packageName ?: return null
        if (!a.standard || pkg in excluded) return null
        if (a.from != NEW && a.from != MAIN) return null
        if (a.now != MAIN) return null
        // The user first went back to the home screen on the main screen, or opened the app through a non-standard system navigation surface such as recents: this navigation chain does not depend on whether a view also sends a click event
        if (homeReturns.any { it in since..a.at }) return null
        if (userTaps.any { it.at in since..a.at }) return null
        // The user had just touched the main screen before the action started (between two actions, only a count, no exact time): it is unclear who opened the one that popped up this time,
        // so conservatively do not pull it back; report it as in use by the user, so that we don't take away the app the user is using (#798/#651)
        if (userActiveBefore) return InUse(a)
        // The user is already tapping it (tapped on this app's window after it appeared): leave it to the user, do not move it
        if (userTaps.any { it.at >= a.at && it.packageName == pkg }) return InUse(a)
        if (a.taskId == topBefore) return if (a.sameTask) InUse(a) else null
        return PullBack(a)
    }
}
