// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.device.shell

/**
 * The local abstract socket of the WebView debugging interface: one per process with debugging on, named `webview_devtools_remote_<pid>`.
 * When the built-in helper connects on our behalf it only accepts names of this form, and the pid must belong to Mika's uid.
 */
object DevtoolsSocket {
    private const val PREFIX = "webview_devtools_remote_"
    private val NAME = Regex("""webview_devtools_remote_([1-9][0-9]{0,9})""")

    fun name(pid: Int): String = "$PREFIX$pid"

    /** The pid in the name; returns null if the name isn't of this form (extra prefix or suffix, leading zeros, out of range). */
    fun pidOf(name: String): Int? = NAME.matchEntire(name)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }

    /** The real uid in `/proc/<pid>/status` (first column of the Uid line); returns null if there is no such line. */
    fun procUid(status: String): Int? =
        status.lineSequence().firstOrNull { it.startsWith("Uid:") }
            ?.removePrefix("Uid:")?.trim()?.split(Regex("\\s+"))?.firstOrNull()?.toIntOrNull()
}
