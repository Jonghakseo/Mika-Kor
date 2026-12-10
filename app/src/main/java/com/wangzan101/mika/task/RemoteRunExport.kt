// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.core.remote.RunExportLookup
import com.wangzan101.mika.core.remote.RunExportRecord
import com.wangzan101.mika.core.remote.RunExportSource
import com.wangzan101.mika.core.remote.RunRecordExport
import com.wangzan101.mika.core.remote.RemoteTask
import com.wangzan101.mika.record.RunStore

/** How a computer task ID maps to its run record. Only recognizes tasks registered in [RemoteTaskHub]. */
interface RemoteRunIndex {
    fun scopeIndex(owner: String): RemoteRunIndex = this
    fun task(id: String): RemoteTask?
    /** Run record ID; null while no record has been opened yet. For a task in progress it is also taken from the run that is still alive. */
    fun rememberedRunId(taskId: String): String?
    /** The computer task this run record belongs to; null when the inbox has no match or the conversation was deleted. */
    fun taskForRun(runId: String): RemoteTask?
}

/**
 * Run record export for the task API: reads run.json and events.jsonl already persisted to disk in [RunStore], by task ID or run record ID.
 * Runs started on the phone are not exported. Screenshot files are not read.
 */
class RemoteRunExport(
    private val index: RemoteRunIndex,
    private val store: () -> RunStore,
) : RunExportSource {
    override fun scope(owner: String): RunExportSource = RemoteRunExport(index.scopeIndex(owner), store)

    override fun load(id: String): RunExportLookup {
        val clean = id.trim()
        if (clean.isEmpty()) return RunExportLookup.Missing
        index.task(clean)?.let { return forTask(it) }
        if (!RunRecordExport.RUN_ID.matches(clean)) return RunExportLookup.Missing
        val runs = store()
        val summary = runs.summary(clean) ?: return RunExportLookup.Missing
        val known = index.taskForRun(clean) ?: return RunExportLookup.Missing
        // origin is only run metadata, never an ownership index; when the index is missing, nothing can be exported.
        return RunExportLookup.Found(RunExportRecord(known.id, known.conversation, clean, summary, runs.events(clean)))
    }

    private fun forTask(task: RemoteTask): RunExportLookup {
        val runId = index.rememberedRunId(task.id)
            ?: return RunExportLookup.Found(RunExportRecord(task.id, task.conversation, null, null, emptyList()))
        val runs = store()
        val summary = runs.summary(runId) ?: return RunExportLookup.Gone(task.id, runId)
        return RunExportLookup.Found(RunExportRecord(task.id, task.conversation, runId, summary, runs.events(runId)))
    }
}
