// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.remote

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.net.ServerSocket

class RelayGatewayTest {
    @Test fun productionRequiresHttpsOriginWithoutCredentialsOrQuery() {
        assertEquals("https://relay.example/", RelayGateway.parse("https://relay.example").toString())
        for (bad in listOf("http://relay.example", "http://127.0.0.1", "https://user:pass@relay.example", "https://relay.example/path", "https://relay.example?key=secret", "https://relay.example/#fragment")) {
            try { RelayGateway.parse(bad); fail("unsafe address accepted") } catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun pairingSendsOnlyCodeAndChecksReturnedEndpoint() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody("""{"deviceToken":"${"d".repeat(43)}","mcpUrl":"${server.url("/mcp")}"}"""))
            val result = RelayGateway(server.url("/"), RelayGateway.http()).pair("one-time-code")
            val sent = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            assertEquals("one-time-code", sent.getValue("code").jsonPrimitive.content)
            assertEquals(setOf("code"), sent.keys)
            assertFalse(result.toString().contains(result.deviceToken))
        }
    }

    @Test fun redirectsNeverReceivePairingSecrets() = runBlocking {
        MockWebServer().use { server -> MockWebServer().use { other ->
            server.start(); other.start()
            server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", other.url("/pair")))
            try { RelayGateway(server.url("/"), RelayGateway.http()).pair("one-time-code"); fail() }
            catch (_: RelayGateway.Failure) { }
            assertEquals(0, other.requestCount)
        } }
    }

    @Test fun revokedGatewayCanBeForgottenWithoutClearingAnotherDevice() = runBlocking {
        MockWebServer().use { server ->
            server.start(); server.enqueue(MockResponse().setResponseCode(401))
            RelayGateway(server.url("/"), RelayGateway.http()).unpair("old-device-token")
            assertEquals("DELETE", server.takeRequest().method)
        }
    }

    /** A pairing code rejected by the gateway (401/403) is a different kind of failure from not reaching the gateway or the gateway returning another error. */
    private suspend fun pairFailure(setup: (MockWebServer) -> Unit): RelayGateway.Failure {
        var failure: RelayGateway.Failure? = null
        MockWebServer().use { server ->
            server.start(); setup(server)
            try { RelayGateway(server.url("/"), RelayGateway.http()).pair("one-time-code") }
            catch (e: RelayGateway.Failure) { failure = e }
        }
        return requireNotNull(failure) { "pairing unexpectedly succeeded" }
    }

    @Test fun rejectedPairingCodeIsToldApartFromOtherFailures() = runBlocking {
        // The gateway explicitly rejects the pairing code: mistyped, expired or already used.
        for (code in listOf(401, 403)) assertTrue("HTTP $code",
            pairFailure { it.enqueue(MockResponse().setResponseCode(code).setBody("""{"error":"invalid_pairing_code"}""")) }.unauthorized)
        // Everything else is a generic failure: the gateway is already paired with another phone, or the response content is wrong.
        assertFalse(pairFailure { it.enqueue(MockResponse().setResponseCode(409).setBody("""{"error":"pairing_unavailable"}""")) }.unauthorized)
        assertFalse(pairFailure { it.enqueue(MockResponse().setResponseCode(200).setBody("""{"deviceToken":"short","mcpUrl":"https://elsewhere.example/mcp"}""")) }.unauthorized)
        // The gateway can't be reached at all.
        val port = ServerSocket(0).use { it.localPort }
        var unreachable: RelayGateway.Failure? = null
        try { RelayGateway("http://127.0.0.1:$port/".toHttpUrl(), RelayGateway.http()).pair("one-time-code") }
        catch (e: RelayGateway.Failure) { unreachable = e }
        assertNotNull(unreachable)
        assertFalse(unreachable!!.unauthorized)
    }

    /**
     * The gateway's pairing rate limit (more than 5 attempts from the same client within a minute) and a mistyped pairing code are both 403, differing only in the error code in the body;
     * a 403 stopped by a device in between isn't even in the gateway's format. Only when the gateway says explicitly that the pairing code is invalid does it count as a rejected pairing code.
     */
    @Test fun onlyTheGatewaysInvalidCodeCountsAsARejectedPairingCode() = runBlocking {
        assertFalse("rate limited", pairFailure { it.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":"access_denied"}""")) }.unauthorized)
        assertFalse("blocked by a proxy", pairFailure { it.enqueue(MockResponse().setResponseCode(403).setBody("<html><body>403 Forbidden</body></html>")) }.unauthorized)
        assertFalse("empty body", pairFailure { it.enqueue(MockResponse().setResponseCode(403)) }.unauthorized)
        assertFalse("another gateway error", pairFailure { it.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":"invalid_device_token"}""")) }.unauthorized)
        assertTrue("wrong code", pairFailure { it.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":"invalid_pairing_code"}""")) }.unauthorized)
    }

    /**
     * When the gateway rate-limits (more than 5 attempts from the same client within a minute) the thing to do is wait a minute, not check the address, network and pairing code, so it is a kind of its own.
     * Only access_denied stated by the gateway counts as rate limiting: a rejected pairing code, a 403 stopped by a device in between, other gateway errors and other status codes do not.
     */
    @Test fun onlyTheGatewaysAccessDeniedCountsAsRateLimitedPairing() = runBlocking {
        assertTrue("rate limited", pairFailure { it.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":"access_denied"}""")) }.rateLimited)
        assertFalse("wrong code", pairFailure { it.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":"invalid_pairing_code"}""")) }.rateLimited)
        assertFalse("blocked by a proxy", pairFailure { it.enqueue(MockResponse().setResponseCode(403).setBody("<html><body>403 Forbidden</body></html>")) }.rateLimited)
        assertFalse("empty body", pairFailure { it.enqueue(MockResponse().setResponseCode(403)) }.rateLimited)
        assertFalse("another gateway error", pairFailure { it.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":"invalid_device_token"}""")) }.rateLimited)
        assertFalse("another status", pairFailure { it.enqueue(MockResponse().setResponseCode(409).setBody("""{"error":"access_denied"}""")) }.rateLimited)
    }
}
