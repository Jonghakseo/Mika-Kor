// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.web

import android.app.Presentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import android.widget.FrameLayout
import com.wangzan101.mika.cap.web.cdp.DesktopProfile
import com.wangzan101.mika.media.copyStridedFrame
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.nio.ByteBuffer

/** Where a web tab is attached: a Presentation on a private display, a window added directly to that display, or no window (the page may not fully render). */
enum class HostMode { Presentation, WindowManager, Detached }

/**
 * Background host for web tabs: a private virtual display the App creates itself (without the PUBLIC flag, not through the shell-identity helper),
 * with a window on it that holds the current tab's WebView. The page therefore believes it is visible, and timers, animation frames and lazy loading run as usual;
 * the display's frames go into an ImageReader, used only for screenshots and visual locating.
 *
 * Two displays: phone-version tabs attach to the one the same size as the main screen; desktop-version tabs attach to the one sized to the desktop viewport. Each is created only when a tab needs it
 * (desktop is the default, so it is created first when the host is built; if it can't be created, the phone one is used), so displays are not built and torn down for nothing;
 * pages draw at 1 CSS pixel per pixel, so screenshots are sharp and coordinates are not compressed. Only one view is attached at a time; [width], [height] and screenshots follow the display it is on.
 *
 * Construction, attach/detach and close are all called on the main thread.
 */
class WebHost(private val context: Context, widthPx: Int, heightPx: Int, densityDpi: Int) : Closeable {
    /** A private display with its window and frames. */
    private inner class Layer(val width: Int, val height: Int, dpi: Int, name: String) {
        val reader: ImageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        val virtualDisplay: VirtualDisplay
        val container: FrameLayout
        val mode: HostMode
        var presentation: Presentation? = null
        var windowManager: WindowManager? = null

        // pendingImage/copyScheduled/lastCopyAt/scratch are only touched on the frame thread; frame is guarded by frameLock, and screenshots read it from any thread
        val frameLock = Any()
        var frame: Bitmap? = null
        var pendingImage: Image? = null
        var copyScheduled = false
        var lastCopyAt = 0L
        var scratch: ByteBuffer? = null

        init {
            var vd: VirtualDisplay? = null
            var addedWindow: View? = null
            try {
                reader.setOnImageAvailableListener({ r -> onFrame(r) }, frameHandler)
                val dm = context.getSystemService(DisplayManager::class.java)
                // flags=0: private display; only this App can put content on it
                vd = dm.createVirtualDisplay(name, width, height, dpi, reader.surface, 0)
                    ?: error("createVirtualDisplay returned null")
                val display = vd.display
                var chosen = HostMode.Detached
                var box = showPresentation(display)?.also { chosen = HostMode.Presentation }
                if (box == null) box = addWindow(display)?.also {
                    chosen = HostMode.WindowManager
                    addedWindow = it
                }
                if (box == null) {
                    Log.w(TAG, "web tabs run detached: pages may not fully render")
                    box = FrameLayout(context).apply { layoutParams = ViewGroup.LayoutParams(width, height) }
                }
                virtualDisplay = vd
                container = box
                mode = chosen
                // Which host a view is attached to can be found from its parent container (used to switch displays when switching versions)
                box.tag = this@WebHost
            } catch (e: Throwable) {
                reader.setOnImageAvailableListener(null, null)
                presentation?.let { p -> runCatching { p.dismiss() } }
                addedWindow?.let { w -> runCatching { windowManager?.removeViewImmediate(w) } }
                vd?.release()
                reader.close()
                throw e
            }
            Log.i(TAG, "web host $name on display ${virtualDisplay.display.displayId} mode=$mode ${width}x$height@$dpi")
        }

        val displayId: Int get() = virtualDisplay.display.displayId

        private fun showPresentation(display: Display): FrameLayout? {
            var p: Presentation? = null
            return try {
                p = Presentation(context, display)
                val c = FrameLayout(p.context)
                p.setContentView(c)
                p.show()
                presentation = p
                c
            } catch (e: Exception) {
                Log.w(TAG, "Presentation on private display failed, trying WindowManager", e)
                runCatching { p?.dismiss() }
                null
            }
        }

        private fun addWindow(display: Display): FrameLayout? {
            // createWindowContext exists only from Android 11; older systems fall back to a WebView without a host (renders and takes screenshots as usual).
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
            return try {
                val wctx = context.createDisplayContext(display)
                    .createWindowContext(WindowManager.LayoutParams.TYPE_PRIVATE_PRESENTATION, null)
                val wm = wctx.getSystemService(WindowManager::class.java)
                val c = FrameLayout(wctx)
                val lp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_PRIVATE_PRESENTATION,
                    0,
                    PixelFormat.OPAQUE,
                )
                wm.addView(c, lp)
                windowManager = wm
                c
            } catch (e: Exception) {
                Log.w(TAG, "WindowManager on private display failed, falling back to detached WebView", e)
                null
            }
        }

