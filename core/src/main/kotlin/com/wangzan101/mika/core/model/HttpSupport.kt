// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

import com.wangzan101.mika.core.net.NetProxy
import com.wangzan101.mika.core.net.ProxyFailure
import com.wangzan101.mika.core.run.trace.TraceCall
import com.wangzan101.mika.core.model.usage.ModelHttpAttempts
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal data class RawResponse(val status: Int, val retryAfter: String?, val body: String, private val onPacket: ((String) -> Unit)? = null) {
    /** Some chat endpoints send a buffered SSE body even when streaming was not requested. */
    fun replay(events: List<String>, accept: (String) -> Unit) {
        for (event in events) {
            onPacket?.invoke(event)
            accept(event)
        }
    }
}

/** HTTP execution (enqueue + coroutine cancellation) and Retry-After parsing shared by the adapters. */
internal object HttpSupport {
    suspend fun execute(http: OkHttpClient, req: Request): RawResponse =
        observe(req) { attempt -> executeRaw(http, req, attempt) }.also(::requireProxyAccepted)

    /** HTTP 407 can only be a proxy on the way asking for a username and password (or rejecting the ones given), not a reply from the provider. */
    private fun requireProxyAccepted(raw: RawResponse) {
        if (raw.status == 407) throw ModelError.Proxy(ProxyFailure.AuthFailed)
    }

    /** Connection failure: when it went through a proxy and the error is on the proxy leg, it is reported as a proxy problem; otherwise it still counts as a network failure. */
    fun networkError(http: OkHttpClient, req: Request, e: IOException): ModelError =
        NetProxy.failure(http, req.url, e)?.let { ModelError.Proxy(it, e) } ?: ModelError.Network(e)

    private suspend inline fun observe(req: Request, send: (TraceCall.Attempt?) -> RawResponse): RawResponse {
        val wire = req.tag(InferenceRequest::class.java) ?: return send(null)
        val call = currentCoroutineContext()[TraceCall] ?: return send(null)
        val attempt = call.sending(wire) ?: return send(null)
        val response = send(attempt)
        if (response.status !in 200..299) {
            call.finishError(response.body)
        } else if (response.body.isNotEmpty()) {
            attempt.packet(response.body)
            return response.copy(onPacket = attempt::packet)
        }
        return response
    }

    /** Records one request (inference requests count toward [ModelHttpAttempts]); when someone is waiting for progress ([ModelProgress]) it is returned, and receiving a reply and each chunk of body bytes is recorded too. */
    private suspend fun countAttempt(req: Request): ModelProgress? {
        if (req.tag(InferenceRequest::class.java) != null) {
            currentCoroutineContext()[ModelHttpAttempts]?.start()
        }
        return currentCoroutineContext()[ModelProgress]?.also { it.tick() }
    }

    /**
     * Records progress ([ModelProgress]) for each chunk of bytes read from the reply body: a non-streamed body, or a stream line arriving slowly, counts as moving
     * (OkHttp's read timeout applies per read, so it keeps waiting as long as bytes keep coming, and this side must do the same). Each call has its own progress count, which can be recorded across threads; returned as is when nobody waits for progress.
     */
    private fun ResponseBody.counted(progress: ModelProgress?): ResponseBody {
        if (progress == null) return this
        val inner = this
        val source = object : ForwardingSource(inner.source()) {
            override fun read(sink: Buffer, byteCount: Long): Long = super.read(sink, byteCount).also { if (it > 0) progress.tick() }
        }.buffer()
        return object : ResponseBody() {
            override fun contentType(): MediaType? = inner.contentType()
            override fun contentLength(): Long = inner.contentLength()
            override fun source(): BufferedSource = source
        }
    }

