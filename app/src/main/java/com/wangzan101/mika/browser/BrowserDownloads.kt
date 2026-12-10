// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.browser

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.webkit.URLUtil
import com.wangzan101.mika.cap.web.DataUrl
import com.wangzan101.mika.cap.web.WebTab
import com.wangzan101.mika.core.workspace.AtomicFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** One item in the browser download list: [status] is the status code of the system DownloadManager. */
data class BrowserDownload(
    val id: Long,
    val title: String,
    val status: Int,
    val soFar: Long,
    val total: Long,
    val mime: String?,
    val reason: Int,
    val updatedAt: Long = 0,
) {
    /** Still queued, downloading or paused. */
    val running: Boolean
        get() = status == DownloadManager.STATUS_PENDING || status == DownloadManager.STATUS_RUNNING || status == DownloadManager.STATUS_PAUSED
    val done: Boolean get() = status == DownloadManager.STATUS_SUCCESSFUL
    val failed: Boolean get() = status == DownloadManager.STATUS_FAILED

    /** Progress percentage when the total size is known. */
    val percent: Int?
        get() = if (running && total > 0) ((soFar * 100) / total).toInt().coerceIn(0, 100) else null
}

/**
 * Downloads in the user's browser: anonymous requests go to the system [DownloadManager]; requests that need cookies are downloaded by the app into the system "Downloads" directory;
 * content the web page generated itself, such as blob: and data:, is read out by the page and written by the app straight into the same Downloads directory (see [saveBytes] and [saveDataUrl]).
 * The User-Agent is carried over from the tab; cookies are sent only with same-origin requests, and downloads handed to the system carry no sign-in state.
 * Only downloads the browser queued itself are listed (their ids are recorded), so other downloads such as the About page's update package don't get mixed in.
 */
class BrowserDownloads(context: Context, dir: File) {
    private val app = context.applicationContext
    private val manager = app.getSystemService(DownloadManager::class.java)
    private val ids = DownloadIds(File(dir, IDS_FILE))
    private val authenticated by lazy { AuthenticatedBrowserDownloads(app) }

    /** Starts a download; returns the saved file name. Null when the link isn't supported, starting fails, or the system has no download service. */
    suspend fun enqueue(url: String, userAgent: String, contentDisposition: String?, mime: String?): String? {
        // Normalize the scheme case before deciding the kind, looking up cookies and handing over to the system download (see [PageDownloads.normalized])
        val target = PageDownloads.normalized(url)
        if (PageDownloads.kind(target) != PageDownloads.Kind.WEB) return null
        val suggested = DownloadNames.sanitize(URLUtil.guessFileName(target, contentDisposition, mime))
        val needsCookies = withContext(Dispatchers.Main.immediate) {
            runCatching { !WebTab.cookieManager().getCookie(target).isNullOrBlank() }.getOrNull()
        } ?: return null
        if (needsCookies) return authenticated.enqueue(target, userAgent, suggested, mime)
        val m = manager ?: return null
        val name = DownloadNames.unique(suggested, existingNames(m))
        val request = DownloadManager.Request(Uri.parse(target))
            .setTitle(name)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(false)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
        mime?.takeIf { it.isNotBlank() }?.let(request::setMimeType)
        userAgent.takeIf { it.isNotBlank() }?.let { request.addRequestHeader("User-Agent", it) }
        val id = runCatching { m.enqueue(request) }.getOrNull() ?: return null
        ids.add(id)
        return name
    }

    /**
     * Content the page generated itself (read from blob:, decoded from data:): written into `Mika Browser/` in the system "Downloads" directory,
     * together with the cookie downloads, and also shown in the downloads panel. The name is null when it exceeds [PageDownloads.MAX_BYTES] or can't be written.
     * The name is taken from the response header, then the name the page gave, then the type, and cleaned by the file name rules (as elsewhere, a clash does not overwrite the existing file: the system download library adds a number).
     */
    internal suspend fun saveBytes(bytes: ByteArray, contentDisposition: String?, pageName: String?, mime: String?): PageDownloads.LocalSave {
        if (bytes.size > PageDownloads.MAX_BYTES) return PageDownloads.LocalSave(null, tooLarge = true)
        val type = PageDownloads.mimeOf(mime)
        val name = PageDownloads.name(contentDisposition, pageName, type)
        return PageDownloads.LocalSave(authenticated.save(bytes, name, type))
    }

    /** data: URL: decodes the content and saves it into the Downloads directory (see [saveBytes]); [PageDownloads.LocalSave.name] is null when it can't be decoded, is too large or can't be written. */
    internal suspend fun saveDataUrl(url: String, contentDisposition: String?, pageName: String?): PageDownloads.LocalSave =
        withContext(Dispatchers.IO) {
            val content = DataUrl.decode(PageDownloads.normalized(url), PageDownloads.MAX_BYTES)
            if (content !is DataUrl.Content.Ok) {
                return@withContext PageDownloads.LocalSave(null, tooLarge = (content as DataUrl.Content.Failed).error == DataUrl.TOO_LARGE)
            }
            val type = PageDownloads.mimeOf(content.mime)
            val name = PageDownloads.name(contentDisposition, pageName, type)
            PageDownloads.LocalSave(authenticated.save(content.bytes, name, type))
        }

