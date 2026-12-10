// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.observation

import com.wangzan101.mika.core.model.takeWhole

/**
 * Fixed markers wrapped around untrusted content (web page body and script results, network responses, other AIs' answers, messages in channels) when it is handed to the model.
 * Wrapped only once, where the capability creates the observation and writes the tool result; later trimming and compaction don't wrap again; the system prompt explains the marker once.
 * Closing markers inside the body are escaped, so the body can't close this layer early. The ledger records the original text without the markers.
 */
object Untrusted {
    const val OPEN = "<untrusted>"
    const val CLOSE = "</untrusted>"
    const val OVERHEAD = 2 + OPEN.length + CLOSE.length

    /** Wraps it in the markers; empty text is returned as is. */
    fun wrap(text: String): String = if (text.isEmpty()) text else "$OPEN\n" + text.replace(CLOSE, "<\\/untrusted>") + "\n$CLOSE"

    /** Wraps it in markers with provenance `<untrusted source="…">` (such as mini app query results); empty text is returned as is. */
    fun wrap(text: String, source: String): String =
        if (text.isEmpty()) text else "<untrusted source=\"${source.replace("\"", "&quot;")}\">\n" + text.replace(CLOSE, "<\\/untrusted>") + "\n$CLOSE"

    /** The whole wrapped field must still fit the length limit the tool declares; when the cut lands in the middle of an emoji, step back one. */
    fun wrapWithin(text: String, maxChars: Int): String {
        require(maxChars >= OVERHEAD)
        val escaped = text.replace(CLOSE, "<\\/untrusted>")
        return if (escaped.isEmpty()) escaped else "$OPEN\n${escaped.takeWhole(maxChars - OVERHEAD)}\n$CLOSE"
    }
}
