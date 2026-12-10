// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.shell

/**
 * What to do with the apps on Mika's screen when a task ends (rules on the shell side, no system API, tested directly by unit tests).
 *
 * Kept by default: moved to the main screen, placed at the very back, so the user sees it in recents stopped on the page where Mika finished, and the next time Mika opens it, it continues from that page.
 * Apps making sound right now (playing audio or video) are closed by default, so they don't suddenly start sounding when the task ends and the mute is undone. What the model marked from the user's words ([keep] / [close])
 * takes priority over the default. Mika's own pages and pages that aren't normal app pages (home screen, recents and the like) are always closed with the display.
 */
object AppsAfterTask {
    /** Why a task was kept or closed; [wire] goes into the result and the run record. */
    enum class Why(val wire: String) {
        /** Marked by the model. */
        Marked("marked"),
        /** Making sound right now. */
        Playing("playing"),
        /** Can't read whether it is making sound, and Mika is muting it: it may suddenly sound when the mute is undone, so count it as making sound. */
        PlaybackUnknown("playback_unknown"),
        /** Default: keep. */
        Default("default"),
        /** Mika's own page. */
        Own("mika"),
        /** A page that isn't a normal app. */
        NotApp("not_app"),
        /** This system can't move tasks, so close with the display as before. */
        MoveUnsupported("move_not_supported"),
        /** Still visible after moving to the main screen and waiting until the timeout: it can't stay in front of the user, so move it back to Mika's screen and close it with the display. */
        StillInFront("still_in_front"),
    }

    /**
     * One task on the screen: [keys] are keys built from the packages its pages belong to (see [keyOf]), [playing] is null when it can't be read,
     * [muted] means Mika is muting it right now (undone at wrap-up).
     */
    data class Task(val id: Int, val keys: List<String>, val standard: Boolean, val own: Boolean, val playing: Boolean?, val muted: Boolean = false)

    data class Fate(val task: Task, val keep: Boolean, val why: Why) {
        val key: String get() = task.keys.firstOrNull().orEmpty()
    }

    /** Key: for the original copy (in Mika's user) it is the package name, for another copy it is package@user, written the same way as the mute records ([AppAudioKey]). */
    fun keyOf(packageName: String, userId: Int, myUser: Int): String =
        AppAudioKey.of(packageName, userId.takeIf { it != myUser && it >= 0 })

    /** Convert the keys the model marked into the same form: another copy written with Mika's own user equals the original copy; malformed ones are dropped. */
    fun normalize(keys: Array<String>?, myUser: Int): Set<String> = keys.orEmpty().mapNotNull { k ->
        AppAudioKey.parse(k)?.let { (pkg, user) -> AppAudioKey.of(pkg, user?.takeIf { it != myUser }) }
    }.toSet()

    fun decide(tasks: List<Task>, keep: Set<String>, close: Set<String>): List<Fate> = tasks.map { t ->
        when {
            t.own -> Fate(t, false, Why.Own)
            !t.standard -> Fate(t, false, Why.NotApp)
            t.keys.any { it in close } -> Fate(t, false, Why.Marked)
            t.keys.any { it in keep } -> Fate(t, true, Why.Marked)
            t.playing == true -> Fate(t, false, Why.Playing)
            // Can't read whether it is making sound: keep it if it isn't muted (if it were going to make sound it already would, and wrap-up changes nothing); if muted, count it as making sound, so it doesn't suddenly sound when the mute is undone
            t.playing == null && t.muted -> Fate(t, false, Why.PlaybackUnknown)
            else -> Fate(t, true, Why.Default)
        }
    }

    /**
     * Look again after moving it: if not marked keep and it has started making sound now, change to close (it would sound as soon as the mute is undone). Ones marked keep are still kept.
     */
    fun recheck(fate: Fate, playingNow: Boolean?): Fate =
        if (fate.keep && fate.why != Why.Marked && playingNow == true) fate.copy(keep = false, why = Why.Playing) else fate

    /**
     * The uids currently playing in `dumpsys audio`: one line per player, `AudioPlaybackConfiguration piid:.. u/pid:<uid>/<pid> state:started ..`.
     * null when the output isn't recognized as the audio service's (no playback record section); the caller treats it as "can't read".
     */
    fun playingUids(dumpsys: String): Set<Int>? {
        if (!dumpsys.contains(PLAYBACK_SECTION)) return null
        return dumpsys.lineSequence().filter { "AudioPlaybackConfiguration" in it }
            .mapNotNull { PLAYER.find(it) }
            .filter { it.groupValues[2] == "started" }
            .mapNotNull { it.groupValues[1].toIntOrNull() }
            .filter { it >= 0 }
            .toSet()
    }

    /** A closed entry in the result: key:reason. */
    fun closedEntry(f: Fate): String = "${f.key}:${f.why.wire}"

    /**
     * One line in the diagnostics: counts only, no package names (diagnostics don't record what is installed or what was opened).
     * E.g. "kept 1, closed 1 (playing 1)", "closed 2 (move not supported)", "none".
     */
    fun diagnosticsLine(kept: Int, closed: List<String>, note: String?): String {
        if (kept == 0 && closed.isEmpty()) return note?.let { "none ($it)" } ?: "none"
        val reasons = closed.map { it.substringAfterLast(':') }.groupingBy { it }.eachCount()
            .entries.sortedBy { it.key }.joinToString(", ") { "${it.key.replace('_', ' ')} ${it.value}" }
        val parts = listOfNotNull(
            "kept $kept".takeIf { kept > 0 },
            if (closed.isEmpty()) null else "closed ${closed.size}" + (if (reasons.isEmpty()) "" else " ($reasons)"),
        )
        return parts.joinToString(", ") + (note?.let { "; $it" } ?: "")
    }

    // Bundle of finishDisplay
    const val KEY_KEPT = "kept"
    const val KEY_CLOSED = "closed"
    const val KEY_NOTE = "note"

    /** Text written into note when a move isn't possible. */
    const val NOTE_MOVE_UNSUPPORTED = "move not supported"
    const val NOTE_PLAYBACK_UNKNOWN = "playback unknown"
    /** A task stayed visible after being moved, so it wasn't kept. */
    const val NOTE_STILL_IN_FRONT = "still visible on main, closed"
    /** Prefixed with a count: moved but couldn't be unhidden, so it is invisible in recents; moved back and fixed the next time the same copy is opened. */
    const val NOTE_LEFT_HIDDEN = "left hidden on main"
    /** Couldn't read the main screen's task list, so it wasn't checked whether the kept ones went to the back. */
    const val NOTE_SETTLE_UNKNOWN = "behind check unavailable"

    // AudioPlaybackConfiguration.PLAYER_STATE_STARTED
    const val PLAYER_STATE_STARTED = 2
    private const val PLAYBACK_SECTION = "PlaybackActivityMonitor"
    private val PLAYER = Regex("""u/pid:(-?\d+)/-?\d+\s+state:(\w+)""")
}

/**
 * A task left behind on the main screen when a task ended ([ShellService.kept]): key and time it was kept ([android.os.SystemClock.elapsedRealtime]).
 */
internal data class KeptTask(val key: String, val keptAt: Long) {
    /**
     * If, after being kept, the user brought it to the foreground themselves (the last active time [lastActiveTime] the system records is later than the keep time), it belongs to the user:
     * when Mika opens this app again it doesn't move it, and a reopen doesn't close it. If the last active time can't be read (null), it still counts as kept by Mika.
     */
    fun userTookOver(lastActiveTime: Long?): Boolean = lastActiveTime != null && lastActiveTime > keptAt
}
