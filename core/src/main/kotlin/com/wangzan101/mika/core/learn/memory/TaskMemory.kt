// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.memory

import kotlinx.serialization.Serializable

/** One step on a task's timeline: when, what was done (one sentence for people to read), and the raw text read at that step (fetched separately on demand). */
@Serializable
data class TaskMemoryStep(
    val atMs: Long,
    val label: String,
    val detail: String,
)

/**
 * A cross-conversation summary of one task: the goal, a one-sentence conclusion, the apps (package names) and websites (domains) touched, and the steps on the timeline.
 * Written automatically when the task ends and persisted to disk encrypted; search returns it in three layers: first the index (compact entries of goal / conclusion / apps / sites),
 * then the timeline (the labels of steps), and finally the raw text of one step (detail). Apps are stored as package names so they can be filtered and traced back by app reliably.
 */
@Serializable
data class TaskMemory(
    val id: String,
    val goal: String,
    val conclusion: String,
    val apps: List<String>,
    val sites: List<String>,
    val createdAt: Long,
    val steps: List<TaskMemoryStep>,
)
