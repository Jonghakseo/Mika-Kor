// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model.usage

import com.wangzan101.mika.core.model.ModelError
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal

class ProviderAllowanceTest {
    private lateinit var server: MockWebServer
    private lateinit var client: ProviderAllowanceClient

    @Before fun setUp() {
        server = MockWebServer().also { it.start() }
        client = ProviderAllowanceClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            chain.proceed(request.newBuilder().url(server.url(path)).build())
        }.build())
    }

    @After fun tearDown() { server.shutdown() }

    // 한국향 포크: 원본에 있던 중국 서비스 세 곳의 잔액 조회 테스트는 그 조회와 함께 뺐다. 아래 테스트들은 남은 OpenRouter로 본다

    @Test fun openRouterDistinguishesZeroFromAnUnsetLimit() = runTest {
        respond("""{"data":{"limit":10,"limit_remaining":0,"limit_reset":"weekly"}}""")
        respond("""{"data":{"limit":null}}""")
        assertEquals(ProviderAllowance.KeyLimit(money("0", "USD"), ResetPeriod.Weekly), client.query(AllowanceSource.OpenRouter, "test-key"))
        assertEquals(ProviderAllowance.KeyLimit(null), client.query(AllowanceSource.OpenRouter, "test-key"))
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/key", request.path)
        assertEquals("Bearer test-key", request.getHeader("Authorization"))
    }

    @Test fun malformedDataAndProviderErrorsAreUnavailable() = runTest {
        respond("""{"data":{"usage":0}}""")
        respond("""{"data":{"limit":10,"limit_remaining":"invalid"}}""")
        respond("""{"error":{"message":"no data"}}""")
        respond("<html>login</html>")
        repeat(4) {
            assertTrue(runCatching { client.query(AllowanceSource.OpenRouter, "test-key") }.exceptionOrNull() is ModelError.BadResponse)
        }
        assertEquals(4, server.requestCount)
    }

    @Test fun rejectsUnauthorizedAndDoesNotFollowRedirects() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/other")))
        assertTrue(runCatching { client.query(AllowanceSource.OpenRouter, "test-key") }.exceptionOrNull() is ModelError.Auth)
        val redirect = runCatching { client.query(AllowanceSource.OpenRouter, "test-key") }.exceptionOrNull() as ModelError.Server
        assertEquals(302, redirect.status)
        assertEquals(2, server.requestCount)
    }

    private fun respond(body: String) { server.enqueue(MockResponse().setBody(body)) }

    private fun money(amount: String, currency: String) = AllowanceMoney(BigDecimal(amount), currency)
}
