// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

/**
 * SSE framing: lines are fed in one by one, `data:` lines are accumulated, and on a blank line they are joined into one event and handed out; other fields (event:, id:, comments) are ignored.
 * Shared by streaming reads and the "whole reply is actually SSE" case.
 * An event whose data is blank (some gateways keep the stream alive with empty `data:` lines) is not handed out: it carries no content, no protocol has events with an empty payload,
 * and handing it downstream would only be parsed as bad JSON and break the whole reply.
 */
internal class SseFramer {
    private val data = mutableListOf<String>()

    /** Feed one line; returns the event when this line ends one, otherwise null. */
    fun feed(line: String): String? = when {
        line.isEmpty() -> flush()
        isData(line) -> { data += line.removePrefix("data:").removePrefix(" "); null }
        else -> null
    }

    /** Hand out the event that hasn't met a blank line yet (called when the stream ends); null when there is none or its data is blank. */
    fun flush(): String? {
        if (data.isEmpty()) return null
        val event = data.joinToString("\n")
        data.clear()
        return event.takeIf { it.isNotBlank() }
    }

    companion object {
        /** This line delivers data (the `data:` field); comments, event / id / retry and blank lines are only the stream's framing and carry no content. */
        fun isData(line: String): Boolean = line.startsWith("data:")
    }
}
