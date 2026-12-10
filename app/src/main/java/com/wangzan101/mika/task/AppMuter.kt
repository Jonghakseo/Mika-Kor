// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.cap.phone.shell.AppAudioKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Keeps apps on Mika's display silent during a task. PLAY_AUDIO is set per "package + user" ([AppAudioKey]); the original copy and other copies (clones, work profile) are muted separately.
 *
 * - [beforeOpen]: when Mika is about to start an app, mute it before the launch is sent so the first few seconds are silent; if this step fails, don't report it yet, retry once it actually opens.
 * - [opened]: an app appears on Mika's display (the launch target, or one opened from another app, or another copy coming to the top): mute it if not muted yet; if it can't be muted, record it as "may make sound".
 * - [notOpened]: the launch was refused (not installed, the user is using it...): immediately restore the one muted early that didn't open, so it isn't silenced for nothing during the task.
 * - [release]: give this app's sound back when the user takes over; a later [opened] mutes it again.
 * - [unmute]: the user explicitly restores sound; for the rest of this task it is no longer muted automatically, and stays audible even after the takeover is handed back.
 * - [muteAgain]: the user explicitly mutes again (the reverse of [unmute]); skips the auto-mute judgment, and stays muted even when visible on the main screen.
 * - [releaseShownOnMain]: a muted app has become visible on the user's main screen (the user opened it, moved it over, or opened it from a notification): give its sound back,
 *   whether the task is working, paused or waiting for the user right now; when it comes back to Mika's display, [opened] mutes it as usual.
 * - [check]: every few seconds, cross-check what the system reports as "really making sound right now". A muted app that makes sound twice in a row means this phone's PLAY_AUDIO didn't stop it:
 *   take the second path first (apply a mute volume shape to its players); if it still makes sound, record it as "may make sound". Other apps on Mika's display that make sound and aren't muted yet are muted as usual.
 *   The sound button of the small window looks at [silenced] (really muted), not just whether the mute command succeeded. When the system doesn't report mute reasons (before Android 14), no check is done and the command result is taken as is.
 *
 * Not touched: Mika itself; system packages without a home screen entry point (system UI, choosers, permission dialogs and the like; muting them would also mute system sounds);
 * what the user can see on the main screen right now (muting applies per package, so it would also silence what the user is using). When muting is turned off in settings, nothing is muted.
 * At the finish, [AudioMute.restoreAll] restores everything together, including those muted midway through the task.
 */
