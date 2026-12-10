// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.device.shell

/**
 * The wish Mika hands to the built-in helper: whether to bring Mika back up after its process is killed ([revive]), and whether to write Mika's accessibility service back into the system list before doing so ([accessibility]).
 * The helper can't read Mika's settings and only goes by the last copy Mika handed over through the Binder (see [RestoreWishSender]).
 */
data class RestoreWish(val revive: Boolean, val accessibility: Boolean) {
    /** The integer passed over AIDL. */
    val flags: Int get() = (if (revive) REVIVE else 0) or (if (accessibility) ACCESSIBILITY else 0)

    companion object {
        const val REVIVE = 1
        const val ACCESSIBILITY = 2

        /** When the helper has just started and Mika hasn't handed over a wish yet: do nothing. */
        val NONE = RestoreWish(revive = false, accessibility = false)

        fun fromFlags(flags: Int) = RestoreWish(flags and REVIVE != 0, flags and ACCESSIBILITY != 0)

        /**
         * After an abnormal death, restore the capabilities the user is still using: the capsule always shown, a task running, or the accessibility service turned on.
         * The last one also restores the service authorization; the repair must not be limited to when the capsule is always shown or a task is running.
         * After the user explicitly quits (including clearing it from recents), [userExited] empties the wish until Mika is next opened manually.
         * The accessibility service is only written back when the user hasn't turned off "Turn on accessibility for me" in Mika ([accessibilityWanted])
         * and Mika really is in the system list at this moment ([accessibilityOn]): if the user turned it off in system settings while Mika was alive, don't turn it on for them.
         */
        fun of(
            capsuleAlways: Boolean,
            taskRunning: Boolean,
            accessibilityWanted: Boolean,
            accessibilityOn: Boolean,
            userExited: Boolean = false,
        ): RestoreWish {
            if (userExited) return NONE
            val revive = capsuleAlways || taskRunning || accessibilityOn
            return RestoreWish(revive, revive && accessibilityWanted && accessibilityOn)
        }
    }
}

/**
 * Mika's side: hands the wish to the helper in hand. Only hands it over when the helper changed (a new Binder) or the wish changed; a failed handover isn't recorded, so it is tried again next time.
 * [send] returns whether it was delivered.
 */
class RestoreWishSender<T : Any>(private val send: (T, RestoreWish) -> Boolean) {
    private var shell: T? = null
    private var sent: RestoreWish? = null

    @Synchronized
    fun update(current: T?, wish: RestoreWish) {
        if (current == null) {
            shell = null
            sent = null
            return
        }
        if (current === shell && wish == sent) return
        if (send(current, wish)) {
            shell = current
            sent = wish
        } else {
            shell = null
            sent = null
        }
    }
}

/** What the helper tells Mika at handoff: when it last brought Mika back up, how many times it did so in the recent window, and when it last gave up because it was doing so too often (wall-clock milliseconds, 0 means none). */
data class HelperRestoreReport(val lastRestoredAtMs: Long, val recent: Int, val gaveUpAtMs: Long) {
    val empty: Boolean get() = lastRestoredAtMs == 0L && gaveUpAtMs == 0L
}

/**
 * The helper's side: when Mika's process is gone and hasn't come back after [GRACE_MS], decides whether to bring it back up.
 * Only looks at the last [RestoreWish] Mika handed over and whether the system has marked the package as force-stopped; at most [maxAttempts] times within [windowMs], and if it dies again right after coming up, stop until the window has passed.
 */
class HelperRestorePolicy(
    private val maxAttempts: Int = MAX_ATTEMPTS,
    private val windowMs: Long = WINDOW_MS,
) {
    enum class Decision {
        Restore,
        /** Mika didn't ask for it (the user explicitly quit, or there is no capability still in use that needs restoring). */
        NotWanted,
        /** The user force-stopped Mika in the system; this death must not be brought back automatically like an abnormal one. */
        ForceStopped,
        /** Mika came back by itself during the wait (or is handing off). */
        AppBack,
        /** Brought back too often recently: Mika dies again as soon as it comes up, so don't bring it back any more. */
        BackedOff,
    }

    private val attempts = ArrayDeque<Long>()
    private var lastRestoredAt = 0L
    private var gaveUpAt = 0L

    @Synchronized
    fun decide(wish: RestoreWish, appBack: Boolean, now: Long, forceStopped: Boolean = false): Decision {
        if (appBack) return Decision.AppBack
        if (forceStopped) return Decision.ForceStopped
        if (!wish.revive) return Decision.NotWanted
        prune(now)
        if (attempts.size >= maxAttempts) {
            gaveUpAt = now
            return Decision.BackedOff
        }
        attempts.addLast(now)
        lastRestoredAt = now
        return Decision.Restore
    }

    @Synchronized
    fun report(now: Long): HelperRestoreReport {
        prune(now)
        return HelperRestoreReport(lastRestoredAt, attempts.size, gaveUpAt)
    }

    private fun prune(now: Long) {
        // Also clear them when the clock goes backwards: if we can't tell, it doesn't count
        while (attempts.isNotEmpty() && (now - attempts.first() >= windowMs || now < attempts.first())) attempts.removeFirst()
    }

    companion object {
        /** How long to wait after Mika dies: the system or the user may open it again right away, and then the helper need not act. */
        const val GRACE_MS = 8_000L
        const val MAX_ATTEMPTS = 3
        const val WINDOW_MS = 10 * 60_000L
    }
}

/** Commands that write the accessibility service back before the helper brings Mika up (in the form stock Android settings uses). */
object RestoreCommands {
    const val ENABLE_ACCESSIBILITY = "settings put secure accessibility_enabled 1"

    /** If Mika isn't in the list, append it (leaving every other service alone); if it is, only turn on the master switch; [current] is the raw output of `settings get`. */
    fun accessibility(current: String?, component: String): List<String> =
        if (AccessibilityList.contains(current, component)) listOf(ENABLE_ACCESSIBILITY)
        else PermissionCommands.writeAccessibility(AccessibilityList.with(current, component))
}

/** The accessibility service problem Mika sees on start: removed from the system list, or in the list but never bound. */
enum class A11yLoss { Removed, Unbound }

/** The last accessibility service problem Mika saw on start and when (wall-clock milliseconds). */
data class A11yLossRecord(val loss: A11yLoss, val atMs: Long)

object A11yStartCheck {
    /** How long to wait for the service to connect: right after the process starts the system usually binds it within a few seconds. */
    const val CONNECT_WAIT_MS = 5_000L

    /**
     * [initial] is how things looked when Mika had just started, [connectedSoon] is whether it connected within [CONNECT_WAIT_MS];
     * when [expected] is false (the service has never connected, for example not set up yet) it doesn't count as a problem.
     */
    fun loss(initial: A11yObservation, connectedSoon: Boolean, expected: Boolean): A11yLoss? = when {
        !expected || initial.connected -> null
        !initial.enabled -> A11yLoss.Removed
        !connectedSoon -> A11yLoss.Unbound
        else -> null
    }
}
