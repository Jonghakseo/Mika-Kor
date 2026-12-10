// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.safety.verify

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames

/**
 * One source of an answer: points back to one observation in the evidence ledger ([obsId], see [com.wangzan101.mika.core.screen.observation.Observation.id]),
 * whatever it is (a UI, a page, a file, a piece of command output, a reply).
 * [kind] is the observation's kind ([com.wangzan101.mika.core.screen.observation.ObsKind.wire]; in old records it is screen / web / app_ai / output / fact);
 * [source] is the capability that produced it (absent in old records); [place] is where it was read (app package name, "网站 <domain>" (site) or a URL, a command or a file), [title] is that page's own title;
 * [step] is the step it was read at; [mediaIds] are the frame IDs saved at that step (empty if none).
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class AnswerSource(
    @JsonNames("entryId") val obsId: Int, val kind: String, val place: String?, val title: String?, val step: Int,
    val mediaIds: List<Int> = emptyList(), val source: String? = null,
)

/** The sources of an answer are found by code, not written by the model: the observations in the evidence ledger that the answer's facts match. */
object AnswerSources {
    /** At most this many are listed. */
    const val MAX = 6

    /**
     * [media] is the frame IDs saved at each step (step → IDs). When the answer has matching facts these observations are listed;
     * when the answer has no facts to match ("已打开蓝牙" (Bluetooth turned on)) the last observation is used, as that is where the result the answer describes is. Empty when nothing was read.
     */
    fun of(ledger: EvidenceLedger, goal: String, answer: String, media: Map<Int, List<Int>>): List<AnswerSource> {
        val hits = ledger.supporting(goal, answer).ifEmpty { listOfNotNull(ledger.all.lastOrNull()) }
        return hits.map { AnswerSource(it.id, it.kind.wire, it.where, it.title, it.step, media[it.step].orEmpty(), it.source) }
            .takeLast(MAX)
    }
}
