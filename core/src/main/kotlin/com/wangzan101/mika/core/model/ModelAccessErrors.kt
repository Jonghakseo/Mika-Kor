// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

import com.wangzan101.mika.core.net.str
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Shared by all adapters: when the error body of an HTTP 400 / 403 / 404 says "this model won't work", rather than that the key or the request itself is wrong, recognize which kind it is.
 * Providers differ in error format and wording; this only checks whether the body contains these kinds of phrases (case-insensitive):
 * - tool calling not supported ("does not support tools" "function calling is not supported" "不支持工具" (tools not supported) ...) -> [ModelError.ToolsUnsupported];
 * - this model can't go through the current API (the provider requires another API shape, such as "Model … must be called via /messages",
 *   "unsupported_model" ..., see [ENDPOINT_MISMATCH]) -> [ModelError.ModelNotAvailable], with the server's verbatim message:
 *   only another model or another API type works; handled like "this account can't use it", moving on to the next one;
 * - this account can't use this model ("not activated" "not authorized to access this model" "does not have access to the model"
 *   "Model.AccessDenied" "未开通" (not activated) "无权限" (no permission) ...), or this model has been retired ("no longer available" "has been retired"
 *   "model … is deprecated" "已下线" (retired) ...) -> [ModelError.ModelNotAvailable], with the server's verbatim message;
 * - no such model ("model_not_found" "model not found" "model does not exist" "not found for API version" "模型不存在" (model does not exist) ...)
 *   -> [ModelError.ModelNotFound], with the verbatim message from the JSON ([jsonDetail]).
 * A 404 that says neither of the first two kinds is handled by the caller as model-not-found as before (also with [jsonDetail]); null when nothing is recognized, and the caller handles it by status code. 401 is always a key problem and is not inspected.
 *
 * HTTP 429 is usually rate limiting or a used-up quota, handled by the caller; only when the body says this account's quota on this model is zero ("limit: 0"
 * "doesn't have a free quota tier" ..., see [QUOTA_ZERO]) does it count as this model being unusable, giving [ModelError.ModelNotAvailable]: no amount of waiting fixes it, only another model works.
 */
object ModelAccessErrors {
    private val json = Json { ignoreUnknownKeys = true }

    private val TOOLS_UNSUPPORTED = listOf(
        "does not support tools", "does not support tool", "doesn't support tools", "tools is not supported", "tools are not supported",
        "tool use is not supported", "tool calling is not supported", "function calling is not supported",
        "does not support function calling", "不支持工具", "不支持函数调用", "不支持 function call",
    )

    private val NOT_AVAILABLE = listOf(
        "not activated", "not been activated", "model.accessdenied", "model access denied", "accessdenied.unpurchased",
        "not authorized to access this model", "not authorized to use this model", "not authorized to access the model",
        "do not have access to the model", "does not have access to the model", "does not have access to model",
        "do not have access to model", "no access to model", "no permission to access the model", "no permission to use the model",
        "model_not_available", "model is not available", "model not available", "not available for your account",
        "is not available on", "not available on", "not allowed to access", "require_workers_paid",
        "has been deprecated", "was deprecated",
        "未开通", "没有开通", "尚未开通", "无权限", "没有权限使用", "无权访问", "无权使用",
        // Model has been retired
        "no longer available", "has been retired", "has been discontinued", "has been shut down",
        "已下线", "已停用", "已下架", "已停止服务",
    )

    /**
     * Phrases saying "this model can't go through this API": a provider splits its models by API shape (for example one model family is only served on `/messages`,
     * and calling it on the OpenAI-compatible path always gives 400 "must be called via /provider/v1/messages"); only another API type,
     * or the next model below, gets through. This is not a key, address or network problem; treat this model as unusable and move on to the next one.
     * Only counts when the error is about the model (see [aboutTheModel]): ones like "Your API key is not supported for this endpoint" are about the key,
     * and go to the caller to handle by status code as before (403 is a key problem, and the whole save is still blocked as before).
     */
    private val ENDPOINT_MISMATCH = listOf(
        "unsupported_model",
        "must be called via",
        "only supported in v1/",
        "not supported for this endpoint",
        "unsupported for this endpoint",
    )

