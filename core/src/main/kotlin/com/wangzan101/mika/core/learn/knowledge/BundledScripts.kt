// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.knowledge

/** Whether a script in a knowledge or skill directory can run right now; when it can't, [reason] gives why. */
data class ScriptState(val file: String, val runnable: Boolean, val reason: String?)

/** The capability to run bundled scripts, given to knowledge_read, skill_read and the reference notes. */
interface BundledScripts {
    /** This task offers the tool for running scripts (the runtime environment may still be getting ready). */
    fun offered(): Boolean

    /** When the runtime environment is ready right now, first sync the skill directory to the packaged copy and return true; false when not ready. */
    suspend fun ready(): Boolean

    /** The scripts in the manifest under [skillDir] and whether they can run right now. */
    fun scripts(skillDir: String): List<ScriptState>
}
