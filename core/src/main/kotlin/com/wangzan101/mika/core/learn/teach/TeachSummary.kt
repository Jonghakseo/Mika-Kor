// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.teach

import com.wangzan101.mika.core.learn.skills.PersonalSkill
import kotlinx.coroutines.CancellationException

/**
 * Orchestration of one summing-up: build the skill and write it to pending review.
 *
 * If the user discards this demonstration during summarising, or has already started a new one, nothing is written: even a draft the model already returned must not land in pending review,
 * or the skill list would show a draft nobody claims. The caller checks the session again under the same lock for the disk write itself;
 * the two [current] checks here only catch "no need to go on" earlier (a model call costs money too).
 */
object TeachSummary {
    sealed interface Outcome {
        /** The draft was written to pending review; [byModel] says whether the body was written by the model. */
        data class Drafted(val draftId: String, val skill: PersonalSkill, val byModel: Boolean) : Outcome

        /** This demonstration is still there, but no usable draft was built. */
        data object Failed : Outcome

        /** The session was discarded or replaced by a new one; nothing was written. */
        data object Abandoned : Outcome
    }

    /**
     * @param current whether this is still the same demonstration
     * @param build hand it to the model or build it locally
     * @param store write to pending review and record in the session; must return false when the session is no longer this one
     * @param newId ID of the new draft
     */
    suspend fun run(
        current: () -> Boolean,
        build: suspend () -> TeachDraft.Result?,
        store: (String, TeachDraft.Result) -> Boolean,
        newId: () -> String,
    ): Outcome {
        if (!current()) return Outcome.Abandoned
        val result = try {
            build()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (result == null) return if (current()) Outcome.Failed else Outcome.Abandoned
        if (!current()) return Outcome.Abandoned
        val id = newId()
        val stored = try {
            store(id, result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
        return when {
            stored -> Outcome.Drafted(id, result.skill, result.byModel)
            current() -> Outcome.Failed
            else -> Outcome.Abandoned
        }
    }
}
