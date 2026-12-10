// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.browser

import com.wangzan101.mika.core.cap.web.WebUrlPolicy
import com.wangzan101.mika.core.model.takeWhole
import com.wangzan101.mika.core.workspace.AtomicFiles
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File

/**
 * How a site looks on the browser page: name ([name], null when unreadable) and its provenance ([rank], see [SiteNames]),
 * and when the site icon was saved ([iconAtMs], null when there is no icon; the UI uses it to decide whether to re-read the icon file).
 */
data class SiteLook(val name: String?, val rank: Int, val iconAtMs: Long?)

/** Everything the UI needs to draw a site: name, first character of the name, background color (used when there is no icon), icon file and its version. */
data class SiteFace(val host: String, val name: String, val initial: String, val color: Long, val icon: File?, val iconAtMs: Long)

/**
 * Site names and icons: recorded when the user opens web pages in the browser page (name from the page, icon from the site icon the WebView received), for "Favorites" and "Recently opened".
 * Recorded by host name, and also on the registrable domain (when it has nothing better yet), so pages on other subdomains of the same site are recognized too.
 * Names are stored in a JSON file in the app's private directory, icons as PNGs in the icons directory next to it; if the file is corrupted, starts again from an empty table.
 */
class SiteLooks(dir: File, private val clock: () -> Long = System::currentTimeMillis) {
    private val file = File(dir, FILE)
    private val iconDir = File(dir, ICONS)
    private val _entries = MutableStateFlow(load())

    /** Host name -> look. */
    val entries: StateFlow<Map<String, SiteLook>> = _entries.asStateFlow()

    /** Records the name the page gives: replaced only when its provenance is no worse than the existing one. */
    @Synchronized
    fun named(host: String, name: String, rank: Int) {
        val n = name.trim().takeIf { it.isNotEmpty() } ?: return
        var map = _entries.value
        keys(host).forEachIndexed { i, h ->
            val cur = map[h]
            // The host name itself: an equally reliable new name also replaces it; the registrable domain: replaced only by a more reliable one (pages on other subdomains don't take the front page's name)
            val replace = cur?.name == null || (if (i == 0) rank >= cur.rank else rank > cur.rank)
            if (replace && cur?.name != n) map = map + (h to SiteLook(n, rank, cur?.iconAtMs))
        }
        if (map != _entries.value) save(map)
    }

    /**
     * Ask here before writing an icon into [iconFile]: which host names to save it to. Saves for the host name itself when it has no icon or the icon is older than [ICON_REFRESH_MS];
     * also saves a copy for the registrable domain when it has no icon yet. An icon arrives with every page opened, so this avoids rewriting it each time.
     */
    @Synchronized
    fun iconTargets(host: String): List<String> = keys(host).filterIndexed { i, h ->
        val at = _entries.value[h]?.iconAtMs
        at == null || (i == 0 && clock() - at >= ICON_REFRESH_MS)
    }

    /** Icon file of this host name (may not exist yet). */
    fun iconFile(host: String): File = File(iconDir, "${host.lowercase()}.png")

    /** The icon has been written into [iconFile]. */
    @Synchronized
    fun iconSaved(host: String) {
        val h = host.lowercase()
        val cur = _entries.value[h]
        save(_entries.value + (h to SiteLook(cur?.name, cur?.rank ?: 0, clock())))
    }

    /** What it takes to draw this site: look up the host name itself first, then the registrable domain; when neither is there, the name and background color are inferred from the host name. */
    fun face(host: String): SiteFace = faceOf(host, _entries.value, ::iconFile)

    @Synchronized
    fun clear() {
        iconDir.listFiles()?.forEach { it.delete() }
        save(emptyMap())
    }

