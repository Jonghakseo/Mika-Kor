// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.device.shell

/**
 * The answer of su on a rooted phone. [Granted]: it agreed and ran the command with the requested identity; [Denied]: it refused (or su exited without running the command);
 * [NoAnswer]: no reply by the time limit (nobody tapped the permission dialog, or the root manager is stuck); [WrongUid]: it agreed but could not switch to the requested identity (this su does not support specifying a user).
 */
enum class SuAnswer { Granted, Denied, NoAnswer, WrongUid }

/** Finds su and reads its answer: judges only by capability (whether the file exists, which uid the command runs as), not by whose root it is. */
object SuProbe {
    /** Common locations of su: a few in the system PATH and a few that root solutions often use. Other entries in PATH are searched too. */
    val DIRS = listOf("/system/bin", "/system/xbin", "/sbin", "/su/bin", "/system/sbin", "/vendor/bin", "/odm/bin", "/debug_ramdisk")

    /** Full path of the first su that exists; null if none. [path] is the PATH environment variable, [exists] checks whether the file is there (replaced in tests). */
    fun find(path: String?, exists: (String) -> Boolean): String? =
        (path.orEmpty().split(':').map { it.trim().trimEnd('/') }.filter { it.startsWith("/") } + DIRS)
            .distinct().map { "$it/su" }.firstOrNull(exists)

    private val UID = Regex("""uid=(\d+)""")

    /** The uid in the output of `id` or `id -u`; null if it can't be read. su may print a few lines of prompts in front, so search line by line. */
    fun uid(output: String): Int? =
        UID.find(output)?.groupValues?.get(1)?.toIntOrNull()
            ?: output.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && it.all(Char::isDigit) }?.toIntOrNull()

    /**
     * The answer after running a command such as `su … -c id`. [output] is the output su gave (an empty string if it exited without any output);
     * [timedOut]: no reply by the time limit; [expectUid]: the requested identity. A wrong uid counts as [SuAnswer.WrongUid]; no readable uid counts as denied.
     */
    fun answer(output: String, timedOut: Boolean, expectUid: Int): SuAnswer {
        val uid = uid(output)
        return when {
            uid == expectUid -> SuAnswer.Granted
            uid != null -> SuAnswer.WrongUid
            timedOut -> SuAnswer.NoAnswer
            else -> SuAnswer.Denied
        }
    }

    /** Arguments for running one command as root: `su -c <command>` (every vendor's su accepts this form; the command is handed to sh as is, as a single argument). */
    fun rootArgs(su: String, command: String): List<String> = listOf(su, "-c", command)

    /**
     * Arguments for running one command with the shell identity (uid 2000): `su 2000 -c <command>`. The su user argument goes before the options,
     * because some su treat every argument after -c as the command. An su that can't switch is detected from the uid the command runs as (see [answer]).
     */
    fun shellArgs(su: String, command: String): List<String> = listOf(su, HelperHandoff.SHELL_UID.toString(), "-c", command)
}

/**
 * Whether "start the phone helper automatically with root" can be used at this moment. [Off]: the user has not asked for it, or there is no explicit permission result yet;
 * [Ready]: the user asked for it, su is present, and su has been confirmed to switch to the shell identity; the rest mean it can't be used after permission was granted, each with its own sentence for the user.
 * [Gone] su is no longer on the phone; [Denied] su refused; [NoAnswer] su did not reply; [NoShellUid] su can't switch to the shell identity.
 * For the last three, su is only asked again after the user taps retry (the permission dialog is not shown over and over).
 */
enum class RootStart {
    Off, Ready, Gone, Denied, NoAnswer, NoShellUid;

    /** The failure reported in the status when it is turned on but can't be used; null for [Off] and [Ready]. */    val failure: BuiltinShellFailure?
        get() = when (this) {
            Off, Ready -> null
            Gone -> BuiltinShellFailure.RootUnavailable
            Denied -> BuiltinShellFailure.RootDenied
            NoAnswer -> BuiltinShellFailure.RootNoAnswer
            NoShellUid -> BuiltinShellFailure.RootNoShellUid
        }

    companion object {
        /** [enabled]: whether the user asked for automatic start; [suPresent]: su can be found; [last]: the answer su explicitly gave. */
        fun of(enabled: Boolean, suPresent: Boolean, last: SuAnswer?): RootStart = when {
            !enabled || last == null -> Off
            !suPresent -> Gone
            last == SuAnswer.Denied -> Denied
            last == SuAnswer.NoAnswer -> NoAnswer
            last == SuAnswer.WrongUid -> NoShellUid
            else -> Ready
        }
    }
}

/**
 * What the root item in settings looks like at this moment (a pure state machine): with no su it is not shown at all; while su is being asked it is [Pending],
 * after asking it becomes [Granted] / [Denied] / [NoAnswer] / [NoShellUid] according to the answer; [Unknown] if never asked.
 */
enum class RootGrant {
    Unknown, Pending, Granted, Denied, NoAnswer, NoShellUid;

    companion object {
        fun of(answer: SuAnswer?): RootGrant = when (answer) {
            null -> Unknown
            SuAnswer.Granted -> Granted
            SuAnswer.Denied -> Denied
            SuAnswer.NoAnswer -> NoAnswer
            SuAnswer.WrongUid -> NoShellUid
        }
    }
}
