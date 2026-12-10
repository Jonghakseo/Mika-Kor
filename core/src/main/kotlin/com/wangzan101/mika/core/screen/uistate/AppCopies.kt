// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate

/**
 * A copy of an app installed in another user (a profile such as a clone or work profile): [packageName] is the package name, [userId] that user's ID (used to specify it when opening),
 * [userName] the name the system gives that user (follows the system language, not hardcoded; empty when it can't be read).
 */
data class AppCopy(val packageName: String, val userId: Int, val userName: String) {
    /** Name listed for the model: "App name (another copy: name of that user)". */
    fun label(appLabel: String): String = "$appLabel (another copy: ${userName.ifBlank { "user $userId" }})"
}

/**
 * Which copies of apps in other users Mika may open, and the entries listed for them. Pure logic, shared by the built-in helper (deciding which users are usable) and Mika (listing, checking).
 *
 * Whether a user is usable (by Android's multi-user model, reading the UserInfo and UserProperties from UserManager and the names the system itself gives the flags, never the user's name):
 * 1. Excluded first, regardless of anything else: user type contains private; the system's flag names contain HIDDEN or PRIVATE; the system marks it hidden from other apps
 *    (profileApiVisibility in UserProperties); guest, demo, ephemeral, disabled (flag names GUEST / DEMO / EPHEMERAL / DISABLED,
 *    or these stock Android flag bits when the flag names can't be read). Anything like a private space is never listed or opened, even when it is running and linked with the current user.
 * 2. Running and unlocked; not in quiet mode (a paused work profile is in quiet mode).
 * 3. Linked with the current user: the profile group (profileGroupId) equals the current user's group, or the parent user reported by the system (parentId) is the current user.
 * 4. And recognizable as a clone or work profile: user type contains clone, or the system's flag names contain CLONE, or UserProperties says it shares media with its parent user,
 *    or it is the stock Android work profile type android.os.usertype.profile.MANAGED.
 * Anything that can't be read counts as not satisfied: better to leave a copy out than to touch a profile the user did not mean to show to others.
 */
object AppCopies {
    // UserInfo.FLAG_* (stock Android values); only used when the system's flag names can't be read
    const val FLAG_GUEST = 0x4
    const val FLAG_DISABLED = 0x40
    const val FLAG_QUIET_MODE = 0x80
    const val FLAG_EPHEMERAL = 0x100
    const val FLAG_DEMO = 0x200
    private const val EXCLUDED_FLAGS = FLAG_GUEST or FLAG_DISABLED or FLAG_EPHEMERAL or FLAG_DEMO
    private val EXCLUDED_NAMES = setOf("GUEST", "DEMO", "EPHEMERAL", "DISABLED")

    /** UserInfo.NO_PROFILE_GROUP_ID (i.e. UserHandle.USER_NULL): not in any profile group. */
    const val NO_PROFILE_GROUP = -10000
    const val TYPE_MANAGED = "android.os.usertype.profile.MANAGED"

    /**
     * A user as read by the built-in helper: [flags] the UserInfo flags, [flagNames] the names the system gives these flags (UserInfo.flagsToString, including system-defined ones;
     * null when they can't be read), [type] the user type (null when it can't be read), [profileGroupId] the profile group, [parentId] the parent user reported by the system (null if none),
     * [running] is running, [unlocked] is unlocked, [quiet] is in quiet mode, [mediaShared] UserProperties.isMediaSharedWithParent,
     * [hidden] UserProperties marks it hidden from other apps; these two are null when they can't be read.
     */
    data class User(
        val id: Int,
        val flags: Int,
        val type: String?,
        val profileGroupId: Int,
        val running: Boolean,
        val unlocked: Boolean = running,
        val quiet: Boolean = false,
        val mediaShared: Boolean? = null,
        val hidden: Boolean? = null,
        val flagNames: List<String>? = null,
        val parentId: Int? = null,
    )

    /** Why a user is usable or not; only [Copy] is usable. */
    enum class Verdict { Copy, Self, Private, Flags, Stopped, Locked, Quiet, NotLinked, NotCopy }

