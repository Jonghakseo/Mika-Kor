// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.search

import com.wangzan101.mika.core.net.NetProxy
import com.wangzan101.mika.core.net.awaitBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import java.io.IOException

/**
 * Fetch a page directly over HTTP without any service; HTML is read into text through [HtmlReader]; plain text, JSON and XML are given as is.
 * No scripts are run: non-2xx, content that isn't a web page, and pages that need scripts to show content (or were blocked) all count as not fetched, and web_fetch has the model switch to the browser.
 * A short body alone doesn't count: static pages that are short anyway are given as usual, see [needsScripts].
 */
class DirectFetch(private val client: OkHttpClient = NetProxy.shared.client()) : WebFetch {
    override suspend fun fetch(url: String): WebFetchResult {
        val target = WebFetch.parseUrl(url)
            ?: return WebFetchResult.Failure("invalid_url", "Enter an HTTP or HTTPS address.")
        val request = Request.Builder().url(target)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.5")
            .get().build()
        return try {
            client.newCall(request).awaitBody(TIMEOUT_SEC) { read(target.toString(), it) }
        } catch (e: IOException) {
            WebFetchResult.Failure("unreachable", "The page could not be reached (${e.javaClass.simpleName}).")
        }
    }

    private fun read(requested: String, response: Response): WebFetchResult {
        val final = response.request.url.toString()
        if (!response.isSuccessful) {
            return WebFetchResult.Failure("http_error", "The page returned HTTP ${response.code}.")
        }
        val body = response.body ?: return WebFetchResult.Failure("no_text", "The page returned no content.")
        val type = body.contentType()
        val mime = type?.let { "${it.type}/${it.subtype}".lowercase() }
        val source = body.source()
        // Anything over the limit is only read up to here: the body of a long page is mostly at the front, and reporting a failure for the whole page would get nothing at all; [WebPage.cut] tells the model it wasn't read to the end
        val cut = source.request(MAX_BYTES + 1)
        val bytes = source.buffer.readByteArray(minOf(source.buffer.size, MAX_BYTES))
        return when {
            mime == null || mime == "text/html" || mime == "application/xhtml+xml" -> {
                val doc = Jsoup.parse(bytes.inputStream(), type?.charset()?.name(), final)
                // Script signs must be checked before reading the body: script and noscript are removed while reading
                val signs = ScriptSigns(doc.select("noscript").isNotEmpty(), doc.select("script").sumOf { it.data().length })
                val page = HtmlReader.read(doc)
                if (needsScripts(page.text, signs)) {
                    WebFetchResult.Failure(
                        "no_text",
                        "Only ${page.text.length} characters of text came back without running the page's scripts; " +
                            "the page probably needs JavaScript, a sign-in, or blocks plain fetches.",
                    )
                } else {
                    WebFetchResult.Success(WebPage(requested, final, page.title, page.text, page.links, cut))
                }
            }
            mime.startsWith("text/") || mime.endsWith("/json") || mime.endsWith("+json") || mime.endsWith("/xml") || mime.endsWith("+xml") -> {
                val text = String(bytes, type.charset() ?: Charsets.UTF_8).trim()
                if (text.isEmpty()) WebFetchResult.Failure("no_text", "The page returned no text.")
                else WebFetchResult.Success(WebPage(requested, final, "", text, cut = cut))
            }
            else -> WebFetchResult.Failure("unsupported_content", "The address returned $mime, not a readable page.")
        }
    }

    internal data class ScriptSigns(val noscript: Boolean, val inlineScriptChars: Int)

    companion object {
        /**
         * Whether the body read without running scripts means no content was fetched: not a single character; or few characters while the page shows signs of relying on scripts for content
         * (a `<noscript>` notice, or inline scripts longer than the body, as in a single-page-app shell or a CAPTCHA page). Few characters without these signs means a page that is short anyway.
         */
        internal fun needsScripts(text: String, signs: ScriptSigns): Boolean =
            text.isEmpty() || (text.length < MIN_HTML_CHARS && (signs.noscript || signs.inlineScriptChars > text.length))

        /** Only this many bytes are read: enough for the HTML of a long article, without pulling down a huge file whole. */
        private const val MAX_BYTES = 3L * 1024 * 1024
        /** When HTML reads out to fewer characters than this, also check for signs of relying on scripts (see [needsScripts]). */
        const val MIN_HTML_CHARS = 200
        private const val TIMEOUT_SEC = 30
        /** Many sites reject clients they don't recognize: report as Chrome on Android. */
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }
}