        fun copy(): Bitmap? = synchronized(frameLock) { frame?.let { Bitmap.createBitmap(it, 0, 0, width, height) } }

        /** Called after the frame thread has stopped. */
        fun release() {
            reader.setOnImageAvailableListener(null, null)
            pendingImage?.close()
            pendingImage = null
            presentation?.let { p -> runCatching { p.dismiss() } }
            container.removeAllViews()
            windowManager?.let { wm -> runCatching { wm.removeViewImmediate(container) } }
            virtualDisplay.release()
            reader.close()
            synchronized(frameLock) {
                frame?.recycle()
                frame = null
            }
        }

        // For each incoming frame keep only the latest, copying at most once every 100 milliseconds; a static page produces no new frames, so the last pending frame is copied too
        private fun onFrame(r: ImageReader) {
            try {
                val image = r.acquireLatestImage() ?: return
                pendingImage?.close()
                pendingImage = image
                if (!copyScheduled) {
                    copyScheduled = true
                    val wait = (FRAME_INTERVAL_MS - (SystemClock.uptimeMillis() - lastCopyAt)).coerceAtLeast(0)
                    frameHandler.postDelayed(::copyPending, wait)
                }
            } catch (e: Throwable) {
                Log.w(TAG, "frame acquire failed", e)
            }
        }

