// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.run.record

/**
 * Reads run records already saved (read-only): the overview (run.json) and the events (events.jsonl). Records are redacted and truncated when persisted, and are returned as read.
 * Returns null / an empty list when the record has been cleaned up, the ID is unknown or it can't be read; does not throw. Implemented on the app side from the persisted records.
 */
interface RunRecords {
    suspend fun summary(runId: String): RunSummary?
    suspend fun events(runId: String): List<RunEvent>
}
