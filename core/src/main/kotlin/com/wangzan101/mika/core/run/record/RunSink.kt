// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.run.record

/** Receiver of the run record. Implementations swallow their own disk write errors: a failure to record must not affect the task. */
interface RunSink {
    fun event(e: RunEvent)

    /** [png] is the [mediaId]-th saved frame. */
    fun media(mediaId: Int, png: ByteArray) {}

    companion object {
        val NONE: RunSink = object : RunSink {
            override fun event(e: RunEvent) {}
        }
    }
}