        private fun copyPending() {
            copyScheduled = false
            val image = pendingImage ?: return
            pendingImage = null
            try {
                val plane = image.planes[0]
                // Rows may have alignment padding at the end: the bitmap is allocated once by row stride and reused, then cropped to the display width when taking a screenshot
                val stridePx = plane.rowStride / plane.pixelStride
                synchronized(frameLock) {
                    val cur = frame
                    val target = if (cur != null && cur.width == stridePx && cur.height == image.height) cur
                    else Bitmap.createBitmap(stridePx, image.height, Bitmap.Config.ARGB_8888).also { cur?.recycle() }
                    // The last row may have no padding, making the buffer shorter than the whole bitmap: copyStridedFrame first pads it into a buffer of equal length
                    scratch = copyStridedFrame(target, plane.buffer, scratch)
                    frame = target
                }
                lastCopyAt = SystemClock.uptimeMillis()
            } catch (e: Throwable) {
                Log.w(TAG, "frame copy failed", e)
            } finally {
                image.close()
            }
        }
    }

    private val phoneWidth = widthPx
    private val phoneHeight = heightPx
    private val phoneDpi = densityDpi
    private val frameThread: HandlerThread
    private val frameHandler: Handler
    private var phone: Layer? = null
    private var desktop: Layer? = null
    private var phoneFailed = false
    private var desktopFailed = false
    @Volatile private var active: Layer

    /** Pixel size of the display currently attached to (that is, the web viewport). */
    val width: Int get() = active.width
    val height: Int get() = active.height
    /** id and attachment mode of the display currently attached to. */
    val displayId: Int get() = active.displayId
    val mode: HostMode get() = active.mode

    /** true after [close]: no more views can be attached. */
    @Volatile var closed: Boolean = false
        private set

    init {
        checkMain()
        frameThread = HandlerThread("mika-web-frames").apply { start() }
        frameHandler = Handler(frameThread.looper)
        // New tabs default to the desktop version: create the desktop display first; if that fails create the phone one, and if neither works throw (the caller then offers only the phone UI)
        active = try {
            desktopLayer() ?: Layer(widthPx, heightPx, densityDpi, PHONE_NAME).also { phone = it }
        } catch (e: Throwable) {
            frameThread.quitSafely()
            frameThread.join()
            throw e
        }
    }

    /**
     * Puts the tab's view into the host window, replacing the one attached. When [desktop] is true it attaches to the desktop-viewport display (if that can't be created, to the phone one);
     * by default it follows the version this tab currently uses.
     */
    fun attach(tab: WebTab, desktop: Boolean = tab.devtools.wantsDesktopHost(tab.view)) {
        val view = tab.view
        checkMain()
        if (closed) return
        val target = (if (desktop) desktopLayer() ?: phoneLayer() else phoneLayer() ?: desktopLayer()) ?: active
        if (view.parent === target.container) {
            active = target
            return
        }
        (view.parent as? ViewGroup)?.removeView(view)
        for (l in listOfNotNull(phone, this.desktop)) if (l !== target) l.container.removeAllViews()
        target.container.removeAllViews()
        target.container.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        active = target
        if (target.mode == HostMode.Detached) layoutDetached(target, view)
    }

    fun detach(view: WebView) {
        checkMain()
        for (l in listOfNotNull(phone, desktop)) if (view.parent === l.container) l.container.removeView(view)
    }

    private fun phoneLayer(): Layer? {
        phone?.let { return it }
        if (phoneFailed) return null
        return try {
            Layer(phoneWidth, phoneHeight, phoneDpi, PHONE_NAME).also { phone = it }
        } catch (e: Throwable) {
            Log.w(TAG, "phone-size web display failed; mobile pages use the desktop-size display", e)
            phoneFailed = true
            null
        }
    }

    private fun desktopLayer(): Layer? {
        desktop?.let { return it }
        if (desktopFailed) return null
        return try {
            Layer(DesktopProfile.HOST_WIDTH, DesktopProfile.HOST_HEIGHT, DesktopProfile.HOST_DPI, "mika-web-desktop").also { desktop = it }
        } catch (e: Throwable) {
            Log.w(TAG, "desktop-size web display failed; desktop pages use the phone-size display", e)
            desktopFailed = true
            null
        }
    }

    /** Latest frame of the display (a copy cropped to the display width), for the picture-in-picture small window; null when there is no frame yet. */
    fun latestFrame(): Bitmap? = active.copy()

    /**
     * Latest frame of the display (at most about 100 milliseconds late); null when no frame has been drawn yet.
     * PNG encoding takes tens of milliseconds; don't call it on the main thread.
     */
    fun latestFramePng(): ByteArray? {
        val bmp = active.copy() ?: return null
        return ByteArrayOutputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            bmp.recycle()
            out.toByteArray()
        }
    }

    override fun close() {
        checkMain()
        if (closed) return
        closed = true
        // Stop the frame thread first; only then can the images it holds and the reader be closed safely
        phone?.reader?.setOnImageAvailableListener(null, null)
        desktop?.reader?.setOnImageAvailableListener(null, null)
        frameThread.quitSafely()
        frameThread.join()
        phone?.release()
        desktop?.release()
    }

    // Without a window nobody lays out the view, so measure it once by hand at the display size
    private fun layoutDetached(l: Layer, view: View) {
        val w = View.MeasureSpec.makeMeasureSpec(l.width, View.MeasureSpec.EXACTLY)
        val h = View.MeasureSpec.makeMeasureSpec(l.height, View.MeasureSpec.EXACTLY)
        l.container.measure(w, h)
        l.container.layout(0, 0, l.width, l.height)
        view.requestLayout()
    }

    private fun checkMain() = check(Looper.myLooper() == Looper.getMainLooper()) { "WebHost must be used on the main thread" }

    companion object {
        private const val TAG = "MikaWebHost"
        private const val FRAME_INTERVAL_MS = 100L
        private const val PHONE_NAME = "mika-web"

        /**
         * The tab of the view switched between phone and desktop version: if it is attached to a host, move it to the display of the matching size, no matter who attached it.
         * Views not on a host (in the user's hands during takeover, in the background) are left alone, and attach by version the next time. Called on the main thread.
         */
        fun followMode(tab: WebTab) {
            val host = (tab.view.parent as? View)?.tag as? WebHost ?: return
            host.attach(tab)
        }
    }
}
