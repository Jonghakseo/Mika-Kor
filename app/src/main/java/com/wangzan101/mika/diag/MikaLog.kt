// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.diag

import android.util.Log
import com.wangzan101.mika.core.workspace.AtomicFiles
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * In-process ring log: warnings and errors go to logcat as usual, and the most recent [CAPACITY] entries are also kept in memory; periodically, on a crash, and when collecting diagnostics or exporting records,
 * they are written to `files/logs/recent.log`. When the process starts, the previous recent.log is renamed to previous.log, so the stretch before a crash survives.
 * It does not replace every Log call: to have a warning in one place carried out with diagnostics, change `Log.w` / `Log.e` to [w] / [e] (same parameters).
 */
object MikaLog {
    const val CAPACITY = 300
    const val DIR = "logs"
    const val RECENT = "recent.log"
    const val PREVIOUS = "previous.log"
    const val LOGCAT = "logcat.txt"
    private const val FRAMES = 4
    private const val LOGCAT_LINES = 500
    private const val LOGCAT_WAIT_S = 3L

    private val ring = ArrayDeque<String>(CAPACITY)
    @Volatile private var dir: File? = null
    @Volatile private var dirty = false

    internal var clock: () -> Long = System::currentTimeMillis
    /** Passed to logcat unchanged; android.util.Log is unavailable when unit tests run on a computer, so swallow it. */
    internal var logcat: (level: Char, tag: String, msg: String, tr: Throwable?) -> Unit = { level, tag, msg, tr ->
        runCatching { if (level == 'E') Log.e(tag, msg, tr) else Log.w(tag, msg, tr) }
    }

    /** Call once when the process starts: sets the directory and keeps the previous process's recent.log as previous.log. */
    fun init(filesDir: File) {
        val d = File(filesDir, DIR)
        dir = d
        runCatching {
            d.mkdirs()
            val recent = File(d, RECENT)
            if (recent.isFile) recent.renameTo(File(d, PREVIOUS).also { it.delete() })
        }
    }

    fun w(tag: String, msg: String, tr: Throwable? = null) = add('W', tag, msg, tr)

    fun e(tag: String, msg: String, tr: Throwable? = null) = add('E', tag, msg, tr)

    private fun add(level: Char, tag: String, msg: String, tr: Throwable?) {
        logcat(level, tag, msg, tr)
        val line = buildString {
            append(STAMP.get()!!.format(Date(clock()))).append(' ').append(level).append('/').append(tag).append(": ").append(msg)
            if (tr != null) {
                append(" | ").append(CrashRecords.headline(tr))
                tr.stackTrace.take(FRAMES).forEach { append("\n    at ").append(it) }
            }
        }
        synchronized(ring) {
            if (ring.size >= CAPACITY) ring.removeFirst()
            ring.addLast(line)
            dirty = true
        }
    }

    /** The entries in memory, oldest first. */
    fun recent(): List<String> = synchronized(ring) { ring.toList() }

    /** Write to files/logs/recent.log if there is anything new; returns the log directory (null before [init]). */
    fun flush(): File? {
        val d = dir ?: return null
        val text = synchronized(ring) {
            if (!dirty) return d
            dirty = false
            ring.joinToString("\n", postfix = "\n")
        }
        runCatching {
            d.mkdirs()
            AtomicFiles.write(File(d, RECENT), text, durable = false, move = AtomicFiles.Move.Rename)
        }
        return d
    }

    /**
     * Capture Mika's own warnings and errors from logcat (Android only lets an app read its own logs) and write them to files/logs/logcat.txt.
     * The Log calls not changed to [w]/[e] are in there too. Returns null when it can't be read.
     */
    fun snapshotLogcat(): File? {
        val d = dir ?: return null
        return runCatching {
            val p = ProcessBuilder("logcat", "-d", "-t", "$LOGCAT_LINES", "*:W").redirectErrorStream(true).start()
            val out = File(d.apply { mkdirs() }, LOGCAT)
            p.inputStream.use { input -> out.outputStream().use { input.copyTo(it) } }
            if (!p.waitFor(LOGCAT_WAIT_S, TimeUnit.SECONDS)) p.destroy()
            out.takeIf { it.length() > 0 }
        }.getOrNull()
    }

    /** Log files on disk (whichever of recent, previous and logcat exist). */
    fun files(): List<File> {
        val d = dir ?: return emptyList()
        return listOf(RECENT, PREVIOUS, LOGCAT).map { File(d, it) }.filter { it.isFile }
    }

    internal fun clearForTest() = synchronized(ring) { ring.clear(); dirty = false }

    private val STAMP = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue() = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    }
}
