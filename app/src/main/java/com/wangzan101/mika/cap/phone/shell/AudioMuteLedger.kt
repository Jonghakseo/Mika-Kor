// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.shell

import com.wangzan101.mika.core.workspace.AtomicFiles
import java.io.File

/**
 * Apps muted by Mika → their PLAY_AUDIO mode before muting, also persisted to a file: if the built-in helper process is killed while apps are muted,
 * or the phone reboots, the next start uses this record to give the sound back. Recorded when muting, deleted after a successful restore; when file I/O fails, fall back to recording in memory only.
 * Only packages in the record are restored; values set by anyone else are never touched. For the record keys see [AppAudioKey]: the copy in another user is a separate entry.
 */
class AudioMuteLedger(private val file: File?) {
    private val modes = LinkedHashMap<String, String>()

    init {
        val text = runCatching { file?.takeIf { it.isFile }?.readText() }.getOrNull().orEmpty()
        modes.putAll(parse(text))
    }

    fun contains(packageName: String): Boolean = packageName in modes
    operator fun get(packageName: String): String? = modes[packageName]
    fun packages(): List<String> = modes.keys.toList()

    fun put(packageName: String, mode: String) {
        modes[packageName] = mode
        save()
    }

    fun remove(packageName: String) {
        if (modes.remove(packageName) != null) save()
    }

    /** Restore every package in the record to [restoreMode]; the record is deleted only when [write] returns true, failures stay for next time. Returns whether all were restored. */
    fun restoreAll(write: (packageName: String, mode: String) -> Boolean): Boolean {
        packages().forEach { pkg -> if (write(pkg, restoreMode(modes.getValue(pkg)))) remove(pkg) }
        return modes.isEmpty()
    }

    private fun save() {
        val f = file ?: return
        runCatching {
            if (modes.isEmpty()) {
                f.delete()
            } else {
                if (!AtomicFiles.write(f, format(modes), durable = false, move = AtomicFiles.Move.Rename)) error("rename failed")
            }
        }
    }

    companion object {
        private val LINE = Regex("""([A-Za-z0-9_.]+(?:@[0-9]+)?) ([a-z_]+)""")

        /**
         * The PLAY_AUDIO mode written when muting. deny rather than ignore: ignore only suppresses the sound, the app is still "playing" and still holds audio focus,
         * taking the foreground app's sound away (#483/#228); deny keeps its audio from starting. Tests check against this value instead of a separate literal.
         */
        const val MUTED_MODE = "deny"

        /**
         * The mode written back on restore. An explicit allow/ignore/deny etc. is written back unchanged; never set (parsed as default) writes allow:
         * Android's audio system only lets sound through when PLAY_AUDIO is allow, and an explicit default leaves the app silent forever,
         * while the system's default when never set is allow anyway, and after writing allow `appops get` also goes back to "not set".
         * default appears in the record from only two sources: never set before muting, or recorded after an old version wrote it wrong; changing either to allow does no harm.
         */
        fun restoreMode(prior: String?): String = if (prior.isNullOrEmpty() || prior == "default") "allow" else prior

        /** Output of `appops get <pkg> PLAY_AUDIO`: "PLAY_AUDIO: ignore; time=..." → "ignore"; "No operations." → null (never set). */
        fun parseSetMode(output: String): String? = Regex("""PLAY_AUDIO:\s*([a-z_]+)""").find(output)?.groupValues?.get(1)

        /** When reading back, tell apart not set (default allow) from an explicit default. */
        internal fun readMode(output: String): String? = parseSetMode(output)
            ?: Regex("""(?m)^Default mode: ([a-z_]+)$""").find(output)?.groupValues?.get(1)
            ?: "allow".takeIf { output.trim() == "No operations." }

        internal fun format(modes: Map<String, String>): String = modes.entries.joinToString("") { "${it.key} ${it.value}\n" }

        internal fun parse(text: String): Map<String, String> =
            text.lineSequence().mapNotNull { LINE.matchEntire(it.trim())?.destructured }
                .associate { (pkg, mode) -> pkg to mode }
    }
}

/**
 * Key of one mute entry. PLAY_AUDIO is set per "package + user": the original copy (in Mika's user) is the package name,
 * the copy installed in another user (app clone, work profile) is "package@user ID"; each copy records its own original value and is restored separately.
 */
object AppAudioKey {
    private val KEY = Regex("""([A-Za-z0-9_.]+)(?:@([0-9]+))?""")

    /** A null [user] is the original copy. */
    fun of(packageName: String, user: Int?): String = if (user == null) packageName else "$packageName@$user"

    /** Split back into (package name, user); the user is null for the original copy. null when malformed. */
    fun parse(key: String): Pair<String, Int?>? =
        KEY.matchEntire(key)?.destructured?.let { (pkg, user) -> pkg to user.takeIf { it.isNotEmpty() }?.toIntOrNull() }
}
