// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.diag.MikaLog
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.wangzan101.mika.settings.KeyCipher
import com.wangzan101.mika.settings.KeystoreKeyCipher
import com.wangzan101.mika.shell.IMikaShell
import com.wangzan101.mika.cap.phone.shell.AppAudioKey
import com.wangzan101.mika.cap.phone.a11y.AppCopyReader
import com.wangzan101.mika.cap.phone.shell.SharedShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/** A persisted set of "original values"; a null value means the item didn't exist originally. [load] returns null when there is no record. */
interface MarkerStore {
    fun load(): Map<String, String?>?
    fun save(values: Map<String, String?>)
    fun clear()
}

/** Stored in SharedPreferences with a synchronous commit: it must be on disk before the system state is changed. */
class PrefsMarker(private val prefs: SharedPreferences, private val name: String) : MarkerStore {
    override fun load(): Map<String, String?>? {
        val keys = prefs.getStringSet("$name.keys", null) ?: return null
        return keys.associateWith { prefs.getString("$name.v.$it", null) }
    }

    override fun save(values: Map<String, String?>) {
        val e = prefs.edit()
        clearInto(e)
        e.putStringSet("$name.keys", values.keys.toSet())
        values.forEach { (k, v) -> e.putString("$name.v.$k", v) }
        e.commit()
    }

    override fun clear() {
        prefs.edit().also { clearInto(it) }.commit()
    }

    private fun clearInto(e: SharedPreferences.Editor) {
        prefs.all.keys.filter { it.startsWith("$name.") }.forEach { e.remove(it) }
    }
}

/** Shell capabilities needed for muting. The argument is the mute key (see [AppAudioKey]): for the original app it is the package name; for the copy in another user it carries the user ID. */
interface AudioPort {
    /** Current PLAY_AUDIO mode; null when it can't be read. */
    fun mode(packageName: String): String?
    fun mute(packageName: String): Boolean
    fun setMode(packageName: String, mode: String): Boolean
    /** The second path when PLAY_AUDIO can't block it: apply a mute curve to the players it is playing on right now; removed together with restoring the mode. Returns false if it can't be applied. */
    fun silence(packageName: String): Boolean = false
}

class ShellAudio(private val shell: IMikaShell) : AudioPort {
    override fun mode(packageName: String): String? = runCatching {
        val (pkg, user) = AppAudioKey.parse(packageName) ?: return null
        if (user == null) shell.getAudioMode(pkg) else shell.getAudioModeInUser(pkg, user)
    }.getOrNull()

    override fun mute(packageName: String): Boolean = runCatching {
        val (pkg, user) = AppAudioKey.parse(packageName) ?: return false
        if (user == null) shell.setAudioMuted(pkg, true) else shell.setAudioMutedInUser(pkg, user, true)
    }.getOrDefault(false)

    override fun setMode(packageName: String, mode: String): Boolean = runCatching {
        // Treat a malformed key as restored: keeping it wouldn't make it restorable
        val (pkg, user) = AppAudioKey.parse(packageName) ?: return true
        if (user == null) shell.setAudioMode(pkg, mode) else shell.setAudioModeInUser(pkg, user, mode)
    }.getOrDefault(false)

    override fun silence(packageName: String): Boolean = runCatching {
        val (pkg, user) = AppAudioKey.parse(packageName) ?: return false
        shell.silencePlayers(pkg, user ?: AppCopyReader.myUser)
    }.getOrDefault(false)
}

/**
 * Mute the target app during a task. Before muting, write the original mode into a persisted record: the shell service ends together with the Mika process,
 * so the original value in its memory is lost, and only this record lets the next start restore it.
 *
 * When several tasks mute the same app (same key) one after another they share one original value: a later task doesn't read the current mode (by then it is the mute value Mika wrote),
 * but copies the original value from the existing record ([priorElsewhere]); at the finish, if another running task still mutes it ([heldElsewhere]), it only deletes its own record and doesn't write back;
 * only the last task to let go writes the original value back. When the user wants it to make sound (takeover, visible on the main screen, explicit restore), [restore] with force writes it back regardless.
 */
