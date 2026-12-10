// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

import java.util.Base64

/**
 * Image generation model. Separate from chat models: an image model request is not a conversation and has no tool calls, context or chain of thought.
 * Returned images are handed up as [GeneratedImage]; HTTP/provider errors still use [ModelError],
 * and only limits of images themselves (unsupported aspect ratio, editing, undecodable image) use [ImageError].
 */
interface ImageModel {
    /** Model name, used only for records. */
    val name: String

    /** What this model supports; upper layers use it to reject unsupported requests before sending, to avoid spending money first and erroring afterwards. */
    val capabilities: ImageCapabilities

    /** Throws [ModelError] or [ImageError] on failure. */
    suspend fun generate(request: ImageRequest): ImageResponse
}

/** Aspect ratio. Providers name them differently; [wire] is Gemini's form, and OpenAI-like ones convert it into a size. */
enum class ImageAspect(val wire: String) {
    Square("1:1"),
    Portrait("2:3"),
    Landscape("3:2"),
    Tall("9:16"),
    Wide("16:9"),
}

/** A reference image. Image models want the original image, without going through [ModelImage]'s screen-reading compression. */
class ImageReference(val bytes: ByteArray, val mime: String)

/** One generation request. [count] is how many images are wanted; how many the provider actually gives is whatever the result has. */
data class ImageRequest(
    val prompt: String,
    val aspect: ImageAspect = ImageAspect.Square,
    val count: Int = 1,
    val references: List<ImageReference> = emptyList(),
)

/** One image returned by the provider. [width]/[height] are 0 when they can't be read, not guessed. */
class GeneratedImage(
    val bytes: ByteArray,
    val mime: String,
    val width: Int,
    val height: Int,
    val revisedPrompt: String? = null,
)

class ImageResponse(val images: List<GeneratedImage>, val usage: Usage? = null)

/**
 * What an image model can do. Capabilities are written from actual tests, not guessed from the model name; upper layers only send requests stated here.
 * [aspects] are the aspect ratios it can generate; [maxReferences] is the most reference images when editing; [maxCount] is the most images per request.
 */
data class ImageCapabilities(
    val supportsEdit: Boolean,
    val maxReferences: Int = 0,
    val maxCount: Int = 1,
    val aspects: Set<ImageAspect> = setOf(ImageAspect.Square),
)

/** Limits of images themselves: not an HTTP error from the provider; retrying or switching models may help. */
sealed class ImageError(message: String) : Exception(message) {
    /** This model/interface doesn't support this request (aspect ratio, editing, count, reference images). */
    class Unsupported(message: String) : ImageError(message)

    /** What came back isn't a recognizable image (not PNG/JPEG/WebP/GIF, or the content is broken). */
    class BadImage(message: String) : ImageError(message)

    /** The image is too large and is not written to the workspace. */
    class TooLarge(val bytes: Long) : ImageError("image is too large")
}

/** Recognizes the image format and size from the file header; null if not recognized. Only recognizes the few kinds image providers return. */
internal class ImageBytes(val mime: String, val width: Int, val height: Int)

internal fun sniffImage(bytes: ByteArray): ImageBytes? = when {
    bytes.size >= 24 && u8(bytes, 0) == 0x89 && u8(bytes, 1) == 'P'.code && u8(bytes, 2) == 'N'.code && u8(bytes, 3) == 'G'.code ->
        ImageBytes("image/png", be32(bytes, 16), be32(bytes, 20))
    bytes.size >= 3 && u8(bytes, 0) == 0xFF && u8(bytes, 1) == 0xD8 && u8(bytes, 2) == 0xFF ->
        jpeg(bytes)
    bytes.size >= 12 && ascii(bytes, 0, 4) == "RIFF" && ascii(bytes, 8, 4) == "WEBP" ->
        webp(bytes)
    bytes.size >= 10 && ascii(bytes, 0, 3) == "GIF" ->
        ImageBytes("image/gif", le16(bytes, 6), le16(bytes, 8))
    else -> null
}

