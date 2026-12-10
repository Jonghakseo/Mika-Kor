// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.sandbox

import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** The most background commands running at once in one task. */
internal const val MAX_JOBS = 4
/** Each background command keeps this many recent bytes of output (stdout and stderr merged); older ones are dropped, and reads report skippedBytes. */
internal const val JOB_KEEP_BYTES = 1 shl 20

/**
 * This task's background commands (run_command's background): processes are started by [SandboxPort.openProcess], output collected into memory on a background thread;
 * [stopAll] stops them all when the task ends. One per task.
 */
internal class SandboxJobs(private val max: Int = MAX_JOBS, private val keepBytes: Int = JOB_KEEP_BYTES) {
    private val jobs = LinkedHashMap<String, Job>()
    private var seq = 0

    @Synchronized fun running(): Int = jobs.values.count { it.running }

    @Synchronized fun full(): Boolean = running() >= max

    @Synchronized fun add(command: String, process: SandboxProcess): Job =
        Job("job${++seq}", command, process, keepBytes).also { jobs[it.id] = it; it.start() }

    @Synchronized fun get(id: String): Job? = jobs[id]

    @Synchronized fun all(): List<Job> = jobs.values.toList()

    /** Task ended: stop all that are still running. */
    fun stopAll() = all().forEach { it.stop() }

    class Job(val id: String, val command: String, private val process: SandboxProcess, private val keepBytes: Int) {
        val startedAt = System.currentTimeMillis()
        private val lock = Object()
        private var kept = ByteArray(8192)
        private var len = 0
        /** Position of the first byte of [kept] in the whole output. */
        private var base = 0L
        private val open = AtomicInteger(2)
        private val closed = AtomicBoolean(false)
        @Volatile var stopped = false; private set
        @Volatile var exitCode: Int? = null; private set
        @Volatile var endedAt: Long? = null; private set
        val running get() = endedAt == null

        val status get() = when {
            running -> "running"
            stopped -> "stopped"
            else -> "exited"
        }

        val runtimeMs get() = (endedAt ?: System.currentTimeMillis()) - startedAt

        val totalBytes: Long get() = synchronized(lock) { base + len }

        internal fun start() {
            pump(process.stdout, "out")
            pump(process.stderr, "err")
        }

        private fun pump(input: InputStream, tag: String) = thread(isDaemon = true, name = "mika-job-$id-$tag") {
            val buf = ByteArray(8192)
            try {
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n > 0) append(buf, n)
                }
            } catch (_: Exception) {
            } finally {
                if (open.decrementAndGet() == 0) finish()
            }
        }

        private fun finish() {
            exitCode = runCatching { process.awaitExit(5_000) }.getOrNull()
            endedAt = System.currentTimeMillis()
            close()
            synchronized(lock) { lock.notifyAll() }
        }

        private fun close() {
            if (closed.compareAndSet(false, true)) runCatching { process.close() }
        }

        /** Stop: the process tree ends, and the reader threads finish as the streams close. */
        fun stop() {
            if (!running) return
            stopped = true
            close()
        }

        private fun append(b: ByteArray, n: Int) = synchronized(lock) {
            val need = len + n
            if (need > kept.size) kept = kept.copyOf(maxOf(need, minOf(kept.size * 2, keepBytes + n)))
            System.arraycopy(b, 0, kept, len, n)
            len = need
            if (len > keepBytes) {
                val drop = len - keepBytes
                System.arraycopy(kept, drop, kept, 0, keepBytes)
                len = keepBytes
                base += drop
            }
            lock.notifyAll()
        }

        /** At most [limit] bytes from [offset]: (bytes, actual start). Anything earlier than what is kept is served from the start of what is kept. */
        fun read(offset: Long, limit: Int): Pair<ByteArray, Long> = synchronized(lock) {
            val from = maxOf(offset, base)
            if (from >= base + len) return ByteArray(0) to from
            val start = (from - base).toInt()
            kept.copyOfRange(start, minOf(start + limit, len)) to from
        }

        /** Waits until there is output after [offset] or the process ends, for at most [timeoutMs]. */
        fun await(offset: Long, timeoutMs: Long) {
            val deadline = System.currentTimeMillis() + timeoutMs
            synchronized(lock) {
                while (running && base + len <= offset) {
                    val left = deadline - System.currentTimeMillis()
                    if (left <= 0) return
                    lock.wait(left)
                }
            }
        }
    }
}
