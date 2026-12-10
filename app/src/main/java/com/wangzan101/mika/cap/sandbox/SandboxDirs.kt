// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.sandbox

import android.content.Context
import com.wangzan101.mika.core.workspace.WorkspaceFileGate
import java.io.File
import java.io.IOException
import java.nio.file.StandardCopyOption
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import com.wangzan101.mika.core.workspace.SandboxTree
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The sandbox's directories on the host: the root filesystem, workspaces, skills and /proc stand-ins under `files/sandbox/`; PRoot's temp directory is in the cache;
 * executables only live in [nativeDir] (from Android 10 files in the data directory can't be execve'd).
 */
class SandboxDirs internal constructor(
    val root: File, val tmp: File, val nativeDir: File,
    /** All host-side reads and writes of these directories (reachable from the sandbox) go through it; on the phone it is [AndroidFdSys.gate], JVM tests pass the path-based one. */
    val gate: WorkspaceFileGate,
    /** Every write into this tree takes its permit first; on the phone it is the one in the process ([SandboxOwner]), tests supply their own. No default: a private copy can't lock out anyone else. */
    val tree: SandboxTree,
) {
    constructor(context: Context) : this(
        File(context.filesDir, "sandbox"), File(context.cacheDir, "proot-tmp"), File(context.applicationInfo.nativeLibraryDir),
        AndroidFdSys.gate, SandboxOwner.of(context).sandboxTree,
    )

    val rootfs: File get() = File(root, "rootfs")
    val work: File get() = File(root, "work")
    val skills: File get() = File(root, "skills")
    val procStandIns: File get() = File(root, "proc")
    /** MCP package cache shared by all workspaces and writable from the sandbox (installed npm/pypi packages, not user data). */
    val mcpCache: File get() = File(root, "mcp-cache")
    /** User home directory (/root in the sandbox): kept outside the root filesystem, untouched when switching runtime environments; deleted along with `files/sandbox/` on reset. */
    val home: File get() = File(root, "home")

    /** One directory per workspace: `p-<ID>` for a project, `c-<ID>` or `h-<hash>` for a conversation (never clashing with `p-`). */
    fun workspace(key: WorkspaceKey): File = File(work, dirName(key))

    fun lib(name: String): File = File(nativeDir, name)

    /**
     * Deleting or replacing any whole directory tree that sandbox commands can write to (workspaces, runtime environment) goes through here: done on an IO thread holding the exclusive permit of [tree],
     * starting only after running commands and other writes have ended; new commands and imports also wait until it's done, so nobody writes in while it is being deleted.
     * Cost: however long deleting a big directory takes, sandbox commands of all conversations wait that long. Things may change while waiting for the permit (for example the conversation gets a task again),
     * so conditions to check are checked in [block] after the permit is obtained.
     */
    suspend fun <T> exclusiveWrite(block: suspend () -> T): T = tree.exclusive { withContext(Dispatchers.IO) { block() } }

    /** Deletes the whole workspace for [key] (deleting by fd, not following links, see [exclusiveWrite]). */
    suspend fun deleteWorkspace(key: WorkspaceKey) = deleteWorkDir(workspace(key).name)

    /**
     * Deletes the workspace named [dirName] under `work/`. If it doesn't exist in the first place (nothing was written into it), returns directly without taking the exclusive permit:
     * taking the exclusive permit revokes all leases ([SandboxTree.lease]), stopping terminals open in other conversations and running stdio MCP servers, while there is nothing to delete here.
     * This check is outside the permit: a write that already holds a shared permit but hasn't created the directory yet (command, attachment import, saved screen) is no longer waited for,
     * and the workspace it creates stays behind, listed in settings under "Space used" as "Deleted chat", where it can be cleared.
     */
    suspend fun deleteWorkDir(dirName: String) {
        if (withContext(Dispatchers.IO) { !Files.exists(File(work, dirName).toPath(), LinkOption.NOFOLLOW_LINKS) }) return
        exclusiveWrite { gate.deleteTree(work, dirName) }
    }

    /**
     * Creates all directories to be bound before binding: when a source directory doesn't exist PRoot writes a warning to stderr,
     * and stderr is merged into the command output, where the model would see it. The skill directory is an empty directory while not yet synced.
     */
    fun ensureBindSources(workspace: File) {
        for (d in listOf(workspace, skills, tmp, mcpCache)) d.mkdirs()
        ensureHome()
    }

    /**
     * Creates [home] if it doesn't exist yet: the existing /root in the root filesystem is moved over whole (a rename within the same partition, moved only this once), leaving an empty directory in its place as the mount point.
     * If it can't be moved, things stay as they are without blocking commands: when [home] doesn't exist [ProcRunner.argv] doesn't bind it, and commands keep using /root in the root filesystem.
     */
    internal fun ensureHome() {
        if (Files.isDirectory(home.toPath(), LinkOption.NOFOLLOW_LINKS) || !rootfs.isDirectory) return
        val inRootfs = File(rootfs, "root").toPath()
        try {
            if (Files.isDirectory(inRootfs, LinkOption.NOFOLLOW_LINKS)) {
                Files.move(inRootfs, home.toPath(), StandardCopyOption.ATOMIC_MOVE)
                Files.createDirectory(inRootfs)
            } else {
                Files.createDirectory(home.toPath())
            }
        } catch (_: IOException) {
            // Another concurrent command moved it first, or it can't be moved: either way go with what is on disk at that moment
        }
    }

    private fun dirName(key: WorkspaceKey): String = when (key) {
        is WorkspaceKey.Project -> "p-${key.id}"
        is WorkspaceKey.Conversation -> conversationDirName(key.id)
    }

    private fun conversationDirName(id: String): String =
        if (SAFE_ID.matches(id)) "c-$id"
        else "h-" + MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)

    private companion object {
        val SAFE_ID = Regex("^[A-Za-z0-9_-]{1,100}$")
    }
}
