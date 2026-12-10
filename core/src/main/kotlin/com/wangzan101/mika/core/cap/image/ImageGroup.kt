// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.image

import com.wangzan101.mika.core.tool.AgentTool

/** The image group: generate/edit images at a cost each time, save images from the workspace into the gallery. The save tool is only offered when the user allows it. */
internal object ImageGroup {
    /** All declarations (unaware of this task's switches); used by knownTools and run records to recognize names. */
    val tools: List<AgentTool> = listOf(ImageGenerate, ImageEdit, ImageSave(ask = true))

    /** The tools actually given in this task: when saving is not turned on, not even its declaration is sent. */
    fun forTask(saveEnabled: Boolean, askBeforeSave: Boolean): List<AgentTool> = buildList {
        add(ImageGenerate)
        add(ImageEdit)
        if (saveEnabled) add(ImageSave(askBeforeSave))
    }
}
