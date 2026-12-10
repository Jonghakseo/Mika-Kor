// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.sandbox

import com.wangzan101.mika.core.workspace.WorkspaceFileGate
import java.io.File

/**
 * The /dev visible in PRoot. The whole /dev is not bound: `/dev/socket/` (such as dnsproxyd, through which the system can resolve domain names for the sandbox)
 * and binder devices (`/dev/binder`, `/dev/hwbinder`, `/dev/vndbinder`, through which system services can carry data out)
 * can both get around network blocking, so only the character devices below are bound; `/dev/fd`, `/dev/stdin` and so on are created in the root filesystem as symlinks pointing into /proc.
 */
object ProotDevices {
    /** Bound only if they exist on the host; each path is bound to the same location in the sandbox. */
    val DEVICE_BINDS = listOf(
        "/dev/null",
        "/dev/zero",
        "/dev/random",
        "/dev/urandom",
        "/dev/tty",
        "/dev/ptmx",
        "/dev/pts",
    )

    /** Symlinks in the root filesystem's /dev: name -> target. */
    val DEV_SYMLINKS = linkedMapOf(
        "fd" to "/proc/self/fd",
        "stdin" to "/proc/self/fd/0",
        "stdout" to "/proc/self/fd/1",
        "stderr" to "/proc/self/fd/2",
    )

    /** PRoot `-b` arguments (only devices that exist on the host). */
    fun bindArgs(exists: (String) -> Boolean = { File(it).exists() }): List<String> =
        DEVICE_BINDS.filter(exists).flatMap { listOf("-b", it) }

    /** Creates the /dev directory and [DEV_SYMLINKS] in the root filesystem; leaves alone what is already correct. Through the gate: if dev has been replaced with a link, nothing gets created outside. */
    fun prepareRootfsDev(rootfs: File, gate: WorkspaceFileGate) {
        for ((name, target) in DEV_SYMLINKS) gate.symlink(rootfs, "dev/$name", target)
    }
}
