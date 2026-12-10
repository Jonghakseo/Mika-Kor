// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

/**
 * One thing Mika got done with a mini app in one turn, drawn by the chat screen under the answer (design doc §8.4):
 * [batch] null means this mini app was saved (created or changed, drawn as a mini app card); not null means a batch was written into it (drawn as "Recorded in <name> · Undo").
 * [name] is the name at the time (if the mini app is later renamed or deleted, the record keeps the name of that time). Only for the UI, not part of the context given to the model.
 */
@kotlinx.serialization.Serializable
data class MiniAppMark(val id: String, val name: String, val batch: Long? = null)
