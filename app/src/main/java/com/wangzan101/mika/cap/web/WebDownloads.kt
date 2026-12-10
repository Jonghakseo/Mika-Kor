// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.web

import com.wangzan101.mika.core.workspace.SandboxTree
import android.util.Log
import com.wangzan101.mika.core.workspace.GatedFile
import com.wangzan101.mika.core.workspace.SandboxError
import com.wangzan101.mika.core.workspace.WorkspaceFileGate
import com.wangzan101.mika.core.cap.web.DownloadAddressPolicy
import com.wangzan101.mika.core.cap.web.DownloadInfo
import com.wangzan101.mika.core.cap.web.WebUrlPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Web downloads: files land in downloads/ of this conversation's workspace (seen in the sandbox as /workspace/downloads/<name>).
 * The workspace is just a folder in the App's private directory, so downloads don't depend on the sandbox. Downloaded files are only saved, never opened or installed (APKs included).
 *
 * - The name comes from Content-Disposition (filename* first), otherwise the name the page gives on the link (`<a download>`, asked from the page script), otherwise the last segment of the URL
 *   (not for blob:/data: URLs); paths, control characters, bidi control characters and leading dots are removed,
 *   it is cut to at most 80 characters by bytes (keeping the extension), an empty name becomes download, a duplicate gets " (2)". The name comes from the web page and is marked as web data when given to the model.
 * - Writing to disk goes through [gate]: a new file is created in downloads/ (never overwriting an existing name), verified by handle, then written on the same handle; a failure deletes only that file itself.
 *   When downloads/ has been replaced with a link (a command in the sandbox can do that), it is refused and marked unsafe_path.
 * - Requests carry the Cookies for that URL (fetched per hop for the address after each redirect), the UA and the referring page; only http/https.
 *   Every hop goes through [addressRefusal] (the same rule as web_navigate, additionally disallowing this phone and the local network); a redirect to a disallowed address is marked blocked_redirect;
 *   domains resolving to an internal network are refused as well ([dns]).
 * - Single-file limit [maxBytes]; beyond it the download is aborted, the partial file deleted and marked too_large; content of blob:/data: is limited to [maxBlobBytes].
 * - At most [maxFiles] files per task, [maxTotalBytes] in total (download_limit); one download (including all redirects) takes at most [timeoutMs] (timed_out).
 */
