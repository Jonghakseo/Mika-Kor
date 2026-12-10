// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

import com.wangzan101.mika.core.net.ProxyFailure

sealed class ModelError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class Auth : ModelError("API Key 无效或没有权限")
    /**
     * The request header value contains characters OkHttp rejects (newlines, other control characters, non-ASCII). Thrown before calling `header()`,
     * so that [IllegalArgumentException] doesn't kill the process while the Request is built. The message doesn't carry the header's raw text, so the key doesn't end up in logs.
     * [header] is only the header's name.
     */
    class IllegalHeader(val header: String) : ModelError("请求头含有无法使用的字符")
    class QuotaExceeded : ModelError("额度已用完")
    /** The reported usage of this task has reached the budget; no more finishing or retry requests are made. */
    class TaskBudgetExceeded(val limit: Long, val used: Long) : ModelError("本任务的 Token 预算已用完")
    /** This provider's usage reported locally today has reached the budget; [providerName] is only used to tell the user which provider it is. */
    class DailyBudgetExceeded(
        val providerName: String, val limit: Long, val used: Long, val providerId: String? = null,
    ) : ModelError("服务商今日的 Token 预算已用完")
    /**
     * Proactive's reported usage today (local calendar day, all providers combined) has reached its own budget; no request is sent.
     * When [byCalls] is true, the request-count limit was hit and [limit], [used] are counts; otherwise they are tokens.
     * Only occurs in Proactive's background calls; the caller should stop quietly and not report it as a failure of a user task. See [com.wangzan101.mika.core.model.usage.ProactiveBudget].
     */
    class ProactiveBudgetExceeded(val limit: Long, val used: Long, val byCalls: Boolean = false) : ModelError("主动能力今日的预算已用完")
    class RateLimited(val retryAfterMs: Long?) : ModelError("请求太频繁,请稍后再试")
    class ContextTooLong : ModelError("对话内容超出模型上下文长度")
    /**
     * The provider has no such model (or the address is wrong and the requested API doesn't exist); [model] is the requested model name, empty when unknown.
     * [detail] is the verbatim message (clipped) from the server's JSON error, empty when there is none: gateways and relay services also use 404 for other situations (such as none of their upstream models being available right now),
     * and only the verbatim message tells which one it is.
     */
    class ModelNotFound(val model: String = "", val detail: String = "") :
        ModelError(if (model.isEmpty()) "找不到该模型" else "找不到模型「$model」")
    /**
     * The provider has this model, but this account can't use it (not activated, no permission, not purchased); [detail] is the server's verbatim message (clipped), empty when there is none.
     * Only switching to another model or activating it in the provider's console helps; retrying is useless. See [ModelAccessErrors].
     * [status] is the HTTP status returned upstream (0 when unknown): 429 means this account's quota on this model is zero, 403 means this account hasn't activated it or has no permission.
     * Both are per account, so another key of the same provider (possibly another account) might work; see [keyRejectionOf].
     */
    class ModelNotAvailable(val model: String = "", val detail: String = "", val status: Int = 0) :
        ModelError(if (model.isEmpty()) "这个账号用不了该模型(没开通或没权限)" else "这个账号用不了模型「$model」(没开通或没权限)")
    /** The server says outright that this model doesn't support tool calling (requests with tools are rejected). Mika works through tools, so it can't be the main model. */
    class ToolsUnsupported(val model: String = "") :
        ModelError(if (model.isEmpty()) "该模型不支持调用工具" else "模型「$model」不支持调用工具")
    class Network(cause: Throwable? = null) : ModelError("网络连接失败", cause)
    /**
     * An error in the proxy leg when going through a network proxy (the proxy can't be reached, or it rejected the username and password), not a provider problem. See [com.wangzan101.mika.core.net.NetProxy].
     */
    class Proxy(val failure: ProxyFailure, cause: Throwable? = null) : ModelError(
        when (failure) {
            ProxyFailure.Unreachable -> "连不上网络代理"
            ProxyFailure.AuthFailed -> "网络代理拒绝了账号或密码"
        },
        cause,
    )
    /**
     * The connection closed before the streaming reply finished (no end marker and no finish reason): most likely a gateway or proxy on the way cut it on idle timeout, or the network switched.
     * The reply is incomplete and unusable; resending the same request usually works; it has nothing to do with the API configuration.
     */
    class StreamCut : ModelError("回复还没传完,连接就被断开了")
    /** [detail] keeps the provider's verbatim error message: the classification is Server and goes through switching; the verbatim message is for diagnostics such as connection probes (MK-1 batch 2). */
    class Server(val status: Int, val detail: String? = null) : ModelError(
        "模型服务出错(HTTP $status)" + (detail?.takeIf { it.isNotBlank() }?.let { ":" + it.take(200) } ?: ""),
    )
    class ContentRefused : ModelError("模型拒绝处理该内容")
    /** The server explicitly rejected the thinking-effort parameter: keep the server's verbatim message and guide the user to change the level; must not be misreported as an address or API error. */
    class ReasoningEffortRejected(val detail: String) : ModelError("模型不接受所选的思考强度")
    class ServiceTierRejected(val detail: String) : ModelError("OpenAI 不接受所选的响应速度")
    /** The allowance the ChatGPT plan gives other apps has hit its limit: no retry; wait for the allowance to recover or switch models. */
    class ChatGptLimitReached : ModelError("ChatGPT 额度用完了")
    /** This ChatGPT account can't use its plan allowance in other apps (the plan doesn't qualify, or region or account policy doesn't allow it): no retry. */
    class ChatGptNotEligible(val detail: String = "") :
        ModelError(if (detail.isEmpty()) "这个账号不能在其他 App 里用 ChatGPT 额度" else "这个账号不能在其他 App 里用 ChatGPT 额度: $detail")
    /** The sign-in has expired (refreshing the token was rejected, or the user disconnected this app in their account) and the user must sign in again. [account] is whose sign-in it is (the name shown in the UI). */
    class SignInExpired(val account: String = "ChatGPT") : ModelError("登录已失效,请重新登录")
    /**
     * An API signed in with an account (such as xAI) returned HTTP 403: the sign-in succeeded, but this subscription level can't call this API. No retry;
     * only this provider's API key works. [account] is which provider, [detail] is the server's verbatim message (clipped), empty when there is none.
     */
    class AccountPlanNotAllowed(val account: String, val detail: String = "") :
        ModelError("你的${account}订阅档位不能用这个接口")
    /**
     * The reply can't be understood. [inStream] true means the streaming reply broke midway (a frame isn't valid JSON, a successful response has no content, a tool-call stream lacks a name or ID):
     * occasional bad frames and empty streams from a relay or provider are temporary, like [StreamCut], and resending the same request usually works: retry on the same route, and switch to the fallback once retries are used up
     * (see [ModelErrors.streamFault]). A whole reply in the wrong format (non-streaming, or not an event stream at all) is deterministic and is not retried.
     */
    class BadResponse(val detail: String = "", cause: Throwable? = null, val inStream: Boolean = false) :
        ModelError(if (detail.isEmpty()) "模型返回了无法解析的内容" else "模型返回了无法解析的内容: $detail", cause) {
        /** The same error, recorded as having happened midway through a stream. */
        fun inStream(): BadResponse = if (inStream) this else BadResponse(detail, cause, inStream = true)
    }
    /**
     * The whole main model chain was tried and every model failed (MK-1 batch 2): [primary] is the main model's original error, and the failure message is based mainly on it;
     * [entries] records each model in the order tried (name, the error it hit), with the main model itself first. Task/daily budget errors are not wrapped in this layer and are passed on as is.
     */
    class ChainFailed(val primary: ModelError, val entries: List<Pair<String, ModelError>>) :
        ModelError(primary.message.orEmpty())

    /** No usable member in the model group: all disabled, capabilities don't match, in cooldown or over their limits. [detail] says which kind, without content. */
    class GroupUnavailable(val group: String = "", val detail: String = "") :
        ModelError(if (detail.isEmpty()) "模型组「$group」没有可用的模型" else "模型组「$group」没有可用的模型: $detail")

    /** All members of the model group have hit their limits. */
    class GroupExhausted(val group: String = "", val detail: String = "") :
        ModelError(if (detail.isEmpty()) "模型组「$group」的模型都达到限额" else "模型组「$group」的模型都达到限额: $detail")
}

/** Shared checks for error classification: which errors are temporary, so that sending the same request again a little later may work. */
object ModelErrors {
    fun transient(e: Throwable): Boolean = when (e) {
        is ModelError.RateLimited, is ModelError.Network -> true
        is ModelError.StreamCut, is ModelError.BadResponse -> streamFault(e)
        is ModelError.Server -> e.status in 500..599
        is ModelError.Proxy -> e.failure == ProxyFailure.Unreachable
        else -> false
    }

    /**
     * This streaming reply itself broke: it disconnected midway ([ModelError.StreamCut]), or unreadable content arrived midway ([ModelError.BadResponse.inStream]).
     * Retry, fallback and circuit breaking all treat these two as the same kind.
     */
    fun streamFault(e: Throwable): Boolean = e is ModelError.StreamCut || (e is ModelError.BadResponse && e.inStream)
}
