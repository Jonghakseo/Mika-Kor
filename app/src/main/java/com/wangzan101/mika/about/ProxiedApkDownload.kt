// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.about

import android.net.Network
import com.wangzan101.mika.download.DownloadFile
import com.wangzan101.mika.download.VerifiedDownload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import javax.net.SocketFactory

/**
 * In-app update download, used for Wi-Fi-bound automatic downloads and for manual downloads through the app proxy.
 * A thin wrapper over [VerifiedDownload] with one fixed task key: writes to `<target>.part` first and renames it to the target file once complete,
 * so "the target file exists" means downloaded. One instance per process (only one download at a time; `start` cancels the previous one);
 * a download unfinished when the process is killed counts as failed, and the user just retries. Other downloads such as voice packs use other keys, so they and this one don't cancel each other.
 */
class ProxiedApkDownload(
    private val http: OkHttpClient,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val downloads = VerifiedDownload(http, scope)
    @Volatile private var target: File? = null

    /**
     * Downloads in the order of [sources], moving to the next when one fails; each source's download first goes through [verify] (size, digest),
     * and failing it also counts as that source failing. When all fail, no target file is left in the process, the state goes back to Failed, and the user can retry.
     */
    @Synchronized
    fun start(
        sources: List<String>,
        file: File,
        wifi: Network? = null,
        verify: (File) -> Unit = {},
    ) {
        require(sources.isNotEmpty()) { "no download source" }
        cancel()
        target = file
        // Use Wi-Fi's own DNS and socket. After Wi-Fi disconnects the connection fails, instead of switching to mobile data to continue the download.
        val client = wifi?.let { network ->
            wifiBoundClient(http, network.socketFactory, object : Dns {
                override fun lookup(hostname: String): List<InetAddress> = network.getAllByName(hostname).toList()
            })
        }
        // Always download the update package again: the previous approach overwrote or deleted a file with the same name, and did not skip already verified files the way voice packs do.
        file.delete()
        downloads.start(KEY, listOf(DownloadFile(file, sources, verify)), client)
    }

    /** State of this [file]: downloading, done, or failed (not downloading and no complete file). */
    @Synchronized
    fun state(file: File): ApkDownloadState {
        val progress = downloads.progress(KEY).value
        return when {
            progress.phase == DownloadPhase.Downloading && target == file ->
                ApkDownloadState(DownloadPhase.Downloading, progress.doneBytes, progress.totalBytes)
            file.isFile -> ApkDownloadState(DownloadPhase.Ready, file.length(), file.length())
            else -> ApkDownloadState(DownloadPhase.Failed)
        }
    }

    @Synchronized
    fun cancel() {
        // Also cut the connection, without waiting for this chunk to finish reading
        downloads.cancel(KEY)
        target?.let { File(it.path + PART).delete() }
    }

    companion object {
        private const val PART = ".part"
        private const val KEY = "app-update"

        /** Pick the proxy per target on every route (including redirects); forbid SOCKS, which would bypass the Wi-Fi socket factory. */
        internal fun wifiBoundClient(http: OkHttpClient, sockets: SocketFactory, dns: Dns): OkHttpClient {
            val delegate = http.proxySelector
            val selector = object : ProxySelector() {
                override fun select(uri: URI): List<Proxy> {
                    val proxies = http.proxy?.let { listOf(it) } ?: delegate.select(uri)
                    if (proxies.any { it.type() == Proxy.Type.SOCKS }) {
                        // IOException is retried by OkHttp during route selection, so fail without retrying.
                        throw IllegalStateException("SOCKS proxy cannot be bound to Wi-Fi")
                    }
                    return proxies
                }

                override fun connectFailed(uri: URI, address: SocketAddress, error: IOException) {
                    delegate.connectFailed(uri, address, error)
                }
            }
            return http.newBuilder().proxy(null).proxySelector(selector).socketFactory(sockets).dns(dns)
                .connectionPool(ConnectionPool()).build()
        }

        /** Downloads [url] to [file], reporting progress as it goes (downloaded, total; total is -1 when unknown); throws on non-2xx or an incomplete download, leaving no target file. */
        suspend fun fetch(http: OkHttpClient, url: String, file: File, onCall: (Call) -> Unit = {}, progress: (Long, Long) -> Unit) =
            VerifiedDownload.fetch(http, url, file, onCall, progress)
    }
}
