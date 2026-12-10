// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

/**
 * Accent colour (primary buttons, selection, switches, user messages, links): blue by default, combinable with any light/dark mode ([ThemeMode]).
 * No green, orange or red: they already mean success, needs you, and error. The value of each colour is in `palette` in `ui/theme/Colors.kt`.
 */
enum class ThemeAccent {
    Blue, Indigo, Purple, Pink, Teal, Graphite;

    companion object {
        fun parse(s: String?): ThemeAccent = entries.firstOrNull { it.name == s } ?: Blue
    }
}
