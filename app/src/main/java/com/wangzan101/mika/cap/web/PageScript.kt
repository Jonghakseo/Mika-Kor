// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.web

import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.wangzan101.mika.core.cap.web.PageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.util.UUID
import kotlin.coroutines.resume

/** Check by ref before a click: reachable ([x], [y] in top-level viewport CSS pixels), covered by another element, outside the viewport, element gone. */
sealed interface HitResult {
    data class Hit(val x: Int, val y: Int) : HitResult
    data class Obscured(val byName: String) : HitResult
    data object Offscreen : HitResult
    data object Gone : HitResult
}

/** For obstacle judgment: whether the page has a password field, and the full addresses of cross-origin frames. */
data class PageFacts(val passwordField: Boolean, val frameUrls: List<String>)

/** Current value of an input field; for a password field only the length. */
sealed interface FieldValue {
    data class Text(val value: String) : FieldValue
    data class Password(val length: Int) : FieldValue
    data object NotAField : FieldValue
}

/**
 * App side of the page script assets/web/page.js: inject, call, poll async results. Scripts written by the model do not go through here
 * (the read script and the page script each run in their own isolated world); here we only call our own fixed code.
 * When the system supports it, inject at the start of every document (before the page's own scripts, so the original entry points can't be changed by the page first); otherwise inject after loading finishes.
 * The page only has one bridge function with a random name, and the interface can only be obtained with a secret that only this side knows; the page gets no entry point into the App,
 * and all results are fetched by this side through evaluateJavascript. When the main document has changed and the script is missing, the next call re-injects it automatically.
 */
/**
 * When [useDocumentStart] is false, inject only after loading finishes (that is the case when the system doesn't support document-start injection; tests use it too).
 * When [downloadsOnly] is true, the page gets only the parts needed for downloads (read blob:, get the download name), without the DOM listeners used for reading the screen: the user's own browser uses it.
 */
class PageScript(private val tab: WebTab, private val useDocumentStart: Boolean = true, private val downloadsOnly: Boolean = false) {
    /** Name of the bridge function on the page; with injection after loading, each document gets a new one (together with the secret); with document-start injection, the pair registered at registration is always used. */
    @Volatile internal var bridgeName = newBridgeName()
        private set
    @Volatile private var secret = UUID.randomUUID().toString()
    private val source: String by lazy {
        tab.view.context.assets.open(ASSET).bufferedReader().use { it.readText() }
    }
    private val bootstrap: String get() =
        "(\n$source\n)(${quote(bridgeName)},${quote(secret)}${if (downloadsOnly) ",{downloadsOnly:true}" else ""})"
    private var documentStartRegistered = false

    /** Whether document-start injection is used; when false, page scripts may change global objects before this script. */
    var documentStart: Boolean = false
        private set

    /** Registers document-start injection (only once), and injects into the current document if it isn't there yet. */
    suspend fun install() {
        withContext(Dispatchers.Main) { registerDocumentStart() }
        if (!present()) inject()
    }

    /**
     * Only registers document-start injection (only once; main thread), leaving the current document alone: called when the tab has just been created and hasn't loaded yet, so it is there from the first page on.
     * Does nothing when the system doesn't support it; the script is then injected on the first call.
     */
    fun registerDocumentStart() {
        if (documentStartRegistered) return
        documentStartRegistered = true
        if (useDocumentStart && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(tab.view, bootstrap, setOf("*"))
            documentStart = true
        }
    }

    private suspend fun present(): Boolean =
        raw("(function(){var g=window[${quote(bridgeName)}];return typeof g==='function'&&!!g(${quote(secret)});})()") == "true"

    // Injection after loading: each new document uses a new name and secret, so a name leaked in the previous document is useless in the new one
    private suspend fun inject() {
        if (!documentStart) {
            bridgeName = newBridgeName()
            secret = UUID.randomUUID().toString()
        }
        raw(bootstrap)
    }

