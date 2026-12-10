// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.shell

/**
 * Rules for "really making sound right now" (shell side, no system API, tested directly by unit tests).
 *
 * In the system's AudioPlaybackConfiguration, a player that is playing (started) isn't necessarily audible: a player blocked by PLAY_AUDIO is still started,
 * and from Android 14 the system separately records what muted it (getMutedBy / `mutedState:` in dumpsys; PLAY_AUDIO blocking is the appOps / opPlayAudio bit).
 * Only a player that is playing and not muted for any reason counts as really making sound; muted ones (PLAY_AUDIO, the app setting its own volume to 0, volume curve, master mute, volume 0) don't count.
 * When the system doesn't report the mute reason (before Android 14) it can't be told apart, so always answer "don't know" instead of treating started as sound, so an already muted app isn't misreported as making sound.
 */
object AudiblePlayback {
    /** One player: [mutedBy] is the MUTED_BY_* bits (0 means not muted), null when the system doesn't report it. */
    data class Player(val piid: Int, val uid: Int, val started: Boolean, val mutedBy: Int?)

    /** The uids making sound; null when a playing player's mute reason can't be read (can't tell). */
    fun audibleUids(players: List<Player>): Set<Int>? {
        val started = players.filter { it.started && it.uid >= 0 }
        if (started.any { it.mutedBy == null }) return null
        return started.filter { it.mutedBy == 0 }.mapTo(HashSet()) { it.uid }
    }

    /**
     * The keys in [candidates] (key → package name, user) making sound right now. When a uid belongs to a user (a [PER_USER_RANGE] block)
     * and that uid has this package (packages sharing a uid count as the same), that copy counts as making sound.
     */
    fun audibleKeys(audibleUids: Set<Int>, candidates: Map<String, Pair<String, Int>>, packagesOf: (uid: Int) -> Set<String>): Set<String> {
        if (audibleUids.isEmpty()) return emptySet()
        val owners = audibleUids.associateWith(packagesOf)
        return candidates.filterValues { (pkg, user) ->
            owners.any { (uid, pkgs) -> uid / PER_USER_RANGE == user && pkg in pkgs }
        }.keys
    }

    /**
     * Read players from `dumpsys audio` (the fallback when uids are hidden or the API is unavailable). Lines without `mutedState:` (before Android 14)
     * get null as the mute reason. null when the player section can't be read.
     */
    fun parseDumpsys(dumpsys: String): List<Player>? {
        if (!dumpsys.contains(PLAYBACK_SECTION)) return null
        return dumpsys.lineSequence().filter { "AudioPlaybackConfiguration" in it }.mapNotNull { line ->
            val m = PLAYER.find(line) ?: return@mapNotNull null
            val uid = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null
            Player(
                piid = PIID.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: -1,
                uid = uid,
                started = m.groupValues[2] == "started",
                mutedBy = mutedState(line),
            )
        }.toList()
    }

    /** `mutedState:none` → 0; `mutedState:opPlayAudio clientVolume` (or other reasons the system adds) → non-zero; null when the field is absent. */
    internal fun mutedState(line: String): Int? {
        val at = line.indexOf(MUTED_STATE)
        if (at < 0) return null
        val first = line.substring(at + MUTED_STATE.length).trim().substringBefore(' ')
        return when (first) {
            "" -> null
            "none" -> 0
            else -> 1
        }
    }

    // android.os.UserHandle.PER_USER_RANGE
    const val PER_USER_RANGE = 100_000
    private const val PLAYBACK_SECTION = "PlaybackActivityMonitor"
    private const val MUTED_STATE = "mutedState:"
    private val PLAYER = Regex("""u/pid:(-?\d+)/-?\d+\s+state:(\w+)""")
    private val PIID = Regex("""piid:(-?\d+)""")
}