    private fun load(): Map<String, SiteLook> {
        if (!file.isFile) return emptyMap()
        return try {
            (Json.parseToJsonElement(file.readText()) as? JsonObject)?.mapNotNull { (h, e) ->
                val o = e as? JsonObject ?: return@mapNotNull null
                val rank = (o["rank"] as? JsonPrimitive)?.intOrNull ?: 0
                // A name given earlier from the title of some other page may be wrong (see SiteNames): drop it and wait for the home page or the declared site name to name it again
                val name = (o["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { rank >= SiteNames.RANK_HOME_TITLE }
                h to SiteLook(name, if (name == null) 0 else rank, (o["iconAt"] as? JsonPrimitive)?.longOrNull)
            }?.toMap().orEmpty()
        } catch (e: SerializationException) {
            emptyMap()
        }
    }

    private fun save(map: Map<String, SiteLook>) {
        _entries.value = map
        file.parentFile?.mkdirs()
        val json = JsonObject(map.mapValues { (_, l) ->
            buildJsonObject {
                l.name?.let { put("name", it) }
                put("rank", l.rank)
                l.iconAtMs?.let { put("iconAt", it) }
            }
        }).toString()
        // Write a temp file first, then rename, so being killed halfway leaves no half-written file
        AtomicFiles.write(file, json, durable = false, move = AtomicFiles.Move.Rename, fallback = AtomicFiles.Fallback.WriteDirect)
    }

    companion object {
        private const val FILE = "browser_sites.json"
        private const val ICONS = "browser_icons"
        /** The icon for the same host name is re-saved only after this long (to keep up when a site changes its icon). */
        const val ICON_REFRESH_MS = 24L * 60 * 60 * 1000

        /** The host name itself, plus its registrable domain (when different). */
        fun keys(host: String): List<String> {
            val h = host.trim().lowercase().removePrefix("www.")
            if (h.isEmpty()) return emptyList()
            val site = WebUrlPolicy.registrable(h)
            return if (site == null || site == h) listOf(h) else listOf(h, site)
        }

        fun faceOf(host: String, looks: Map<String, SiteLook>, iconFile: (String) -> File?): SiteFace {
            val found = keys(host).mapNotNull { looks[it] }
            val name = found.firstNotNullOfOrNull { it.name } ?: SiteNames.fallback(host)
            val iconKey = keys(host).firstOrNull { looks[it]?.iconAtMs != null }
            return SiteFace(
                host, name, SiteNames.initial(name), SiteTiles.color(host),
                iconKey?.let(iconFile), iconKey?.let { looks[it]?.iconAtMs } ?: 0L,
            )
        }
    }
}

/**
 * Where a site name comes from; the more reliable, the larger [rank]: the site name declared by the page (og:site_name, application-name) is the most reliable;
 * the home page title comes next (it mostly starts with the site name). Titles of other pages are not used for naming: which part of them is the site name is uncertain, and the titles of sign-in and error pages
 * often end with a page name such as "统一登录" (unified sign-in), which would rename the site wrongly. When there is nothing, a name is inferred from the host name.
 */
object SiteNames {
    const val RANK_DECLARED = 3
    /** Names whose source ranks below this (recorded earlier from the titles of other pages) are no longer used and are dropped when read in (see [SiteLooks]). */
    const val RANK_HOME_TITLE = 2
    /** A name that is too long is cut to this many characters (one grid cell cannot hold more). */
    const val MAX_LEN = 12

    /** Separators commonly used in a title between the site name and the page name: a dash or colon with spaces on both sides, or a vertical bar, underscore or middle dot. */
    private val SEPARATORS = Regex("""\s+[-–—:：]\s+|\s*[|｜_·•]\s*""")

    /** Picks a name and its origin from what was read on the page: the declared site name, or the first part of the home page title; null when none can be picked. */
    fun pick(declared: String?, title: String?, homePage: Boolean): Pair<String, Int>? {
        clean(declared)?.let { return it to RANK_DECLARED }
        if (!homePage) return null
        val first = title?.split(SEPARATORS)?.firstNotNullOfOrNull(::clean) ?: return null
        return first to RANK_HOME_TITLE
    }

    /** Read-only script that reads the site name and title in the main frame of the page; the result is JSON of {site, title} (wrapped in one more string layer by evaluateJavascript). */
    val SCRIPT = """(function(){try{function m(s){var e=document.querySelector(s);return e&&e.content?String(e.content):'';}
return JSON.stringify({site:m('meta[property="og:site_name"]')||m('meta[name="application-name"]')||m('meta[name="apple-mobile-web-app-title"]'),title:String(document.title||'')});}catch(x){return null;}})()"""

    /** Parses the result of [SCRIPT]: (declared site name, title); null when it cannot be read. */
    fun parse(raw: String?): Pair<String?, String?>? {
        val inner = runCatching { (Json.parseToJsonElement(raw ?: return null) as? JsonPrimitive)?.takeIf { it.isString }?.content }.getOrNull() ?: return null
        val o = runCatching { Json.parseToJsonElement(inner) as? JsonObject }.getOrNull() ?: return null
        fun str(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
        return str("site") to str("title")
    }

    /** A path that is empty or / counts as the home page. */
    fun isHomePage(url: String): Boolean {
        val path = runCatching { java.net.URI(url.trim()).rawPath }.getOrNull().orEmpty()
        return path.isEmpty() || path == "/"
    }

    /** When no name was read: the registrable domain without its suffix (shop.example.com → example); IP addresses and the like are kept as is. */
    fun fallback(host: String): String {
        val h = host.trim().lowercase().removePrefix("www.")
        if ('.' !in h || h.startsWith("[") || h.all { it.isDigit() || it == '.' }) return h
        WebUrlPolicy.registrable(h)?.let { return it.substringBefore('.') }
        return h.substringBeforeLast('.')
    }

    /** The first character of the name (Latin letters in upper case). */
    fun initial(name: String): String {
        val cp = name.trim().codePointAt0() ?: return "?"
        return String(Character.toChars(cp)).uppercase()
    }

    private fun String.codePointAt0(): Int? = if (isEmpty()) null else codePointAt(0)

    private fun clean(s: String?): String? {
        val t = s?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return if (t.length > MAX_LEN) t.takeWhole(MAX_LEN).trimEnd() else t
    }
}

/** Background color of a site tile without an icon: picked deterministically from the host name (ignoring www), the same every time for the same site. */
object SiteTiles {
    /** A few colors (ARGB) that hold white text well in both light and dark themes. */
    val PALETTE = listOf(
        0xFFE5533D, 0xFFF08A24, 0xFFC9A100, 0xFF2E9E5B, 0xFF16A0A0,
        0xFF2F7DE1, 0xFF5B5BD6, 0xFF9A4FD0, 0xFFD6457F, 0xFF6B7280,
    )

    fun color(host: String): Long {
        val key = host.trim().lowercase().removePrefix("www.")
        // FNV-1a: similar host names still come out different, and the result is the same on every run
        var h = 0x811C9DC5.toInt()
        for (ch in key) h = (h xor ch.code) * 0x01000193
        return PALETTE[Math.floorMod(h, PALETTE.size)]
    }
}
