// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.sandbox

import com.wangzan101.mika.core.workspace.SandboxTree
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import com.wangzan101.mika.core.workspace.GatedFile
import com.wangzan101.mika.core.workspace.SandboxPaths
import com.wangzan101.mika.core.workspace.WorkspaceFileGate
import com.wangzan101.mika.core.cap.sandbox.SANDBOX_WORKSPACE_MAX_BYTES
import com.wangzan101.mika.core.cap.sandbox.ShareRules
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream

/** A batch of attached files: [added] is (sandbox path, size), [rejected] is the names of files not accepted (too big or unreadable). */
data class ImportResult(
    val added: List<Pair<String, Long>>,
    val rejected: List<String>,
    val failures: List<AttachmentFailure> = rejected.map { AttachmentFailure(it, AttachmentFailureReason.IO_ERROR) },
)

data class AttachmentFailure(val name: String, val reason: AttachmentFailureReason)

enum class AttachmentFailureReason { TOO_LARGE, LOW_DEVICE_SPACE, WORKSPACE_LIMIT, IO_ERROR }

/** Two storage limits, per file and per workspace; injected by the caller after the level is changed in settings, defaults match the old hard-coded values. */
data class AttachmentLimits(
    val maxFileBytes: Long = Attachments.MAX_BYTES,
    val workspaceMaxBytes: Long = SANDBOX_WORKSPACE_MAX_BYTES,
) {
    companion object { val DEFAULT = AttachmentLimits() }
}

/** Files the user attaches in chat: copied into inbox/ of the current conversation's workspace, /workspace/inbox/ in the sandbox. */
object Attachments {
    const val MAX_BYTES = 200L shl 20
    const val MIN_FREE = 500L shl 20
    private const val CHECK_EVERY = 16L shl 20
    private const val MAX_NAME = 120
    private const val TAG = "MikaAttachments"

