// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.a11y

import com.wangzan101.mika.cap.phone.shell.ShellService
import com.wangzan101.mika.core.screen.uistate.AppCopies
import com.wangzan101.mika.core.screen.uistate.AppCopy
import com.wangzan101.mika.core.screen.uistate.AppProfiles
import com.wangzan101.mika.core.screen.uistate.UserProfile
import com.wangzan101.mika.shell.IMikaShell

/** Ask the built-in helper: other copies of apps that can be opened (installed in another user such as an app clone or work profile). */
internal object AppCopyReader {
    /** The user Mika runs in: the original copy of an app is here; one in another user is the other copy. */
    val myUser: Int get() = android.os.Process.myUid() / 100_000 // UserHandle.PER_USER_RANGE

    /**
     * The built-in helper decides which users are usable (rules in [AppCopies]), then checks what is installed in those users and matches it against the [apps] the current user can open;
     * names come from what the system gives in `pm list users` (following the system language). null when the query fails, empty when there is no other copy.
     */
    fun read(shell: IMikaShell, apps: List<Pair<String, String>>): List<AppCopy>? {
        val ids = shell.appCopyUsers()?.getIntArray(ShellService.KEY_COPY_USERS) ?: return null
        if (ids.isEmpty()) return emptyList()
        val names = AppProfiles.parseUsers(shell.listUsers().orEmpty()).associate { it.id to it.name }
        val packages = ids.associateWith { AppProfiles.parsePackages(shell.listPackages(it) ?: return null) }
        return AppCopies.copies(apps, ids.map { UserProfile(it, names[it].orEmpty(), running = true) }, packages)
    }
}
