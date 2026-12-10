// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.download

import com.wangzan101.mika.about.DownloadPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import kotlin.coroutines.coroutineContext

/**
 * One file in a task: downloaded to [target] trying [sources] in order; after each source finishes it must first pass [verify] (size, digest, etc.),
 * otherwise that source counts as failed. [size] is the byte count known in advance (written in the manifest), used to compute the progress of the whole task; -1 when unknown.
 */
data class DownloadFile(
    val target: File,
    val sources: List<String>,
    val verify: (File) -> Unit,
    val size: Long = -1,
)

/** Progress of one task. [totalBytes] is -1 when unknown; [error] is the reason for the last failure when in [DownloadPhase.Failed]. */
data class DownloadProgress(
    val phase: DownloadPhase,
    val doneBytes: Long,
    val totalBytes: Long,
    val error: Throwable? = null,
)

/**
 * General verifying downloader, shared by app updates (`about/`) and offline voice packs (`voice/`), so it is a top-level package of its own.
 *
 * - A task downloads a group of files in order; each file tries its sources in order on its own, the whole group does not have to come from the same source.
 * - Each file is first written to `<target>.part`, renamed to the target only once complete, and **then** verified; files whose target already exists and passes verification at the start are skipped.
 * - A target file existing under its final name does **not** mean it was verified: that can be the case while verification runs, after a failed verification before it got deleted, or after an interrupted previous run.
 *   Callers (such as the voice pack install) may only use these files in [start]'s `onComplete`, or after verifying them again themselves.
 * - If all sources of some file fail (or `onComplete` fails), the whole task fails and none of this task's target files are kept,
 *   including those skipped at the start because they had already passed verification. Cancelling only clears the file being downloaded; verified ones stay and are skipped on retry.
 * - Tasks are told apart by key: only one task per key at a time, and different keys do not cancel each other.
 * - An unfinished download counts as failed after the process is killed; the user just retries. Downloads only start when the caller asks (a user tap).
 */
