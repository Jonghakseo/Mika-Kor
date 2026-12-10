// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.shell

import com.wangzan101.mika.core.tool.LinkPolicy

/** The two checks the shell service makes before opening a link; they don't depend on Android classes and are called directly by unit tests. */
internal object ShellLinks {
    /** Returns [ShellService.START_INVALID_LINK] when the link may not be opened, null when allowed. The dispatcher already checked; check once more here. */
    fun refuse(action: String?, uri: String?, pkg: String?): Int? =
        if (LinkPolicy.check(action, uri, pkg) != null) ShellService.START_INVALID_LINK else null

    /** It counts as in use if one of the apps that can open the link has a task on the main screen; when none can be resolved it can't be told, so it is also treated as in use. */
    fun inUse(candidates: List<String>, onMainScreen: Set<String>): Boolean =
        candidates.isEmpty() || candidates.any { it in onMainScreen }
}
