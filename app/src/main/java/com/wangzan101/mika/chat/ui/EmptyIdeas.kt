// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.provider.MediaStore
import android.provider.Settings
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.i18n.uiLocale
import kotlin.math.max
import kotlin.random.Random
import com.wangzan101.mika.settings.RecommendedTask
import com.wangzan101.mika.ui.theme.MikaIcons

/**
 * An example in an empty conversation: tapping it fills the composer with the prompt of [task]; [app] is the icon of the matching app on the phone,
 * and without it [site] (the website's own logo) is used, and without that [fallback].
 */
internal data class Idea(val task: RecommendedTask, val app: ImageBitmap?, val fallback: ImageVector, val site: Int? = null, val blurb: String? = null)

/** A point in the nebula: icon and the main color taken from it; [idea] is its showcase example, only points with one are hit by the light beams, and it is null for background-only points. */
internal data class NebulaApp(val key: String, val icon: ImageBitmap, val tint: Color, val idea: Idea?)

/** Promotion: always placed first in the row under the greeting. [appKey] is the matching point in the nebula; without one (such as "Share Mika") no light beam is drawn. */
internal data class Promo(val id: String, val idea: Idea, val appKey: String?)

/** Built-in idea examples: text + which kind of system action finds the app that handles it. Examples with no app found are not shown. */
private class Seed(val id: String, val text: Int, val intent: () -> Intent, val fallback: ImageVector)

