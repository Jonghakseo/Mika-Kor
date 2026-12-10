// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.miniapp

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Icon
import android.util.Log
import com.wangzan101.mika.R
import com.wangzan101.mika.core.miniapp.MiniAppEntry
import com.wangzan101.mika.core.miniapp.MiniAppStore

/**
 * Putting a mini app on the home screen (design doc §8.4): one pinned shortcut per mini app; tapping it opens its own UI ([MiniAppActivity], in a separate task).
 * The ID is built from the mini app id ([shortcutId]), so pinning again updates that one; when the mini app is deleted, the shortcut is disabled by ID ([remove]).
 * minSdk 29, so the system ShortcutManager is used directly.
 */
object MiniAppShortcuts {
    private const val TAG = "MiniAppShortcuts"
    internal const val ICON_PX = 192
    private const val ACCENT = 0xFF0A7CFF.toInt()

    /** The shortcut ID: `miniapp:<id>`, always the same for the same mini app. */
    fun shortcutId(appId: String): String = "miniapp:$appId"

    /** The character drawn in the circle when there is no icon.png: the first character of the name after trimming whitespace (emoji and the like are not split); an empty name uses "小" (mini). English letters are uppercased. */
    fun letter(name: String): String {
        val t = name.trim()
        if (t.isEmpty()) return "小"
        val end = t.offsetByCodePoints(0, 1)
        return t.substring(0, end).uppercase()
    }

    /**
     * The decoded image of the current version's icon.png; null when it is missing, can't be decoded or has an absurd size. Reads disk; call on a background thread.
     * icon.png comes from the mini app package (imported, untrusted): a PNG of a few KB can declare sides of tens of thousands of pixels, and decoding it whole either runs out of memory
     * or throws "too large bitmap" while drawing (which can't be caught on the draw path, so the sidebar crashes as soon as it opens). So only the size is read first, and with [sampleSize]
     * absurd ones are rejected and the rest scaled to around [ICON_PX] before decoding.
     */
    fun icon(store: MiniAppStore, appId: String): Bitmap? = runCatching {
        store.read(appId, "icon.png")?.let { bytes ->
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val sample = sampleSize(bounds.outWidth, bounds.outHeight) ?: return@let null
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    }.onFailure { Log.w(TAG, "icon of $appId", it) }.getOrNull()

    /** Maximum icon side: larger ones are not decoded (a normal icon is a few hundred pixels). */
    internal const val MAX_ICON_SIDE = 4096

    /** At most this many pixels in a decoded image (within 4 MB), long thin images included. */
    internal const val MAX_DECODED_PIXELS = 1024L * 1024L

    /**
     * The inSampleSize (a power of 2) for decoding a [width]×[height] icon: scales down to the smallest step at which both sides are still at least [ICON_PX],
     * with the decoded pixels not exceeding [MAX_DECODED_PIXELS]. Null, and no decoding, when the size can't be read (≤0) or a side exceeds [MAX_ICON_SIDE].
     */
    internal fun sampleSize(width: Int, height: Int): Int? {
        if (width <= 0 || height <= 0 || width > MAX_ICON_SIDE || height > MAX_ICON_SIDE) return null
        var sample = 1
        while (width / (sample * 2) >= ICON_PX && height / (sample * 2) >= ICON_PX) sample *= 2
        while ((width / sample).toLong() * (height / sample) > MAX_DECODED_PIXELS) sample *= 2
        return sample
    }

    /**
     * Asks the launcher to add a shortcut that opens [entry] (draws the first character of the name when [icon] is null). Returns false when the launcher doesn't support pinned shortcuts or the request wasn't sent.
     * true only means the launcher accepted the request (it will ask the user whether to add it); it doesn't guarantee the user tapped Add.
     */
    fun pin(context: Context, entry: MiniAppEntry, icon: Bitmap?): Boolean {
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return false
        if (!manager.isRequestPinShortcutSupported) return false
        // A shortcut intent must have an action; separate task, one Recents slot per mini app (intents are told apart by id)
        val open = MiniAppActivity.intent(context, entry.id).setAction(Intent.ACTION_VIEW)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val info = ShortcutInfo.Builder(context, shortcutId(entry.id))
            .setShortLabel(entry.name.ifBlank { context.getString(R.string.miniapp_flag_title) })
            .setLongLabel(entry.name.ifBlank { context.getString(R.string.miniapp_flag_title) })
            .setIcon(Icon.createWithAdaptiveBitmap(adaptive(icon ?: letterIcon(entry.name))))
            .setIntent(open)
            .build()
        return runCatching {
            // Already pinned (and still enabled): update the name and icon, and the one on the home screen follows
            if (manager.pinnedShortcuts.any { it.id == info.id && it.isEnabled }) manager.updateShortcuts(listOf(info))
            manager.requestPinShortcut(info, null)
        }.onFailure { Log.w(TAG, "pin ${entry.id}", it) }.getOrDefault(false)
    }

    /** Mini app deleted: disable its home screen shortcut (tapping it shows "This mini app is no longer available"); do nothing if it was never pinned. */
    fun remove(context: Context, appId: String) {
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return
        runCatching { manager.disableShortcuts(listOf(shortcutId(appId)), context.getString(R.string.miniapp_unavailable)) }
            .onFailure { Log.w(TAG, "disable $appId", it) }
    }

    /** Draws the first character of the name on the accent color (the light theme's accent); the launcher crops it to its own shape. */
    private fun letterIcon(name: String): Bitmap {
        val bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(ACCENT)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            textSize = ICON_PX * 0.36f
        }
        val y = ICON_PX / 2f - (paint.descent() + paint.ascent()) / 2f
        canvas.drawText(letter(name), ICON_PX / 2f, y, paint)
        return bmp
    }

    /** An adaptive icon's safe zone is only the middle 72/108: the icon is inset with margins all round, so neither a round nor a square crop by the launcher cuts into it. */
    private fun adaptive(src: Bitmap): Bitmap {
        val size = ICON_PX * 108 / 72
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(src.getPixel(0, 0).takeIf { Color.alpha(it) == 0xff } ?: Color.WHITE)
        val inset = (size - ICON_PX) / 2f
        canvas.drawBitmap(Bitmap.createScaledBitmap(src, ICON_PX, ICON_PX, true), inset, inset, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }
}
