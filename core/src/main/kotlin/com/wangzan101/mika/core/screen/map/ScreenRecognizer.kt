// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.map

/** Screen recognition result: which screen [id] it was recognized as, the confidence [confidence], and which skeleton anchors were hit [matched]. */
data class Recognition(val id: String, val confidence: Double, val matched: Set<String>)

/**
 * Screen recognition: a pure function with zero model calls. Given the set of skeleton texts [texts] of the current screen (same definition as `RouteAnchors.texts`:
 * digits, list contents, input fields and text typed by the user removed), finds the most similar screen in [nodes].
 *
 * Ranking uses one score folded from `(overlap, coverage, rarity)`: `confidence = coverage × mean rarity`.
 * Coverage = |S ∩ anchors| / |anchors|; rarity = Σ 1/max(1, number of screens the text has appeared on).
 * "确定"/"返回" (OK/Back) are everywhere, so rarity pushes the confidence below the threshold → when it doesn't know it returns null and does not guess (design D2).
 */
object ScreenRecognizer {
    fun identify(texts: Set<String>, nodes: List<ScreenNode>, confidenceMin: Double = 0.5): Recognition? {
        if (nodes.isEmpty() || texts.isEmpty()) return null
        // On how many screens' anchors each skeleton text has appeared (document frequency)
        val df = nodes.flatMap { it.anchors.keys }.groupingBy { it }.eachCount()

        var best: ScreenNode? = null
        var bestScore = -1.0
        var bestMatched: Set<String> = emptySet()
        var bestOverlap = 0

        for (node in nodes) {
            if (node.anchors.isEmpty()) continue
            val matched = node.anchors.keys.filterTo(linkedSetOf()) { it in texts }
            if (matched.isEmpty()) continue
            val coverage = matched.size.toDouble() / node.anchors.size
            val rarityMean = matched.sumOf { 1.0 / maxOf(1, df[it] ?: 1) } / matched.size
            val score = coverage * rarityMean
            // On equal scores, take the one with more overlap
            if (score > bestScore || (score == bestScore && matched.size > bestOverlap)) {
                best = node
                bestScore = score
                bestMatched = matched
                bestOverlap = matched.size
            }
        }

        val node = best ?: return null
        if (bestScore < confidenceMin) return null
        return Recognition(node.id, bestScore, bestMatched)
    }
}