    /** Says "model ... is deprecated / retired": deprecated alone may mean some parameter is deprecated; it only counts when tied to model. */
    private val MODEL_RETIRED = Regex("""\bmodels?\b[^;,\n]{0,80}?\b(?:is|has been|was)\s+(?:deprecated|retired)|\bdeprecated\s+models?\b""")

    /** A 429 saying this account's quota on this model is zero: finds `limit: 0`, `"quotaValue": "0"`, or says outright that there is no free quota tier. */
    private val QUOTA_ZERO = Regex(
        """\blimit\s*:\s*0(?![\d.])|"quotavalue"\s*:\s*"?0"?\s*[,}]|(?:doesn't|does not|don't|do not) have (?:a |any )?free quota tier|has no free quota tier""",
    )

    private val NOT_FOUND = listOf(
        "model_not_found", "model not found", "model does not exist", "model not exist", "no such model", "unknown model",
        "not found for api version", "模型不存在", "找不到模型",
    )

    /** [model] is the requested model name. */
    fun of(status: Int, body: String, model: String): ModelError? {
        val lower = body.lowercase()
        if (status == 429) return if (QUOTA_ZERO.containsMatchIn(lower)) ModelError.ModelNotAvailable(model, detail(body), status) else null
        if (status != 400 && status != 403 && status != 404) return null
        return when {
            TOOLS_UNSUPPORTED.any { it in lower } -> ModelError.ToolsUnsupported(model)
            ENDPOINT_MISMATCH.any { it in lower } && aboutTheModel(lower, body, model) -> ModelError.ModelNotAvailable(model, detail(body), status)
            NOT_AVAILABLE.any { it in lower } || MODEL_RETIRED.containsMatchIn(lower) -> ModelError.ModelNotAvailable(model, detail(body), status)
            status != 404 && NOT_FOUND.any { it in lower } -> ModelError.ModelNotFound(model, jsonDetail(body))
            else -> null
        }
    }

    /** The error is about the model itself: it mentions model (including `unsupported_model`, `"param":"model"`), or the verbatim message directly names the requested model. */
    private fun aboutTheModel(lower: String, body: String, model: String): Boolean =
        "model" in lower || (model.isNotBlank() && model.lowercase() in (said(body) ?: body).lowercase())

    /** The server's verbatim message: the one in the JSON ([said]), or the whole body when it is not JSON; clipped when too long ([clip]). */
    internal fun detail(body: String): String = clip(said(body) ?: body)

    /** Like [detail], but only the verbatim message in the JSON: empty when the body is not JSON (an HTML page returned by a reverse proxy when the address is wrong, empty content). */
    internal fun jsonDetail(body: String): String = said(body)?.let(::clip).orEmpty()

    /** Trim leading and trailing whitespace; when longer than [DETAIL_MAX] characters, clip and append "…" so it shows there is more. */
    internal fun clip(text: String): String =
        text.trim().let { if (it.length <= DETAIL_MAX) it else it.takeWhole(DETAIL_MAX).trimEnd() + "…" }

    /** `error.message`, `error` (when it is a string), `message`, `msg`, `detail` in the JSON object (some services return an array; take the first); null when none of them is present. */
    private fun said(body: String): String? {
        val parsed = runCatching { json.parseToJsonElement(body) }.getOrNull()
        val root = parsed as? JsonObject ?: (parsed as? JsonArray)?.firstOrNull() as? JsonObject
        val err = root?.get("error")
        val errorsArray = (root?.get("errors") as? JsonArray)?.firstOrNull() as? JsonObject
        return (err as? JsonObject)?.str("message") ?: (err as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            ?: errorsArray?.str("message")
            ?: root?.str("message") ?: root?.str("msg") ?: root?.str("detail")
    }


    private const val DETAIL_MAX = 160
}
