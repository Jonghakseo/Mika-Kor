// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.shell

import kotlinx.coroutines.flow.StateFlow
import com.wangzan101.mika.shell.IMikaShell

/** One connection to the service running as shell; [SharedShell] binds/unbinds it by reference count, and callers only look at these few things. */
interface ShellBinding {
    /** The service interface while bound and connected, otherwise null. */
    val shell: StateFlow<IMikaShell?>

    /** Was connected and is still needed, but is disconnected now. Reset after reconnecting or unbinding. */
    val dropped: StateFlow<Boolean>

    fun bind()

    /** After unbinding, no virtual displays, muting or clipboard changes are left behind. */
    fun unbind()

    /** "Reconnect": try again manually when it failed to reconnect automatically after a disconnect. */
    fun reconnect()
}
