// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.display

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.wangzan101.mika.media.copyStridedFrame
import com.wangzan101.mika.shell.IMikaShell
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * Virtual display dedicated to the agent. Frames go to an ImageReader in this process, so screenshots don't depend on the accessibility screenshot API.
 * Frame processing is limited to ≤10 fps: when a frame arrives less than 100ms after the last processed one, wait until that time and then take the latest frame;
 * older frames in between are dropped by acquireLatestImage.
 */
class AgentDisplay(
    private val shell: IMikaShell,
    @Volatile private var bufferWidth: Int,
    @Volatile private var bufferHeight: Int,
    private var dpi: Int,
    private val displayManager: DisplayManager,
) {
    private val thread = HandlerThread("agent-display").apply { start() }
    private val handler = Handler(thread.looper)
    private var reader = ImageReader.newInstance(bufferWidth, bufferHeight, PixelFormat.RGBA_8888, 2)

    val displayId: Int

    // ImageReader uses the physical size of the current buffer; the app's logical coordinates rotate with the virtual display, independent of the main screen's orientation.
    private val geometry get() = DisplayFrameGeometry(bufferWidth, bufferHeight,
        displayManager.getDisplay(displayId)?.rotation ?: Surface.ROTATION_0)
    val width: Int get() = geometry.width
    val height: Int get() = geometry.height

    private val _frames = MutableStateFlow<Bitmap?>(null)
    /** Live frames: limited to ≤10 fps, short side ≤360 for the normal preview, ≤720 after the two-pane layout resizes the virtual display. */
    val frames: StateFlow<Bitmap?> = _frames.asStateFlow()

    private val frameLock = Any()
    private var fullFrame: Bitmap? = null // Full frame with row padding, width = rowStride / pixelStride
    private var scratch: ByteBuffer? = null // Padding buffer used when the buffer is shorter than a full frame; only touched on the frame thread
    private var hasFrame = false
    private var frameGeometry = DisplayFrameGeometry(bufferWidth, bufferHeight, Surface.ROTATION_0)
    private var lastProcessedAt = 0L
    private var pending = false
    /** Monotonic-clock nanosecond timestamp from the virtual display producer, published under frameLock together with the full frame and the thumbnail frame. */
    private var frameTimestampNanos = 0L
    @Volatile private var released = false

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    @Volatile private var previewLimit = PREVIEW_SHORT_SIDE
    @Volatile private var interactive = false
    @Volatile private var activeFrameIntervalMs = FRAME_INTERVAL_MS
    private fun effectivePreviewLimit(): Int = if (interactive) maxOf(previewLimit, INTERACTIVE_SHORT_SIDE) else previewLimit
    internal val previewWidth get() = geometry.let { it.previewSize(it.previewWidth(effectivePreviewLimit())).first }
    internal val previewHeight get() = geometry.let { it.previewSize(it.previewWidth(effectivePreviewLimit())).second }

    private val process = Runnable {
        pending = false
        lastProcessedAt = SystemClock.uptimeMillis()
        processLatest()
    }
    private val refreshPreview = Runnable { refreshPreviewFrame() }

    init {
        val id = try {
            shell.createDisplay(reader.surface, bufferWidth, bufferHeight, dpi)
        } catch (t: Throwable) {
            closeLocal()
            throw t
        }
        if (id < 0) {
            closeLocal()
            throw IllegalStateException("createDisplay failed")
        }
        displayId = id
        reader.setOnImageAvailableListener({ schedule() }, handler)
        // Frames may already be queued while the display is being created; get the correct display ID first, then process those frames.
        handler.post { schedule() }
    }

    /** Swap the receiver on the frame thread, keeping the same displayId and app tasks; on failure keep using the old frames. */
    suspend fun resize(newWidth: Int, newHeight: Int, newDpi: Int): Boolean = kotlin.coroutines.suspendCoroutine { continuation ->
        if (released) { continuation.resumeWith(Result.success(false)); return@suspendCoroutine }
        val posted = handler.post {
            if (released) { continuation.resumeWith(Result.success(false)); return@post }
            val target = geometry.resized(newWidth, newHeight)
            if (bufferWidth == target.bufferWidth && bufferHeight == target.bufferHeight && dpi == newDpi) {
                continuation.resumeWith(Result.success(true)); return@post
            }
            var next: ImageReader? = null
            val resized = try {
                next = ImageReader.newInstance(target.bufferWidth, target.bufferHeight, PixelFormat.RGBA_8888, 2)
                if (!shell.resizeDisplay(displayId, next.surface, target.bufferWidth, target.bufferHeight, newDpi)) false else {
                    reader.setOnImageAvailableListener(null, null)
                    reader.close()
                    synchronized(frameLock) {
                        previewLimit = 720
                        bufferWidth = target.bufferWidth
                        bufferHeight = target.bufferHeight
                        dpi = newDpi
                        fullFrame?.recycle()
                        fullFrame = null
                        hasFrame = false
                        frameTimestampNanos = 0L
                        _frames.value = null
                    }
                    reader = next
                    next = null
                    reader.setOnImageAvailableListener({ schedule() }, handler)
                    schedule()
                    true
                }
            } catch (_: Exception) { false }
            finally { next?.close() }
            continuation.resumeWith(Result.success(resized))
        }
        if (!posted) continuation.resumeWith(Result.success(false))
    }

    private fun schedule() {
        if (pending || released) return
        pending = true
        val wait = lastProcessedAt + activeFrameIntervalMs - SystemClock.uptimeMillis()
        if (wait > 0) handler.postDelayed(process, wait) else handler.post(process)
    }

    /**
     * Switch dynamically between the interactive high-refresh mode (720p @ ~30fps) and the background power-saving level:
     * raise to a high frame rate and sharp preview when the user expands the small window and starts control, drop back to the base level right after exiting (keeping the previewLimit from the two-pane resize).
     */
    fun setInteractiveQuality(interactive: Boolean) {
        val nextInterval = if (interactive) INTERACTIVE_FRAME_INTERVAL_MS else FRAME_INTERVAL_MS
        val upgraded = (interactive && !this.interactive) || nextInterval < activeFrameIntervalMs
        this.interactive = interactive
        activeFrameIntervalMs = nextInterval
        if (upgraded && !released) {
            handler.post(refreshPreview)
        }
    }

    private fun processLatest() {
        if (released) return
        val image = try {
            reader.acquireLatestImage()
        } catch (t: Throwable) {
            // When no new frame is obtained, keep the existing null/freshness protection; leave evidence of the failed frame fetch and don't treat the old frame as new.
            Log.w(TAG, "acquireLatestImage failed: ${t.javaClass.simpleName}", t)
            null
        } ?: return
        try {
            val plane = image.planes[0]
            val strideWidth = plane.rowStride / plane.pixelStride
            val capturedGeometry = geometry
            synchronized(frameLock) {
                var bmp = fullFrame
                if (bmp == null || bmp.width != strideWidth) {
                    bmp?.recycle()
                    bmp = Bitmap.createBitmap(strideWidth, bufferHeight, Bitmap.Config.ARGB_8888)
                    fullFrame = bmp
                }
                // The last row may have no padding, so the buffer is shorter than the whole bitmap: copying directly would throw, so copyStridedFrame first pads to an equal-length buffer
                scratch = copyStridedFrame(bmp!!, plane.buffer, scratch)
                hasFrame = true
                // Rate limiting or thread scheduling delays consumption, so the time the bitmap is copied can't be recorded as the frame time.
                frameTimestampNanos = image.timestamp
                frameGeometry = capturedGeometry
                _frames.value = uprightDisplayFrame(bmp, capturedGeometry, capturedGeometry.previewWidth(effectivePreviewLimit()), paint)
            }
        } finally {
            image.close()
        }
    }

    /** Full PNG of the latest frame; null when no frame has been received yet. */
    fun latestFramePng(): ByteArray? {
        val crop = latestFrameBitmap() ?: return null
        return try {
            ByteArrayOutputStream().also { crop.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        } finally {
            crop.recycle()
        }
    }

    /** Monotonic-clock nanosecond timestamp of the latest published frame. */
    fun lastFrameAt(): Long? = synchronized(frameLock) {
        frameTimestampNanos.takeIf { !released && it > 0 }
    }

    /** OCR uses a full-size copy of the frame, avoiding PNG encoding and decoding; the caller is responsible for recycle. */
    fun latestFrameBitmap(): Bitmap? = synchronized(frameLock) {
        val bmp = fullFrame
        if (!hasFrame || bmp == null) null else uprightDisplayFrame(bmp, frameGeometry, paint = paint)
    }

    /** When a static page produces no new frame, republish the thumbnail preview frame from the cached full frame at the current sharpness. */
    private fun refreshPreviewFrame(): Bitmap? = synchronized(frameLock) {
        val bmp = fullFrame
        if (released || !hasFrame || bmp == null) return null
        uprightDisplayFrame(bmp, frameGeometry, frameGeometry.previewWidth(effectivePreviewLimit()), paint).also {
            _frames.value = it
        }
    }

    fun release() {
        if (released) return
        released = true
        runCatching { shell.releaseDisplay(displayId) }
        closeLocal()
        _frames.value = null
    }

    private fun closeLocal() {
        released = true
        handler.removeCallbacks(process)
        handler.removeCallbacks(refreshPreview)
        // Finish on the frame thread, to avoid running concurrently with a frame being processed
        handler.post {
            reader.close()
            synchronized(frameLock) {
                fullFrame?.recycle()
                fullFrame = null
                hasFrame = false
            }
        }
        thread.quitSafely()
    }

    private companion object {
        const val TAG = "AgentDisplay"
        const val PREVIEW_SHORT_SIDE = 360
        const val FRAME_INTERVAL_MS = 100L
        const val INTERACTIVE_SHORT_SIDE = 720
        const val INTERACTIVE_FRAME_INTERVAL_MS = 33L
    }
}
