// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.map

/**
 * Grows the map at wrap-up: merges the screen/edge fragments grown in this run (the output of [ScreenMapBuilder.apply]) into the stored map by screen id.
 * Per app: read the old map → merge with [ScreenGraph.mergedWith] → write back; read/write failures are thrown upward and guarded by the caller (design D4: a failure doesn't affect the task).
 */
object ScreenMapGrower {
    fun grow(store: ScreenMapStore, fragments: Map<String, ScreenGraph>) {
        for ((app, fragment) in fragments) {
            if (fragment.nodes.isEmpty()) continue
            val existing = store.load(app) ?: ScreenGraph(app, emptyMap())
            store.save(app, existing.mergedWith(fragment))
        }
    }
}
