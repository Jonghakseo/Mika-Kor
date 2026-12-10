// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice.ondevice

import android.content.Context
import android.net.ConnectivityManager
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.about.ApkIntegrity
import com.wangzan101.mika.about.MirrorSettings
import com.wangzan101.mika.about.UpdateMirrors
import com.wangzan101.mika.core.net.NetProxy
import com.wangzan101.mika.download.DownloadFile
import com.wangzan101.mika.download.DownloadProgress
import com.wangzan101.mika.download.DownloadUrls
import com.wangzan101.mika.download.VerifiedDownload
import com.wangzan101.mika.voice.model.VoiceCatalogStore
import com.wangzan101.mika.voice.model.VoiceModelEnvironment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.coroutines.coroutineContext

/**
 * Download, manual import and deletion of voice packs, called by the voice pack cards on the settings page (has no UI itself).
 *
 * - **Only one operation per pack at a time**: download and import are mutually exclusive, a second request is not queued, `download` returns false and `import` returns [ImportResult.Busy];
 *   [busy] lets the UI check. Deletion is not a second request: it first cancels a running download, waits until the job has fully ended (or for an import in progress to finish), then deletes.
 * - Download and import both create staging through [VoicePackStore], and once everything passes [VoicePackStore.commit] takes effect in one go, then the model is written into the voice catalog
 *   ([VoiceCatalogStore.installVoicePack]). Failure and cancellation both [VoicePackStore.abandon], no staging is kept; when commit fails the old version stays in use and the catalog is unchanged.
 *   `commit` can also throw when deleting the old version after the new one has been renamed into place; then look at [VoicePackStore.installed] again: if installed, it counts as success
 *   (the leftover old version is removed by `cleanup` at next startup).
 * - Downloads only start when the user taps ([download] is never called automatically elsewhere); they go through the app proxy and are not bound to Wi-Fi. The UI calls [preflight] first.
 * - Hashing and file I/O are all on [io].
 */
