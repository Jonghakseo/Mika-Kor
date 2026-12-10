// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.shell

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import java.util.concurrent.CopyOnWriteArrayList
import com.wangzan101.mika.shell.ShellProbeActivity
import com.wangzan101.mika.cap.phone.a11y.DeviceSupport
import com.wangzan101.mika.core.tool.LinkPolicy

/** One record sent by the probe page. */
data class ProbeEvent(
    val kind: String,
    val display: Int,
    val task: Int,
    val pid: Int,
    val action: Int,
    val x: Int,
    val y: Int,
    val keyCode: Int,
)

/** Receives the broadcasts of [ShellProbeActivity] in the Mika process. Close it when done. */
class ShellProbe(private val context: Context) : AutoCloseable {
    private val events = CopyOnWriteArrayList<ProbeEvent>()
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            events += ProbeEvent(
                kind = i.getStringExtra(KIND).orEmpty(),
                display = i.getIntExtra(DISPLAY, -1),
                task = i.getIntExtra(TASK, -1),
                pid = i.getIntExtra(PID, -1),
                action = i.getIntExtra(ACTION, -1),
                x = i.getIntExtra(X, -1),
                y = i.getIntExtra(Y, -1),
                keyCode = i.getIntExtra(KEY_CODE, -1),
            )
        }
    }

    init {
        val filter = IntentFilter(BROADCAST)
        // Broadcasts come from the shell process, so they must be receivable from outside
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
    }

    fun all(): List<ProbeEvent> = events.toList()

    /** Wait for the latest record that matches; return null on timeout. */
    fun await(timeoutMs: Long = 10_000, match: (ProbeEvent) -> Boolean): ProbeEvent? {
        val end = System.currentTimeMillis() + timeoutMs
        while (true) {
            events.lastOrNull(match)?.let { return it }
            if (System.currentTimeMillis() >= end) return null
            Thread.sleep(50)
        }
    }

    fun clear() = events.clear()

    override fun close() {
        runCatching { context.unregisterReceiver(receiver) }
    }

    companion object {
        const val BROADCAST = ShellProbeActivity.BROADCAST
        val COMPONENT get() = "${DeviceSupport.TEST_PACKAGE}/com.wangzan101.mika.shell.ShellProbeActivity"
        /**
         * The link the probe page handles (the manifest only matches the scheme). Another copy of the test package installed side by side (.dev.test from `-PdevInstall`) handles it too,
         * so without a specified app the shell gets two candidates, the system asks "Open with", and the probe page does not start: to open it, pass [DeviceSupport.TEST_PACKAGE].
         */
        const val LINK = "mika-parity://probe"

        /**
         * Links the shell should refuse: one for each scheme [LinkPolicy] blocks, plus a web link with no app specified.
         * Generated from [LinkPolicy], not written out again in the test; communication links such as phone and SMS are allowed and are not included.
         */
        val REFUSED_LINKS: List<String> get() =
            LinkPolicy.BLOCKED_SCHEMES.sorted().map { "$it:mika-refused" } + "https://example.com/"

        const val RESUMED = ShellProbeActivity.RESUMED
        const val FOCUSED = ShellProbeActivity.FOCUSED
        const val TOUCH = ShellProbeActivity.TOUCH
        const val KEY = ShellProbeActivity.KEY

        private const val KIND = ShellProbeActivity.KIND
        private const val DISPLAY = ShellProbeActivity.DISPLAY
        private const val TASK = ShellProbeActivity.TASK
        private const val PID = ShellProbeActivity.PID
        private const val ACTION = ShellProbeActivity.ACTION
        private const val X = ShellProbeActivity.X
        private const val Y = ShellProbeActivity.Y
        private const val KEY_CODE = ShellProbeActivity.KEY_CODE
    }
}