class AudioMute(
    private val port: AudioPort,
    private val store: MarkerStore,
    /** The original value of this key in other tasks' records (running, or not successfully restored); null if none. */
    private val priorElsewhere: (key: String) -> String? = { null },
    /** Another running task still mutes this key. */
    private val heldElsewhere: (key: String) -> Boolean = { false },
    /** The instances of all tasks share one lock, so record reads and writes don't interleave. */
    private val lock: Any = Any(),
) {
    fun mute(packageName: String): Boolean = synchronized(lock) {
        val saved = store.load().orEmpty()
        if (packageName !in saved) {
            val prior = priorElsewhere(packageName) ?: port.mode(packageName) ?: return false
            store.save(saved + (packageName to prior))
        }
        port.mute(packageName)
    }

    /** The second path when it is muted but still making sound (see [AudioPort.silence]); the shell undoes it together with [restore]. */
    fun silence(packageName: String): Boolean = port.silence(packageName)

    /**
     * Restore just one app; if it can't be restored, keep it in the record. One that was never muted counts as restored.
     * Without [force], if another running task still mutes it, only delete its own record; with [force] (the user wants sound), write the original value back regardless.
     */
    fun restore(packageName: String, force: Boolean = false): Boolean = synchronized(lock) {
        val saved = store.load().orEmpty()
        if (packageName !in saved) return true
        if ((force || !heldElsewhere(packageName)) && !port.setMode(packageName, saved[packageName] ?: "default")) return false
        val left = saved - packageName
        if (left.isEmpty()) store.clear() else store.save(left)
        true
    }

    /** Restore all apps in the record (those still muted by another running task only get their record deleted); those that can't be restored stay in the record for next time. */
    fun restoreAll(setMode: (String, String) -> Boolean = port::setMode): Boolean = synchronized(lock) {
        val saved = store.load() ?: return true
        val left = saved.filterNot { (pkg, mode) -> heldElsewhere(pkg) || setMode(pkg, mode ?: "default") }
        if (left.isEmpty()) store.clear() else store.save(left)
        left.isEmpty()
    }
}

/**
 * Encrypted backup of the user's original clipboard text (and the text Mika put in) while Mika borrows the clipboard to paste: when the shell process is killed together with Mika,
 * the original clipboard in its memory is gone, and the next start can only use this to give the user's content back. Encrypted with [cipher] and stored as text, deleted after restoring.
 */
class ClipBackup(private val read: () -> String?, private val write: (String?) -> Unit, private val cipher: KeyCipher) {
    fun save(original: String, ours: String) {
        val plain = buildJsonObject { put("original", original); put("ours", ours) }.toString().toByteArray()
        write(Base64.getEncoder().encodeToString(cipher.encrypt(plain)))
    }

    /** (original text, text Mika put in); null when there is no backup or it can't be decrypted (the key has changed). */
    fun load(): Pair<String, String>? = runCatching {
        val data = read() ?: return null
        val o = Json.parseToJsonElement(String(cipher.decrypt(Base64.getDecoder().decode(data)))).jsonObject
        o.getValue("original").jsonPrimitive.content to o.getValue("ours").jsonPrimitive.content
    }.getOrNull()

    fun clear() = write(null)
}

/**
 * System changes left behind after Mika exits abnormally (muted apps, the clipboard temporarily replaced while pasting, system animations turned off), restored at the next start.
 * There is one mute record per task (by [TaskRun.key]), so when several tasks run at once each records its own packages.
 * Changes during a task are cleaned up by the task itself at its finish; recovery only handles the ones nobody cleaned up: records of still-running tasks ([live]) are left alone,
 * and the clipboard is not restored while a task is running (it may be borrowing the clipboard to paste right then).
 * The App creates one and hands it out through [Owner] ([live] must be shared across tasks); when waiting for the helper it uses the process-wide shared [sharedShell].
 */
class TaskRecovery(context: Context, private val sharedShell: SharedShell) {
    private val app = context.applicationContext
    private val clipCipher by lazy { KeystoreKeyCipher(CLIP_KEY_ALIAS) }

    /** Shared by recovery and the registration at task start, so the two don't interleave. */
    val lock = Mutex()

    /** Tasks still running; empty after the process is killed, so all records go to recovery. */
    private val live = ConcurrentHashMap.newKeySet<String>()

    /** The lock shared by all tasks' [AudioMute]: when the same app is muted one after another, the original value and the release order are computed over all records. */
    private val audioLock = Any()

