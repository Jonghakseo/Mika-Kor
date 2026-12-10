// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

/** Default number of ended records kept in file ledgers (shared by the run, delivery and subtask ledgers). */
internal const val LEDGER_MAX_ENDED = 500

/**
 * Keep all records that haven't ended and the latest [maxEnded] ended records. An append-only ledger would make every state change rewrite an ever-growing file;
 * ended records keep the newest and drop the oldest by the insertion order of [records], and the just-saved [justSaved] is kept wherever it is, so disk and memory don't diverge.
 */
internal fun <K, V> retainRecent(
    records: Map<K, V>,
    maxEnded: Int,
    justSaved: Collection<K>,
    isEnded: (V) -> Boolean,
): LinkedHashMap<K, V> {
    val ended = records.filterValues(isEnded).keys
    val excess = ended.size - maxEnded
    if (excess <= 0) return LinkedHashMap(records)
    val keep = justSaved.toHashSet()
    val dropped = ended.asSequence().filter { it !in keep }.take(excess).toHashSet()
    return LinkedHashMap<K, V>().apply {
        records.forEach { (id, value) -> if (id !in dropped) put(id, value) }
    }
}
