// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model.usage

import com.wangzan101.mika.core.model.HttpSupport
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.model.headerOrReject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.math.BigDecimal
import java.util.concurrent.TimeUnit

/** The query URL is fixed to the official service; the Base URL in the configuration is only used to choose the provider. */
enum class AllowanceSource(internal val url: String) {
    // 한국향 포크: 원본에 있던 중국 서비스 세 곳의 잔액 조회는 그 프리셋과 함께 뺐다
    OpenRouter("https://openrouter.ai/api/v1/key"),
}

data class AllowanceMoney(val amount: BigDecimal, val currency: String)

sealed interface ProviderAllowance {
    data class Balance(val amounts: List<AllowanceMoney>) : ProviderAllowance

    /** remaining null means this key has no spending limit configured. */
    data class KeyLimit(val remaining: AllowanceMoney?, val reset: ResetPeriod? = null) : ProviderAllowance
}

enum class ResetPeriod { Daily, Weekly, Monthly }

class ProviderAllowanceClient(http: OkHttpClient) {
    private val http = http.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(10, TimeUnit.SECONDS)
        .build()

    suspend fun query(source: AllowanceSource, apiKey: String): ProviderAllowance {
        val request = Request.Builder().url(source.url).headerOrReject("Authorization", "Bearer $apiKey").build()
        val response = HttpSupport.execute(http, request)
        when (response.status) {
            401, 403 -> throw ModelError.Auth()
            429 -> throw ModelError.RateLimited(HttpSupport.retryAfterMs(response.retryAfter))
            !in 200..299 -> throw ModelError.Server(response.status)
        }
        val root = try {
            Json.parseToJsonElement(response.body) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        } ?: throw ModelError.BadResponse()
        return when (source) {
            AllowanceSource.OpenRouter -> openRouter(root.data())
        }
    }

    private fun openRouter(data: JsonObject): ProviderAllowance.KeyLimit {
        if (data["limit"] == JsonNull) return ProviderAllowance.KeyLimit(null)
        val remaining = AllowanceMoney(data.amount("limit_remaining"), "USD")
        val period = when (data.text("limit_reset")) {
            "daily" -> ResetPeriod.Daily
            "weekly" -> ResetPeriod.Weekly
            "monthly" -> ResetPeriod.Monthly
            else -> null
        }
        return ProviderAllowance.KeyLimit(remaining, period)
    }

    private fun JsonObject.data(): JsonObject = get("data") as? JsonObject ?: throw ModelError.BadResponse()

    private fun JsonObject.text(name: String): String? = (get(name) as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.amount(name: String): BigDecimal = text(name)?.toBigDecimalOrNull()
        ?: throw ModelError.BadResponse()
}
