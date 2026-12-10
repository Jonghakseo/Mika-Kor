// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.ui

/** Find in page counts at most this many matches at a time and highlights only this many: beyond that nobody can look through them one by one anyway. */
internal const val FIND_LIMIT = 1000

/**
 * Find in page: find every occurrence of [query] in [text], case-insensitively, up to [limit] occurrences.
 * The returned positions are in order of occurrence, and adjacent occurrences are not merged (for example, finding "aa" in "aaaa" gives two).
 * An empty query finds nothing - otherwise there would be a match before every character, which is meaningless.
 */
internal fun findRanges(text: CharSequence, query: String, limit: Int = Int.MAX_VALUE): List<IntRange> {
    if (query.isEmpty() || limit <= 0) return emptyList()
    val found = ArrayList<IntRange>()
    var from = 0
    while (found.size < limit) {
        val at = text.indexOf(query, from, ignoreCase = true)
        if (at < 0) break
        found += at until at + query.length
        from = at + query.length
    }
    return found
}
