// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.sandbox

import androidx.annotation.VisibleForTesting
import com.wangzan101.mika.core.learn.knowledge.GuideCatalog
import com.wangzan101.mika.core.cap.sandbox.RootfsExtractor
import com.wangzan101.mika.core.workspace.SandboxError
import com.wangzan101.mika.core.workspace.SandboxPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest

/**
 * Syncs the skill scripts bundled with the app (manifest + files listed in the manifest) to `files/sandbox/skills/`, which is `/opt/mika/skills` in the sandbox.
 * This directory is writable in the sandbox (PRoot binds are writable), so every time it is checked against what is actually on disk: left alone only when identical to the bundled copy;
 * extra, missing or modified files, or links and other non-regular files, mean a new copy is written alongside first and then swapped in as a whole.
 *
 * Parallel tasks: syncing is serialized by [lock]; at the moment the directory is swapped, a script starting in another task may fail to find its file and error out (returned truthfully);
 * interpreters already running have read the script long before and are unaffected. run_bundled_script also checks byte by byte once more before running ([matches]).
 */
object SkillsSync {
    private val lock = Mutex()
    private val packaged by lazy { GuideCatalog.loadBundled().scriptFiles() }

    /** Only for on-device tests: temporarily adds a test skill. Production code doesn't set it. */
    @VisibleForTesting
    @Volatile var extraForTests: Map<String, ByteArray> = emptyMap()

    /** Files of standard skills the user imported (in regular use or on trial) to put into `imported/<name>/`; MikaApp hooks it up to the personal skill store. */
    @Volatile var imported: () -> Map<String, ByteArray> = { emptyMap() }

    val bundled: Map<String, ByteArray> get() {
        val extra = runCatching(imported).getOrDefault(emptyMap())
        return if (extraForTests.isEmpty() && extra.isEmpty()) packaged else packaged + extra + extraForTests
    }

    /**
     * Mutually exclusive with install and reset through [SandboxTree] (this step inside install runs within the permit the install holds); [proceed] is checked again after obtaining the permit:
     * if the runtime environment was reset while waiting for the permit (no longer ready), nothing is written, so the skill directory isn't recreated in a directory that was just emptied.
     */
    suspend fun sync(dirs: SandboxDirs, files: Map<String, ByteArray> = bundled, proceed: () -> Boolean = { true }) = dirs.tree.shared { lock.withLock {
        withContext(Dispatchers.IO) {
            if (!proceed()) return@withContext
            if (onDisk(dirs)?.let(::hashOf) == hashOf(files)) return@withContext
            val staging = File(dirs.root, "skills.new")
            RootfsExtractor.deleteTree(staging)
            staging.mkdirs()
            for ((rel, bytes) in files) {
                // Paths come from the bundled manifest; still resolve them by the rules so they can't write outside the directory
                val f = SandboxPaths.resolveHost(staging, rel) ?: continue
                f.parentFile?.mkdirs()
                f.writeBytes(bytes)
            }
            // The skill directory is writable from the sandbox: deleting the whole tree has to go by fd, not following directories swapped for links midway
            dirs.gate.deleteTree(dirs.root, dirs.skills.name)
            check(staging.renameTo(dirs.skills)) { "could not move synced skills into place" }
            // Older versions decided by a marker file, which is no longer used
            File(dirs.root, "skills.sha256").delete()
        }
    } }

    /** [rel] on disk (read through the gate, not following links) is byte-for-byte identical to the bundled [expected]. */
    internal fun matches(dirs: SandboxDirs, rel: String, expected: ByteArray): Boolean = try {
        dirs.gate.openRead(dirs.skills, rel).use { g -> g.size == expected.size.toLong() && g.read(0, expected.size).contentEquals(expected) }
    } catch (e: SandboxError) {
        false
    } catch (e: IOException) {
        false
    }

    /** All files in the directory (relative path -> content); null when there are links, special files, files too large or unreadable (always treated as a mismatch). Listing the directory is only for finding names; contents are read through the gate. */
    private fun onDisk(dirs: SandboxDirs): Map<String, ByteArray>? {
        val base = dirs.skills.toPath()
        if (!Files.isDirectory(base, LinkOption.NOFOLLOW_LINKS)) return null
        val out = HashMap<String, ByteArray>()
        var total = 0L
        return try {
            Files.walk(base).use { paths ->
                for (p in paths) {
                    if (p == base || Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) continue
                    if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) return null
                    val rel = base.relativize(p).joinToString("/")
                    out[rel] = dirs.gate.openRead(dirs.skills, rel).use { g ->
                        total += g.size
                        if (total > MAX_ON_DISK) return null
                        g.read(0, g.size.toInt())
                    }
                }
            }
            out
        } catch (e: SandboxError) {
            null
        } catch (e: IOException) {
            null
        } catch (e: java.io.UncheckedIOException) {
            null
        }
    }

    /** The bundled skill scripts plus imported skills (at most 10 MB each) are far below this; large files stuffed in from the sandbox are not read into memory but treated as a mismatch and resynced. */
    private const val MAX_ON_DISK = 256L shl 20

    internal fun hashOf(files: Map<String, ByteArray>): String {
        val md = MessageDigest.getInstance("SHA-256")
        for ((rel, bytes) in files.toSortedMap()) {
            md.update(rel.toByteArray(Charsets.UTF_8)); md.update(0)
            md.update(bytes.size.toString().toByteArray()); md.update(0)
            md.update(bytes)
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
