// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model.usage

import com.wangzan101.mika.core.model.Usage
import com.wangzan101.mika.core.run.record.ConversationTokens
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.run.record.RunMetrics
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * 한국향 포크: 원본의 하나뿐이던 요금표(중국 서비스의 것)를 뺐다. 원본의 이 테스트는 그 요금표로 비용 계산을 봤다.
 * 계산의 일반 동작(구간이 갈리는 시간대의 범위, 값을 매기지 못한 호출의 표시)은 테스트 안의 가짜 요금표로 그대로 보고,
 * 그 서비스의 요금 페이지를 읽고 캐시하는 테스트는 구현과 함께 뺐다.
 */
class PricingTest {
    /** 가짜 요금표: UTC 01시대는 값이 두 가지일 수 있는 시간대(구간 1), 그 밖에는 한 가지(구간 0). */
    private object FakeTariff : Tariff {
        override val id = "fake"
        override val currency = "USD"
        override fun matches(baseUrl: String) = baseUrl == "https://priced.example/v1"
        override fun bucket(time: Instant) = if (time.atZone(java.time.ZoneOffset.UTC).hour == 1 && time.atZone(java.time.ZoneOffset.UTC).dayOfWeek.value <= 5) 1 else 0
        override fun source(http: OkHttpClient) = PriceSource { table }
    }

    @Test fun calculatesCachePricesAndOnlyShowsARangeInBucketsWithTwoPrices() {
        val usage = Usage(1_000_000, 1_000_000, 500_000)
        val cost = RunCost()
        // 월요일 01:00, 월요일 04:00, 일요일 01:00(UTC). 첫 호출만 값이 두 가지일 수 있는 시간대에 든다
        cost.add(FakeTariff, "model-a", Instant.parse("2026-11-02T01:00:00Z"), usage, 1)
        cost.add(FakeTariff, "model-a", Instant.parse("2026-11-02T04:00:00Z"), usage, 1)
        cost.add(FakeTariff, "model-a", Instant.parse("2026-11-01T01:00:00Z"), usage, 1)
        assertEquals(setOf("fake"), cost.tariffsWithUsage())
        assertEquals(TaskCost("12", "16", currency = "USD"), cost.estimate(mapOf("fake" to table)))
    }

    @Test fun marksUnpricedRequestsAndMissingUsageWithoutCountingThemAsFree() {
        val tables = mapOf("fake" to table)
        val cost = RunCost()
        // Provider without a price list: no cost computed, and not treated as free either
        cost.add(null, "gpt-x", time, Usage(100, 100), 1)
        assertNull(cost.estimate(tables))
        cost.add(FakeTariff, "model-unknown", time, Usage(100, 100), 1)
        assertEquals(TaskCost(partial = true, currency = "USD"), cost.estimate(tables))
        cost.add(FakeTariff, "model-a", time, Usage(1_000_000, 1_000_000, 500_000), 2)
        cost.add(FakeTariff, "model-a", time, null, 1)
        assertEquals(TaskCost("4", "4", partial = true, currency = "USD"), cost.estimate(tables))
        assertEquals(TaskCost(partial = true, currency = "USD"), cost.estimate(mapOf("fake" to null)))
    }

    /** 등록된 요금표가 없다: 어느 주소도 값이 매겨지지 않고(뺀 서비스의 공식 주소 포함), 비용 표시 설정은 감춰진다. */
    @Test fun noTariffIsRegistered() = runTest {
        assertTrue(Tariffs.all.isEmpty())
        assertFalse(Tariffs.supported)
        for (url in listOf("https://api.deepseek.com", "https://api.deepseek.com/v1", "https://api.openai.com/v1", "https://priced.example/v1")) {
            assertNull(url, Tariffs.forEndpoint(url))
        }
        assertNull(PriceBook(OkHttpClient()).table("deepseek"))
        // 요금표가 없는 호출만 있는 작업은 금액이 없다(「값을 못 매김」으로도 나오지 않는다)
        val cost = RunCost()
        cost.add(Tariffs.forEndpoint("https://api.deepseek.com"), "deepseek-flash", time, Usage(100, 100), 1)
        assertTrue(cost.tariffsWithUsage().isEmpty())
        assertNull(cost.estimate(emptyMap()))
    }

    @Test fun preservesOptionalCostInRunRecordsAndAlignsTheDisplayedTokens() {
        val tally = RunUsageTally()
        tally.add(Usage(10, 5), 1)
        tally.add(Usage(4, 2), 1)
        val cost = TaskCost("0.1", "0.2")
        val event = tally.event(10, cost)
        val decoded = RunEvent.decode(RunEvent.encode(event)) as RunEvent.ModelCalls
        assertEquals(cost, decoded.cost)
        val metrics = checkNotNull(RunMetrics.of(listOf(
            RunEvent.TaskStarted(0, "查天气", "deepseek-flash"),
            RunEvent.ModelReply(5, 1, "", null, null, 10, 5, 0, 4),
            decoded,
        )))
        assertEquals(cost, metrics.cost)
        assertEquals(15L, ConversationTokens.turn(metrics))
        assertEquals(21L, ConversationTokens.turn(metrics, includeSideCalls = true))
        assertNull((RunEvent.decode(RunEvent.encode(tally.event(10))) as RunEvent.ModelCalls).cost)
        // Records from before the rename (deepSeekCost / minCny / maxCny) still read
        val old = """{"type":"model_calls","atMs":1,"calls":1,"unreported":0,"inputTokens":1,"outputTokens":1,"cachedTokens":0,"deepSeekCost":{"minCny":"0.1","maxCny":"0.2"}}"""
        assertEquals(TaskCost("0.1", "0.2", currency = "CNY"), (RunEvent.decode(old) as RunEvent.ModelCalls).cost)
    }

    private val time = Instant.parse("2026-11-01T01:00:00Z")
}

/** [PricingTest]의 가짜 가격: 구간 0은 한 가지 값, 구간 1은 그 값과 두 배 값 사이. */
private val table = PriceTable { model, bucket ->
    val low = Rates("0.20".toBigDecimal(), "1.80".toBigDecimal(), "3".toBigDecimal())
    val high = Rates("0.40".toBigDecimal(), "3.60".toBigDecimal(), "6".toBigDecimal())
    if (model != "model-a") null else if (bucket == 1) low to high else low to low
}
