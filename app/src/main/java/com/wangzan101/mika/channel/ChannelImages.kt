// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.channel

import android.content.Context
import android.net.Uri
import com.wangzan101.mika.cap.sandbox.AndroidSandbox
import com.wangzan101.mika.cap.sandbox.Attachments
import com.wangzan101.mika.cap.sandbox.SandboxDirs
import com.wangzan101.mika.cap.sandbox.SandboxState
import com.wangzan101.mika.chat.WorkspaceResolver
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.Delivery
import com.wangzan101.mika.core.workspace.SandboxTree
import com.wangzan101.mika.core.workspace.WorkspaceFileGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.min

/**
 * One set of rules for receiving images across the four channels:
 * - **Limit**: at most [MAX_IMAGES] images per message; each one no larger than the attachment limit in settings, with a channel protocol's own smaller limit applied separately ([byteLimit]).
 * - **Bad images**: if any image fails to download, is empty, is over the limit or can't be decoded, the whole message starts no task and only gets the reply "the images were not received";
 *   it does not quietly drop one of them and let the task start with a missing attachment.
 * - **Quoted images**: when the message carries no image itself but quotes (replies to) a message with images, use the quoted message's images ([withQuoted]);
 *   when the platform does not include the quoted message's images in the message (Slack thread replies), only the quoted text is carried.
 */
object ChannelImagePolicy {
    const val MAX_IMAGES = 10

    fun byteLimit(settingBytes: Long, protocolCap: Long): Long = min(settingBytes, protocolCap).coerceAtLeast(1L)

    fun checkCount(count: Int) {
        if (count == 0 || count > MAX_IMAGES) throw IOException("Image count limit exceeded")
    }

    fun checkBytes(bytes: ByteArray, limit: Long) {
        if (bytes.isEmpty() || bytes.size.toLong() > limit) throw IOException("Image is empty or over the size limit")
    }

    fun <T> withQuoted(direct: List<T>, quoted: () -> List<T>): List<T> = direct.ifEmpty(quoted)
}

internal fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/** One inbound image downloaded by URL. [name] gives the workspace file name (the argument is the extension after processing). */
class RemoteImage(
    val url: String,
    val contentType: String?,
    val filename: String,
    val name: (extension: String) -> String,
)

data class SavedChannelImage(
    val workspacePath: String,
    val bytes: Long,
)

/**
 * Shared storage for channels that receive images by URL (Discord, Slack): validated against [ChannelImagePolicy], scaled down to within the model budget,
 * and the whole batch placed atomically into the task workspace; outgoing images are read from the workspace inbox or from an exported content:// URI.
 */
class StoredRemoteImages(
    private val tempDir: File,
    private val workspace: (String) -> File,
    private val gate: WorkspaceFileGate,
    private val tree: SandboxTree,
    private val download: suspend (String, Long) -> ByteArray,
    private val maxDownloadBytes: () -> Long,
    private val room: (String) -> Boolean,
    private val openExport: (String) -> InputStream?,
    /** Before storing, scale down to within read_file's image budget (5 MiB); GIFs keep their first frame. */
    private val prepare: (ByteArray, String) -> PreparedInboundImage = ::prepareInboundImage,
) {
    /** [fetch]: the download method for this batch (Slack needs the current bot token); defaults to the one given at construction. */
    suspend fun saveIncoming(
        images: List<RemoteImage>,
        peer: ChannelPeer,
        maxBytes: Long,
        fetch: suspend (String, Long) -> ByteArray = download,
    ): List<SavedChannelImage> =
        withContext(Dispatchers.IO) {
            if (images.isEmpty()) return@withContext emptyList()
            ChannelImagePolicy.checkCount(images.size)
            if (!room(peer.threadId)) throw IOException("Not enough space for images")
            val limit = ChannelImagePolicy.byteLimit(maxBytes, maxDownloadBytes())
            val batch = File(tempDir, "receive-${UUID.randomUUID()}")
            if (!batch.mkdirs()) throw IOException("Cannot stage images")
            try {
                val sources = images.mapIndexed { index, image ->
                    currentCoroutineContext().ensureActive()
                    if (image.url.isBlank()) throw IOException("Image has no download URL")
                    val bytes = fetch(image.url, limit)
                    ChannelImagePolicy.checkBytes(bytes, limit)
                    val prepared = prepare(bytes, inboundImageExtension(image.contentType, image.filename))
                    currentCoroutineContext().ensureActive()
                    // Staged files are named only by their index within the batch, fully isolated from the characters and length of the original ID / file name, to avoid same-name overwrites or names too long to write.
                    // Workspace naming is left to the numbering in withTaskFiles.
                    image.name(prepared.extension) to File(batch, "img_$index").apply { writeBytes(prepared.bytes) }
                }
                val taskContext = currentCoroutineContext()
                Attachments.withTaskFiles(sources, workspace(peer.threadId), gate, tree, { room(peer.threadId) }) { stored ->
                    taskContext.ensureActive()
                    stored.map { (path, size) -> SavedChannelImage(path, size) }
                }
            } finally {
                batch.deleteRecursively()
            }
        }

    suspend fun verify(peer: ChannelPeer, image: Delivery.Image): Boolean = withContext(Dispatchers.IO) {
        val relative = image.uri.removePrefix("/workspace/").trimStart('/')
        if (relative.startsWith("inbox/")) {
            val root = workspace(peer.threadId)
            return@withContext runCatching {
                gate.openRead(root, relative, under = "inbox").use { file ->
                    val bytes = file.read(0, file.size.toInt())
                    file.size == image.size && (image.sha256 == null || sha256Hex(bytes).equals(image.sha256, ignoreCase = true))
                }
            }.getOrDefault(false)
        }
        // content:// image exported by TaskService
        image.uri.startsWith("content://") && image.size > 0L
    }

    suspend fun read(peer: ChannelPeer, image: Delivery.Image): ByteArray = withContext(Dispatchers.IO) {
        if (image.uri.startsWith("content://")) {
            return@withContext openExport(image.uri)?.use { it.readBytes() }
                ?: throw IOException("Cannot read exported image: ${image.uri}")
        }
        val relative = image.uri.removePrefix("/workspace/").trimStart('/')
        gate.openRead(workspace(peer.threadId), relative, under = "inbox").use { file ->
            file.read(0, file.size.toInt())
        }
    }

    companion object {
        /** Keep only characters that are safe in file names and strip leading dots; use [fallback] if nothing is left. */
        fun safeName(raw: String, fallback: String): String =
            raw.replace(Regex("[^A-Za-z0-9._-]"), "_").trimStart('.').ifBlank { fallback }

        fun android(
            context: Context,
            cacheDir: String,
            download: suspend (String, Long) -> ByteArray,
            maxDownloadBytes: () -> Long,
        ): StoredRemoteImages {
            val dirs = SandboxDirs(context)
            val sandbox = AndroidSandbox(context, SandboxState.get(context))
            return StoredRemoteImages(
                tempDir = File(context.cacheDir, cacheDir),
                workspace = { thread -> dirs.workspace(WorkspaceResolver.resolveFor(context, thread)) },
                gate = dirs.gate,
                tree = dirs.tree,
                download = download,
                maxDownloadBytes = maxDownloadBytes,
                room = { thread -> sandbox.hasRoom(WorkspaceResolver.resolveFor(context, thread)) },
                openExport = { uri -> context.contentResolver.openInputStream(Uri.parse(uri)) },
            )
        }
    }
}