    /** The browser's own downloads, newest first, at most [limit]. */
    suspend fun list(limit: Int = LIMIT): List<BrowserDownload> = withContext(Dispatchers.IO) {
        val secured = authenticated.list()
        val m = manager ?: return@withContext secured.sortedByDescending { it.updatedAt }.take(limit)
        val wanted = ids.all()
        if (wanted.isEmpty()) return@withContext secured.sortedByDescending { it.updatedAt }.take(limit)
        val system = runCatching {
            m.query(DownloadManager.Query().setFilterById(*wanted)).use { c ->
                val id = c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
                val title = c.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE)
                val status = c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
                val soFar = c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                val total = c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                val mime = c.getColumnIndexOrThrow(DownloadManager.COLUMN_MEDIA_TYPE)
                val reason = c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)
                val modified = c.getColumnIndexOrThrow(DownloadManager.COLUMN_LAST_MODIFIED_TIMESTAMP)
                val out = ArrayList<BrowserDownload>()
                while (c.moveToNext()) {
                    out += BrowserDownload(
                        id = c.getLong(id),
                        title = c.getString(title).orEmpty().ifBlank { DOWNLOAD },
                        status = c.getInt(status),
                        soFar = c.getLong(soFar).coerceAtLeast(0),
                        total = c.getLong(total),
                        mime = c.getString(mime),
                        reason = c.getInt(reason),
                        updatedAt = c.getLong(modified),
                    )
                }
                ids.pruneMissing(wanted, out.map { it.id }.toSet())
                out.sortedByDescending { it.id }.take(limit)
            }
        }.getOrDefault(emptyList())
        (system + secured).sortedByDescending { it.updatedAt }.take(limit)
    }

    /** Cancels a download or deletes the record (the system deletes the downloaded file with it). */
    fun remove(id: Long) {
        if (id < 0) return authenticated.remove(id)
        runCatching { manager?.remove(id) }
        ids.remove(id)
    }

    /** content:// URI of a downloaded file; null when not finished. */
    fun contentUri(id: Long): Uri? =
        if (id < 0) authenticated.uri(id) else runCatching { manager?.getUriForDownloadedFile(id) }.getOrNull()

    private fun existingNames(m: DownloadManager): Set<String> {
        val names = HashSet<String>()
        runCatching {
            m.query(DownloadManager.Query()).use { c ->
                val i = c.getColumnIndex(DownloadManager.COLUMN_TITLE)
                if (i >= 0) while (c.moveToNext()) c.getString(i)?.let(names::add)
            }
        }
        return names
    }

    companion object {
        const val LIMIT = 50
        private const val IDS_FILE = "browser_download_ids.txt"
        private const val DOWNLOAD = "download"
    }
}

/** Ids of downloads the browser queued itself; only these are listed, so other downloads such as the update package don't get mixed in. Stored in a small file in the app's private directory. */
internal class DownloadIds(private val file: File, private val limit: Int = 200) {
    private val ids = LinkedHashSet<Long>()

    init {
        runCatching {
            if (file.isFile) file.readLines().mapNotNull { it.trim().toLongOrNull() }.forEach { ids += it }
        }
    }

    @Synchronized
    fun add(id: Long) {
        ids += id
        while (ids.size > limit) ids.remove(ids.first())
        save()
    }

    @Synchronized
    fun remove(id: Long) {
        if (ids.remove(id)) save()
    }

    @Synchronized
    fun pruneMissing(queried: LongArray, found: Set<Long>) {
        if (ids.removeAll(queried.filterNot(found::contains).toSet())) save()
    }

    @Synchronized
    fun all(): LongArray = ids.toLongArray()

    private fun save() {
        runCatching {
            file.parentFile?.mkdirs()
            // Write a temp file first, then rename, so being killed halfway leaves no half-written file
            AtomicFiles.write(file, ids.joinToString("\n"), durable = false, move = AtomicFiles.Move.Rename, fallback = AtomicFiles.Fallback.WriteDirect)
        }
    }
}

/** Download file name: removes path separators and characters the system rejects, shortens it when too long (keeping the extension); adds " (2)" on a name clash. */
object DownloadNames {
    private const val MAX = 100
    private const val BAD = "/\\:*?\"<>|"

    fun sanitize(raw: String): String {
        val cleaned = raw.map { if (it.isISOControl() || it in BAD) '_' else it }.joinToString("").trim().trimEnd('.')
        val name = cleaned.ifEmpty { "download" }
        return truncate(name)
    }

    fun unique(name: String, taken: Set<String>): String {
        if (name !in taken) return name
        val dot = name.lastIndexOf('.')
        val ext = if (dot > 0) name.substring(dot) else ""
        val base = if (ext.isEmpty()) name else name.dropLast(ext.length)
        var i = 2
        while (true) {
            val candidate = "$base ($i)$ext"
            if (candidate !in taken) return candidate
            i++
        }
    }

    private fun truncate(name: String): String {
        if (name.length <= MAX) return name
        val dot = name.lastIndexOf('.')
        val ext = if (dot in 1 until name.length && name.length - dot <= 10) name.substring(dot) else ""
        val base = if (ext.isEmpty()) name else name.dropLast(ext.length)
        return base.take(MAX - ext.length) + ext
    }
}
