// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.sandbox

import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import com.wangzan101.mika.core.learn.knowledge.ScriptEntry
import com.wangzan101.mika.core.workspace.SandboxError
import com.wangzan101.mika.core.workspace.WorkspaceFileGate
import com.wangzan101.mika.core.workspace.SandboxTree
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject

/** When a sandbox command requests a phone tool, it is handed back to this task's action execution entry point. */
fun interface PhoneCommandHandler {
    suspend fun call(tool: String, args: JsonObject): JsonObject
}

sealed interface SandboxStatus {
    data class Unsupported(val reason: String) : SandboxStatus
    data object NotInstalled : SandboxStatus
    data class Installing(val percent: Int, val step: String) : SandboxStatus
    data class Ready(val network: Boolean) : SandboxStatus
    data class Broken(val reason: String) : SandboxStatus
}

/** Default per-workspace limit (4 GiB); the default level in settings and the default limit for attachment imports both use this one value. */
const val SANDBOX_WORKSPACE_MAX_BYTES = 4L shl 30

/** The Agent's single entry point to the Linux sandbox; all paths are paths inside the sandbox ([SandboxPaths]). */
interface SandboxPort {
    val folderFiles: FolderFiles? get() = null

    /** Tree lock of the sandbox directory: everything written into a workspace is written under its permit. */
    val tree: SandboxTree

    fun status(): SandboxStatus

    /** Whether the user allows the sandbox network access (known even before the runtime environment is ready); by default taken from the ready status. */
    fun networkAllowed(): Boolean = (status() as? SandboxStatus.Ready)?.network == true

    /** [cwd]: a path relative to `/workspace`; null means `/workspace` itself. */
    suspend fun run(workspace: String, argv: List<String>, cwd: String?, timeoutMs: Long, onProgress: (String) -> Unit): CommandResult

    /**
     * Starts a long-running command (stdio MCP server), with stdin/stdout/stderr wired straight to the process. Unsupported by default;
     * implementations must confine the process to the sandbox and must not let it reach the App's private directories. [environment] is explicitly added environment
     * (secrets enter the process through here, not argv); implementations merge it by allowlist and don't inherit the host/App environment.
     */
    suspend fun openProcess(workspace: String, argv: List<String>, cwd: String? = null, environment: Map<String, String> = emptyMap()): SandboxProcess =
        throw SandboxError("sandbox_stdio_unsupported", "This device cannot run stdio MCP servers.", recoverable = true)

    /**
     * A terminal the user opens themselves: starts a shell with a pseudo-terminal in [workspace]. It belongs to no task, doesn't go through the model,
     * and writes no run record; like [run], it runs with the network setting at the time. Unsupported by default.
     */
    suspend fun openShell(workspace: String, cols: Int = 80, rows: Int = 24): SandboxShell =
        throw SandboxError("sandbox_shell_unsupported", "This device cannot open a terminal.", recoverable = true)

    /** When the current task provides a phone tool entry point, commands can call it through the bridge; older implementations can still implement only [run]. */
    suspend fun runWithPhone(workspace: String, argv: List<String>, cwd: String?, timeoutMs: Long,
        onProgress: (String) -> Unit, phone: PhoneCommandHandler?): CommandResult =
        run(workspace, argv, cwd, timeoutMs, onProgress)

    /** The host file for a sandbox path; returns null when out of bounds (including symlinks pointing outside) or, with [forWrite], when not under the workspace. Only for checking; reads and writes go through [files]. */
    fun hostPath(workspace: String, sandboxPath: String, forWrite: Boolean): File?

    /** Every host-side read or write of files in the sandbox directory passes through this: open once, verify on the handle, then read or write on that handle. */
    val files: WorkspaceFileGate

    /** Normalized sandbox path → (host root directory, path relative to the root), for [files]; the skills directory is read-only; null when out of bounds. Creates the workspace directory if it doesn't exist. */
    fun hostRoot(workspace: String, normalized: String, forWrite: Boolean): Pair<File, String>?

    /** Saves to the phone's "Download/Mika" and returns "Download/Mika/<name>". */
    suspend fun share(file: File, name: String): String

    fun freeBytes(): Long
    fun workspaceBytes(workspace: String): Long

    /**
     * The most one workspace may take (Settings › Task running › Per-workspace storage limit). A single file sandbox commands can write is also bounded by it,
     * so producing a file in the workspace as large as the limit is allowed. Default [SANDBOX_WORKSPACE_MAX_BYTES].
     */
    fun workspaceMaxBytes(): Long = SANDBOX_WORKSPACE_MAX_BYTES

    /**
     * Saves the full output to /workspace/.mika/out-<n>.txt and returns the sandbox path. Created through [files] (throws, writing nothing, if .mika has been replaced by a link or the like).
     */
    fun saveOutput(workspace: String, text: String): String

    /** [skillPath]: the skill directory under `/opt/mika/skills` (relative path); reads the manifest bundled with the App, empty if none. */
    fun scriptManifest(skillPath: String): List<ScriptEntry>

    /**
     * When the runtime environment isn't ready yet (unpacking on first launch, or not started yet): starts preparing and waits for it, at most [timeoutMs]; returns the status after waiting.
     * Returns quickly on unsupported devices or when preparation fails. The default implementation doesn't wait.
     */
    suspend fun awaitReady(timeoutMs: Long): SandboxStatus = status()

    /** Checks `/opt/mika/skills` against the copy bundled with the App: anything extra, missing or modified is synced again. Failures are only logged, not thrown. */
    suspend fun prepare() {}

    /** [file] under [skillPath] is byte-for-byte identical to the bundled copy; if it differs, sync once more and check again; false if it still differs. */
    suspend fun verifyScript(skillPath: String, file: String): Boolean = true
}

/** The long-running process returned by [SandboxPort.openProcess]; closing it ends the whole process tree. */
interface SandboxProcess : Closeable {
    val stdin: OutputStream
    val stdout: InputStream
    val stderr: InputStream

    /** Waits at most [timeoutMs] for the process to exit (0 = don't wait) and returns the exit code; null if still running or the implementation doesn't know. */
    fun awaitExit(timeoutMs: Long): Int? = null
}

/**
 * Session of the user's terminal: [input] writes to the shell's stdin, [output] is merged stdout and stderr.
 * Closing it ends the whole process tree; [revoked] becomes true when the tree lock is taken back by a reset/cleanup.
 */
interface SandboxShell : Closeable {
    val input: OutputStream
    val output: InputStream

    /** Exit code when the shell exits; killed by a signal is 128 + signal. */
    val exited: Deferred<Int>

    /** True once taken back by an exclusive permit of [SandboxTree] (reset, workspace cleanup). */
    val revoked: StateFlow<Boolean>

    /** Changes the window size; does nothing if the implementation doesn't support it. */
    fun resize(cols: Int, rows: Int) {}
}