    fun verdict(u: User, current: Int, group: Int): Verdict {
        val type = u.type.orEmpty()
        val names = u.flagNames.orEmpty().map { it.uppercase() }
        return when {
            u.id == current -> Verdict.Self
            type.contains("private", ignoreCase = true) || u.hidden == true ||
                names.any { "HIDDEN" in it || "PRIVATE" in it } -> Verdict.Private
            (if (u.flagNames != null) names.any { it in EXCLUDED_NAMES } else u.flags and EXCLUDED_FLAGS != 0) -> Verdict.Flags
            !u.running -> Verdict.Stopped
            !u.unlocked -> Verdict.Locked
            u.quiet || u.flags and FLAG_QUIET_MODE != 0 || "QUIET_MODE" in names -> Verdict.Quiet
            !(u.profileGroupId == group && group != NO_PROFILE_GROUP) && u.parentId != current -> Verdict.NotLinked
            type.contains("clone", ignoreCase = true) || names.any { "CLONE" in it } || u.mediaShared == true || type == TYPE_MANAGED -> Verdict.Copy
            else -> Verdict.NotCopy
        }
    }

    /** The profile group of the current user [current]; when the current user can't be read or is not in a group, the user itself. */
    fun groupOf(current: Int, users: List<User>): Int =
        users.firstOrNull { it.id == current }?.profileGroupId?.takeIf { it != NO_PROFILE_GROUP } ?: current

    /** IDs of the other users whose apps can be opened. */
    fun usable(current: Int, users: List<User>): List<Int> {
        val group = groupOf(current, users)
        return users.filter { verdict(it, current, group) == Verdict.Copy }.map { it.id }
    }

    /** One line for diagnostics: for each other user, its ID, flags (and the flag names the system gives), type, profile group, parent and verdict; no names and nothing about what is installed. */
    fun summary(current: Int, users: List<User>): String {
        val group = groupOf(current, users)
        val others = users.filter { it.id != current }
        val usable = others.count { verdict(it, current, group) == Verdict.Copy }
        if (others.isEmpty()) return "no other users"
        return "${others.size} other, $usable usable: " + others.joinToString("; ") { u ->
            "${u.id} flags=0x${Integer.toHexString(u.flags)}" + (u.flagNames?.let { " (${it.joinToString("|")})" } ?: "") +
                " type=${u.type ?: "?"} group=${u.profileGroupId}" + (u.parentId?.let { " parent=$it" } ?: "") +
                (if (!u.running) " stopped" else if (u.unlocked) " unlocked" else " locked") +
                " -> ${verdict(u, current, group).name.lowercase()}"
        }
    }

    /** A few fields of one user in `dumpsys user`: the names the system gives the flags (the ones in parentheses) and the parent user (parentId). */
    data class Dumped(val flagNames: List<String>?, val parentId: Int?)

    private val DUMP_USER = Regex("""UserInfo\{(\d+):""")
    private val DUMP_PARENT = Regex("""parentId=(-?\d+)""")
    private val DUMP_FLAGS = Regex("""^\s*Flags:\s*-?\d+\s*\(([^)]*)\)""")

    /** Reads `dumpsys user`: the flag names and parent user of each user (by ID); null for flag names that can't be read. Used when reflection can't read the flag names. */
    fun parseDumpsys(output: String): Map<Int, Dumped> {
        val out = linkedMapOf<Int, Dumped>()
        var id: Int? = null
        for (line in output.lineSequence()) {
            val user = DUMP_USER.find(line)
            if (user != null) {
                val u = user.groupValues[1].toInt()
                id = u
                out[u] = Dumped(null, DUMP_PARENT.find(line)?.groupValues?.get(1)?.toInt())
                continue
            }
            val u = id ?: continue
            val flags = DUMP_FLAGS.find(line) ?: continue
            out[u] = out.getValue(u).copy(flagNames = flags.groupValues[1].split('|').map(String::trim).filter(String::isNotEmpty))
        }
        return out
    }

    /**
     * The other copies to list: [apps] the apps the current user can open (package name, display name), [users] the usable users (with names),
     * [packages] the packages installed in each user. Only those the current user also has installed (matching an app in the list) are listed, in the order of [apps].
     */
    fun copies(apps: List<Pair<String, String>>, users: List<UserProfile>, packages: Map<Int, Set<String>>): List<AppCopy> =
        apps.flatMap { (pkg, _) ->
            users.filter { pkg in packages[it.id].orEmpty() }.map { AppCopy(pkg, it.id, it.name) }
        }
}
