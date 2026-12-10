// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.export

import com.wangzan101.mika.core.export.ExportWarning
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** A text preview returns the content directly; an HTML preview hands ownership of this staging directory to the caller. */
sealed interface ExportPreview {
    val warnings: List<ExportWarning>

    data class Text(
        val formatId: String,
        val text: String,
        override val warnings: List<ExportWarning>,
        val truncated: Boolean = false,
    ) : ExportPreview

    data class Html(
        val directory: File,
        val entry: String,
        override val warnings: List<ExportWarning>,
    ) : ExportPreview {
        private val released = AtomicBoolean(false)

        /** Called when closing the preview or leaving the panel; releasing twice does not wrongly delete a later preview's directory. */
        fun release() {
            if (released.compareAndSet(false, true)) directory.deleteRecursively()
        }
    }
}
