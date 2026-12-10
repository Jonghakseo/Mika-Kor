// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.tool

/**
 * A tool waits inside its own execute for the user to answer one question (the same per-use approval as for self operations).
 * When there is nobody to ask (unattended, timed out, the channel can't answer), it returns null; the caller must treat that as a refusal and never approve automatically.
 */
internal interface AskPort {
    suspend fun awaitAnswer(prompt: String, options: List<String>?): String?
}
