// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

/**
 * Contract of the mini app component library shipped with the APK (design doc §8.2): the version number maps to mika-ui.js and mika-ui.css under `https://lib.mika.local/<version>/`,
 * and [TAGS] are all the custom elements this version defines. Mini app UIs should only use these tags; the examples of the built-in skill miniapp-authoring are checked against it.
 */
object ComponentLib {
    const val VERSION = 1

    val TAGS: Set<String> = setOf(
        "mika-list",
        "mika-form",
        "mika-stat",
        "mika-chart",
        "mika-checklist",
        "mika-calendar",
        "mika-empty",
        "mika-ask",
        "mika-run",
        "mika-source-badge",
    )
}
