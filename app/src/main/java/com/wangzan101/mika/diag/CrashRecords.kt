// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.diag

import java.io.File
import java.time.Instant

/**
 * Crash records under `files/crash/`: one file per crash, `<time in ms>-<kind>.txt`, keeping at most [MAX_FILES].
 * They come from two places: exceptions not caught in the process (written right then by the global handler), and how the system recorded the last process exit (ANR, native crash, low-memory kill,
 * recorded later at startup; [importExits] tracks by time how far it has recorded, so the same exit is recorded only once).
 * The same records are also used to count "crashing repeatedly in a short time" ([inCrashLoop]): when crashing repeatedly, startup does not bring up background work such as channels and Proactive.
 */
class CrashRecords(private val dir: File, private val clock: () -> Long = System::currentTimeMillis) {

    enum class Kind(val id: String, val countsAsLoop: Boolean) {
        Crash("crash", true),
        Anr("anr", true),
        Native("native", true),
        /** Killed because system memory was tight: not an error of Mika itself; only recorded, does not count toward repeated crashes. */
        LowMemory("lowmemory", false),
    }

    data class Entry(val atMs: Long, val kind: Kind, val process: String, val headline: String, val file: File)

    /** One process exit recorded by the system (only the kinds worth recording are taken); [trace], when readable, is the thread stacks at the time of the ANR. */
    data class Exit(val atMs: Long, val kind: Kind, val process: String, val description: String, val details: String, val trace: () -> String? = { null })

    fun record(kind: Kind, atMs: Long, process: String, headline: String, body: String): File? = runCatching {
        dir.mkdirs()
        var f = File(dir, "$atMs-${kind.id}.txt")
        if (f.exists()) f = File(dir, "$atMs-${kind.id}-${System.nanoTime() % 1000}.txt")
        f.writeText(
            "kind: ${kind.id}\nprocess: $process\nat: ${Instant.ofEpochMilli(atMs)}\nheadline: ${headline.lineSequence().firstOrNull().orEmpty().take(MAX_HEADLINE)}\n\n$body",
        )
        prune()
        f
    }.getOrNull()

    /** An uncaught exception: class name and message (plus the innermost cause) as a one-line headline, the whole stack trace as the body. */
    fun recordUncaught(thread: Thread, error: Throwable, process: String): File? =
        record(Kind.Crash, clock(), process, headline(error), "thread: ${thread.name}\n\n${error.stackTraceToString()}")

    /** Newest first. */
    fun list(): List<Entry> = files().mapNotNull(::parse).sortedByDescending { it.atMs }

    /** Crashes that count as errors reached [LOOP_THRESHOLD] within the last [LOOP_WINDOW_MS]. */
    fun inCrashLoop(): Boolean {
        val now = clock()
        return list().count { it.kind.countsAsLoop && now - it.atMs in 0..LOOP_WINDOW_MS } >= LOOP_THRESHOLD
    }

    /** Add the exits recorded by the system to the records: only those after the time last recorded up to, then move that time forward. Returns how many were newly recorded. */
    fun importExits(exits: List<Exit>): Int {
        if (exits.isEmpty()) return 0
        val mark = File(dir, SEEN_FILE)
        val seen = runCatching { mark.readText().trim().toLong() }.getOrDefault(0L)
        val fresh = exits.filter { it.atMs > seen }.sortedBy { it.atMs }
        fresh.forEach { e ->
            val trace = runCatching { e.trace() }.getOrNull()
            record(e.kind, e.atMs, e.process, e.description.ifBlank { e.kind.id }, e.details + (trace?.let { "\n\n$it" }.orEmpty()))
        }
        runCatching {
            dir.mkdirs()
            mark.writeText(maxOf(seen, exits.maxOf { it.atMs }).toString())
        }
        return fresh.size
    }

    private fun files(): List<File> =
        dir.listFiles { f -> f.isFile && f.name.endsWith(".txt") }.orEmpty().toList()

    private fun prune() {
        files().sortedByDescending { it.name.substringBefore('-').toLongOrNull() ?: 0L }.drop(MAX_FILES).forEach { it.delete() }
    }

    private fun parse(f: File): Entry? = runCatching {
        val at = f.name.substringBefore('-').toLong()
        val kindId = f.name.removeSuffix(".txt").split('-').getOrNull(1)
        val kind = Kind.entries.firstOrNull { it.id == kindId } ?: return null
        val head = f.bufferedReader().useLines { lines -> lines.take(5).toList() }
        fun field(name: String) = head.firstOrNull { it.startsWith("$name: ") }?.substringAfter(": ").orEmpty()
        Entry(at, kind, field("process"), field("headline"), f)
    }.getOrNull()

    companion object {
        const val MAX_FILES = 20
        const val LOOP_WINDOW_MS = 10 * 60_000L
        const val LOOP_THRESHOLD = 3
        private const val MAX_HEADLINE = 300
        private const val SEEN_FILE = "exits-seen"

        fun headline(error: Throwable): String {
            val root = generateSequence(error) { it.cause.takeIf { c -> c !== it } }.take(20).last()
            fun one(t: Throwable) = t.javaClass.name + (t.message?.lineSequence()?.firstOrNull()?.let { ": $it" }.orEmpty())
            return one(error) + if (root !== error) " (caused by ${one(root)})" else ""
        }
    }
}