    /**
     * JSON of visible elements within the viewport (input format of PageTree); an empty tree when the page can't be read.
     * The ref table is stored under [key] (snapshot number), and the page keeps the most recent few; when [key] is null, it only reads without registering.
     */
    suspend fun tree(key: String? = DEFAULT_KEY): String =
        call("tree(${key?.let(::quote) ?: "null"})")?.takeIf { it is JsonObject }?.toString() ?: EMPTY_TREE

    /**
     * Expression evaluated in the page's main world via DevTools: returns the array of elements in ref table [key] (null for the latest screen read), or null when the script is missing.
     * Only for DevTools (it returns element objects), not through [call].
     */
    internal fun refNodesExpression(key: String?): String =
        "(function(){var g=window[${quote(bridgeName)}];var m=typeof g==='function'&&g(${quote(secret)});" +
            "return m?m.refNodes(${key?.let(::quote) ?: "null"}):null;})()"

    suspend fun facts(): PageFacts {
        val r = call("facts()") as? JsonObject ?: return PageFacts(false, emptyList())
        val frames = (r["frames"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
        return PageFacts(r["password"]?.jsonPrimitive?.booleanOrNull == true, frames)
    }

    suspend fun mutationCount(): Long = (call("mutationCount()") as? JsonPrimitive)?.long ?: 0L

    /** First scrolls the element to the middle of the viewport, then gives the center of its visible part (top-level viewport CSS pixels); null when the element is gone. */
    suspend fun centerOf(ref: String, key: String = DEFAULT_KEY): Pair<Int, Int>? = pair(call("centerOf(${quote(ref)},${quote(key)})"))

    suspend fun hitTest(ref: String, key: String = DEFAULT_KEY): HitResult {
        val r = call("hitTest(${quote(ref)},${quote(key)})") as? JsonObject ?: return HitResult.Gone
        return when (r["k"]?.jsonPrimitive?.content) {
            "hit" -> HitResult.Hit(r["x"]!!.jsonPrimitive.int, r["y"]!!.jsonPrimitive.int)
            "obscured" -> HitResult.Obscured(r["by"]?.jsonPrimitive?.content.orEmpty())
            "offscreen" -> HitResult.Offscreen
            else -> HitResult.Gone
        }
    }

    /** When [ref] is null, reads the input field that currently has focus. */
    /** Content of a blob: URL in the page; gives the reason when it can't be read or exceeds [maxBytes]. */
    sealed interface Blob {
        class Ok(val mime: String?, val bytes: ByteArray) : Blob
        class Failed(val error: String) : Blob
    }

    /**
     * Has the page script read the blob: content as base64, fetches it back in chunks and decodes it. The length the page reports and each chunk are checked against the limits of [BlobChunks];
     * for a blob: URL the web page has already revoked, the page script reads the content it recorded at injection (see page.js "blob: downloads").
     * Parsing, joining and decoding of each roughly 2MB reply happen on a background thread. A timeout waiting for the result, an error or a cancellation all make the page drop this content (the page also clears it itself when it expires).
     */
    suspend fun readBlob(url: String, maxBytes: Long): Blob = withContext(Dispatchers.Default) { readBlobChunks(url, maxBytes) }

    private suspend fun readBlobChunks(url: String, maxBytes: Long): Blob {
        val token = nextToken()
        try {
            if (call("startBlob(${quote(token)},${quote(url)},$maxBytes)") == null) return Blob.Failed(BlobChunks.UNREADABLE)
            val meta = poll(token, BLOB_TIMEOUT_MS) as? JsonObject ?: return Blob.Failed(BlobChunks.UNREADABLE)
            if ((meta["ok"] as? JsonPrimitive)?.booleanOrNull != true) return Blob.Failed((meta["error"] as? JsonPrimitive)?.content ?: BlobChunks.UNREADABLE)
            val length = (meta["length"] as? JsonPrimitive)?.intOrNull ?: return Blob.Failed(BlobChunks.UNREADABLE)
            val chunks = BlobChunks(length, maxBytes)
            chunks.refusal()?.let { return Blob.Failed(it) }
            while (!chunks.complete) {
                val part = (call("blobChunk(${quote(token)},${chunks.received})") as? JsonPrimitive)?.content ?: return Blob.Failed(BlobChunks.UNREADABLE)
                if (part.isEmpty()) break
                chunks.add(part)?.let { return Blob.Failed(it) }
            }
            return when (val o = chunks.finish()) {
                is BlobChunks.Outcome.Ok -> Blob.Ok((meta["mime"] as? JsonPrimitive)?.content?.ifBlank { null }, o.bytes)
                is BlobChunks.Outcome.Failed -> Blob.Failed(o.error)
            }
        } finally {
            if (!tab.destroyed) withContext(NonCancellable) { call("blobDone(${quote(token)})") }
        }
    }

    /**
     * The download name the page gives on a link pointing to [url] (`<a download="…">`): recorded by the page script on click, or taken from a link in the document pointing to it.
     * null when there is none. The name comes from the web page and is cleaned by the download side according to file name rules. Very long data: URLs are not compared.
     */
    suspend fun downloadName(url: String): String? {
        if (url.length > MAX_NAMED_URL_CHARS) return null
        return (call("downloadName(${quote(url)})") as? JsonPrimitive)?.takeIf { it.isString }?.content
    }

    /** HTTP status of the main document's response; null when not available. */
    suspend fun navStatus(): Int? = (call("navStatus()") as? JsonPrimitive)?.intOrNull

    /** Whether the current focus is this element (or inside this editable area of it). */
    suspend fun isActive(ref: String, key: String = DEFAULT_KEY): Boolean =
        (call("isActive(${quote(ref)},${quote(key)})") as? JsonPrimitive)?.booleanOrNull == true

    suspend fun fieldValue(ref: String?, key: String = DEFAULT_KEY): FieldValue {
        val r = call("fieldValue(${ref?.let(::quote) ?: "null"},${quote(key)})") as? JsonObject ?: return FieldValue.NotAField
        return when (r["k"]?.jsonPrimitive?.content) {
            "password" -> FieldValue.Password(r["len"]!!.jsonPrimitive.int)
            "text" -> FieldValue.Text(r["v"]?.jsonPrimitive?.content.orEmpty())
            else -> FieldValue.NotAField
        }
    }

    /**
     * Readable text of the whole page (PageText JSON). When [scroll] is true, before reading the first page it scrolls down at most 5 screens to trigger lazy loading, and resets afterwards;
     * verifying a result uses false, which leaves the page's scroll position alone. When [whole] is true it reads the whole body, not only the main content area.
     */
    suspend fun readPage(maxChars: Int, offset: Int, scroll: Boolean = true, whole: Boolean = false): String {
        val token = nextToken()
        val max = maxChars.coerceIn(1, MAX_READ_CHARS)
        if (call("startRead(${quote(token)},$max,${offset.coerceAtLeast(0)},$scroll,$whole)") == null) return error("read_failed", "page script unavailable")
        val r = poll(token, READ_TIMEOUT_MS)
        if (r == null) {
            call("discard(${quote(token)})")
            return error("read_failed", "page did not finish reading")
        }
        return r.toString()
    }

    /** Matches against all visible text of the page inside the page; returns null when it can't be read. */
    suspend fun containsText(value: String): Boolean? =
        (call("containsText(${quote(value)})") as? JsonPrimitive)?.booleanOrNull

    /** Whole-page read for web_read_page (sections, foldable list blocks, quality signs; format in PageDigest), without scrolling; null when it can't be read. */
    suspend fun digest(): JsonObject? {
        val token = nextToken()
        if (call("startDigest(${quote(token)},${PageDigest.scriptOptions})") == null) return null
        val r = poll(token, READ_TIMEOUT_MS)
        if (r == null) call("discard(${quote(token)})")
        return (r as? JsonObject)?.takeIf { it["error"] == null }
    }

    /** (length, digest) of the main text, used to judge whether the main text is stable; null when it can't be read. */
    suspend fun contentSample(): Pair<Int, Int>? = runCatching { pair(call("contentSample()")) }.getOrNull()

    /**
     * Scrolls down a few screens to trigger lazy loading and returns only when done; [endLazy] must be called afterwards to reset the scroll position. Returns a token; null when the page script is missing.
     */
    suspend fun startLazy(): String? {
        val token = nextToken()
        if (call("startLazy(${quote(token)})") == null) return null
        poll(token, LAZY_TIMEOUT_MS)
        return token
    }

    suspend fun endLazy(token: String) {
        call("endLazy(${quote(token)})")
    }

    /** Scroll position (CSS pixels); when [ref] is null, it is the page itself. null when the element is gone. */
    suspend fun scrollState(ref: String?, key: String = DEFAULT_KEY): Pair<Int, Int>? =
        pair(call("scrollState(${ref?.let(::quote) ?: "null"},${quote(key)})"))

    private suspend fun poll(token: String, timeoutMs: Long): JsonElement? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            val r = call("take(${quote(token)})")
            if (r != null && r !is JsonNull) return r
            if (tab.crashed) return null
            delay(POLL_MS)
        }
        return null
    }

