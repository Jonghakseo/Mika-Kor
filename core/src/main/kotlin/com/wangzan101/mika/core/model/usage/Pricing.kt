// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model.usage

import com.wangzan101.mika.core.model.Usage
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames
import okhttp3.OkHttpClient
import java.math.BigDecimal
import java.time.Instant

/**
 * Cost estimate for one task: [min]–[max] in [currency] at full precision (a range when the time window is uncertain); amounts are empty when there is no call that can be estimated;
 * [partial]: some calls were not counted (no usage reported, model not in the price list, the provider has no price list...).
 * Old records have only DeepSeek amounts in CNY (minCny / maxCny), still read as before.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class TaskCost(
    @JsonNames("minCny") val min: String? = null,
    @JsonNames("maxCny") val max: String? = null,
    val partial: Boolean = false,
    val currency: String = "CNY",
)

/** Price per million tokens: cache-hit input, cache-miss input, output. */
data class Rates(val hit: BigDecimal, val miss: BigDecimal, val output: BigDecimal) {
    fun cost(hitTokens: Long, missTokens: Long, outputTokens: Long): BigDecimal =
        (hit * hitTokens.toBigDecimal() + miss * missTokens.toBigDecimal() + output * outputTokens.toBigDecimal()).movePointLeft(6)
}

/** A price list: the possible lowest and highest prices of a model in a time window ([Tariff.bucket]); null if the model is not listed. */
fun interface PriceTable {
    fun rates(model: String, bucket: Int): Pair<Rates, Rates>?
}

/**
 * How one provider prices: which API URLs it recognizes, which currency, which pricing window the call time falls into (same price range within a window), where the price list comes from.
 * For a new provider, add an implementation and register it in [Tariffs.all].
 */
interface Tariff {
    val id: String
    val currency: String
    /** [baseUrl] is this provider's official API (only official URLs count: resellers price differently). */
    fun matches(baseUrl: String): Boolean
    fun bucket(time: Instant): Int = 0
    /** Source of the price list; null when it can't be read. */
    fun source(http: OkHttpClient): PriceSource
}

fun interface PriceSource {
    suspend fun table(): PriceTable?
}

/**
 * 한국향 포크: 원본의 하나뿐이던 요금표(중국 서비스의 것)를 뺐다. 지금은 등록된 요금표가 없어서 어느 호출도 값이 매겨지지 않고,
 * 설정의 「작업 비용 표시」 항목도 보이지 않는다. 틀([Tariff], [RunCost])은 남겨 두었으니 요금표를 여기에 등록하면 다시 쓸 수 있다.
 */
object Tariffs {
    val all: List<Tariff> = emptyList()

    /** 값을 매길 수 있는 서비스가 하나라도 있는가. 없으면 비용 표시 설정을 화면에 내지 않는다. */
    val supported: Boolean get() = all.isNotEmpty()

    fun forEndpoint(baseUrl: String): Tariff? = all.firstOrNull { it.matches(baseUrl) }
}

/** Sources of each provider's price list, one set per process (each cached separately). */
class PriceBook(http: OkHttpClient) {
    private val sources = Tariffs.all.associate { it.id to it.source(http) }

    suspend fun table(tariffId: String): PriceTable? = sources[tariffId]?.table()
}

/** Usage of one task: only counts accumulated by pricing, model and time window; no per-call data is kept for long tasks. */
class RunCost {
    private data class Key(val tariff: String, val model: String, val bucket: Int)
    private data class Tokens(var hit: Long = 0, var miss: Long = 0, var output: Long = 0)
    private val calls = mutableMapOf<Key, Tokens>()
    private var currency: String? = null
    private val tariffs = linkedSetOf<String>()
    private var partial = false

    /** [tariff] null: this call's provider has no price list; recorded as not counted. */
    @Synchronized
    internal fun add(tariff: Tariff?, model: String, time: Instant, usage: Usage?, httpAttempts: Int) {
        if (httpAttempts <= 0) return
        if (tariff == null) {
            partial = true
            return
        }
        // A task is totaled in one currency only; calls in other currencies are treated as left out
        if (currency != null && currency != tariff.currency) {
            partial = true
            return
        }
        currency = tariff.currency
        tariffs += tariff.id
        if (httpAttempts > 1) partial = true
        if (usage == null || usage.outputTokens < 0 || usage.cachedInputTokens !in 0..usage.inputTokens) {
            partial = true
            return
        }
        val tokens = calls.getOrPut(Key(tariff.id, model, tariff.bucket(time))) { Tokens() }
        tokens.hit += usage.cachedInputTokens.toLong()
        tokens.miss += (usage.inputTokens - usage.cachedInputTokens).toLong()
        tokens.output += usage.outputTokens.toLong()
    }

    /** Pricing schemes that have counted usage (their price lists need to be fetched). */
    @Synchronized
    fun tariffsWithUsage(): Set<String> = calls.keys.mapTo(linkedSetOf()) { it.tariff }

    /** [tables]: pricing → price list (null if it couldn't be fetched). Null if no provider with a price list was used. */
    @Synchronized
    fun estimate(tables: Map<String, PriceTable?>): TaskCost? {
        val unit = currency ?: return null
        var low: BigDecimal? = null
        var high: BigDecimal? = null
        var incomplete = partial
        for ((key, tokens) in calls) {
            val rates = tables[key.tariff]?.rates(key.model, key.bucket)
            if (rates == null) {
                incomplete = true
                continue
            }
            val a = rates.first.cost(tokens.hit, tokens.miss, tokens.output)
            val b = rates.second.cost(tokens.hit, tokens.miss, tokens.output)
            low = (low ?: BigDecimal.ZERO) + minOf(a, b)
            high = (high ?: BigDecimal.ZERO) + maxOf(a, b)
        }
        return TaskCost(low?.stripTrailingZeros()?.toPlainString(), high?.stripTrailingZeros()?.toPlainString(), incomplete, unit)
    }
}