    /** Removes path separators, control characters and format characters, keeps Chinese and spaces, at most 120 characters; called attachment when nothing is left. */
    fun safeName(display: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < display.length) {
            val cp = display.codePointAt(i)
            i += Character.charCount(cp)
            if (cp == '/'.code || cp == '\\'.code || ShareRules.hiddenChar(cp)) continue
            sb.appendCodePoint(cp)
        }
        val name = sb.toString().trim().trimStart('.')
        // The file system counts length in bytes: a 120-character Chinese name can exceed 255 bytes; keep the extension when truncating
        return ShareRules.fitName(name.ifEmpty { "attachment" }, maxChars = MAX_NAME)
    }

    /** When the name has no ".", appends the extension [ext] recognized from the type; returns it unchanged when it already has an extension or [ext] is empty. */
    fun withExtension(name: String, ext: String?): String = if ('.' in name || ext.isNullOrBlank()) name else "$name.$ext"

    /**
     * The type given by the provider that actually says what the file is (parameters removed, lowercased); null when it has no "/", contains a wildcard,
     * or is application/octet-stream. Same rule as for shared-in attachments (SharedDraftImporter).
     */
    fun specificType(mime: String?): String? =
        mime?.substringBefore(';')?.trim()?.lowercase()?.takeIf { it.contains('/') && '*' !in it && it != "application/octet-stream" }

    /** Extension for the type of a content URI (image/jpeg is jpg); null when the type can't be read or recognized. */
    fun typeExtension(context: Context, uri: Uri): String? =
        specificType(runCatching { context.contentResolver.getType(uri) }.getOrNull())?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }

    /** When a file with the same name exists, adds " (2)", " (3)"..., keeping the extension at the end. */
    fun numbered(name: String, n: Int): String = WorkspaceFileGate.numbered(name, n)

    /**
     * Copies into inbox/ under [workspace], adding an extension by type when the name has none (see [withExtension]); each file <= [AttachmentLimits.maxFileBytes] (larger ones are deleted and recorded in rejected).
     * Space is checked before each file (and every 16 MB while copying): nothing is accepted when the phone has less than 500 MB free or the workspace exceeds [AttachmentLimits.workspaceMaxBytes].
     * Creates files in inbox/ through [gate] (no overwriting, verified by fd): even if a command in the sandbox replaces inbox with a link, nothing is written outside; on failure only the file it created is deleted.
     */
    suspend fun importInto(
        context: Context, uris: List<Uri>, workspace: File, gate: WorkspaceFileGate, tree: SandboxTree,
        freeBytes: () -> Long = { workspace.usableSpace }, workspaceBytes: () -> Long = { 0L },
        limits: AttachmentLimits = AttachmentLimits.DEFAULT,
    ): ImportResult = tree.shared { withContext(Dispatchers.IO) { // Writes into files/sandbox/: mutually exclusive with reset
        val added = mutableListOf<Pair<String, Long>>()
        val failures = mutableListOf<AttachmentFailure>()
        for (uri in uris) {
            currentCoroutineContext().ensureActive()
            val display = displayName(context, uri) ?: uri.lastPathSegment ?: "attachment"
            val base = withExtension(safeName(display), typeExtension(context, uri))
            val result = importOne(workspace, gate, base, freeBytes, workspaceBytes, {
                context.contentResolver.openInputStream(uri) ?: throw IOException("Cannot open attachment")
            }, logFailure = { e ->
                Log.w(TAG, "Attachment import failed for \"$base\" (${e.javaClass.simpleName}: ${e.message})")
            }, limits = limits)
            added += result.added
            failures += result.failures
        }
        ImportResult(added, failures.map { it.name }, failures)
    } }

    private fun roomFailure(freeBytes: () -> Long, workspaceBytes: () -> Long, limits: AttachmentLimits): AttachmentFailureReason? = when {
        freeBytes() < MIN_FREE -> AttachmentFailureReason.LOW_DEVICE_SPACE
        workspaceBytes() > limits.workspaceMaxBytes -> AttachmentFailureReason.WORKSPACE_LIMIT
        else -> null
    }

    internal suspend fun importOne(
        workspace: File, gate: WorkspaceFileGate, base: String,
        freeBytes: () -> Long, workspaceBytes: () -> Long, open: () -> InputStream,
        onCopied: (Pair<String, Long>) -> Unit = {},
        logFailure: (Exception) -> Unit = {}, limits: AttachmentLimits = AttachmentLimits.DEFAULT,
    ): ImportResult {
        fun failure(e: Exception): ImportResult {
            logFailure(e)
            val reason = (e as? AttachmentLimitException)?.reason ?: AttachmentFailureReason.IO_ERROR
            return ImportResult(emptyList(), listOf(base), listOf(AttachmentFailure(base, reason)))
        }
        val copied = try {
            roomFailure(freeBytes, workspaceBytes, limits)?.let { throw AttachmentLimitException(it) }
            copyOne(workspace, gate, base, { roomFailure(freeBytes, workspaceBytes, limits) }, open, limits.maxFileBytes)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return failure(e)
        }
        return copied.use { file ->
            try {
                currentCoroutineContext().ensureActive()
                val entry = try { file.entry() } catch (e: Exception) {
                    file.delete()
                    return@use failure(e)
                }
                onCopied(entry)
                ImportResult(listOf(entry), emptyList())
            } catch (e: Throwable) {
                file.delete()
                throw e
            }
        }
    }

    private class AttachmentLimitException(val reason: AttachmentFailureReason) : IOException("Attachment storage limit reached: $reason")

    /** Keep the exact handles until the phone accepts the task, so a failed batch leaves no partial input. */
    suspend fun <T> withTaskFiles(
        sources: List<Pair<String, File>>, workspace: File, gate: WorkspaceFileGate, tree: SandboxTree,
        room: () -> Boolean, limits: AttachmentLimits = AttachmentLimits.DEFAULT,
        launch: (List<Pair<String, Long>>) -> T,
    ): T = tree.shared {
        val created = mutableListOf<GatedFile>()
        try {
            for ((name, source) in sources) {
                if (!room()) throw IOException("Not enough space for task attachments")
                created += copyOne(workspace, gate, safeName(name), { if (room()) null else AttachmentFailureReason.IO_ERROR }, { source.inputStream() }, limits.maxFileBytes)
            }
            launch(created.map { it.entry() })
        } catch (e: Throwable) {
            created.forEach { it.delete() }
            throw e
        } finally { created.forEach { it.close() } }
    }

    private suspend fun copyOne(workspace: File, gate: WorkspaceFileGate, base: String, room: () -> AttachmentFailureReason?,
        open: () -> InputStream, maxFileBytes: Long = MAX_BYTES): GatedFile {
        val (_, g) = gate.createNumbered(workspace, INBOX, base, max = 1000)
        var size = 0L
        try {
            open().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val r = input.read(buf)
                    if (r < 0) break
                    size += r
                    if (size > maxFileBytes) throw AttachmentLimitException(AttachmentFailureReason.TOO_LARGE)
                    if (size % CHECK_EVERY < r) room()?.let { throw AttachmentLimitException(it) }
                    g.write(if (r == buf.size) buf else buf.copyOf(r))
                }
            }
            return g
        } catch (e: Throwable) {
            try { g.delete() } finally { g.close() }
            throw e
        }
    }

    private fun GatedFile.entry() = "${SandboxPaths.WORKSPACE}/$INBOX/$name" to currentSize()

    private const val INBOX = "inbox"

    private fun displayName(context: Context, uri: Uri): String? =
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
}