private val seeds = listOf(
    Seed("maps", R.string.chat_idea_maps, { Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=coffee")) }, MikaIcons.Globe),
    Seed("camera", R.string.chat_idea_camera, { Intent(MediaStore.ACTION_IMAGE_CAPTURE) }, MikaIcons.Camera),
    Seed("sms", R.string.chat_idea_sms, { Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")) }, MikaIcons.Message),
    Seed("news", R.string.chat_idea_news, { Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")) }, MikaIcons.Search),
    Seed("dark", R.string.chat_idea_dark, { Intent(Settings.ACTION_SETTINGS) }, MikaIcons.Moon),
    Seed("music", R.string.chat_idea_music, { Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MUSIC) }, MikaIcons.Spark),
    Seed("email", R.string.chat_idea_email, { Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_EMAIL) }, MikaIcons.Message),
    Seed("screenshot", R.string.chat_idea_screenshot, { Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_GALLERY) }, MikaIcons.Photo),
    Seed("meeting", R.string.chat_idea_meeting, { Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR) }, MikaIcons.Calendar),
)

/** When fewer than this many entries in the example library are installed on the phone, fill up with the system action examples. */
private const val MIN_LIBRARY = 8

/** At most this many points in the nebula; more do not fit. */
internal const val NEBULA_MAX = 24

private const val ICON_PX = 128

/**
 * Contents of an empty conversation: the points in the nebula and the promotions shown first in the row under the greeting.
 * The nebula is filled in order: apps matching promotions → ones with a showcase example → other installed ones from the example library → common apps from the list (background only).
 */
internal data class EmptyIdeas(val apps: List<NebulaApp>, val promos: List<Promo>)


/** Promotions the user tapped are recorded here and no longer placed first. */
internal object PromoSeen {
    private const val PREFS = "chat_empty_state"
    private const val KEY = "promos_done"
    fun all(context: Context): Set<String> = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(KEY, emptySet()).orEmpty()
    fun mark(context: Context, id: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().putStringSet(KEY, prefs.getStringSet(KEY, emptySet()).orEmpty() + id).apply()
    }
}

/** Reads PackageManager and draws icons; call it on a background thread. */
internal fun loadEmptyIdeas(context: Context, random: Random): EmptyIdeas {
    val pm = context.packageManager
    fun iconOf(pkg: String): ImageBitmap? = icons.getOrPut(pkg) {
        runCatching { renderIcon(pm.getApplicationIcon(pkg)).asImageBitmap() }.getOrNull() ?: return null
    }
    fun installed(pkg: String) = runCatching { pm.getApplicationInfo(pkg, 0); true }.getOrDefault(false)
    fun handler(intent: Intent): String? = runCatching {
        pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .map { it.activityInfo.packageName }.firstOrNull { it != "android" && !isOwn(context, it) }
    }.getOrNull()

    val nodes = LinkedHashMap<String, NebulaApp>()
    fun addNode(key: String, icon: ImageBitmap, idea: Idea?) {
        val old = nodes[key]
        if (old == null) nodes[key] = NebulaApp(key, icon, tintOf(key, icon), idea)
        else if (old.idea == null && idea != null) nodes[key] = old.copy(idea = idea)
    }

    // Promotions: the web one uses the GitHub logo as its point in the nebula; following the creator uses Xiaohongshu (X outside China); the group chat uses WeChat; sharing has no matching point
    val zh = uiLocale().language == "zh"
    val promos = ChatCopy.promos.mapIndexedNotNull { i, p ->
        val task = RecommendedTask("promo-$i", p.title, p.prompt)
        val (key, icon) = when (p.kind) {
            ChatCopy.ExampleKind.Web -> "site:github" to siteTile(context, R.drawable.ic_site_github)
            ChatCopy.ExampleKind.Follow -> when {
                zh -> "com.xingin.xhs".let { k -> k to (iconOf(k) ?: return@mapIndexedNotNull null) }
                installed("com.twitter.android") -> "com.twitter.android".let { k -> k to iconOf(k) }
                else -> "site:x" to siteTile(context, R.drawable.ic_site_x)
            }
            ChatCopy.ExampleKind.GroupChat -> "com.tencent.mm".let { k -> k to (iconOf(k) ?: return@mapIndexedNotNull null) }
            ChatCopy.ExampleKind.Share -> null to iconOf(context.packageName)
            else -> null to null
        }
        Promo(p.kind.name, Idea(task, icon, fallbackFor(p.kind), blurb = p.blurb), key)
    }
    promos.forEach { p -> if (p.appKey != null && p.idea.app != null) addNode(p.appKey, p.idea.app, null) }

    val library = IdeaLibrary.load(context, uiLocale()).mapIndexedNotNull { i, e ->
        val pkg = e.packages.firstOrNull { iconOf(it) != null } ?: return@mapIndexedNotNull null
        Triple(e, pkg, Idea(RecommendedTask("idea-lib-$i", e.text, e.text), iconOf(pkg), MikaIcons.Spark))
    }
    val filler = if (library.size >= MIN_LIBRARY) emptyList() else seeds.mapNotNull { seed ->
        val pkg = handler(seed.intent()) ?: return@mapNotNull null
        val text = tr(seed.text)
        pkg to Idea(RecommendedTask("idea-${seed.id}", text, text), iconOf(pkg), seed.fallback)
    }
    val heroes = library.filter { IdeaLibrary.isHero(it.first) }.map { it.second to it.third } + filler
    heroes.shuffled(random).forEach { (pkg, idea) -> idea.app?.let { addNode(pkg, it, idea) } }
    library.forEach { (_, pkg, idea) -> idea.app?.let { addNode(pkg, it, null) } }
    IdeaLibrary.knownPackages(context).shuffled(random).forEach { pkg ->
        if (nodes.size < NEBULA_MAX && pkg !in nodes && !isOwn(context, pkg)) iconOf(pkg)?.let { addNode(pkg, it, null) }
    }

    val seen = PromoSeen.all(context)
    return EmptyIdeas(nodes.values.take(NEBULA_MAX), promos.filter { it.id !in seen })
}

/**
 * Draws an app icon as a full square image; the nebula clips them all to the same rounded corners.
 * Adaptive icons draw the foreground and background layers directly (the outer ring is there for the system to clip shapes, so it is cut off); legacy icons have the transparent margins around them removed.
 */
private fun renderIcon(d: android.graphics.drawable.Drawable): Bitmap {
    val bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    if (d is android.graphics.drawable.AdaptiveIconDrawable && (d.background != null || d.foreground != null)) {
        // The two layers are 108dp and the visible part is the middle 72dp: each side has an extra 18/72 = 25%
        val pad = ICON_PX / 4
        listOf(d.background, d.foreground).forEach { layer ->
            layer ?: return@forEach
            layer.setBounds(-pad, -pad, ICON_PX + pad, ICON_PX + pad)
            layer.draw(canvas)
        }
        return bmp
    }
    val raw = d.toBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
    val px = IntArray(ICON_PX * ICON_PX).also { raw.getPixels(it, 0, ICON_PX, 0, 0, ICON_PX, ICON_PX) }
    var l = ICON_PX; var t = ICON_PX; var r = -1; var b = -1
    for (y in 0 until ICON_PX) for (x in 0 until ICON_PX) if ((px[y * ICON_PX + x] ushr 24) > 24) {
        if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y
    }
    if (r < l || b < t) return raw
    val side = max(r - l, b - t) + 1
    val cx = (l + r) / 2; val cy = (t + b) / 2
    val src = android.graphics.Rect(cx - side / 2, cy - side / 2, cx - side / 2 + side, cy - side / 2 + side)
    canvas.drawBitmap(raw, src, android.graphics.Rect(0, 0, ICON_PX, ICON_PX), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
    return bmp
}

/** Mika itself (and the dev and test builds) does not go into the nebula; it is already in the middle. */
private fun isOwn(context: Context, pkg: String) = pkg == context.packageName || pkg.startsWith("com.wangzan101.mika")

/** Draws a website logo as a square icon on a dark background, placed in the nebula together with app icons. */
private fun siteTile(context: Context, res: Int): ImageBitmap = icons.getOrPut("site:$res") {
    val bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    canvas.drawColor(0xFF181717.toInt())
    val mark = ContextCompat.getDrawable(context, res)!!.mutate().apply { setTint(0xFFFFFFFF.toInt()) }
    val inset = (ICON_PX * 0.2f).toInt()
    mark.setBounds(inset, inset, ICON_PX - inset, ICON_PX - inset)
    mark.draw(canvas)
    bmp.asImageBitmap()
}

/** Color for the light beams and glow: website logos use a fixed brand color, apps take it from the icon. */
private fun tintOf(key: String, icon: ImageBitmap): Color = when (key) {
    "site:github" -> Color(0xFF2F81F7)
    "site:x" -> Color(0xFF8A8A8A)
    else -> {
        val small = Bitmap.createScaledBitmap(icon.asAndroidBitmap(), 24, 24, true)
        val px = IntArray(24 * 24).also { small.getPixels(it, 0, 24, 0, 0, 24, 24) }
        Color(dominantColor(px))
    }
}

/**
 * Main color of an icon: the average of sufficiently vivid pixels; if too few are vivid (black-and-white icons), the average of all opaque pixels.
 * If the result is too dark it is brightened a little, so the light beams stay visible on a dark background.
 */
internal fun dominantColor(argb: IntArray): Int {
    fun ch(px: Int) = intArrayOf((px shr 16) and 0xFF, (px shr 8) and 0xFF, px and 0xFF)
    val opaque = argb.filter { (it ushr 24) > 200 }
    if (opaque.isEmpty()) return 0xFF8A8A8A.toInt()
    val vivid = opaque.filter { px ->
        val c = ch(px); val max = c.max(); val min = c.min()
        max > 64 && (max - min).toFloat() / max > 0.35f
    }
    val src = if (vivid.size > opaque.size * 0.08) vivid else opaque
    val avg = IntArray(3) { k -> src.sumOf { ch(it)[k] } / src.size }
    val max = avg.max()
    val lift = if (max in 1 until 115) 115f / max else 1f
    val (r, g, b) = avg.map { (it * lift).toInt().coerceAtMost(255) }
    return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
}

/** App icons already drawn, by package name; when an app changes its icon it updates only after the process restarts, which is good enough. */
private val icons = java.util.concurrent.ConcurrentHashMap<String, ImageBitmap>()

private fun fallbackFor(kind: ChatCopy.ExampleKind): ImageVector = when (kind) {
    ChatCopy.ExampleKind.Web -> MikaIcons.Globe
    ChatCopy.ExampleKind.Follow -> MikaIcons.Person
    ChatCopy.ExampleKind.GroupChat -> MikaIcons.Message
    ChatCopy.ExampleKind.Share -> MikaIcons.Share
    ChatCopy.ExampleKind.Alarm -> MikaIcons.Alarm
    ChatCopy.ExampleKind.Schedule -> MikaIcons.Calendar
}
