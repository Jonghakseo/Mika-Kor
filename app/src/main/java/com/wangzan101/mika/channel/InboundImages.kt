// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.channel

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.IOException

data class PreparedInboundImage(val bytes: ByteArray, val extension: String)

/**
 * Images received over chat channels are scaled down before entering the task workspace, to fit within read_file's image budget (5 MiB, see MAX_IMAGE in SandboxTools),
 * and only the png / jpg / webp formats that read_file accepts are kept. png, jpg and webp already within budget are returned as is; the rest (gif, over budget, other formats)
 * are decoded with bounds-based sampling and re-encoded, longest side 4096 and at most 8M pixels, without decoding the full original size. Throws [IOException] if it can't be decoded; the caller treats that as an image not received.
 */
fun prepareInboundImage(bytes: ByteArray, extension: String): PreparedInboundImage {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val width = bounds.outWidth
    val height = bounds.outHeight
    if (width <= 0 || height <= 0 || width.toLong() * height > 64L * 1024 * 1024)
        throw IOException("Invalid image dimensions")
    var sample = 1
    // Round up: an odd dimension such as 8193 must not decode to 4097 at sample=2.
    while ((width + sample - 1) / sample > 4096 || (height + sample - 1) / sample > 4096 ||
        ((width + sample - 1) / sample).toLong() * ((height + sample - 1) / sample) > 8L * 1024 * 1024) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    var bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        ?: throw IOException("Cannot decode image")
    try {
        if (sample == 1 && bytes.size <= MODEL_IMAGE_BYTES && extension in setOf("png", "jpg", "jpeg", "webp"))
            return PreparedInboundImage(bytes, extension)
        val png = bitmap.hasAlpha()
        while (true) {
            val output = ByteArrayOutputStream()
            if (!bitmap.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 90, output))
                throw IOException("Cannot prepare image")
            if (output.size() <= MODEL_IMAGE_BYTES)
                return PreparedInboundImage(output.toByteArray(), if (png) "png" else "jpg")
            val smaller = Bitmap.createScaledBitmap(bitmap, (bitmap.width / 2).coerceAtLeast(1),
                (bitmap.height / 2).coerceAtLeast(1), true)
            if (smaller === bitmap) throw IOException("Cannot fit image into task input")
            bitmap.recycle()
            bitmap = smaller
        }
    } finally { bitmap.recycle() }
}

/** The image extension (lowercase): if the file name has a known image extension, keep it (IMG.jpg does not become .jpeg because the Content-Type is image/jpeg),
 *  otherwise look at the Content-Type (image/heic → heic); if neither gives one, use [fallback]. */
fun inboundImageExtension(contentType: String?, filename: String, fallback: String = "jpg"): String {
    val fromName = filename.lowercase().substringAfterLast('.', "").takeIf { it in IMAGE_EXTENSIONS }
    val type = contentType?.lowercase().orEmpty()
    return fromName ?: type.takeIf { it.startsWith("image/") && it.length > "image/".length }
        ?.removePrefix("image/")?.substringBefore(';') ?: fallback
}

/** Replace the file name's extension with [extension]; if the original name has none, append it. */
fun withInboundExtension(name: String, extension: String): String = name.substringBeforeLast('.', name) + "." + extension

private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif")
private const val MODEL_IMAGE_BYTES = 5 * 1024 * 1024
