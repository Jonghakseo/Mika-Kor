// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice.ondevice

import android.os.StatFs
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** State of a voice pack on this phone; the cards on the settings page display by it. */
enum class VoicePackStatus {
    NotInstalled,
    Installed,

    /** The current version's directory exists but files are missing or sizes don't match; needs downloading again. */
    Corrupt,

    /** Only an old version is installed: it works as usual ([VoicePackStore.installedAny]), the card says a new version is available, and the user decides whether to update. */
    UpdateAvailable,
}

/**
 * Storage of voice packs on this phone: `<root>/<pack id>/<version>/<file name>`, root is `filesDir/voice-models` (not included in backups).
 * Download and import first write into `<root>/.staging/<pack id>-<version>/`; once everything passes, [commit] renames it into place in one go, then deletes the old version;
 * a failure midway only drops staging, installed versions are unaffected.
 *
 * On load only file sizes are checked, hashes are not recomputed (too slow for hundreds of MB); hashes are verified when download or import completes.
 * [freeSpace] is replaceable only for tests; by default it uses [StatFs] for the free space of the partition holding root.
 *
 * Concurrency: [stagingDir], [commit], [abandon], [delete], [cleanup] are mutually exclusive within one process (a process-wide lock, however many instances exist),
 * all blocking file operations, called on a background thread. The directory [stagingDir] gives out is registered as "in use" until [commit] or [abandon];
 * [cleanup] doesn't touch staging in use. When the process is killed the registrations go with it, and [cleanup] at next startup clears the leftovers.
 * So download and import (Task 7) must create, commit or abandon staging through this class and must not create directories under `.staging` themselves.
 *
 * Deletion doesn't follow symbolic links: the link itself is deleted and what it points to is untouched; nothing outside root is deleted either.
 */