class WebDownloads(
    private val workspaceDir: File,
    private val gate: WorkspaceFileGate,
    /** Lock of the tree the workspace lives in: downloads write to disk under its permit. */
    private val tree: SandboxTree,
    http: OkHttpClient,
    private val cookies: (String) -> String?,
    private val scope: CoroutineScope,
    private val maxBytes: Long = 200L shl 20,
    private val maxBlobBytes: Long = 20L shl 20,
    private val maxFiles: Int = 50,
    private val maxTotalBytes: Long = 1L shl 30,
    private val timeoutMs: Long = 10 * 60_000L,
    /** Reason it can't be fetched (null = it can); tests let through the local test server. */
    private val addressRefusal: (String) -> String? = DownloadAddressPolicy::refusal,
    dns: Dns = DownloadAddressPolicy.guardedDns(),
) {
    private class Entry(val file: String, val mime: String?) {
        @Volatile var bytes = 0L
        @Volatile var status = RUNNING
        @Volatile var error: String? = null
        /** Handle used for writing (already verified at the gate); closed at the end (done or failed). */
        var gated: GatedFile? = null
        /** Holds task allowance (one file + [charged] bytes written). */
        var counted = false
        var charged = 0L
    }

    private val entries = mutableListOf<Entry>()
    /** Allowance: files held and bytes written, both changed inside synchronized(entries). */
    private var files = 0
    private var totalBytes = 0L

    private val client = http.newBuilder()
        // Follow redirects ourselves one hop at a time, checking the address on every hop
        .followRedirects(false)
        .followSslRedirects(false)
        .dns(dns)
        // Every request after a redirect carries the Cookies for its own address
        .addNetworkInterceptor { chain ->
            val req = chain.request()
            val c = cookies(req.url.toString())
            chain.proceed(if (c.isNullOrEmpty()) req else req.newBuilder().header("Cookie", c).build())
        }
        .build()

    /** Downloads still asking the page for a name and not yet registered. */
    private val naming = AtomicInteger()

    /**
     * The name the page gives a download (`<a download>`) exists only in the page, and the download listener can't get it: first ask the page with [pageName], then (whether or not it answered) hand off to [then] to register.
     * While the name is being asked, the download counts as started; [awaitNamed] waits for them to be registered. [then] runs under the permit for writing `files/sandbox/` (see SandboxTree).
     */
    fun withPageName(pageName: suspend () -> String?, then: (String?) -> Unit) {
        naming.incrementAndGet()
        scope.launch {
            try {
                val name = try { pageName() } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
                tree.shared { then(name) }
            } finally {
                naming.decrementAndGet()
            }
        }
    }

    /** Waits for downloads that are asking for a name to be registered, at most [capMs]. */
    suspend fun awaitNamed(capMs: Long) {
        withTimeoutOrNull(capMs) { while (naming.get() > 0) delay(NAMING_POLL_MS) }
    }

    /**
     * Starts downloading [url]; returns the sandbox path immediately, with the state first running. [suggested] is the name the page gave.
     * [viaPage]: when we can't connect ourselves because of a TLS / handshake kind of error (before any byte was written), the page fetches it with the browser's own network stack instead (up to the given byte count);
     * returns (content, type) when fetched, null otherwise. Without it, no switch. The caller only passes it when the URL is same-origin with the page (the page side also only fetches same-origin, without following redirects);
     * the address rules are checked again before switching.
     */
    fun start(
        url: String, ua: String, contentDisposition: String?, mime: String?, referer: String?, suggested: String? = null,
        viaPage: (suspend (Long) -> Pair<ByteArray, String?>?)? = null,
    ): String {
        val name = fileName(contentDisposition, url, mime, suggested)
        if (WebUrlPolicy.checkNavigable(url) != null || !(url.startsWith("http://", true) || url.startsWith("https://", true))) {
            return failed(name, mime, "not_a_web_address")
        }
        addressRefusal(url)?.let { return failed(name, mime, "$BLOCKED_ADDRESS ($it)") }
        val entry = reserve(name, mime)
        if (entry.status == FAILED) return entry.file
        scope.launch {
            val unreached = try {
                tree.shared { fetch(url, ua, referer, entry) }
            } catch (e: CancellationException) {
                fail(entry, "cancelled")
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "download failed", e)
                networkError(e)
            }
            if (unreached != null) fallBack(entry, url, unreached, viaPage)
        }
        return entry.file
    }

    /**
     * We couldn't connect ourselves ([reason] carries the real error type): if it is a TLS / handshake kind, [viaPage] was given, and the address still passes the rules, the page fetches it instead,
     * and it is saved if fetched; otherwise the failure is recorded with the reason.
     */
    private suspend fun fallBack(entry: Entry, url: String, reason: String, viaPage: (suspend (Long) -> Pair<ByteArray, String?>?)?) {
        val usable = viaPage?.takeIf { reason.startsWith(TLS_ERROR) && addressRefusal(url) == null }
        val got = usable?.let { read ->
            try { read(maxBlobBytes) } catch (e: CancellationException) { fail(entry, "cancelled"); throw e } catch (e: Exception) { null }
        }
        if (got == null) return fail(entry, reason)
        if (got.first.size > maxBlobBytes) return fail(entry, TOO_LARGE)
        tree.shared { write(entry, got.first) }
    }

    /** Saves directly the blob: content read by the page script, or the decoded data: content. */
    fun save(sourceUrl: String, contentDisposition: String?, mime: String?, bytes: ByteArray, suggested: String? = null): String {
        val name = localName(sourceUrl, contentDisposition, mime, suggested)
        if (bytes.size > maxBlobBytes) return failed(name, mime, TOO_LARGE)
        val entry = reserve(name, mime)
        if (entry.status == FAILED) return entry.file
        write(entry, bytes)
        return entry.file
    }

    /**
     * blob: download: register first (running), then [read] has the page read the content (at most [maxBlobBytes]); gives a reason when it can't be read.
     * [read] returns (content, type reported by the page) or a failure reason.
     */
    fun startFrom(
        sourceUrl: String, contentDisposition: String?, mime: String?, suggested: String? = null,
        read: suspend (Long) -> Pair<ByteArray, String?>?,
    ): String {
        val name = localName(sourceUrl, contentDisposition, mime, suggested)
        val entry = reserve(name, mime)
        if (entry.status == FAILED) return entry.file
        scope.launch {
            try {
                val got = read(maxBlobBytes) ?: return@launch fail(entry, "unreadable")
                if (got.first.size > maxBlobBytes) return@launch fail(entry, TOO_LARGE)
                tree.shared { write(entry, got.first) }
            } catch (e: CancellationException) {
                fail(entry, "cancelled")
                throw e
            } catch (e: BlobRefused) {
                fail(entry, e.reason)
            } catch (e: Exception) {
                Log.w(TAG, "blob download failed", e)
                fail(entry, "unreadable")
            }
        }
        return entry.file
    }

    /** An explicit reason reported by the reader of [startFrom] (such as too_large). */
    class BlobRefused(val reason: String) : Exception(reason)

    private fun localName(sourceUrl: String, contentDisposition: String?, mime: String?, suggested: String?) =
        fileName(contentDisposition, sourceUrl.takeUnless { it.startsWith("blob:", true) || it.startsWith("data:", true) }.orEmpty(), mime, suggested)

    private fun write(entry: Entry, bytes: ByteArray) {
        try {
            if (!charge(entry, bytes.size.toLong())) return fail(entry, DOWNLOAD_LIMIT)
            entry.gated!!.write(bytes)
            entry.bytes = bytes.size.toLong()
            done(entry)
        } catch (e: IOException) {
            fail(entry, "write_failed")
        }
    }

    /** data: URL: decoded as base64 or percent-encoding and saved; a failure is recorded when it can't be decoded (see [DataUrl]). */
    fun dataUrl(url: String, contentDisposition: String?, suggested: String? = null): String =
        when (val content = DataUrl.decode(url, maxBlobBytes)) {
            is DataUrl.Content.Ok -> save(url, contentDisposition, content.mime, content.bytes, suggested)
            is DataUrl.Content.Failed -> failed(fileName(contentDisposition, "", content.mime, suggested), content.mime, content.error)
        }

    fun list(): List<DownloadInfo> = synchronized(entries) {
        entries.map { DownloadInfo(it.file, it.bytes, it.mime, it.status, it.error) }
    }

    /** Downloads started after this point; used to mention them in the result of the action that triggered the download. */
    fun count(): Int = synchronized(entries) { entries.size }

    fun since(count: Int): List<DownloadInfo> = list().drop(count)

    /**
     * Fetches hop by hop: each hop checks the address first; the whole download (including redirects and reading the body) takes no longer than [timeoutMs].
     * When it can't connect (before any byte was written), no failure is recorded and the reason is returned for the caller to switch routes; in every other case it records the result itself and returns null.
     */
    private fun fetch(url: String, ua: String, referer: String?, entry: Entry): String? {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        var current = url.toHttpUrlOrNull() ?: return fail(entry, "not_a_web_address").let { null }
        var hops = 0
        while (true) {
            val left = (deadline - System.nanoTime()) / 1_000_000
            if (left <= 0) return fail(entry, TIMED_OUT).let { null }
            val req = Request.Builder().url(current).header("User-Agent", ua).apply { referer?.let { header("Referer", it) } }.build()
            val call = client.newCall(req)
            call.timeout().timeout(left, TimeUnit.MILLISECONDS)
            val resp = try {
                call.execute()
            } catch (e: IOException) {
                val reason = failureOf(e, hops, deadline)
                // A TLS / handshake kind of error, and still on the first hop: let the caller decide whether the page should fetch it instead; refused addresses, timeouts and errors after a redirect are recorded as they are
                if (reason.startsWith(TLS_ERROR) && hops == 0) return reason
                return fail(entry, reason).let { null }
            }
            try {
                if (resp.isRedirect) {
                    val next = resp.header("Location")?.let { resp.request.url.resolve(it) } ?: return fail(entry, "http_${resp.code}").let { null }
                    if (++hops > MAX_REDIRECTS) return fail(entry, "too_many_redirects").let { null }
                    addressRefusal(next.toString())?.let { return fail(entry, "$BLOCKED_REDIRECT ($it)").let { null } }
                    current = next
                    continue
                }
                if (!resp.isSuccessful) return fail(entry, "http_${resp.code}").let { null }
                val body = resp.body ?: return fail(entry, "empty_response").let { null }
                if (body.contentLength() > maxBytes) return fail(entry, TOO_LARGE).let { null }
                val out = entry.gated ?: return null
                val input = body.byteStream()
                val buf = ByteArray(BUFFER)
                var total = 0L
                while (true) {
                    val n = try { input.read(buf) } catch (e: IOException) { return fail(entry, failureOf(e, hops, deadline)).let { null } }
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) return fail(entry, TOO_LARGE).let { null }
                    if (!charge(entry, n.toLong())) return fail(entry, DOWNLOAD_LIMIT).let { null }
                    out.write(if (n == buf.size) buf else buf.copyOf(n))
                    entry.bytes = total
                    if (System.nanoTime() > deadline) return fail(entry, TIMED_OUT).let { null }
                }
                return done(entry).let { null }
            } finally {
                resp.close()
            }
        }
    }

    /** When stopped by the address rules, include which address, e.g. blocked_address (example.com resolves to 10.0.0.2, a local or private network address). */
    private fun failureOf(e: IOException, hops: Int, deadline: Long): String {
        val blocked = generateSequence<Throwable>(e) { it.cause }.filterIsInstance<DownloadAddressPolicy.BlockedAddress>().firstOrNull()
        return when {
            blocked != null -> "${if (hops == 0) BLOCKED_ADDRESS else BLOCKED_REDIRECT} (${blocked.message})"
            System.nanoTime() >= deadline || e is java.io.InterruptedIOException -> TIMED_OUT
            else -> networkError(e)
        }
    }

    /**
     * Network errors carry the real error type (the innermost cause), e.g. tls_error (SSLHandshakeException: …), network_error (UnknownHostException: …);
     * certificate and handshake kinds (SSLException) are called tls_error separately.
     */
    private fun networkError(e: Throwable): String {
        val chain = generateSequence(e) { it.cause }.toList()
        val root = chain.last()
        val detail = root.message?.lineSequence()?.firstOrNull()?.take(MAX_ERROR_DETAIL)?.let { ": $it" }.orEmpty()
        val kind = if (chain.any { it is javax.net.ssl.SSLException }) TLS_ERROR else NETWORK_ERROR
        return "$kind (${root.javaClass.simpleName}$detail)"
    }

    /**
     * Takes a name and a share of the allowance: creates an empty file in downloads/ through the gate (not following links, not overwriting existing ones), keeping the handle for writing.
     * Returns an already-failed record when the allowance is not enough or the directory is unsafe.
     */
    private fun reserve(name: String, mime: String?): Entry = synchronized(entries) {
        if (files >= maxFiles) return failedEntry(name, mime, DOWNLOAD_LIMIT)
        // Refused by the gate (downloads/ replaced with a link, etc.) or can't be created: record unsafe_path
        val opened = try {
            gate.createNumbered(workspaceDir, DIR, name, MAX_SAME_NAME)
        } catch (e: SandboxError) {
            null
        } catch (e: IOException) {
            null
        } ?: return failedEntry(name, mime, UNSAFE_PATH)
        files++
        Entry("$SANDBOX_DIR/${opened.first}", mime).also {
            it.gated = opened.second
            it.counted = true
            entries += it
        }
    }

    /** Records [n] bytes just written; false when the task total is exceeded. */
    private fun charge(entry: Entry, n: Long): Boolean = synchronized(entries) {
        if (totalBytes + n > maxTotalBytes) return false
        totalBytes += n
        entry.charged += n
        true
    }

    private fun done(entry: Entry) = synchronized(entry) {
        if (entry.status != RUNNING) return
        entry.status = DONE
        entry.gated?.close()
        entry.gated = null
    }

    private fun failed(name: String, mime: String?, error: String): String = failedEntry(name, mime, error).file

    private fun failedEntry(name: String, mime: String?, error: String): Entry =
        Entry("$SANDBOX_DIR/$name", mime).also { it.status = FAILED; it.error = error; synchronized(entries) { entries += it } }

    /** Failure: deletes the file this download created (the one verified by handle; left alone if the name was replaced by something else), and returns the allowance. */
    private fun fail(entry: Entry, error: String) {
        synchronized(entry) {
            if (entry.status != RUNNING) return
            entry.status = FAILED
            entry.error = error
            entry.gated?.let { g -> runCatching { g.delete() }; g.close() }
            entry.gated = null
        }
        synchronized(entries) {
            if (entry.counted) {
                entry.counted = false
                files--
                totalBytes -= entry.charged
            }
        }
    }

    companion object {
        const val RUNNING = "running"
        const val DONE = "done"
        const val FAILED = "failed"
        const val TOO_LARGE = "too_large"
        const val UNSAFE_PATH = "unsafe_path"
        const val BLOCKED_ADDRESS = "blocked_address"
        const val BLOCKED_REDIRECT = "blocked_redirect"
        const val DOWNLOAD_LIMIT = "download_limit"
        const val TIMED_OUT = "timed_out"
        const val NETWORK_ERROR = "network_error"
        const val TLS_ERROR = "tls_error"
        private const val MAX_ERROR_DETAIL = 120
        private const val MAX_REDIRECTS = 10
        /** The name comes from the web page; its length is limited before it goes to the model. */
        const val MAX_NAME_CHARS = 80
        private const val TAG = "MikaDownloads"
        private const val DIR = "downloads"
        private const val SANDBOX_DIR = "/workspace/downloads"
        private const val BUFFER = 64 * 1024
        private const val MAX_SAME_NAME = 999
        private const val MAX_NAME_BYTES = 200
        private const val MAX_EXT_BYTES = 20
        private const val FALLBACK = "download"
        private const val NAMING_POLL_MS = 20L

        private val FILENAME_STAR = Regex("""filename\*\s*=\s*([^']*)'[^']*'([^;]+)""", RegexOption.IGNORE_CASE)
        private val FILENAME_QUOTED = Regex("""filename\s*=\s*"((?:[^"\\]|\\.)*)"""", RegexOption.IGNORE_CASE)
        private val FILENAME_TOKEN = Regex("""filename\s*=\s*([^;\s]+)""", RegexOption.IGNORE_CASE)
        /** Control characters, bidi control characters and zero-width characters: they can make "exe" display as "pdf" and the like. */
        private val UNSAFE_CHARS = Regex("[\\u0000-\\u001f\\u007f-\\u009f\\u061c\\u200b-\\u200f\\u202a-\\u202e\\u2066-\\u2069\\ufeff]")
        private val MIME_EXT = mapOf(
            "application/pdf" to "pdf", "text/csv" to "csv", "text/plain" to "txt", "application/json" to "json",
            "application/zip" to "zip", "image/png" to "png", "image/jpeg" to "jpg", "image/gif" to "gif", "image/webp" to "webp",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
            "application/vnd.ms-excel" to "xls", "application/msword" to "doc", "text/html" to "html",
        )

        /** File name of the download: see the class doc. [suggested] is the name the page gave (`<a download>`), ranked after the response header and before the URL. */
        fun fileName(contentDisposition: String?, url: String, mime: String?, suggested: String? = null): String {
            val fromHeader = contentDisposition?.let { cd ->
                FILENAME_STAR.find(cd)?.let { m ->
                    val charset = m.groupValues[1].ifBlank { "UTF-8" }
                    runCatching { URLDecoder.decode(m.groupValues[2].trim().replace("+", "%2B"), charset) }.getOrNull()
                } ?: FILENAME_QUOTED.find(cd)?.groupValues?.get(1)?.replace(Regex("""\\(.)"""), "$1")
                    ?: FILENAME_TOKEN.find(cd)?.groupValues?.get(1)
            }
            val fromUrl = runCatching { URI(url).rawPath }.getOrNull()?.substringAfterLast('/')
                ?.let { runCatching { URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") }.getOrNull() }
            var name = clean(fromHeader ?: "").ifEmpty { clean(suggested ?: "") }.ifEmpty { clean(fromUrl ?: "") }.ifEmpty { FALLBACK }
            if (!name.contains('.')) MIME_EXT[mime?.substringBefore(';')?.trim()?.lowercase()]?.let { name = "$name.$it" }
            return fitBytes(name)
        }

        private fun clean(raw: String): String {
            // Keep only the last segment: both slash and backslash count as separators
            val last = raw.substringAfterLast('/').substringAfterLast('\\')
            return last.replace(UNSAFE_CHARS, "").trim().trimStart('.').trim().takeUnless { it == "." || it == ".." }.orEmpty()
        }

        private fun fitBytes(name: String): String {
            fun chars(t: String) = t.codePointCount(0, t.length)
            if (name.toByteArray().size <= MAX_NAME_BYTES && chars(name) <= MAX_NAME_CHARS) return name
            val ext = name.substringAfterLast('.', "").takeIf { it.isNotEmpty() && it.toByteArray().size <= MAX_EXT_BYTES }?.let { ".$it" }.orEmpty()
            var base = name.removeSuffix(ext)
            // Cut by code point, so surrogate pairs are not split
            while (((base + ext).toByteArray().size > MAX_NAME_BYTES || chars(base + ext) > MAX_NAME_CHARS) && base.isNotEmpty()) {
                base = base.substring(0, base.offsetByCodePoints(base.length, -1))
            }
            return (base + ext).ifEmpty { FALLBACK }
        }
    }
}
