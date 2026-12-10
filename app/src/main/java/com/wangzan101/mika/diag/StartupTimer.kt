// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.diag

/**
 * Cold start measurement: each step on the main thread in [com.wangzan101.mika.MikaApp.onCreate] records its duration once, and at the end a [StartupReport] is kept
 * for diagnostics (total time and the slowest steps). It only measures and changes nothing: which step should move to the background is decided once there is data from real devices.
 *
 * [nanoTime] is the clock used for timing; tests swap in a controllable one.
 */
class StartupTimer(private val nanoTime: () -> Long = System::nanoTime) {
    private val began = nanoTime()
    private val steps = mutableListOf<StartupReport.Step>()

    /** Measure one step; on an error the duration is still recorded before rethrowing. */
    fun <T> step(name: String, block: () -> T): T {
        val start = nanoTime()
        try {
            return block()
        } finally {
            steps += StartupReport.Step(name, (nanoTime() - start) / 1_000_000)
        }
    }

    /** Finish: [sinceProcessStartMs] is the time from process start until now (null when unavailable). */
    fun finish(sinceProcessStartMs: Long? = null): StartupReport =
        StartupReport((nanoTime() - began) / 1_000_000, sinceProcessStartMs, steps.toList())
}

/** One cold start: total onCreate time, time from process start to the end of onCreate, and the steps in order. */
data class StartupReport(val onCreateMs: Long, val sinceProcessStartMs: Long?, val steps: List<Step>) {
    data class Step(val name: String, val ms: Long)

    /** The slowest [n] steps, slowest first. */
    fun slowest(n: Int = SLOWEST): List<Step> = steps.sortedByDescending { it.ms }.take(n)

    /** One-line summary (for the log). */
    fun summary(): String = "cold start: onCreate ${onCreateMs} ms" +
        (sinceProcessStartMs?.let { ", since process start $it ms" } ?: "") +
        "; slowest: " + slowest().joinToString { "${it.name} ${it.ms} ms" }

    companion object {
        const val SLOWEST = 5

        /** The one for this process; null until onCreate has finished. */
        @Volatile var last: StartupReport? = null
    }
}
