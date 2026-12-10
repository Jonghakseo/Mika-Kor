// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.ui.theme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.wangzan101.mika.settings.FeatureFlags
import java.io.File
import java.io.IOException
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A square cut from the center of an image: top-left corner and side length (in pixels). */
data class LogoCrop(val left: Int, val top: Int, val side: Int)

/**
 * Custom logo: an image the user picked from the gallery, center-cropped to a square with a side of at most [SIDE], stored at `files/logo/logo.webp`.
 * It is re-encoded, so the original's EXIF is not carried over. The version number is in [FeatureFlags.logoVersion]; 0 is the default logo.
 * The logo in the app and on the floating capsule changes with it; the About page always uses the original logo.
 */
object LogoImage {
    const val SIDE = 512
    private const val DIR = "logo"
    private const val FILE = "logo.webp"

    private fun file(context: Context) = File(File(context.filesDir, DIR), FILE)

    fun squareCrop(width: Int, height: Int): LogoCrop {
        val side = min(width, height)
        return LogoCrop((width - side) / 2, (height - side) / 2, side)
    }

    /** Read the image, crop it to a square and save it; on success bump the version so the UI switches to it immediately. Returns false if it can't be read, leaving the old one untouched. */
    suspend fun import(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        val decoded = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                val w = info.size.width
                val h = info.size.height
                // Downscale while decoding so the short side is at most SIDE: a large photo never goes into memory whole
                val scale = min(1f, SIDE.toFloat() / min(w, h))
                decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } catch (e: IOException) {
            return@withContext false
        } catch (e: RuntimeException) {
            return@withContext false
        }
        val crop = squareCrop(decoded.width, decoded.height)
        val square = Bitmap.createBitmap(decoded, crop.left, crop.top, crop.side, crop.side)
        if (square !== decoded) decoded.recycle()
        val target = file(context)
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "$FILE.tmp")
        val written = try {
            tmp.outputStream().use { square.compress(lossyWebp(), 90, it) }
        } catch (e: IOException) {
            false
        } finally {
            square.recycle()
        }
        if (!written || !tmp.renameTo(target)) {
            tmp.delete()
            return@withContext false
        }
        cached = null
        FeatureFlags.get(context).setLogoVersion(System.currentTimeMillis())
        true
    }

    /** Switch back to the default logo and delete the saved image. */
    fun clear(context: Context) {
        FeatureFlags.get(context).setLogoVersion(0L)
        file(context).delete()
        cached = null
    }

    /** The process keeps only one decoded image (by version), shared everywhere. */
    @Volatile private var cached: Pair<Long, ImageBitmap>? = null

    fun cachedFor(version: Long): ImageBitmap? = cached?.takeIf { it.first == version }?.second

    /** null when the version is 0 or the file can't be read; the caller then uses the default logo. */
    fun load(context: Context, version: Long): ImageBitmap? {
        if (version == 0L) return null
        cachedFor(version)?.let { return it }
        val bitmap = BitmapFactory.decodeFile(file(context).path) ?: return null
        return bitmap.asImageBitmap().also { cached = version to it }
    }
}
