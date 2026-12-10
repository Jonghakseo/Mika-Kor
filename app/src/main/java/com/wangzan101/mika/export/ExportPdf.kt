// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.export

import android.app.Activity
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintManager

/**
 * Export PDF: put this HTML export (attachments and screenshots are all in the staging directory) into a hidden WebView, lay it out and hand it to system printing,
 * where the user picks "Save as PDF" in the system print UI. System printing and "Save as PDF" come with Android and exist on every phone, so no separate PDF library is needed.
 * After the print UI closes (saved or cancelled), the WebView and staging directory are released.
 */
internal object ExportPdf {
    fun print(activity: Activity, preview: ExportPreview.Html, jobName: String) {
        var session: HtmlPreviewSession? = null
        session = HtmlPreviewSession(activity, preview) { webView ->
            val inner = webView.createPrintDocumentAdapter(jobName)
            val adapter = object : PrintDocumentAdapter() {
                override fun onStart() = inner.onStart()

                override fun onLayout(
                    oldAttributes: PrintAttributes?,
                    newAttributes: PrintAttributes,
                    cancellationSignal: CancellationSignal?,
                    callback: LayoutResultCallback,
                    extras: Bundle?,
                ) = inner.onLayout(oldAttributes, newAttributes, cancellationSignal, callback, extras)

                override fun onWrite(
                    pages: Array<out PageRange>,
                    destination: ParcelFileDescriptor,
                    cancellationSignal: CancellationSignal?,
                    callback: WriteResultCallback,
                ) = inner.onWrite(pages, destination, cancellationSignal, callback)

                override fun onFinish() {
                    inner.onFinish()
                    session?.release()
                }
            }
            activity.getSystemService(PrintManager::class.java)
                .print(jobName, adapter, PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4).build())
        }
    }
}