class VoicePackInstaller(
    private val catalog: VoicePackCatalog,
    private val store: VoicePackStore,
    private val download: VerifiedDownload,
    private val mirrors: () -> MirrorSettings,
    /** Whether the current network is metered; in the product this is `ConnectivityManager.isActiveNetworkMetered()`. */
    private val metered: () -> Boolean,
    private val voiceCatalog: VoiceCatalogStore,
    private val engines: OnDeviceEngines,
    private val backends: OnDeviceBackends = OnDeviceBackends(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /** Result of the pre-download check; in order: device unsupported → not enough space → metered network needs confirmation. */
    sealed interface Preflight {
        data object Ready : Preflight
        /** Metered network: tell the user first that [bytes] bytes will be downloaded, then [download] after they confirm. */
        data class ConfirmMetered(val bytes: Long) : Preflight
        data class NoSpace(val needed: Long, val free: Long) : Preflight
        data object UnsupportedDevice : Preflight
    }

    /** One import input: a file the user picked (a single model file or a whole-pack zip). [name] is the display name, [open] reads from the start on each call. */
    data class ImportInput(val name: String, val open: () -> InputStream)

    sealed interface ImportResult {
        data object Installed : ImportResult
        /** These files from the manifest are not among the files picked. */
        data class Missing(val files: List<String>) : ImportResult
        /** This file's size or SHA-256 doesn't match the manifest. */
        data class Mismatch(val file: String) : ImportResult
        /** This pack is being downloaded or imported. */
        data object Busy : ImportResult
        data class NoSpace(val needed: Long, val free: Long) : ImportResult
        data object UnsupportedDevice : ImportResult
        /** Couldn't be read (file won't open, zip is broken) or couldn't be written. */
        data class Failed(val error: Throwable) : ImportResult
    }

    /** One lock per pack: held by a download from start until the job fully ends, by an import from start to finish, and during deletion. */
    private val locks = ConcurrentHashMap<String, Mutex>()

    private fun lock(entry: VoicePackEntry) = locks.getOrPut(entry.id) { Mutex() }

    /** A download or import of this pack is in progress. */
    fun busy(entry: VoicePackEntry): Boolean = lock(entry).isLocked

    /**
     * Download sources of a file, in order: the user's mirrors (when on, in the user's order) + Release address, official Release address, upstream pinned-commit address.
     * Each goes through [DownloadUrls.requireTrusted]; ones that fail (e.g. a non-HTTPS mirror the user entered) are simply not used.
     */
    fun sources(entry: VoicePackEntry, file: VoicePackFile): List<String> {
        val settings = mirrors()
        val release = catalog.releaseUrl(entry, file)
        val upstream = catalog.upstreamUrl(entry, file)
        val candidates = UpdateMirrors.candidates(release, settings).map { it to release } + (upstream to upstream)
        return candidates.filter { (url, official) ->
            try {
                DownloadUrls.requireTrusted(url, official, settings.mirrors, null)
                true
            } catch (_: IllegalArgumentException) {
                false
            }
        }.map { it.first }.distinct()
    }

    /** "Copy download links": the official Release address of each file, one per line. */
    fun downloadUrls(entry: VoicePackEntry): String = entry.files.joinToString("\n") { catalog.releaseUrl(entry, it) }

    fun preflight(entry: VoicePackEntry): Preflight {
        if (!supported(entry)) return Preflight.UnsupportedDevice
        space(entry)?.let { (needed, free) -> return Preflight.NoSpace(needed, free) }
        if (metered()) return Preflight.ConfirmMetered(entry.totalBytes)
        return Preflight.Ready
    }

    /**
     * Starts a download (the user taps "Download", after [preflight]). Does nothing and returns false when this pack already has a download or import in progress;
     * also returns false when there is no usable source at all. Progress is in [progress].
     *
     * On the calling thread it only takes this pack's lock and computes addresses (the first time reads the mirror settings), without touching staging: creating staging (which deletes last time's leftovers) happens in the download job,
     * on a background thread. The lock is held until the job fully ends; abandoning staging and releasing the lock hang on the job's own end (onEnd of [VerifiedDownload.start]),
     * not on a separately launched coroutine, so nothing is missed even if the scope is cancelled.
     */
    fun download(entry: VoicePackEntry): Boolean {
        val lock = lock(entry)
        if (!lock.tryLock()) return false
        var started = false
        try {
            val sources = entry.files.map { sources(entry, it) }
            if (sources.any { it.isEmpty() }) return false
            val staging = store.stagingPath(entry)
            val files = entry.files.mapIndexed { i, f ->
                DownloadFile(File(staging, f.name), sources[i], verify = { verify(it, f) }, size = f.size)
            }
            started = download.start(
                key(entry), files,
                prepare = {
                    // An empty new directory, registered as in use; only this one locked operation touches it
                    check(store.stagingDir(entry) == staging) { "unexpected staging dir" }
                },
                onEnd = {
                    // On success staging has already been renamed away and this does nothing; on failure or cancellation it clears staging and removes the registration.
                    try {
                        store.abandon(entry)
                    } finally {
                        lock.unlock()
                    }
                },
            ) { install(entry, staging) }
        } finally {
            // Never started (no source, key taken, start threw): staging hasn't been created, just release the lock
            if (!started) lock.unlock()
        }
        return started
    }

    fun progress(entry: VoicePackEntry): StateFlow<DownloadProgress> = download.progress(key(entry))

    /** Cancels the download; staging is cleared after the job fully stops, and then [busy] turns back to false. */
    fun cancel(entry: VoicePackEntry) = download.cancel(key(entry))

    /**
     * Imports from files the user picked: [inputs] can be several separate files or a zip (entries may sit in one `<pack id>/` directory), or a mix.
     * File names are matched against the manifest names, Release asset names `<pack id>--<file name>` are recognized too; files not in the manifest are ignored.
     * Zip entries are only accepted as "file name" or "`<pack id>/`file name"; `..`, absolute paths and other subdirectories are always skipped, and only manifest file names inside staging are ever written.
     * Each file is written up to the manifest size at most; beyond that it stops and reports [ImportResult.Mismatch] (against zip bombs). It commits only when all sizes and SHA-256 match.
     */
    suspend fun import(entry: VoicePackEntry, inputs: List<ImportInput>): ImportResult {
        val lock = lock(entry)
        if (!lock.tryLock()) return ImportResult.Busy
        try {
            if (!supported(entry)) return ImportResult.UnsupportedDevice
            return withContext(io) {
                space(entry)?.let { (needed, free) -> return@withContext ImportResult.NoSpace(needed, free) }
                try {
                    val staging = store.stagingDir(entry)
                    importInto(entry, staging, inputs)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Can't open (file gone, no permission), broken zip, bad entry name encoding, can't write
                    ImportResult.Failed(e)
                } finally {
                    // On success staging has already been renamed away, so this does nothing
                    runCatching { store.abandon(entry) }
                }
            }
        } finally {
            lock.unlock()
        }
    }

    /**
     * Deletes this pack: a download is cancelled first and waited on until it fully stops, an import in progress is waited on to finish; then the loaded model is released, files are deleted, and it is removed from the voice catalog
     * (voice input goes back to "Automatic" if it was selected). If deleting files errors it is still removed from the catalog, and the error is then rethrown.
     */
    suspend fun delete(entry: VoicePackEntry) {
        download.cancel(key(entry))
        val lock = lock(entry)
        lock.lock()
        try {
            download.join(key(entry))
            engines.release(entry.id)
            withContext(io) {
                try {
                    store.abandon(entry)
                    store.delete(entry.id)
                } finally {
                    voiceCatalog.removeVoicePack(entry.id)
                }
            }
        } finally {
            lock.unlock()
        }
    }

    private suspend fun importInto(entry: VoicePackEntry, staging: File, inputs: List<ImportInput>): ImportResult {
        val manifest = entry.files.associateBy { it.name }
        val written = HashSet<String>()
        val mismatched = HashSet<String>()

        /** Writes a stream as manifest [file]; skipped if a matching copy already exists. */
        fun accept(file: VoicePackFile, input: InputStream) {
            if (file.name in written) return
            val target = File(staging, file.name)
            if (copyVerified(input, target, file)) {
                written += file.name
                mismatched -= file.name
            } else {
                target.delete()
                mismatched += file.name
            }
        }

        for (input in inputs) {
            coroutineContext.ensureActive()
            val direct = packFileName(input.name, entry.id, allowDir = false)?.let(manifest::get)
            if (direct != null) {
                input.open().use { accept(direct, it) }
                continue
            }
            if (!isZip(input)) continue
            ZipInputStream(input.open().buffered()).use { zip ->
                while (true) {
                    coroutineContext.ensureActive()
                    val item = zip.nextEntry ?: break
                    if (item.isDirectory) continue
                    val file = packFileName(item.name, entry.id, allowDir = true)?.let(manifest::get) ?: continue
                    accept(file, zip)
                }
            }
        }
        entry.files.firstOrNull { it.name in mismatched }?.let { return ImportResult.Mismatch(it.name) }
        val missing = entry.files.map { it.name }.filter { it !in written }
        if (missing.isNotEmpty()) return ImportResult.Missing(missing)
        install(entry, staging)
        return ImportResult.Installed
    }

    /**
     * Commits staging and writes it into the voice catalog, then releases this pack's loaded model (after a version change the old model doesn't stay in memory; the new one loads on next use).
     * When commit throws, if staging is gone (the rename took effect) and the new version is fully installed, the error came from deleting the old version afterwards, so it counts as success;
     * otherwise rethrow, and the old version and the catalog stay as they were. When re-downloading the same version and the rename fails, the old copy is moved back, and `installed` is not empty either,
     * so looking only at `installed` is not enough; check whether staging is still there.
     */
    private fun install(entry: VoicePackEntry, staging: File) {
        try {
            store.commit(entry, staging)
        } catch (e: IOException) {
            if (staging.exists() || store.installed(entry) == null) throw e
        }
        voiceCatalog.installVoicePack(entry)
        engines.release(entry.id)
    }

    /** Writes the stream's content into [target], stopping after at most the manifest size plus one byte; returns true when both size and SHA-256 match. */
    private fun copyVerified(input: InputStream, target: File, file: VoicePackFile): Boolean {
        val sha = MessageDigest.getInstance("SHA-256")
        var total = 0L
        target.outputStream().use { out ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val room = (file.size - total + 1).coerceAtMost(buf.size.toLong()).toInt()
                val n = input.read(buf, 0, room)
                if (n < 0) break
                total += n
                if (total > file.size) return false
                out.write(buf, 0, n)
                sha.update(buf, 0, n)
            }
        }
        return total == file.size && sha.digest().joinToString("") { "%02x".format(it) }.equals(file.sha256, ignoreCase = true)
    }

    private fun isZip(input: ImportInput): Boolean = input.open().use { s ->
        val head = ByteArray(4)
        var read = 0
        while (read < 4) {
            val n = s.read(head, read, 4 - read)
            if (n < 0) break
            read += n
        }
        read == 4 && head.contentEquals(ZIP_MAGIC)
    }

    private fun verify(file: File, manifest: VoicePackFile) = ApkIntegrity.verify(file, manifest.size, "sha256:" + manifest.sha256)

    private fun supported(entry: VoicePackEntry): Boolean =
        backends.find(entry.backend)?.let { it.supports(entry.family) && it.abiSupported() } == true

    /** Returns (needed, available) when there isn't enough space. */
    private fun space(entry: VoicePackEntry): Pair<Long, Long>? {
        val needed = entry.totalBytes + VoicePackStore.SPACE_MARGIN
        val free = store.freeBytes()
        return if (free < needed) needed to free else null
    }

    companion object {
        private val ZIP_MAGIC = byteArrayOf(0x50, 0x4b, 0x03, 0x04)

        fun key(entry: VoicePackEntry) = "voice-pack:${entry.id}"

        /**
         * Which manifest file name a user-given name maps to: strips one `<pack id>/` directory ([allowDir], only zip entries have it) or the Release asset
         * `<pack id>--` prefix. Any other path (`..`, absolute paths, deeper directories, backslashes) always returns null.
         */
        internal fun packFileName(name: String, id: String, allowDir: Boolean): String? {
            val parts = name.split('/')
            val base = when {
                parts.size == 1 -> parts[0]
                allowDir && parts.size == 2 && parts[0] == id -> parts[1]
                else -> return null
            }
            val plain = base.removePrefix("$id--")
            return plain.takeIf { VoicePackCatalog.isSafeName(it) }
        }

        /**
         * Called at app startup after [VoicePackStore.cleanup] (background thread): registers packs whose files are installed (any version) but have no model in the voice catalog.
         * This happens when the process is killed after commit renamed the new version into place but before it was written into the voice catalog; without this the pack would be installed but not selectable. Registered ones are left alone, nothing written.
         */
        fun restoreInstalled(catalog: VoicePackCatalog, store: VoicePackStore, voiceCatalog: VoiceCatalogStore) {
            voiceCatalog.restoreVoicePacks(catalog.packs.filter { store.installedAny(it) != null })
        }

        @Volatile
        private var shared: VoicePackInstaller? = null

        /** The one shared instance in the app (shares the same [VoicePackStore], manifest and voice catalog with [VoiceModelEnvironment]). */
        fun get(context: Context): VoicePackInstaller = shared ?: synchronized(this) {
            shared ?: create(context.applicationContext).also { shared = it }
        }

        private fun create(context: Context): VoicePackInstaller {
            val env = VoiceModelEnvironment.get(context)
            val app = context as MikaApp
            val connectivity = context.getSystemService(ConnectivityManager::class.java)
            return VoicePackInstaller(
                catalog = env.voicePackCatalog!!(),
                store = env.voicePacks!!,
                // Goes through the app proxy (including SOCKS), not bound to Wi-Fi: downloads only start when the user taps
                download = VerifiedDownload(NetProxy.shared.client(OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS))),
                mirrors = app.updateMirrors::snapshot,
                // When network info is unavailable, treat it as metered; better to ask once more
                metered = { connectivity?.isActiveNetworkMetered ?: true },
                voiceCatalog = env.catalog,
                engines = OnDeviceEngines.shared,
            )
        }
    }
}
