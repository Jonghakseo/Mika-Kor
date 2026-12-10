// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.discord

import android.content.Context
import com.wangzan101.mika.channel.ChannelImagePolicy
import com.wangzan101.mika.channel.PreparedInboundImage
import com.wangzan101.mika.channel.RemoteImage
import com.wangzan101.mika.channel.SavedChannelImage
import com.wangzan101.mika.channel.StoredRemoteImages
import com.wangzan101.mika.channel.prepareInboundImage
import com.wangzan101.mika.channel.withInboundExtension
import com.wangzan101.mika.core.cap.discord.DiscordApi
import com.wangzan101.mika.core.cap.discord.DiscordAttachment
import com.wangzan101.mika.core.cap.discord.DiscordMessage
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.Delivery
import com.wangzan101.mika.core.workspace.SandboxTree
import com.wangzan101.mika.core.workspace.WorkspaceFileGate
import java.io.File
import java.io.InputStream

interface DiscordImages {
    suspend fun saveIncoming(message: DiscordMessage, peer: ChannelPeer, maxBytes: Long): List<SavedDiscordImage>
    suspend fun verify(peer: ChannelPeer, image: Delivery.Image): Boolean
    suspend fun read(peer: ChannelPeer, image: Delivery.Image): ByteArray
}

typealias SavedDiscordImage = SavedChannelImage

/** Images attached to the message; when it has none but quotes a message with images, the quoted message's images are used ([ChannelImagePolicy.withQuoted]). */
fun DiscordMessage.imageAttachments(): List<DiscordAttachment> =
    ChannelImagePolicy.withQuoted(attachments.filter { it.isImage() }) {
        referencedMessage?.attachments.orEmpty().filter { it.isImage() }
    }

/** Discord images are downloaded by attachment URL; writing to disk follows [StoredRemoteImages]. */
class StoredDiscordImages(private val remote: StoredRemoteImages) : DiscordImages {
    constructor(
        tempDir: File,
        workspace: (String) -> File,
        gate: WorkspaceFileGate,
        tree: SandboxTree,
        download: suspend (String, Long) -> ByteArray,
        maxDownloadBytes: () -> Long,
        room: (String) -> Boolean,
        openExport: (String) -> InputStream?,
        prepare: (ByteArray, String) -> PreparedInboundImage = ::prepareInboundImage,
    ) : this(StoredRemoteImages(tempDir, workspace, gate, tree, download, maxDownloadBytes, room, openExport, prepare))

    override suspend fun saveIncoming(message: DiscordMessage, peer: ChannelPeer, maxBytes: Long): List<SavedDiscordImage> {
        // The message ID only tells messages apart: strip path separators and similar characters and limit the length, so it brings no path and is not too long once put into a file name.
        val prefix = "discord_${StoredRemoteImages.safeName(message.id, "unknown").take(32)}_"
        val images = message.imageAttachments().mapIndexed { index, att ->
            val file = StoredRemoteImages.safeName(att.filename, "img_$index.jpg").takeLast(64)
            RemoteImage(att.url.ifBlank { att.proxyUrl.orEmpty() }, att.contentType, att.filename) { ext ->
                prefix + withInboundExtension(file, ext)
            }
        }
        return remote.saveIncoming(images, peer, maxBytes)
    }

    override suspend fun verify(peer: ChannelPeer, image: Delivery.Image) = remote.verify(peer, image)
    override suspend fun read(peer: ChannelPeer, image: Delivery.Image) = remote.read(peer, image)
}

internal fun androidDiscordImages(context: Context, api: DiscordApi, maxDownloadBytes: () -> Long): DiscordImages =
    StoredDiscordImages(
        StoredRemoteImages.android(context, "discord-images", { url, limit -> api.downloadAttachment(url, limit) }) {
            ChannelImagePolicy.byteLimit(maxDownloadBytes(), DiscordApi.MAX_DOWNLOAD_BYTES)
        },
    )
