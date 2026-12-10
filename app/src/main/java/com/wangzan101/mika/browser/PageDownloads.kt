// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.browser

import com.wangzan101.mika.cap.web.WebDownloads

/**
 * Which path a download triggered by the page itself takes, and what to name blob:/data: content the system download service can't fetch.
 * http(s) goes to the system download (or the app downloads it with cookies); blob: is read out by a page script; data: is decoded directly; other addresses (such as intent:) are not downloaded.
 */
internal object PageDownloads {
    /** blob:/data: content passes through memory in full, so anything larger than this (bytes) is not downloaded; matches the same kind of limit for agent downloads. */
    const val MAX_BYTES = 20L shl 20

    enum class Kind { WEB, BLOB, DATA }

    /** Result of saving page-generated content (blob:, data:) into the Downloads directory: [name] is the name actually saved, null when not saved. */
    data class LocalSave(val name: String?, val tooLarge: Boolean = false)

    /** Which path the download of [url] takes; null for addresses that are not downloaded. Schemes are recognized in any case (see [normalized]). */
    fun kind(url: String): Kind? = when {
        url.startsWith("http://", true) || url.startsWith("https://", true) -> Kind.WEB
        url.startsWith("blob:", true) -> Kind.BLOB
        url.startsWith("data:", true) -> Kind.DATA
        else -> null
    }

    /**
     * Lowercases recognized scheme names (HTTP:// -> http://) and leaves the rest as is: routing, cookie lookup and handing to the system download all use the same address,
     * so no place accepts an uppercase scheme while another does not. Unrecognized schemes (including forms without `://`) are returned unchanged, without touching the host name and the like.
     */
    fun normalized(url: String): String {
        val colon = url.indexOf(':')
        if (colon <= 0) return url
        val lower = url.substring(0, colon).lowercase()
        if (lower != "http" && lower != "https" && lower != "blob" && lower != "data") return url
        return lower + url.substring(colon)
    }

    /**
     * Name used when saving: the name in the response header first, then the name the page gave (`<a download>`), and download when neither exists;
     * an extension is added by type when there is none. The name comes from the web page, and the cleaning rules are the same as for agent downloads (see [WebDownloads.fileName]).
     */
    fun name(contentDisposition: String?, pageName: String?, mime: String?): String =
        DownloadNames.sanitize(WebDownloads.fileName(contentDisposition, "", mime, suggested = pageName))

    /** Type handed to the system download library: parameters removed, keeping only the `type/subtype` shape; null when what the page gave doesn't look like a type. */
    fun mimeOf(raw: String?): String? =
        raw?.substringBefore(';')?.trim()?.lowercase()?.takeIf { MIME.matches(it) }

    private val MIME = Regex("""^[a-z0-9!#${'$'}&^_.+-]+/[a-z0-9!#${'$'}&^_.+-]+$""")
}
