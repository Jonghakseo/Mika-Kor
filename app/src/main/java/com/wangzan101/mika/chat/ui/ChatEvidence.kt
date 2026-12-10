// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.i18n.trPlural
import com.wangzan101.mika.core.run.record.RunEvent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * The answer and basis text on the result card come only from here. New answers have no basis section (the code finds the source in the evidence ledger, see [evidenceSource]);
 * in old run records and conversation files, the "依据:" (Basis:) section the model wrote at the end itself is still split off as before. If [evidence] is given, it is used directly.
 */
fun answerParts(answer: String, evidence: String? = null): Pair<String, String?> =
    evidence?.trim()?.takeIf { it.isNotEmpty() }?.let { answer.trim() to it } ?: splitEvidence(answer)

/**
 * Source of the answer: the app or site it is in ([place], null when unknown), the related frame numbers, and item-by-item descriptions ([items], "Step 3 · 12306 · train lookup").
 * Taken from the run record: if the code recorded sources (sources event), use them; for old records, use the last step that saved a frame.
 */
data class EvidenceSource(val place: String?, val screenshots: List<Int>, val items: List<String> = emptyList())

/** See [EvidenceSource]; [appLabel] turns a package name into the app name; sites and URLs show the domain. */
fun evidenceSource(events: List<RunEvent>, appLabel: (String) -> String = { it }): EvidenceSource {
    events.filterIsInstance<RunEvent.Sources>().lastOrNull()?.items?.takeIf { it.isNotEmpty() }?.let { list ->
        fun where(p: String?) = p?.let { placeLabel(it, appLabel) }
        val items = list.map { s -> listOfNotNull(tr(R.string.step_number, s.step), where(s.place), s.title).joinToString(" · ") }
        return EvidenceSource(list.asReversed().firstNotNullOfOrNull { where(it.place) }, list.flatMap { it.mediaIds }.distinct(), items)
    }
    val shots = events.filterIsInstance<RunEvent.Media>()
    val lastStep = shots.maxOfOrNull { it.step } ?: return EvidenceSource(null, emptyList())
    val final = shots.filter { it.step == lastStep }
    val place = shots.lastOrNull { it.place != null }?.place?.let { if (it.startsWith(SITE_PREFIX)) it.removePrefix(SITE_PREFIX) else appLabel(it) }
    return EvidenceSource(place, final.map { it.mediaId }.distinct())
}

/** In run records the "place" of a web page screen is written as "网站 <domain>" (site <domain>). */
internal const val SITE_PREFIX = "网站 "

/** A place in the sources: "网站 <domain>" and URLs show the domain, package names become app names, anything else (commands, files) as is. */
private fun placeLabel(place: String, appLabel: (String) -> String): String = when {
    place.startsWith(SITE_PREFIX) -> place.removePrefix(SITE_PREFIX)
    place.startsWith("http://") || place.startsWith("https://") -> runCatching { java.net.URI(place).host }.getOrNull() ?: place
    com.wangzan101.mika.core.tool.PACKAGE_NAME_RE.matches(place) -> appLabel(place)
    else -> place
}

/** The "Source" line: "Source · 12306 · 2 screenshots"; the part is left out when there is no place or no screenshot. */
fun sourceLabel(source: EvidenceSource?): String = listOfNotNull(
    tr(R.string.source_label), source?.place, source?.screenshots?.size?.takeIf { it > 0 }?.let { trPlural(R.plurals.screenshots, it) },
).joinToString(" · ")

/**
 * Split the answer into "conclusion" and "basis". In old run records and conversation files, the last line of the answer starts with "依据:" (Basis:);
 * the model does not always comply, so "证据 / 来源" (evidence / source) and the case where it continues at the end of a sentence are also recognized; everything after counts as basis.
 * When it can't be recognized, the whole text is the conclusion and no "Source" is placed below the answer.
 */
fun splitEvidence(answer: String): Pair<String, String?> {
    val m = EVIDENCE.find(answer) ?: return answer.trim() to null
    val evidence = answer.substring(m.range.last + 1).trim()
    val main = answer.substring(0, m.range.first + m.groupValues[1].length).trim()
    if (evidence.isEmpty() || main.isEmpty()) return answer.trim() to null
    return main to evidence
}

// At the start of a paragraph or after sentence-ending punctuation, optionally with markdown prefixes such as **, #, -
private val EVIDENCE = Regex("""(^|\n|[。.!！?？]\s*)[\s*#>\-]*\**(?:依据|证据|来源)\**\s*[:：]\**""")
