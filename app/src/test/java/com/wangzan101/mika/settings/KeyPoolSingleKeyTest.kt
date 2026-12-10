// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import com.wangzan101.mika.core.model.ImageCapabilities
import com.wangzan101.mika.core.model.KeyPoolManager
import com.wangzan101.mika.core.model.ListedModel
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.core.model.TtsCapabilities
import com.wangzan101.mika.core.model.decision.DecisionConfig
import com.wangzan101.mika.core.model.decision.DecisionProtocol
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator

/**
 * When a provider stores several keys (joined by commas/newlines), every path that borrows its key sends only one key from the pool,
 * never putting the whole string into a request header as one key; the rejected key is recorded, and the next request switches to the next one.
 */
class KeyPoolSingleKeyTest {
    @get:Rule val tmp = TemporaryFolder()

    private val aes = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    /** A minimal RIFF/WAVE (44-byte header + 4 bytes of samples); the read-aloud adapter recognizes audio by its file header. */
    private val WAV = buildString {
        append("RIFF")
        append(0x2C.toChar()); append(0x00.toChar()); append(0x00.toChar()); append(0x00.toChar())
        append("WAVEfmt ")
        append(0x10.toChar()); append(0x00.toChar()); append(0x00.toChar()); append(0x00.toChar())
        append(0x01.toChar()); append(0x00.toChar()); append(0x01.toChar()); append(0x00.toChar())
        append(0xC0.toChar()); append(0x5D.toChar()); append(0x00.toChar()); append(0x00.toChar())
        append(0x80.toChar()); append(0xBB.toChar()); append(0x00.toChar()); append(0x00.toChar())
        append(0x02.toChar()); append(0x00.toChar()); append(0x10.toChar()); append(0x00.toChar())
        append("data")
        append(0x04.toChar()); append(0x00.toChar()); append(0x00.toChar()); append(0x00.toChar())
        append(0x01.toChar()); append(0x00.toChar()); append(0x02.toChar()); append(0x00.toChar())
    }.toByteArray(Charsets.ISO_8859_1)
    private val none = com.wangzan101.mika.core.model.Capabilities(
        toolCalls = false, vision = false, contextTokens = 64_000, reasoning = false,
    )

    /** One separate directory per test case: ProviderStore writes providers and roles into files, and a shared directory would leak one case's choices into the next. */
    private fun store() = ProviderStore(tmp.newFolder(), AesGcmKeyCipher { aes }, userAgent = "Mika/1.2.3")

    private fun connected(
        s: ProviderStore, name: String, kind: ProviderConfig.Kind, baseUrl: String, keys: String,
        models: List<ListedModel> = emptyList(),
    ): Provider {
        val p = s.connect(name, kind, baseUrl, keys, models)
        KeyPoolManager.shared.reset(p.id)
        return p
    }

    /** The key fetched fresh before each request: it can only be one key from the pool, not the joined string. */
    @Test fun keyRotationHandsOutOnePooledKeyAtATime() {
        val s = store()
        val p = connected(s, "P", ProviderConfig.Kind.OpenAiCompat, "https://p.test/v1", "k1, k2\nk3")
        val pool = s.keyRotation(p.id)!!

        val handed = (1..6).map { pool.nextKey() }
        assertEquals(setOf("k1", "k2", "k3"), handed.toSet())
        assertFalse(handed.any { ',' in it!! || '\n' in it })

        // Rejected keys are recorded in the pool and won't come up again
        pool.onKeyRejected("k1", null, 401)
        pool.onKeyRejected("k2", 60_000L, 429)
        assertEquals("k3", pool.nextKey())
        assertEquals(1, KeyPoolManager.shared.activeKeyCount(p.id))
    }

    @Test fun keyRotationIsNullWithoutAStoredKey() {
        val s = store()
        val p = connected(s, "P", ProviderConfig.Kind.OpenAiCompat, "https://p.test/v1", "")
        assertNull(s.keyRotation(p.id))
    }

    /** Models built for images and read-aloud really send a request: the request header carries only one key from the pool, not the comma-joined string. */
    @Test fun providerBackedModelsNeverPutTheJoinedKeyListOnTheWire() = runTest {
        val server = MockWebServer().also { it.start() }
        try {
            val s = store()
            val p = connected(s, "P", ProviderConfig.Kind.OpenAiCompat, server.url("/v1").toString().trimEnd('/'), "k1, k2")
            val png = java.util.Base64.getEncoder().encodeToString(java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=",
            ))

            server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
                .setBody("""{"data":[{"b64_json":"$png"}]}"""))
            s.imageModel(ImageChoice(p.id, "image-model", ImageProtocol.OpenAiImages), ImageCapabilities(true))!!
                .generate(com.wangzan101.mika.core.model.ImageRequest("a cat"))
            val imageKey = server.takeRequest(2, TimeUnit.SECONDS)!!.getHeader("Authorization")
            assertTrue(imageKey, imageKey in listOf("Bearer k1", "Bearer k2"))

