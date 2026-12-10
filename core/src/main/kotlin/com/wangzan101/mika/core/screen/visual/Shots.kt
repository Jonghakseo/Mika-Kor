// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.visual

import com.wangzan101.mika.core.prompt.Feedback
import com.wangzan101.mika.core.tool.RECALL_KEEP
import com.wangzan101.mika.core.tool.ToolExecution
import com.wangzan101.mika.core.tool.refExpired
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The latest [RECALL_KEEP] screen reads, for view_past_screens to look back at; no image is kept for protected pages or payment pages. */
internal class Recall(val id: Int, val step: Int, val app: String?, val png: ByteArray?, val elementsText: String)

/**
 * Frame IDs and look-back shared by all screens: screenshotId counts up across one task, so view_past_screens can find it whichever screen it came from.
 * [step] is the turn this call is in ("step N" of the loop), the step in look-back records.
 */
internal class Shots {
    var step = 0
    var lastId = 0
        private set
    val recalls = ArrayDeque<Recall>()

    fun next(): Int = ++lastId

    fun remember(r: Recall) {
        recalls.addLast(r)
        while (recalls.size > RECALL_KEEP) recalls.removeFirst()
    }

    /**
     * The frame's screenshotId was used as a snapshotId (common when operating by looking at the image): frame IDs are only for looking back, not for tapping.
     * Screen-read IDs are never purely numeric, so a purely numeric one no greater than the frame IDs already sent is this mistake; point out truthfully which one to use.
     */
    fun idAsSnapshot(o: JsonObject): ToolExecution? {
        val p = o["snapshotId"] as? JsonPrimitive ?: return null
        val n = p.content.trim().toIntOrNull() ?: return null
        if (n < 1 || n > lastId) return null
        return refExpired(Feedback.format("screenshot_id_as_snapshot", "id" to n), "screenshot_id")
    }
}