    /** Calls a method of the page script; when the script is missing (the main document changed), injects it and retries once. null when no result is obtained. */
    private suspend fun call(expr: String): JsonElement? {
        repeat(2) { attempt ->
            val js = "(function(){var g=window[${quote(bridgeName)}];var m=typeof g==='function'&&g(${quote(secret)});" +
                "if(!m)return {missing:1};return {v:m.$expr};})()"
            val r = raw(js) ?: return null
            if (r == "null") return null
            val o = runCatching { Json.parseToJsonElement(r) }.getOrNull() as? JsonObject ?: return null
            if (o["missing"] == null) return o["v"] ?: JsonNull
            if (attempt == 0) inject()
        }
        return null
    }

    /** Raw callback string of evaluateJavascript; null on timeout or when the tab is no longer valid. */
    private suspend fun raw(js: String, timeoutMs: Long = CALL_TIMEOUT_MS): String? {
        if (tab.crashed) return null
        return withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { c -> tab.view.evaluateJavascript(js) { c.resume(it) } }
            }
        }
    }

    private fun pair(e: JsonElement?): Pair<Int, Int>? {
        val a = e as? JsonArray ?: return null
        if (a.size != 2) return null
        return a[0].jsonPrimitive.int to a[1].jsonPrimitive.int
    }

    private fun nextToken() = UUID.randomUUID().toString()

    private fun error(code: String, message: String) = buildJsonObject {
        put("ok", false)
        put("error", code)
        put("message", message)
    }.toString()

    private fun quote(s: String) = JsonPrimitive(s).toString()

    companion object {
        private fun newBridgeName() = "_" + UUID.randomUUID().toString().replace("-", "").take(16)
        private const val ASSET = "web/page.js"
        private const val MAX_NAMED_URL_CHARS = 100_000
        /** The ref table the page script uses when no snapshot number is given. */
        const val DEFAULT_KEY = "default"
        private const val MAX_READ_CHARS = 30_000
        private const val READ_TIMEOUT_MS = 15_000L
        /** Scroll a few screens, waiting a moment on each; normally done within two seconds. When the page hangs, reading the page is not held up by it. */
        private const val LAZY_TIMEOUT_MS = 5_000L
        private const val BLOB_TIMEOUT_MS = 30_000L
        private const val CALL_TIMEOUT_MS = 5_000L
        private const val POLL_MS = 100L
        private const val EMPTY_TREE = """{"els":[],"vw":0,"vh":0,"dpr":1,"trunc":false,"mut":0}"""
    }
}
