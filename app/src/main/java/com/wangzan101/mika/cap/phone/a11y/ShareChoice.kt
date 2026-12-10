// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.a11y

import com.wangzan101.mika.settings.AppAccessStore

/**
 * What the three choices on the overlay mean when the user actively shares the screen of a blocked app:
 * 1 = "Allow screen sharing only" (can be shared actively from now on; automatic reading and operation stay blocked), 2 = "Remove from blocked" (allow this app, restoring normal use), 0/other = cancel sharing.
 * Returns whether to continue this share; cancelling leaves permissions untouched. Choosing "Allow screen sharing only" does not lift the block; choosing "Remove from blocked" clears the separate share permission.
 */
internal fun applyShareChoice(choice: Int, pkg: String, store: AppAccessStore): Boolean = when (choice) {
    1 -> { store.setShareAllowed(pkg, true); true }
    2 -> { store.setBlocked(pkg, false); true }
    else -> false
}
