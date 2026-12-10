// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.visual

/** Grid and thresholds for the rough comparison of the two frames before and after an action (side evidence for judging the effect of an action). */
object FrameTuning {
    /** Number of columns and rows in the frame grid. */
    const val GRID_COLS = 24
    const val GRID_ROWS = 48
    /** A cell whose brightness difference exceeds this counts as changed. */
    const val CELL_DELTA = 16
    /** At least this share of cells over the whole screen (about 1%) must change to count as a visible change. */
    const val FRAME_VISIBLE = 0.01
    /** At least this share of cells in the target region must change to count as a visible change in the region. */
    const val REGION_VISIBLE = 0.15
    /** This share of cells changing over the whole screen counts as a large-area change. */
    const val FRAME_LARGE = 0.25
}