class VoicePackStore(
    private val root: File,
    private val freeSpace: (File) -> Long = { StatFs(it.path).availableBytes },
) {
    private val staging get() = File(root, STAGING)

    /** Returns the current version when it is fully installed (every file present, sizes matching the manifest), otherwise null. */
    fun installed(entry: VoicePackEntry): InstalledVoicePack? {
        val dir = versionDir(entry.id, entry.version)
        return if (complete(entry, dir)) InstalledVoicePack(entry, dir) else null
    }

    /**
     * The usable copy: the current version if fully installed; otherwise the newest of the installed old versions.
     * The manifest has no sizes for old versions, so only check that the files (by the current manifest's file names) are all present.
     */
    fun installedAny(entry: VoicePackEntry): InstalledVoicePack? =
        installed(entry) ?: olderVersions(entry).firstOrNull { (_, dir) -> filesPresent(entry, dir) }
            ?.let { (_, dir) -> InstalledVoicePack(entry, dir) }

    fun status(entry: VoicePackEntry): VoicePackStatus = when {
        installed(entry) != null -> VoicePackStatus.Installed
        versionDir(entry.id, entry.version).exists() -> VoicePackStatus.Corrupt
        installedAny(entry) != null -> VoicePackStatus.UpdateAvailable
        else -> VoicePackStatus.NotInstalled
    }

    /** Staging directory for this version of this pack, a freshly created empty directory every time (leftovers of an unfinished previous download are cleared), registered as in use. */
    fun stagingDir(entry: VoicePackEntry): File = synchronized(lock) {
        val dir = stagingFor(entry)
        deleteInside(dir)
        if (!dir.mkdirs()) throw IOException("cannot create $dir")
        active += dir.canonicalPath
        dir
    }

    /** The path [stagingDir] would give; only computes the path, without creating the directory or registering it. Used by downloads that need each file's target path in advance. */
    fun stagingPath(entry: VoicePackEntry): File = stagingFor(entry)

    /** Download or import failed or was cancelled: deletes the staging of this version of this pack and removes the in-use registration. */
    fun abandon(entry: VoicePackEntry) = synchronized(lock) {
        val dir = stagingFor(entry)
        active -= dir.canonicalPath
        deleteInside(dir)
    }

    /**
     * Renames the downloaded [stagingDir] to `<id>/<version>/` to take effect, then deletes this pack's other versions.
     * Throws [IOException] and touches nothing when files in staging are incomplete or sizes are wrong; also throws [IOException] when the rename fails, and the original version stays.
     *
     * When re-downloading the same version, the installed copy is first moved to `<id>/<version>.previous` and deleted after the new one is renamed in. It is moved within the pack directory rather than
     * into staging: whichever step the process is killed at, the next [cleanup] can recover a usable copy (if the new one didn't make it, the old one is moved back).
     */
    fun commit(entry: VoicePackEntry, stagingDir: File): InstalledVoicePack = synchronized(lock) {
        if (!complete(entry, stagingDir)) throw IOException("voice pack ${entry.id} staging is incomplete")
        val target = versionDir(entry.id, entry.version)
        target.parentFile?.mkdirs()
        val previous = asideFor(target)
        deleteInside(previous)
        if (target.exists() && !target.renameTo(previous)) throw IOException("cannot move aside $target")
        if (!stagingDir.renameTo(target)) {
            if (previous.exists()) previous.renameTo(target)
            throw IOException("cannot move $stagingDir to $target")
        }
        active -= stagingDir.canonicalPath
        target.parentFile?.listFiles()?.filter { it != target }?.forEach { deleteInside(it) }
        InstalledVoicePack(entry, target)
    }

    /** Deletes all versions of this pack. */
    fun delete(id: String) = synchronized(lock) {
        deleteInside(File(root, safeId(id)))
    }

    /**
     * Called once at app startup (background thread): clears unused staging leftovers, packs no longer in the manifest, and every version of each pack other than "the usable copy".
     * First moves a `<version>.previous` left by a [commit] killed midway back into place (not used if a new one is already there).
     * When there is no usable copy at all, the current version's directory is kept (status shows "Damaged", prompting a new download) and the rest are deleted.
     */
    fun cleanup(catalog: VoicePackCatalog) = synchronized(lock) {
        if (!root.isDirectory) return@synchronized
        staging.listFiles()?.filter { it.canonicalPath !in active }?.forEach { deleteInside(it) }
        if (staging.list()?.isEmpty() == true) staging.delete()
        root.listFiles()?.forEach { idDir ->
            if (idDir.name == STAGING) return@forEach
            val entry = catalog.entry(idDir.name)
            if (entry == null || isLink(idDir) || !idDir.isDirectory) {
                deleteInside(idDir)
                return@forEach
            }
            restoreAside(idDir)
            val keep = installedAny(entry)?.dir ?: versionDir(entry.id, entry.version)
            idDir.listFiles()?.filter { it != keep }?.forEach { deleteInside(it) }
        }
    }

    /** Free bytes on the partition holding root; download and import require at least the pack size plus [SPACE_MARGIN]. */
    fun freeBytes(): Long {
        root.mkdirs()
        return freeSpace(root)
    }

    private fun stagingFor(entry: VoicePackEntry) = File(staging, "${safeId(entry.id)}-${entry.version}")

    private fun versionDir(id: String, version: Int) = File(File(root, safeId(id)), version.toString())

    private fun asideFor(target: File) = File(target.parentFile, target.name + ASIDE)

    /** The original place of `<version>.previous` is gone (killed after commit moved the old one aside): move it back. */
    private fun restoreAside(idDir: File) {
        idDir.listFiles()?.filter { it.name.endsWith(ASIDE) && !isLink(it) }?.forEach { aside ->
            val target = File(idDir, aside.name.removeSuffix(ASIDE))
            if (!target.exists() && !isLink(target)) aside.renameTo(target)
        }
    }

    /** Version directories older than the current version, newest first. Names that aren't pure numbers, like `.previous`, don't count. */
    private fun olderVersions(entry: VoicePackEntry): List<Pair<Int, File>> =
        File(root, safeId(entry.id)).listFiles().orEmpty()
            .mapNotNull { dir -> dir.name.toIntOrNull()?.takeIf { it < entry.version && dir.isDirectory }?.let { it to dir } }
            .sortedByDescending { it.first }

    private fun complete(entry: VoicePackEntry, dir: File): Boolean =
        dir.isDirectory && entry.files.all { f -> File(dir, f.name).let { it.isFile && it.length() == f.size } }

    private fun filesPresent(entry: VoicePackEntry, dir: File): Boolean =
        dir.isDirectory && entry.files.all { File(dir, it.name).isFile }

    private fun isLink(f: File) = Files.isSymbolicLink(f.toPath())

    /**
     * Deletes [f]: if it is a symbolic link only the link itself is deleted; anything not under root is left alone; directories are deleted level by level without following links
     * (`File.deleteRecursively` would follow links to directories and delete inside them).
     */
    private fun deleteInside(f: File) {
        val path = f.toPath()
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
        if (Files.isSymbolicLink(path)) {
            Files.deleteIfExists(path)
            return
        }
        val base = root.canonicalPath + File.separator
        if (!f.canonicalPath.startsWith(base)) return
        // walkFileTree doesn't follow links by default: a link is passed to visitFile as an ordinary entry, and the link itself is deleted
        Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.deleteIfExists(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                Files.deleteIfExists(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    /** Pack id used as a directory name: same rules as [VoicePackCatalog.isSafeName], and it must not clash with the staging directory name. */
    private fun safeId(id: String): String {
        require(VoicePackCatalog.isSafeName(id) && id != STAGING) { "invalid voice pack id '$id'" }
        return id
    }

    companion object {
        /** Margin of free space required beyond the pack size. */
        const val SPACE_MARGIN = 50L * 1024 * 1024
        private const val STAGING = ".staging"
        private const val ASIDE = ".previous"

        /** Process-wide: the instances created separately by startup cleanup and by downloads are mutually exclusive too. */
        private val lock = Any()

        /** Staging directories in use (canonical paths), registered by [stagingDir], removed by [commit]/[abandon]. Only read and written inside [lock]. */
        private val active = HashSet<String>()
    }
}
