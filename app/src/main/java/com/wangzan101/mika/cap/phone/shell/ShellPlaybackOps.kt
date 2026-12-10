// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.shell

import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.VolumeShaper
import android.util.Log
import com.wangzan101.mika.cap.phone.shell.ShellService.Companion.PER_USER_RANGE
import com.wangzan101.mika.cap.phone.shell.ShellService.Companion.TAG
import com.wangzan101.mika.cap.phone.shell.ShellService.Companion.TASK_INFO

// Helper service: checks that a muted app really is silent; when PLAY_AUDIO can't block it, applies a mute curve to its players

private val CONFIG = AudioPlaybackConfiguration::class.java

/**
 * The current players (with mute reasons, see [AudiblePlayback]). First asks the audio service (it only gives uid and mute reasons with MODIFY_AUDIO_ROUTING,
 * and getMutedBy only exists from Android 14); when uids are hidden, reads `dumpsys audio` instead. null when neither can be read.
 */
internal fun ShellService.players(): List<AudiblePlayback.Player>? {
    val viaApi = runCatching {
        val mutedOf = runCatching { CONFIG.getMethod("getMutedBy") }.getOrNull()
        activeConfigs().map { c ->
            AudiblePlayback.Player(c.piid(), clientUid(c), playerState(c) == AppsAfterTask.PLAYER_STATE_STARTED, mutedOf?.invoke(c) as Int?)
        }
    }.onFailure { Log.w(TAG, "playback configurations unavailable", it) }.getOrNull()
    if (viaApi != null && viaApi.none { it.uid < 0 }) return viaApi
    return sh("dumpsys", "audio").takeIf { it.first == 0 }?.second?.let(AudiblePlayback::parseDumpsys)
}

/** Implementation of [ShellService.audibleApps]: the keys, among [keys] and the apps on Mika's display [displayId], that are really making sound right now. */
internal fun ShellService.audibleKeysOn(displayId: Int, keys: Array<String>?): Array<String>? {
    val uids = AudiblePlayback.audibleUids(players() ?: return null) ?: return null
    val candidates = LinkedHashMap<String, Pair<String, Int>>()
    keys.orEmpty().forEach { k -> AppAudioKey.parse(k)?.let { (pkg, user) -> candidates[k] = pkg to (user ?: myUser) } }
    if (displayId >= 0 && ownDisplay(displayId)) {
        for (t in tasksOn(displayId)) {
            val user = runCatching { TASK_INFO.getField("userId").getInt(t) }.getOrDefault(myUser)
            packagesOf(t).filter { it !in ownPackages }.forEach { pkg -> candidates[AppsAfterTask.keyOf(pkg, user, myUser)] = pkg to user }
        }
    }
    return AudiblePlayback.audibleKeys(uids, candidates) { packagesForUid(it) }.toTypedArray()
}

/**
 * Implementation of [ShellService.silencePlayers]: for the players this copy of the app ([user] empty is the normal copy) is playing right now, applies to each a VolumeShaper with volume fixed at 0
 * (the same path the system uses to duck other apps, unrelated to PLAY_AUDIO; the volume the app sets itself is not touched). Those applied are recorded, and [unsilence] removes them.
 */
internal fun ShellService.silenceApp(packageName: String, user: Int?): Boolean {
    val u = user ?: myUser
    val key = AppAudioKey.of(packageName, user)
    var done = 0
    for (c in activeConfigs()) {
        val uid = clientUid(c)
        if (uid < 0 || uid / PER_USER_RANGE != u || playerState(c) != AppsAfterTask.PLAYER_STATE_STARTED) continue
        if (packageName !in packagesForUid(uid)) continue
        if (applyShaper(c, 0f)) {
            synchronized(silencedPlayers) { silencedPlayers.getOrPut(key) { HashSet() } += c.piid() }
            done++
        }
    }
    return done > 0
}

/** Removes the mute curve applied to this copy of the app (replaced by the same one with volume fixed at 1, which equals none); does nothing if none was applied. */
internal fun ShellService.unsilence(packageName: String, user: Int?) {
    val piids = synchronized(silencedPlayers) { silencedPlayers.remove(AppAudioKey.of(packageName, user)) } ?: return
    runCatching { activeConfigs().filter { it.piid() in piids }.forEach { applyShaper(it, 1f) } }
        .onFailure { Log.w(TAG, "cannot lift player silencing", it) }
}

private fun ShellService.activeConfigs(): List<AudioPlaybackConfiguration> =
    context.getSystemService(AudioManager::class.java).activePlaybackConfigurations

private fun ShellService.packagesForUid(uid: Int): Set<String> =
    runCatching { context.packageManager.getPackagesForUid(uid)?.toSet() }.getOrNull().orEmpty()

private fun clientUid(c: AudioPlaybackConfiguration): Int = CONFIG.getMethod("getClientUid").invoke(c) as Int
private fun playerState(c: AudioPlaybackConfiguration): Int = CONFIG.getMethod("getPlayerState").invoke(c) as Int
private fun AudioPlaybackConfiguration.piid(): Int = CONFIG.getMethod("getPlayerInterfaceId").invoke(this) as Int

/**
 * Applies to the player, through PlayerProxy, a VolumeShaper with volume fixed at [volume], with the fixed ID [SHAPER_ID] (an unused one in the system-reserved range);
 * applying again with the same ID replaces the previous one. Returns false when the interface can't be obtained or the player is already released.
 */
private fun applyShaper(c: AudioPlaybackConfiguration, volume: Float): Boolean = runCatching {
    val proxy = CONFIG.getMethod("getPlayerProxy").invoke(c) ?: return false
    val builder = VolumeShaper.Configuration.Builder()
        .setCurve(floatArrayOf(0f, 1f), floatArrayOf(volume, volume))
        .setInterpolatorType(VolumeShaper.Configuration.INTERPOLATOR_TYPE_LINEAR)
        .setDuration(SHAPER_MS)
    VolumeShaper.Configuration.Builder::class.java.getMethod("setId", Int::class.javaPrimitiveType).invoke(builder, SHAPER_ID)
    proxy.javaClass.getMethod("applyVolumeShaper", VolumeShaper.Configuration::class.java, VolumeShaper.Operation::class.java)
        .invoke(proxy, builder.build(), VolumeShaper.Operation.PLAY)
    true
}.onFailure { Log.w(TAG, "cannot apply volume shaper", it) }.getOrDefault(false)

/** System VolumeShaper IDs are 0..15 (1 ducks other apps, 2 fades out, 3 and 4 also have uses); pick an unused one. */
private const val SHAPER_ID = 13
private const val SHAPER_MS = 50L