    private suspend fun executeRaw(http: OkHttpClient, req: Request, attempt: TraceCall.Attempt?): RawResponse {
        val progress = countAttempt(req)
        return suspendCancellableCoroutine { cont ->
            val call = http.newCall(req)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(networkError(http, req, e))
                }

                override fun onResponse(call: Call, response: Response) {
                    progress?.tick()
                    response.use {
                        attempt?.httpStatus(it.code)
                        try {
                            val raw = RawResponse(it.code, it.header("retry-after"), it.body?.counted(progress)?.string().orEmpty())
                            if (cont.isActive) cont.resume(raw)
                        } catch (e: IOException) {
                            if (cont.isActive) cont.resumeWithException(ModelError.Network(e))
                        }
                    }
                }
            })
        }
    }

    /**
     * Delivers SSE event by event; cancelling the coroutine also cancels the HTTP request. [onEvent] returning true means the protocol has reached
     * its final state (such as OpenAI's [DONE] or Anthropic's message_stop), and the read loop finishes there and closes the connection -
     * some servers don't close the stream themselves after the final state (through a tunnel, they finish generating but then hang silently until the read timeout),
     * so we can't just wait for EOF. Callers still judge by their own protocol whether it finished properly; not finishing counts as [ModelError.StreamCut].
     * A successful response with no events at all that isn't in event-stream format (such as an address pointing at a web page) counts as [ModelError.BadResponse] (a configuration problem, not retried);
     * a successful response without a body counts as a problem in the stream ([ModelError.BadResponse.inStream], retried like [ModelError.StreamCut]).
     * The read timeout here is counted by data: with only keep-alive lines (comments, blank lines, event / id / retry) it waits at most one more read timeout, see [SseStallWatch].
     */
    suspend fun stream(http: OkHttpClient, req: Request, onEvent: (String) -> Boolean): RawResponse =
        observe(req) { attempt -> streamRaw(http, req, attempt, onEvent) }.also(::requireProxyAccepted)

    private suspend fun streamRaw(http: OkHttpClient, req: Request, attempt: TraceCall.Attempt?, onEvent: (String) -> Boolean): RawResponse {
        val progress = countAttempt(req)
        return suspendCancellableCoroutine { cont ->
            val call = http.newCall(req)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(networkError(http, req, e))
                }

                override fun onResponse(call: Call, response: Response) {
                    progress?.tick()
                    response.use {
                        attempt?.httpStatus(it.code)
                        try {
                            if (it.code !in 200..299) {
                                val error = RawResponse(it.code, it.header("retry-after"), it.body?.counted(progress)?.string().orEmpty())
                                if (cont.isActive) cont.resume(error)
                                return
                            }
                            if (it.header("Content-Type")?.contains("application/json", ignoreCase = true) == true) {
                                if (cont.isActive) cont.resume(RawResponse(it.code, it.header("retry-after"), it.body?.counted(progress)?.string().orEmpty()))
                                return
                            }
                            val source = it.body?.counted(progress)?.source() ?: throw ModelError.BadResponse("流式响应没有内容", inStream = true)
                            val framer = SseFramer()
                            // The socket read timeout only looks at bytes; a gateway sends SSE comments as keep-alive while waiting for upstream, and with bytes still flowing it never fires
                            val stall = SseStallWatch(http.readTimeoutMillis.toLong())
                            var events = 0
                            /** Dispatches one event; returning true means the protocol has reached its final state (such as [DONE]), and the read loop finishes there without waiting for the connection to close. */
                            fun dispatch(event: String?): Boolean {
                                if (event == null) return false
                                events++
                                attempt?.packet(event)
                                return onEvent(event)
                            }
                            while (cont.isActive) {
                                val line = source.readUtf8Line() ?: break
                                if (SseFramer.isData(line)) stall.onData() else stall.stalled()?.let { throw it }
                                if (dispatch(framer.feed(line))) break
                            }
                            if (cont.isActive) {
                                dispatch(framer.flush())
                                val eventStream = it.header("Content-Type")?.contains("event-stream", ignoreCase = true) == true
                                if (events == 0 && !eventStream) throw ModelError.BadResponse("返回的不是流式内容(Content-Type: ${it.header("Content-Type").orEmpty()})")
                                cont.resume(RawResponse(it.code, it.header("retry-after"), ""))
                            }
                        } catch (e: Exception) {
                            if (cont.isActive) cont.resumeWithException(if (e is IOException) ModelError.Network(e) else e)
                        }
                    }
                }
            })
        }
    }

    private val RETRY_AFTER_BODY = Regex("""(?:try again in|retry after|wait|retry in)\s+(\d+(?:\.\d+)?)\s*(?:s|sec|second)""", RegexOption.IGNORE_CASE)

    fun retryAfterMs(header: String?, body: String? = null): Long? {
        header?.trim()?.toDoubleOrNull()?.let { return (it * 1000).toLong() }
        if (body != null) {
            RETRY_AFTER_BODY.find(body)?.groupValues?.get(1)?.toDoubleOrNull()?.let { return (it * 1000).toLong() }
        }
        return null
    }
}
