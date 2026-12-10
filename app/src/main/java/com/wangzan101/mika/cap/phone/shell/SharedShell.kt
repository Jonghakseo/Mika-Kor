// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.shell

import android.os.Handler
import android.os.Looper

/**
 * One shell connection shared within the process, bound/unbound by reference count; one instance is created by [com.wangzan101.mika.cap.phone.PhoneServices].
 * Unbinding undoes the virtual displays and other changes on the shell side, so tasks and startup recovery can't each bind their own and unbind it on their own. [create] builds the connection on first use.
 */
class SharedShell(private val create: () -> ShellBinding) {
    private var connection: ShellBinding? = null
    private var users = 0
    private val main = Handler(Looper.getMainLooper())

    @Synchronized
    fun acquire(): ShellBinding {
        val c = connection ?: create().also { connection = it }
        if (users++ == 0) onMain { c.bind() }
        return c
    }

    @Synchronized
    fun release() {
        check(users > 0) { "release without acquire" }
        if (--users == 0) {
            val c = connection
            onMain { synchronized(this) { if (users == 0) c?.unbind() } }
        }
    }

    /** "Reconnect": when bound but there is no helper, asks the watchdog to start one again right away; when nobody is bound, does nothing. */
    @Synchronized
    fun reconnect() {
        connection?.takeIf { users > 0 }?.reconnect()
    }

    // Binding/unbinding always happens on the main thread, so it doesn't interleave with connection callbacks
    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }
}