    fun audioMute(shell: IMikaShell, runKey: String): AudioMute {
        val own = "${MUTED}_$runKey"
        fun records(names: Collection<String>) = names.filter { it != own }.mapNotNull { PrefsMarker(prefs(), it).load() }
        return AudioMute(
            ShellAudio(shell), marker(runKey),
            priorElsewhere = { key -> records(markerNames()).firstOrNull { key in it }?.let { it[key] ?: "default" } },
            heldElsewhere = { key -> records(liveNames()).any { key in it } },
            lock = audioLock,
        )
    }

    private fun marker(runKey: String) = PrefsMarker(prefs(), "${MUTED}_$runKey")

    /** All existing mute record names (including the one from the old version). */
    private fun markerNames(): List<String> =
        prefs().all.keys.filter { it.startsWith(MUTED) && it.endsWith(".keys") }.map { it.removeSuffix(".keys") }

    private fun liveNames() = live.mapTo(HashSet()) { "${MUTED}_$it" }

    fun pending(): Boolean =
        markerNames().any { it !in liveNames() } ||
            (live.isEmpty() && (prefs().getBoolean(CLIP_HELD, false) || animations(null).holding))

    /** The system animation switch; [shell] is only used when this process lacks WRITE_SECURE_SETTINGS. */
    private fun animations(shell: IMikaShell?) = AnimationHold(GlobalSettings(app) { shell }, PrefsMarker(prefs(), ANIMATIONS))

    /** Turn off system animations before a task does its work (several tasks running at once share one original value); if that fails, work as usual anyway. */
    suspend fun holdAnimations(shell: IMikaShell) = lock.withLock {
        withContext(Dispatchers.IO) { runCatching { animations(shell).hold() }.onFailure { MikaLog.w(TAG, "animations not turned off", it) } }
    }

    /** Task finish (after [endRun]): when no other task is running, restore system animations; whatever can't be restored is left for the next recovery. */
    suspend fun releaseAnimations(shell: IMikaShell?) = lock.withLock {
        if (live.isEmpty()) withContext(Dispatchers.IO) {
            if (runCatching { animations(shell).restore() }.getOrDefault(false) != true) MikaLog.w(TAG, "animations not restored yet")
        }
    }

    /** Task start: first restore leftovers nobody cleaned up, then register as running. */
    suspend fun beginRun(shell: IMikaShell, runKey: String) = lock.withLock {
        withContext(Dispatchers.IO) { recoverWith(shell) }
        live += runKey
    }

    /** Called after the task's finish (its own muting already restored); whatever wasn't restored stays in the record for recovery next time. */
    fun endRun(runKey: String) {
        live -= runKey
    }

    /** While pasting, the clipboard belongs to Mika; if the process ends during that time, the next start has the shell give the user's original clipboard back. */
    fun markClipHeld(held: Boolean) {
        prefs().edit().putBoolean(CLIP_HELD, held).apply { if (!held) remove(CLIP_BACKUP) }.commit()
    }

    private fun clipBackup() = ClipBackup(
        { prefs().getString(CLIP_BACKUP, null) },
        { v -> prefs().edit().apply { if (v == null) remove(CLIP_BACKUP) else putString(CLIP_BACKUP, v) }.commit() },
        clipCipher,
    )

    /** Back up after replacing the clipboard succeeds; if encryption fails, don't back up (only the restore after the process is killed is lost). */
    fun saveClip(original: String, ours: String) {
        runCatching { clipBackup().save(original, ours) }.onFailure { MikaLog.w(TAG, "clipboard backup not saved", it) }
    }

    /** Called while already holding [lock]. */
    fun recoverWith(shell: IMikaShell) {
        val records = markerNames().associateWith { PrefsMarker(prefs(), it) }
        val restored = synchronized(audioLock) { restoreRuns(records, ShellAudio(shell), liveNames()) }
        if (!restored) MikaLog.w(TAG, "muted apps not restored yet")
        if (live.isNotEmpty()) return
        if (!runCatching { animations(shell).restore() }.getOrDefault(false)) MikaLog.w(TAG, "animations not restored yet")
        // If the shell process is still there, restore the original clipboard it remembers (it won't touch the clipboard if the user has replaced it);
        // if the shell was killed too, restore from the encrypted backup; both steps only replace it while the clipboard still belongs to Mika
        val inShell = runCatching { shell.restoreClip() }.getOrDefault(false)
        val fromBackup = restoreClip(clipBackup()) { o, u -> shell.restoreClipText(o, u) }
        if (inShell && fromBackup) markClipHeld(false)
    }

