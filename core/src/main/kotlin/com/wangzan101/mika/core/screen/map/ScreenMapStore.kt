// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.map

/** Storage interface for screen maps. A read/write failure means "no map"; the caller only counts it, and the task is not affected (design D8). */
interface ScreenMapStore {
    fun load(app: String): ScreenGraph?
    fun save(app: String, graph: ScreenGraph)
    fun apps(): List<String>
}
