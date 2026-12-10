// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

import java.net.SocketTimeoutException

/**
 * The read timeout of a streaming reply counted by data, covering a kind of stall the socket read timeout can't catch (see [HttpSupport.stream]).
 * The socket read timeout only checks whether bytes arrive: when the server (or a gateway on the way) sends SSE comments as keep-alives while waiting on upstream, bytes keep coming and it never fires.
 * This records the time of the latest `data:` line; when other lines arrive later (comments, blank lines, event / id / retry), it compares, and past [limitMs] reports the same exception as a socket
 * read timeout, which the caller handles as a network timeout (retry, switch to the fallback).
 * [limitMs] is twice the read timeout rather than equal to it: gateways also send keep-alives while the model is thinking (OpenRouter's comments exist precisely so clients don't time out),
 * and reasoning models that think for a long time through such gateways must not be cut off. When the read timeout is 0 (not set), [limitMs] is also 0 and nothing is checked.
 * Pure logic: the time comes from [now] (monotonic, milliseconds), replaced with fixed values in tests.
 */
internal class SseStallWatch(
    readTimeoutMs: Long,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val limitMs = readTimeoutMs * KEEP_ALIVE_PATIENCE
    private val readTimeoutSec = readTimeoutMs / 1000
    private var lastDataAt = now()

    /** Call after reading a data line. */
    fun onData() {
        lastDataAt = now()
    }

    /** Call after reading a line that isn't data: returns the exception to throw when more than [limitMs] has passed since the last data line, otherwise null. */
    fun stalled(): SocketTimeoutException? {
        if (limitMs <= 0) return null
        val withoutDataMs = now() - lastDataAt
        if (withoutDataMs < limitMs) return null
        return SocketTimeoutException(
            "no SSE data for ${withoutDataMs / 1000} s (read timeout ${readTimeoutSec} s, keep-alive lines only)",
        )
    }

    private companion object {
        /** How many times the read timeout keep-alive lines can stretch the wait to at most. */
        const val KEEP_ALIVE_PATIENCE = 2L
    }
}
