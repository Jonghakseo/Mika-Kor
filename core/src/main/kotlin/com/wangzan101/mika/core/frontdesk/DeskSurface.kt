// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.frontdesk

/** One report the front desk is to say: [event] is the change in the background task, [title] is the short name given to the task at dispatch. */
data class DeskReport(val event: DeskEvent, val title: String)

/**
 * The entry point currently attached to the front desk (chat screen, voice call, phone call...), which says the report in its own way of speaking.
 * Returns false if the entry point is not online and nothing was said; throws [kotlinx.coroutines.CancellationException] when the user interrupts it midway.
 */
interface DeskSurface {
    suspend fun deliver(report: DeskReport): Boolean
}

/** The catch-all when no entry point is online: writes back to this conversation and posts a notification; implemented by the app layer. */
interface DeskSink {
    suspend fun record(conversationId: String, report: DeskReport)
}