    /**
     * Called at startup: if there are leftover changes, wait for the built-in helper to connect and then restore; if it doesn't come, leave it for next time (no waiting for the helper when this process can write system animations).
     * Don't hold the lock while waiting for the helper, so new tasks don't wait along; after taking the lock, check again whether leftovers remain.
     */
    suspend fun recover() {
        if (!pending()) return
        // System animations don't depend on the helper: if this process has WRITE_SECURE_SETTINGS, restore them first (after a phone reboot the helper is often not there)
        lock.withLock {
            if (live.isEmpty()) withContext(Dispatchers.IO) { runCatching { animations(null).restore() } }
        }
        if (!pending()) return
        val connection = sharedShell.acquire()
        try {
            val shell = withTimeoutOrNull(SHELL_WAIT_MS) { connection.shell.filterNotNull().first() } ?: return
            lock.withLock { if (pending()) recoverWith(shell) }
        } finally {
            sharedShell.release()
        }
    }

    private fun prefs() = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The Application that provides the single instance in the process. */
    interface Owner {
        val taskRecovery: TaskRecovery
    }

    companion object {
        private const val TAG = "MikaTask"
        private const val PREFS = "task_recovery"
        private const val SHELL_WAIT_MS = 60_000L
        private const val CLIP_HELD = "clip_held"
        private const val CLIP_BACKUP = "clip_backup"
        private const val CLIP_KEY_ALIAS = "mika-clip-backup"
        /** Original values recorded before turning off animations (see [AnimationHold]). */
        private const val ANIMATIONS = "animations"
        /** Each task's mute record name is muted_<task key>; the old version had only one, named muted, which is restored as well. */
        private const val MUTED = "muted"

        /**
         * While Mika keeps system animations off for its work, the user's original animator duration scale (1 if never set); null when they are not off.
         * Mika's own UI uses it to decide whether to animate, instead of following the 0 Mika set temporarily.
         */
        fun userAnimatorScale(context: Context): Float? {
            val saved = PrefsMarker(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE), ANIMATIONS).load() ?: return null
            val key = android.provider.Settings.Global.ANIMATOR_DURATION_SCALE
            // When this item has already been restored (only other items remain unrestored), use the system's current value
            if (key !in saved) return null
            return saved[key]?.toFloatOrNull() ?: 1f
        }

        fun of(context: Context): TaskRecovery = (context.applicationContext as? Owner)?.taskRecovery
            ?: error("the Application (${context.applicationContext.javaClass.name}) must implement TaskRecovery.Owner to give the task recovery")

        /**
         * Restore all muting in [records] (record name -> record) that doesn't belong to [live]; returns true when all are restored.
         * For keys still muted by a running task, only delete the leftover record and don't write back: that task remembers the same original value and writes it at its finish.
         */
        fun restoreRuns(records: Map<String, MarkerStore>, port: AudioPort, live: Set<String>): Boolean {
            val held = records.filterKeys { it in live }.values.flatMapTo(HashSet()) { it.load()?.keys.orEmpty() }
            // The same original value for the same package and user is tried only once. If different original values come up, they are still restored in record order.
            val attempts = HashMap<String, Pair<String, Boolean>>()
            return records.filterKeys { it !in live }.values.map { store ->
                AudioMute(port, store, heldElsewhere = { it in held }).restoreAll { pkg, mode ->
                    val previous = attempts[pkg]
                    if (previous?.first == mode) previous.second
                    else port.setMode(pkg, mode).also { attempts[pkg] = mode to it }
                }
            }.all { it }
        }

        /** Give the user's original clipboard back from the backup; the backup is only deleted once restored, when the user has copied something else, or when there is no backup; when it can't be read, it is left for next time. */
        fun restoreClip(backup: ClipBackup, restore: (original: String, ours: String) -> Boolean): Boolean {
            val (original, ours) = backup.load() ?: return true.also { backup.clear() }
            return runCatching { restore(original, ours) }
                .onSuccess { finished -> if (finished) backup.clear() }
                .getOrDefault(false)
        }
    }
}
