// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.map

import com.wangzan101.mika.core.run.record.RunEvent

/**
 * merge gate self-check (design D7): two gates that must be 0, used as a self-check/test for `screen-map`, not as runtime metrics.
 * Blocks the "wrong merge" direction (two different pages taken as one, or a screen filed under the wrong app); the "split" direction has no threshold (D9).
 */
object ScreenMapMergeGate {
    /**
     * Two screens labeled with different semantic names but identified as the same screen by [ScreenRecognizer.identify] → suspected wrong merge.
     * Returns pairs of (misidentified screen id, what it was taken as); not judged when [labeled] lacks a name (empty/unlabeled) (this version labels no screens, so it is naturally empty).
     */
    fun wrongMerge(nodes: List<ScreenNode>, labeled: Map<String, String>): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        for (a in nodes) {
            val labelA = labeled[a.id] ?: continue
            val rec = ScreenRecognizer.identify(a.anchors.keys.toSet(), nodes) ?: continue
            if (rec.id == a.id) continue
            val labelB = labeled[rec.id] ?: continue
            if (labelA != labelB) out += a.id to rec.id
        }
        return out
    }

    /**
     * A screen in the events was filed under the wrong app: the same screen signature appears under two different non-null package names (and both package names already have a graph).
     * Filing under system / unknown (package name null) or under a package name with no graph does not count (D7 "allowed, just not recorded"). Returns the signatures of the screens filed under the wrong app.
     */
    fun wrongOwner(events: List<RunEvent>, graphs: Map<String, ScreenGraph>): List<String> {
        val owners = mutableMapOf<String, MutableSet<String>>()
        for (e in events) {
            val at = e as? RunEvent.ActionTarget ?: continue
            if (at.incomplete) continue
            for (a in listOf(at.before, at.after)) {
                val pkg = a.packageName ?: continue
                if (pkg !in graphs) continue
                val sig = ScreenId.signature(a.texts)
                owners.getOrPut(sig) { mutableSetOf() }.add(pkg)
            }
        }
        return owners.filterValues { it.size > 1 }.keys.sorted()
    }
}
