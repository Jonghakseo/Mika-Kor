// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.ui

import com.wangzan101.mika.core.model.decision.DecisionChoice
import com.wangzan101.mika.core.model.decision.DecisionConfig
import com.wangzan101.mika.core.model.decision.DecisionModel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import com.wangzan101.mika.settings.AesGcmKeyCipher
import com.wangzan101.mika.settings.DecisionSettings
import com.wangzan101.mika.settings.ProviderKeyRotation
import com.wangzan101.mika.settings.ui.JevKeyInput
import com.wangzan101.mika.settings.ui.JevPreset
import com.wangzan101.mika.settings.ui.testDecisionConnection

class JevSettingsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val aes = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test fun connectionProbeOnlySendsTheFixedSyntheticInputAndChecksItsAnswer() = runTest {
        var called = false
        val model = DecisionModel { state, instructions, options, applicability ->
            called = true
            assertEquals(JsonPrimitive("Hello!"), state)
            assertEquals("Classify this synthetic test message.", instructions)
            assertEquals(mapOf("greeting" to "A greeting", "other" to "Anything else"), options)
            assertNull(applicability)
            DecisionChoice("greeting", 0.9)
        }
        assertTrue(testDecisionConnection(model))
        assertTrue(called)
        assertFalse(testDecisionConnection(DecisionModel { _, _, _, _ -> DecisionChoice("other", 0.9) }))
    }

    @Test fun presetsKeepExactProviderModelIdentifiersAndRecognizeCustomConfiguration() {
        assertEquals(JevPreset.Google, JevPreset.entries.first())
        assertEquals(JevPreset.Google, JevPreset.of(DecisionConfig()))
        assertEquals(JevPreset.TypeSafe, JevPreset.of(DecisionConfig(endpoint = DecisionConfig.TYPE_SAFE_ENDPOINT,
            model = DecisionConfig.TYPE_SAFE_MODEL)))
        assertEquals(JevPreset.OpenRouter, JevPreset.of(DecisionConfig(endpoint = DecisionConfig.OPEN_ROUTER_ENDPOINT,
            model = DecisionConfig.OPEN_ROUTER_MODEL)))
        assertEquals(JevPreset.Custom, JevPreset.of(DecisionConfig(endpoint = "https://example.com/v1/systemone")))
        assertEquals(JevPreset.Custom, JevPreset.of(DecisionConfig(model = "custom-model")))
    }

    /**
     * No explicit key saved under the Google preset: the field shows the key borrowed from the Gemini provider, but Save/Test submits an empty string,
     * so what gets stored is "empty explicit key + rotate through the key pool at runtime"; as soon as the user edits the field it becomes an explicit key.
     */
    @Test fun borrowedGeminiKeyIsShownButOnlyAnExplicitKeyIsSubmitted() {
        // storedGeminiApiKey gives the key the provider has stored (the same one fetched live from the provider's pool)
        val s = DecisionSettings(tmp.root, AesGcmKeyCipher { aes }) { " AIza-1 " }
        val start = JevKeyInput.atStart(s)
        assertTrue(start.borrowed)
        assertEquals("AIza-1", start.text)
        assertEquals("", start.explicit)

        // In the borrowed state both canTest / canSave are allowed (the provider's key covers an empty explicit key)
        val google = DecisionConfig(enabled = true)
        assertTrue(s.canTest(google, start.explicit))
        assertTrue(s.canSave(google, start.explicit))

        // Typed in by the user, it becomes an explicit key
        val typed = start.typed("AIza-explicit")
        assertFalse(typed.borrowed)
        assertEquals("AIza-explicit", typed.explicit)

        // Switching away and back to Google: once cleared, it borrows again
        assertEquals("", start.endpointChanged().explicit)
        val back = JevKeyInput.onGooglePreset(start.endpointChanged(), "AIza-1", endpointChanged = true)
        assertTrue(back.borrowed)
        assertEquals("AIza-1", back.text)

        // Switching to another preset clears it
        val other = JevKeyInput.onOtherPreset(start, endpointChanged = true)
        assertEquals("", other.text)
        assertFalse(other.borrowed)

        // After saving: a Google preset saved with an empty explicit key -> still borrowed
        assertTrue(JevKeyInput.afterSave("", savedIsGoogle = true, storedGemini = "AIza-1").borrowed)
        assertFalse(JevKeyInput.afterSave("AIza-explicit", savedIsGoogle = true, storedGemini = "x").borrowed)
    }

    /**
     * Saving in the borrowed state stores an empty explicit key: after reloading it can still rotate through the provider's multiple keys,
     * and the model built takes a fresh key from the pool each time, never treating the joined string as one key.
     */
    @Test fun borrowedGeminiSaveRoundTripsToARotatingKeyPool() = runBlocking {
        MockWebServer().use { server ->
            val s = DecisionSettings(
                tmp.root, AesGcmKeyCipher { aes },
                geminiKeyProvider = { "AIza-1" },
            )
            val start = JevKeyInput.atStart(s)
            val cfg = DecisionConfig(
                enabled = true,
                endpoint = server.url("/v1beta/decisions").toString(),
                model = DecisionConfig.GOOGLE_MODEL,
            )
            assertTrue(JevKeyInput.atStart(s).borrowed)

            // The page stores an empty explicit key
            s.save(cfg, start.explicit)
            assertEquals("", s.apiKey())
            assertTrue(s.canSave(cfg.copy(enabled = false), ""))

            // Rotating through the pool at runtime: two requests each use a different key from the pool
            val keys = ArrayDeque(listOf("AIza-1", "AIza-2"))
            val rotation = ProviderKeyRotation(nextKey = { keys.removeFirstOrNull() }, onKeyRejected = { _, _, _ -> })
            val runtime = DecisionSettings(
                tmp.root, AesGcmKeyCipher { aes },
                geminiKeyRotation = { rotation },
                geminiKeyProvider = { "AIza-1" },
            )
            repeat(2) {
                server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(
                    """{"answers":{"choice":{"type":"choice","choice":"greeting","probabilities":{"greeting":0.9,"other":0.1}}}}""",
                ))
                runtime.testModel(cfg, "").choose(
                    JsonPrimitive("Hello!"), "Classify", mapOf("greeting" to "g", "other" to "o"), null,
                )
            }
            val sent = (1..2).map { server.takeRequest(2, TimeUnit.SECONDS)!!.getHeader("x-goog-api-key") }
            assertEquals(listOf("AIza-1", "AIza-2"), sent)
        }
    }
}