class AppMuter(
    private val audio: AudioMute,
    /** Settings > Task running "Mute the app being used"; read fresh each time, so turning it off midway through a task also takes effect. */
    private val enabled: () -> Boolean,
    /** Whether this package can be muted (see the first two items under "Not touched" in the class doc). */
    private val mutable: (packageName: String) -> Boolean,
    /** This package (the [user] copy, null for the original copy) is visible on the main screen right now. */
    private val onMainScreen: (packageName: String, user: Int?) -> Boolean,
    /** Should have been muted but wasn't: the task progress shows "This app may make sound". */
    private val failed: (packageName: String) -> Unit,
    /** The keys, among [keys] and the apps on display [displayId], that are really making sound right now; null when it can't tell (the system doesn't report mute reasons, or the read fails). */
    private val audible: (displayId: Int, keys: Set<String>) -> Set<String>? = { _, _ -> null },
) {
    /** Keys muted during this task (not yet restored). */
    private val muted = HashSet<String>()

    /** Keys muted before launch that haven't been seen opening yet: used to restore them when the launch is refused. */
    private val early = HashSet<String>()

    /** Keys whose sound the user explicitly restored; not muted automatically again during this task. */
    private val unmuted = HashSet<String>()

    /** Keys the user explicitly muted again ([muteAgain]): not restored even when visible on the main screen. */
    private val forced = HashSet<String>()

    /** Keys making sound at the last [check]. */
    private var heardBefore: Set<String> = emptySet()

    /** Keys muted yet making sound at two [check]s in a row: PLAY_AUDIO didn't stop them. */
    private val loud = HashSet<String>()

    /** Keys that already took the second path (a mute volume shape on their players); when the sound is given back, the shell removes it as well, and they are forgotten here too. */
    private val shaped = HashSet<String>()

    /** Keys already warned about as "may make sound" after a check, so not every check warns again. */
    private val warned = HashSet<String>()

    private val _silenced = MutableStateFlow<Set<String>>(emptySet())

    /** Keys really muted right now: muted, and not making sound when checked. The sound button of the small window shows this. */
    val silenced: StateFlow<Set<String>> = _silenced.asStateFlow()

    /** Keys whose sound the user explicitly restored and that haven't been muted again (not muted automatically again during this task). */
    private val _userUnmuted = MutableStateFlow<Set<String>>(emptySet())
    val userUnmuted: StateFlow<Set<String>> = _userUnmuted.asStateFlow()

    @Synchronized
    fun beforeOpen(packageName: String, user: Int?) {
        val key = AppAudioKey.of(packageName, user)
        if (key in muted || key in unmuted || !wanted(packageName) || onMainScreen(packageName, user)) return
        if (audio.mute(key)) {
            muted += key
            early += key
            publish()
        }
    }

    @Synchronized
    fun opened(packageName: String, user: Int?) {
        val key = AppAudioKey.of(packageName, user)
        early -= key
        if (key in muted || key in unmuted || !wanted(packageName)) return
        // The user is using it on the main screen: don't mute it, and say plainly that it may make sound
        if (onMainScreen(packageName, user) || !audio.mute(key)) {
            failed(packageName)
            return
        }
        muted += key
        publish()
    }

    @Synchronized
    fun notOpened(packageName: String, user: Int?) {
        val key = AppAudioKey.of(packageName, user)
        if (!early.remove(key)) return
        if (audio.restore(key)) forget(key)
    }

    /** Restore one app's sound (user takeover); returns false if it can't be restored, and it stays in the record to retry at the finish. */
    @Synchronized
    fun release(packageName: String, user: Int?): Boolean {
        val key = AppAudioKey.of(packageName, user)
        early -= key
        if (!audio.restore(key, force = true)) return false
        forget(key)
        forced -= key
        return true
    }

    /** For muted apps visible on the main screen right now (except those the user explicitly muted again), give their sound back; those that can't be restored stay to retry next time. */
    @Synchronized
    fun releaseShownOnMain() {
        (muted - forced).forEach { key ->
            val (pkg, user) = AppAudioKey.parse(key) ?: return@forEach
            if (onMainScreen(pkg, user) && audio.restore(key, force = true)) {
                forget(key)
                early -= key
            }
        }
    }

    /**
     * The user explicitly restores sound. On success it is no longer muted automatically during this task; on failure the mute and its persisted record are kept,
     * so tapping again can retry, and restoreAll at the task's finish can still restore it.
     */
    @Synchronized
    fun unmute(packageName: String, user: Int?): Boolean {
        val key = AppAudioKey.of(packageName, user)
        if (!audio.restore(key, force = true)) return false
        early -= key
        forget(key)
        forced -= key
        unmuted += key
        _userUnmuted.value = unmuted.toSet()
        return true
    }

    /**
     * The user explicitly mutes again (the reverse action in the small window). Skips the auto-mute judgment: explicit intent wins, and it is muted even when visible on the main screen.
     * On success it goes back to automatic management, consistent with the mute ledger and restored at the finish as usual; on failure the restored state is kept so it can be retried.
     */
    @Synchronized
    fun muteAgain(packageName: String, user: Int?): Boolean {
        val key = AppAudioKey.of(packageName, user)
        if (!audio.mute(key)) return false
        early -= key
        unmuted -= key
        muted += key
        forced += key
        // The user wants it muted: show it as muted first; if later checks still hear it, change it back to reflect what actually happens
        loud -= key
        _userUnmuted.value = unmuted.toSet()
        publish()
        return true
    }

    /**
     * Check once (every few seconds while a task runs; rules in the class doc). System readings are taken outside the lock, so waiting on the shell doesn't block other mute operations.
     * It only counts after making sound twice in a row: right after muting, or right as playback starts, the system may not have recorded the mute reason yet.
     */
    fun check(displayId: Int) {
        val keys = synchronized(this) { if (!enabled() && muted.isEmpty()) return; muted.toSet() }
        val heard = audible(displayId, keys) ?: return
        // Other apps on Mika's display that make sound and haven't been muted (the one on the same display that isn't in front): muted as usual the first time they are heard
        val newcomers = synchronized(this) { heard - muted - heardBefore }
        newcomers.forEach { key -> AppAudioKey.parse(key)?.let { (pkg, user) -> opened(pkg, user) } }
        synchronized(this) {
            val confirmed = HashSet<String>()
            for (key in heard) {
                if (key !in muted) continue
                val pkg = AppAudioKey.parse(key)?.first ?: continue
                val twice = key in heardBefore
                if (twice) confirmed += key
                when {
                    // Already given a mute volume shape: apply it to newly appearing players too; if it is still making sound in a row after that, neither path stopped it
                    key in shaped -> {
                        audio.silence(key)
                        if (twice) warn(key, pkg)
                    }
                    // PLAY_AUDIO didn't stop it: take the second path and look again at the next check; if it can't be applied, warn truthfully
                    twice -> {
                        shaped += key
                        if (!audio.silence(key)) warn(key, pkg)
                    }
                }
            }
            loud.clear()
            loud += confirmed
            heardBefore = heard
            publish()
        }
    }

    private fun warn(key: String, packageName: String) {
        if (warned.add(key)) failed(packageName)
    }

    /** The sound was given back: no longer counted as muted, and the check results are forgotten too (the shell already removed the mute volume shape when restoring). */
    private fun forget(key: String) {
        muted -= key
        loud -= key
        shaped -= key
        publish()
    }

    private fun publish() {
        _silenced.value = muted - loud
    }

    private fun wanted(packageName: String) = enabled() && mutable(packageName)
}
