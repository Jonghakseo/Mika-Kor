// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.about.Diagnostics
import com.wangzan101.mika.core.remote.RunExportRecord
import com.wangzan101.mika.core.remote.RunRecordExport
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.run.record.RunSummary
import com.wangzan101.mika.record.RunStore
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * "Export this run record" in "See how it went": first take a snapshot with [RunStore.copyTo] (so a half-written directory is not read even while the task is still running),
 * then redact it the same way as when a computer pulls run records ([RunRecordExport]), and zip it together with Mika's own logs and crash records (redacted the same way as diagnostics).
 * No screenshots.
 */
object RunRecordZip {
    const val RECORD = "run.jsonl"

    /**
     * Writes into [out]. [staging] is a temporary directory, deleted afterwards; [logs] are the log files to include, [crashes] are the crash records,
     * placed under logs/ and crash/ in the zip. Throws [IOException] when the record no longer exists.
     */
    fun write(store: RunStore, runId: String, staging: File, out: OutputStream, logs: List<File> = emptyList(), crashes: List<File> = emptyList()) {
        staging.deleteRecursively()
        try {
            if (!store.copyTo(runId, staging)) throw IOException("Run is unavailable")
            val summary = runCatching {
                RunEvent.json.decodeFromString(RunSummary.serializer(), File(staging, RunStore.RUN_JSON).readText())
            }.getOrNull()
            val eventsFile = File(staging, RunStore.EVENTS)
            val events = if (eventsFile.isFile) eventsFile.readLines().filter { it.isNotBlank() }
                .mapNotNull { runCatching { RunEvent.decode(it) }.getOrNull() } else emptyList()
            val payload = RunRecordExport.of(RunExportRecord(null, null, summary?.let { runId }, summary, events))
            ZipOutputStream(out).use { zip ->
                zip.text(RECORD, payload.jsonl)
                logs.filter { it.isFile }.forEach { zip.text("logs/${it.name}", Diagnostics.sanitize(it.readText())) }
                crashes.filter { it.isFile }.forEach { zip.text("crash/${it.name}", Diagnostics.sanitize(it.readText())) }
            }
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun ZipOutputStream.text(name: String, text: String) {
        putNextEntry(ZipEntry(name))
        write(text.toByteArray(Charsets.UTF_8))
        closeEntry()
    }
}
