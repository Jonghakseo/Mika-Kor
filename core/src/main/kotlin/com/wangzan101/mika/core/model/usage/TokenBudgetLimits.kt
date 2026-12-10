// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model.usage

/** Range of token budget the user may set; null in the settings layer means no limit. */
object TokenBudgetLimits {
    const val MIN = 10_000L
    const val MAX = 100_000_000L
    val PRESETS = listOf(500_000L, 1_000_000L, 5_000_000L, 10_000_000L)

    fun valid(value: Long): Boolean = value in MIN..MAX
}
