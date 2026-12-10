// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.a11y

/** Whether the foreground changing to another package counts as "switched away". */
internal object AppSwitch {
    /** [byTarget]: the new foreground is in the target app's own task and was opened by it (e.g. sharing to another app), so the wording does not treat it as an interruption. */
    data class Switch(val packageName: String, val byTarget: Boolean)

    /**
     * Does not count as switched away: system choosers, file/photo pickers, permission dialogs ([partOfTask]), and system settings pages that the target app
     * opens in its own task ([settingsPage], e.g. a city picker provided by system settings). Other apps in the target task
     * (including preinstalled browsers and app stores) are still reported, but marked byTarget.
     * [sameTask] is checked only when the package name differs and it is not a chooser.
     * When the package name is the same, only [otherCopy] is looked at: the same app installed twice (app clone, work profile), with the top changed to the copy that is not the target, also counts as switched away.
     */
    fun switchedTo(
        target: String?,
        current: String?,
        sameTask: () -> Boolean,
        partOfTask: Set<String>,
        settingsPage: (String) -> Boolean,
        otherCopy: () -> Boolean = { false },
    ): Switch? {
        if (target != null && current == target) return if (otherCopy()) Switch(current, byTarget = false) else null
        if (target == null || current == null || current in partOfTask) return null
        if (!sameTask()) return Switch(current, byTarget = false)
        return if (settingsPage(current)) null else Switch(current, byTarget = true)
    }
}
