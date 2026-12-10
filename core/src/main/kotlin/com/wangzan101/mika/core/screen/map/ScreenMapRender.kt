// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.map

/**
 * Renders the screen map as compact map text for the model (design D8). Screens have no semantic names (D3), so the skeleton anchors describe them;
 * when the map is too long only the screen list is cut, so the element list is not pushed out.
 */
object ScreenMapRender {
    /** Which screen you are on now; empty string when not recognized. */
    fun renderPosition(graph: ScreenGraph, currentId: String?): String {
        val node = currentId?.let { graph.nodes[it] } ?: return ""
        return "你现在在「${label(node)}」屏"
    }

    /**
     * Screen map given to the model on entering an app: only when there is a map, and not when the screen can't be read ([skeletonTexts] is null);
     * when the current screen is recognized it includes "where you are + how to go from here", otherwise only the screen list.
     */
    fun renderMapFor(graph: ScreenGraph?, skeletonTexts: Set<String>?): String? {
        if (graph == null || graph.nodes.isEmpty()) return null
        if (skeletonTexts == null) return null
        val currentId = ScreenRecognizer.identify(skeletonTexts, graph.nodes())?.id
        return renderMap(graph, currentId)
    }

    /**
     * Screen list + paths from the current screen. Beyond [maxScreens] the screen list is cut, beyond [maxChars] the whole text.
     * An empty map returns an empty string.
     */
    fun renderMap(graph: ScreenGraph, currentId: String?, maxScreens: Int = 12, maxChars: Int = 1200): String {
        if (graph.nodes.isEmpty()) return ""
        val lines = mutableListOf<String>()
        val all = graph.nodes.values.sortedBy { label(it) }
        lines.add("屏（${all.size}）：" + all.take(maxScreens).joinToString(" / ") { label(it) })
        val cur = currentId?.let { graph.nodes[it] }
        if (cur != null) {
            lines.add("现在在「${label(cur)}」屏")
            val outs = cur.transitions.values.filter { it.to != null && it.to != currentId }
            if (outs.isNotEmpty()) {
                lines.add("从这屏可走：")
                outs.forEach { t ->
                    val toLabel = t.to?.let { graph.nodes[it]?.let(::label) } ?: t.to.orEmpty()
                    val what = t.target ?: t.action
                    lines.add("  点「$what」→ $toLabel")
                }
            }
        }
        val out = lines.joinToString("\n")
        return if (out.length <= maxChars) out else out.take(maxChars)
    }

    private fun label(node: ScreenNode): String =
        node.anchors.keys.sorted().joinToString("、").ifEmpty { node.id.take(8) }
}