class VerifiedDownload(
    private val http: OkHttpClient,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private class Run(val files: List<DownloadFile>) {
        lateinit var job: Job
        @Volatile var call: Call? = null
        @Volatile var current: File? = null
        /** Why the task failed; null while the task did not end normally means it was cancelled. */
        @Volatile var failure: Throwable? = null
        /** Bytes downloaded and total bytes per file; total bytes start as [DownloadFile.size] and are updated when the response length arrives during download and the actual length is known after it finishes. */
        val done = LongArray(files.size)
        val sizes = LongArray(files.size) { files[it].size }
    }

    private val runs = mutableMapOf<String, Run>()
    /** The latest task for each key; a new task with the same key starts only after it has fully ended (connection closed, partial file cleared). */
    private val last = mutableMapOf<String, Job>()
    private val flows = mutableMapOf<String, MutableStateFlow<DownloadProgress>>()

    /**
     * Start downloading [files]; when a task for [key] is already running, do nothing and return false.
     * When [client] is null, the [http] given to the constructor is used (through the app proxy); after everything passes, [onComplete] runs first (e.g. moving files to the install location),
     * and only if it also succeeds is it [DownloadPhase.Ready]; if it throws, it counts as failed.
     *
     * [prepare] runs inside the task before the first file is downloaded (e.g. creating the empty target directory on a background thread); if it throws, it counts as failed.
     * [onEnd] is called once after the task has fully ended, whether it succeeded, failed or was cancelled, and even if the scope was cancelled before the task started running;
     * it runs before progress turns final, and the caller cleans up its own things in it (discard staging, release locks). It should not throw; if it does, the error is just swallowed.
     */
    @Synchronized
    fun start(
        key: String,
        files: List<DownloadFile>,
        client: OkHttpClient? = null,
        prepare: suspend () -> Unit = {},
        onEnd: () -> Unit = {},
        onComplete: suspend () -> Unit = {},
    ): Boolean {
        require(files.isNotEmpty()) { "nothing to download" }
        require(files.all { it.sources.isNotEmpty() }) { "no download source" }
        if (key in runs) return false
        val run = Run(files)
        val previous = last[key]
        runs[key] = run
        flow(key).value = progress(run, DownloadPhase.Downloading)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            previous?.join()
            try {
                prepare()
                download(key, run, client ?: http)
                onComplete()
            } catch (e: Throwable) {
                // A real cancellation (the task itself is no longer running) is handled as a cancellation; everything else counts as failed, including Error,
                // and a CancellationException raised in verify/onComplete while the task is still running (e.g. a timeout).
                if (e is CancellationException && !isActive) throw e
                run.failure = e
                files.forEach { it.target.delete() }
                // VM errors such as running out of memory are still thrown after cleanup, not swallowed as ordinary failures; other failures are only recorded in the progress.
                if (e is VirtualMachineError) throw e
            }
        }
        run.job = job
        last[key] = job
        // Finishing goes in the completion callback: when the scope is cancelled before the task starts running, not a line of the task body runs, and the key must still be released.
        job.invokeOnCompletion { cause ->
            try {
                runCatching(onEnd)
            } finally {
                finish(key, run, cause)
            }
        }
        job.start()
        return true
    }

    @Synchronized
    private fun finish(key: String, run: Run, cause: Throwable?) {
        if (last[key] === run.job) last.remove(key)
        // When stopped by [cancel], it was already removed and Idle was already emitted.
        if (runs[key] !== run) return
        runs.remove(key)
        val failure = run.failure
        flow(key).value = when {
            failure != null -> progress(run, DownloadPhase.Failed, failure)
            cause == null -> progress(run, DownloadPhase.Ready)
            else -> DownloadProgress(DownloadPhase.Idle, 0, -1)
        }
    }

    @Synchronized
    fun progress(key: String): StateFlow<DownloadProgress> = flow(key).asStateFlow()

    /**
     * Wait until the latest task for [key] has fully ended (including, after [cancel], the connection closing, the partial file being cleared and `onComplete` finishing); returns immediately if there is none.
     * Callers use it when they need to clean up their own things after the task ends (such as voice pack staging); progress alone is not enough: on cancel progress goes back to Idle immediately while the task may not have stopped yet.
     */
    suspend fun join(key: String) {
        val job = synchronized(this) { last[key] }
        job?.join()
    }

    /** Stop the task for [key]: also cut the connection without waiting for the current chunk to be read; the partial file being downloaded is deleted and progress returns to [DownloadPhase.Idle]. */
    @Synchronized
    fun cancel(key: String) {
        val run = runs.remove(key) ?: return
        run.job.cancel()
        run.call?.cancel()
        run.call = null
        run.current?.let { File(it.path + PART).delete() }
        flow(key).value = DownloadProgress(DownloadPhase.Idle, 0, -1)
    }

    private suspend fun download(key: String, run: Run, client: OkHttpClient) {
        for ((index, file) in run.files.withIndex()) {
            coroutineContext.ensureActive()
            if (alreadyVerified(file)) {
                update(key, run) { run.sizes[index] = file.target.length(); run.done[index] = run.sizes[index] }
                continue
            }
            run.current = file.target
            var failure: Exception? = null
            for (url in file.sources) {
                coroutineContext.ensureActive()
                // When switching sources, this file starts counting from zero.
                update(key, run) { run.done[index] = 0; run.sizes[index] = file.size }
                try {
                    fetch(client, url, file.target, onCall = { next ->
                        synchronized(this) {
                            if (runs[key] === run && run.job.isActive) run.call = next else next.cancel()
                        }
                    }) { done, size ->
                        update(key, run) {
                            run.done[index] = done
                            if (file.size < 0) run.sizes[index] = size
                        }
                    }
                    coroutineContext.ensureActive()
                    file.verify(file.target)
                    coroutineContext.ensureActive()
                    failure = null
                    break
                } catch (e: CancellationException) {
                    file.target.delete()
                    throw e
                } catch (e: Exception) {
                    // Connection exceptions caused by cancellation must not trigger the next source.
                    file.target.delete()
                    coroutineContext.ensureActive()
                    failure = e
                }
            }
            failure?.let { throw it }
            update(key, run) { run.sizes[index] = file.target.length(); run.done[index] = run.sizes[index] }
        }
        run.current = null
    }

    private fun alreadyVerified(file: DownloadFile): Boolean {
        if (!file.target.isFile) return false
        return try {
            file.verify(file.target)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            file.target.delete()
            false
        }
    }

    /** Only change the progress of this task while it is still running; late callbacks after it is cancelled or replaced do not overwrite the new state. */
    private inline fun update(key: String, run: Run, change: () -> Unit) {
        synchronized(this) {
            if (runs[key] !== run) return
            change()
            flow(key).value = progress(run, DownloadPhase.Downloading)
        }
    }

    private fun progress(run: Run, phase: DownloadPhase, error: Throwable? = null) = DownloadProgress(
        phase,
        run.done.sum(),
        if (run.sizes.any { it < 0 }) -1 else run.sizes.sum(),
        error,
    )

    private fun flow(key: String) = flows.getOrPut(key) { MutableStateFlow(DownloadProgress(DownloadPhase.Idle, 0, -1)) }

    companion object {
        private const val PART = ".part"

        /** Downloads [url] to [file], reporting progress as it goes (downloaded, total; total is -1 when unknown); throws on non-2xx or an incomplete download, leaving no target file. */
        suspend fun fetch(http: OkHttpClient, url: String, file: File, onCall: (Call) -> Unit = {}, progress: (Long, Long) -> Unit) {
            val part = File(file.path + PART)
            try {
                val call = http.newCall(Request.Builder().url(url).build())
                onCall(call)
                coroutineContext.ensureActive()
                call.execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                    val body = resp.body ?: throw IOException("empty body")
                    val size = body.contentLength()
                    var done = 0L
                    progress(0, size)
                    body.byteStream().use { input ->
                        part.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                coroutineContext.ensureActive()
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                done += n
                                progress(done, size)
                            }
                        }
                    }
                    if (size >= 0 && done != size) throw IOException("incomplete download")
                }
                coroutineContext.ensureActive()
                if (!part.renameTo(file)) throw IOException("cannot move download")
            } finally {
                part.delete()
            }
        }
    }
}