            server.enqueue(MockResponse().setHeader("Content-Type", "audio/wav").setBody(Buffer().write(WAV)))
            s.ttsModel(VoiceChoice(p.id, "tts-1", TtsProtocol.OpenAiSpeech), TtsCapabilities(voices = setOf("alloy")))!!
                .synthesize(com.wangzan101.mika.core.model.TtsRequest("hi", "alloy"))
            val ttsKey = server.takeRequest(2, TimeUnit.SECONDS)!!.getHeader("Authorization")
            assertTrue(ttsKey, ttsKey in listOf("Bearer k1", "Bearer k2"))
        } finally { server.shutdown() }
    }

    /** Keys borrowed for allowance queries, model listing, probe calls and the decision model all take just one key. */
    @Test fun singleKeySitesNeverReturnTheJoinedKeyList() {
        val s = store()
        val p = connected(s, "Gemini", ProviderConfig.Kind.Gemini, "https://generativelanguage.googleapis.com",
            "AIza-1,AIza-2", listOf(ListedModel("gemini-2.5-flash")))
        assertTrue(s.use(ModelRole.Main, p.id, "gemini-2.5-flash", none))

        assertEquals("AIza-1", s.geminiDeveloperApiKey())
        val revision = s.providerKeyRevisions.value.getValue(p.id)
        assertEquals("AIza-1", s.allowanceKey(s.provider(p.id)!!, revision))
        assertEquals(listOf("AIza-1", "AIza-2"), s.providerKeys(p.id))
    }

    /** The search grounding request header carries only one key from the pool; the rejected one is recorded and the next one is used. */
    @Test fun groundingSearchSendsOneKeyAndRotatesOnRejection() = runTest {
        val server = MockWebServer().also { it.start() }
        try {
            val s = store()
            val base = server.url("/").toString().trimEnd('/')
            val p = connected(s, "Gemini", ProviderConfig.Kind.Gemini, base, "gk1,gk2", listOf(ListedModel("gemini-2.5-flash")))
            assertTrue(s.use(ModelRole.Main, p.id, "gemini-2.5-flash", none))

            server.enqueue(MockResponse().setResponseCode(429).setBody("{}"))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(
                """{"candidates":[{"content":{"parts":[{"text":"Sunny."}]},"groundingMetadata":{"groundingChunks":[{"web":{"uri":"https://example.com/wx","title":"Tokyo"}}]}}]}""",
            ))

            val search = s.googleGroundingSearch()
            assertNotNull("搜索接地没建出来", search)
            val result = search!!.search("tokyo weather", 3)

            assertTrue("期望成功,实际 $result", result is com.wangzan101.mika.core.search.WebSearchResult.Success)
            // Which key comes first depends on the pool's rotation, and this case doesn't pin the order: what matters is that the two requests each use a different key from the pool, not the whole string
            val sent = (1..2).map { server.takeRequest(2, TimeUnit.SECONDS)!!.getHeader("x-goog-api-key") }
            assertTrue("请求头里出现了连起来的整串:$sent", sent.all { it == "gk1" || it == "gk2" })
            assertEquals("两次请求用了同一把:$sent", 2, sent.distinct().size)
            // 429 is rate limiting: the rejected key goes into cooldown, and only the other one is left in the pool
            assertEquals(1, KeyPoolManager.shared.activeKeyCount(p.id))
        } finally { server.shutdown() }
    }

    /** When the decision model has no key of its own, it borrows the Gemini provider's key pool: one key fetched fresh each time, never sending the whole string. */
    @Test fun decisionModelBorrowsOneKeyFromTheGeminiPool() {
        val s = store()
        val p = connected(s, "Gemini", ProviderConfig.Kind.Gemini, "https://generativelanguage.googleapis.com",
            "AIza-1,AIza-2", listOf(ListedModel("gemini-2.5-flash")))
        assertTrue(s.use(ModelRole.Main, p.id, "gemini-2.5-flash", none))

        val pool = s.geminiDeveloperKeyRotation()!!
        assertEquals(setOf("AIza-1", "AIza-2"), (1..4).map { pool.nextKey() }.toSet())
    }

    /** A key filled in for the decision model itself may also be several joined with commas: only one is sent each time, and the rejected one is recorded and the next one used. */
    @Test fun decisionModelSendsOneExplicitKeyAndRotatesOnRejection() = runBlocking {
        val server = MockWebServer().also { it.start() }
        try {
            val s = DecisionSettings(tmp.newFolder(), AesGcmKeyCipher { aes })
            val cfg = DecisionConfig(
                enabled = true,
                endpoint = server.url("/v1beta/decisions").toString(),
                model = DecisionConfig.GOOGLE_MODEL,
                protocol = DecisionProtocol.Google,
            )
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"code":401}}"""))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(
                """{"model":"gemini-decision-1","answers":{"choice":{"type":"choice","choice":"a","probabilities":{"a":0.9,"b":0.1}}}}""",
            ))

            s.testModel(cfg, "AIza-e1,AIza-e2").choose(JsonPrimitive("hi"), "Pick", mapOf("a" to "A", "b" to "B"), null)

            val sent = (1..2).map { server.takeRequest(2, TimeUnit.SECONDS)!!.getHeader("x-goog-api-key") }
            assertTrue("请求头里出现了连起来的整串:$sent", sent.all { it == "AIza-e1" || it == "AIza-e2" })
            assertEquals("两次请求用了同一把:$sent", 2, sent.distinct().size)
        } finally { server.shutdown() }
    }
}