/** JPEG size is in the SOF0/SOF1/SOF2 segment; skip through the segments one by one to find it. */
private fun jpeg(b: ByteArray): ImageBytes? {
    var i = 2
    while (i + 9 < b.size) {
        if (u8(b, i) != 0xFF) { i++; continue }
        val marker = u8(b, i + 1)
        if (marker == 0xD8 || marker == 0xD9) { i += 2; continue }
        if (marker in 0xD0..0xD7 || marker == 0x01) { i += 2; continue }
        if (i + 4 > b.size) return null
        val length = be16(b, i + 2)
        if (length < 2) return null
        if (marker in 0xC0..0xC2 || marker in 0xC5..0xC7 || marker in 0xC9..0xCB || marker in 0xCD..0xCF) {
            if (i + 9 > b.size) return null
            return ImageBytes("image/jpeg", be16(b, i + 7), be16(b, i + 5))
        }
        i += 2 + length
    }
    return ImageBytes("image/jpeg", 0, 0)
}

/** WebP: VP8X has an extended size; VP8 (lossy) and VP8L (lossless) are each read by their own header. */
private fun webp(b: ByteArray): ImageBytes? {
    var i = 12
    while (i + 8 <= b.size) {
        val fourcc = ascii(b, i, 4)
        val size = le32(b, i + 4).coerceAtLeast(0)
        val data = i + 8
        when (fourcc) {
            "VP8X" -> if (data + 10 <= b.size) {
                val w = 1 + (u8(b, data + 4) or (u8(b, data + 5) shl 8) or (u8(b, data + 6) shl 16))
                val h = 1 + (u8(b, data + 7) or (u8(b, data + 8) shl 8) or (u8(b, data + 9) shl 16))
                return ImageBytes("image/webp", w, h)
            }
            "VP8 " -> if (data + 10 <= b.size) {
                val w = le16(b, data + 6) and 0x3FFF
                val h = le16(b, data + 8) and 0x3FFF
                return ImageBytes("image/webp", w, h)
            }
            "VP8L" -> if (data + 5 <= b.size) {
                val bits = le32(b, data + 1)
                val w = 1 + (bits and 0x3FFF)
                val h = 1 + ((bits ushr 14) and 0x3FFF)
                return ImageBytes("image/webp", w, h)
            }
        }
        i = data + size + (size and 1)
    }
    return ImageBytes("image/webp", 0, 0)
}

private fun u8(b: ByteArray, at: Int): Int = b[at].toInt() and 0xFF
private fun be16(b: ByteArray, at: Int): Int = (u8(b, at) shl 8) or u8(b, at + 1)
private fun be32(b: ByteArray, at: Int): Int = (u8(b, at) shl 24) or (u8(b, at + 1) shl 16) or (u8(b, at + 2) shl 8) or u8(b, at + 3)
private fun le16(b: ByteArray, at: Int): Int = u8(b, at) or (u8(b, at + 1) shl 8)
private fun le32(b: ByteArray, at: Int): Int = u8(b, at) or (u8(b, at + 1) shl 8) or (u8(b, at + 2) shl 16) or (u8(b, at + 3) shl 24)
private fun ascii(b: ByteArray, at: Int, n: Int): String = String(b, at, n, Charsets.ISO_8859_1)

/** Images returned by the provider have their format recognized by content; shared by the b64 and URL paths. */
internal fun decodeImage(bytes: ByteArray, revisedPrompt: String? = null): GeneratedImage {
    if (bytes.size > MAX_IMAGE_BYTES) throw ImageError.TooLarge(bytes.size.toLong())
    val info = sniffImage(bytes) ?: throw ImageError.BadImage("response is not a PNG, JPEG, WebP or GIF image")
    return GeneratedImage(bytes, info.mime, info.width, info.height, revisedPrompt)
}

internal fun decodeBase64Image(text: String, revisedPrompt: String? = null): GeneratedImage {
    val bytes = try { Base64.getDecoder().decode(text) } catch (e: IllegalArgumentException) {
        throw ImageError.BadImage("response is not valid base64")
    }
    return decodeImage(bytes, revisedPrompt)
}

/** Maximum bytes of one generated image; beyond it, it isn't written to the workspace. */
internal const val MAX_IMAGE_BYTES = 20 * 1024 * 1024

/** Picks an extension for a multipart image; png when unknown. */
internal fun extensionOf(mime: String): String = when (mime.substringAfter('/', "").lowercase()) {
    "jpeg", "jpg" -> "jpg"
    "webp" -> "webp"
    "gif" -> "gif"
    else -> "png"
}
