// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import com.wangzan101.mika.core.model.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import javax.crypto.KeyGenerator

class ReasoningSettingsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val caps = Capabilities(toolCalls = true, vision = true, contextTokens = 100_000, reasoning = true)
    private val setups = mutableListOf<ClientSetup>()
    private fun store() = ProviderStore(tmp.root, AesGcmKeyCipher { key }, modelFactory = { cfg, _, _, setup ->
        setups += setup
        object : ChatModel {
            override val name = cfg.model
            override val capabilities = cfg.capabilities
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply = error("not called")
        }
    })
    private fun connected(s: ProviderStore) = s.connect("Responses", ProviderConfig.Kind.OpenAiResponses, "https://example.test/v1", "k",
        listOf(ListedModel("m", reasoningEfforts = listOf("low", "medium", "high")), ListedModel("other", reasoningEfforts = emptyList())))

    @Test fun sameModelCanHaveDifferentEffortPerRoleAndSurvivesReload() {
        val s = store()
        val p = connected(s)
        ModelRole.entries.forEach { assertTrue(s.use(it, p.id, "m", caps)) }
        assertEquals(1, s.list().size)
        assertTrue(s.setReasoningEffort(ModelRole.Main, "high"))
        assertTrue(s.setReasoningEffort(ModelRole.Vision, "medium"))
        assertTrue(s.setReasoningEffort(ModelRole.Light, "low"))
        val reloaded = store()
        ModelRole.entries.forEach { reloaded.modelFor(it) }
        assertEquals(listOf("high", "medium", "low"), setups.map { it.reasoningEffort })
        assertEquals(listOf("low", "medium", "high"), reloaded.provider(p.id)!!.models!!.first().reasoningEfforts)
        assertEquals(emptyList<String>(), reloaded.provider(p.id)!!.models!![1].reasoningEfforts)
        assertTrue(reloaded.setReasoningEffort(ModelRole.Light, null))
        assertNull(store().roles.value.reasoningEffort(ModelRole.Light))
        assertEquals("high", store().roles.value.reasoningEffort(ModelRole.Main))
    }

    @Test fun conversationEffortReplacesTheGlobalMainEffortOnlyWhenGiven() {
        val s = store()
        val p = connected(s)
        s.use(ModelRole.Main, p.id, "m", caps)
        s.setReasoningEffort(ModelRole.Main, "high")
        s.modelFor(ModelRole.Main, mainEffort = "low")
        assertEquals("low", setups.last().reasoningEffort)
        s.modelFor(ModelRole.Main)
        assertEquals("high", setups.last().reasoningEffort)
        // Levels the current main model doesn't support are not sent
        s.modelFor(ModelRole.Main, mainEffort = "max")
        assertNull(setups.last().reasoningEffort)
        assertEquals("high", s.roles.value.reasoningEffort(ModelRole.Main))
    }

    @Test fun followingMainInheritsEffortAndChangingModelClearsOnlyItsOwnChoice() {
        val s = store()
        val p = connected(s)
        s.use(ModelRole.Main, p.id, "m", caps)
        s.setReasoningEffort(ModelRole.Main, "high")
        assertFalse(s.setReasoningEffort(ModelRole.Light, "low"))
        s.modelFor(ModelRole.Light)
        assertEquals("high", setups.last().reasoningEffort)
        s.use(ModelRole.Light, p.id, "m", caps)
        s.setReasoningEffort(ModelRole.Light, "low")
        s.use(ModelRole.Main, p.id, "other", caps)
        assertNull(s.roles.value.reasoningEffort(ModelRole.Main))
        assertEquals("low", s.roles.value.reasoningEffort(ModelRole.Light))
        s.choose(ModelRole.Light, RoleChoice.SameAsMain)
        assertNull(s.roles.value.reasoningEffort(ModelRole.Light))
        assertFalse(s.roles.value.reasoningEfforts.containsKey(ModelRole.Light))
    }

    @Test fun unsupportedLevelsAreRejectedAndOldSettingsKeepServerDefault() {
        val s = store()
        val p = connected(s)
        s.use(ModelRole.Main, p.id, "m", caps)
        assertFalse(s.setReasoningEffort(ModelRole.Main, "max"))
        assertNull(store().roles.value.reasoningEffort(ModelRole.Main))
        val saved = Json.parseToJsonElement(tmp.root.resolve("providers.json").readText()).jsonObject
        assertFalse(saved["uses"]!!.jsonObject["Main"]!!.jsonObject.containsKey("reasoningEffort"))
        store().modelFor(ModelRole.Main)
        assertNull(setups.last().reasoningEffort)
        s.use(ModelRole.Main, p.id, "other", caps)
        assertFalse(s.setReasoningEffort(ModelRole.Main, "low"))
        assertTrue(s.setReasoningEffort(ModelRole.Main, null))
    }

    @Test fun providerReportedLevelsWorkForEveryProtocol() {
        val cfg = ProviderConfig("c", ProviderConfig.Kind.OpenAiCompat, "https://example.test", "m", caps)
        assertFalse(ReasoningOptions.of(cfg, null)!!.fromProvider)
        val chat = ListedModel(
            "m", endpoint = ModelEndpoint(ModelProtocol.ChatCompletions, "https://example.test"),
            reasoningEfforts = listOf("low", "high"),
        )
        listOf(ModelProtocol.ChatCompletions, ModelProtocol.Messages, ModelProtocol.GenerateContent, ModelProtocol.Responses)
            .forEach { protocol ->
                val listed = chat.copy(endpoint = ModelEndpoint(protocol, "https://example.test"))
                assertEquals(listOf("low", "high"), ReasoningOptions.of(cfg, listed)!!.levels)
                assertTrue(ReasoningOptions.of(cfg, listed)!!.fromProvider)
            }
    }

    @Test fun manualLevelsFollowTheProtocolAndNeedReasoningSupport() {
        val direct = ProviderConfig("c", ProviderConfig.Kind.OpenAiResponses, "https://example.test", "m", caps)
        assertFalse(ReasoningOptions.of(direct, null)!!.fromProvider)
        assertEquals(emptyList<String>(), ReasoningOptions.of(direct, ListedModel("m", reasoning = false))!!.levels)
        val xai = ProviderConfig("x", ProviderConfig.Kind.Xai, "https://example.test", "m", caps)
        assertFalse(ReasoningOptions.of(xai, null)!!.fromProvider)
        // Subscription sign-in doesn't follow other protocols written in the list, and the levels also follow the Responses it actually uses (same check as model building)
        val viaMessages = ListedModel("m", endpoint = ModelEndpoint(ModelProtocol.Messages, "https://example.test"))
        assertFalse(ReasoningOptions.of(xai, viaMessages)!!.fromProvider)
        assertEquals(ProviderConfig.Kind.Xai, ProviderStore.adapterFor(xai, viaMessages.endpoint).first)
        // List not loaded yet, or it only says the model can think without giving levels: OpenAI-compatible APIs get the generic levels, marked as not from the provider;
        // Anthropic / Gemini still don't guess (each model is written differently, and a wrong guess is rejected every time)
        val thinking = ListedModel("m", reasoning = true)
        val generic = listOf("none", "minimal", "low", "medium", "high", "xhigh", "max")
        for (kind in listOf(ProviderConfig.Kind.Anthropic, ProviderConfig.Kind.Gemini)) {
            assertNull(ReasoningOptions.of(direct.copy(kind = kind), null))
            assertNull(ReasoningOptions.of(direct.copy(kind = kind), thinking))
        }
        val compat = direct.copy(kind = ProviderConfig.Kind.OpenAiCompat)
        assertEquals(generic, ReasoningOptions.of(compat, null)!!.levels)
        assertFalse(ReasoningOptions.of(compat, null)!!.fromProvider)
        assertEquals(generic, ReasoningOptions.of(compat, thinking)!!.levels)
        assertFalse(ReasoningOptions.of(compat, thinking)!!.fromProvider)
    }

    /**
     * 한국향 포크: 원본에는 추론 단계를 프리셋에 적어 둔 서비스가 하나(DeepSeek) 있었고, 여기서 그 단계가 쓰이는지 봤다.
     * 그 프리셋을 빼서 지금은 단계를 적어 둔 프리셋이 없다. OpenAI 호환 서비스는 목록이 단계를 알려 주면 그대로,
     * 알려 주지 않으면 손으로 고르는 공통 단계를 준다. 프리셋에 단계를 적는 장치(코드)는 남아 있고, 데이터가 없어 여기서 보지 못한다.
     */
    @Test fun compatibleProvidersWithoutListedLevelsGetTheManualLevels() {
        val s = store()
        val p = s.connect("Mistral", ProviderConfig.Kind.OpenAiCompat, "https://api.mistral.ai/v1", "k", listOf(ListedModel("mistral-test-model")))
        s.use(ModelRole.Main, p.id, "mistral-test-model", caps)
        val options = ReasoningOptions.of(s.configFor(ModelRole.Main)!!, p.models!!.first())!!
        assertEquals(listOf("none", "minimal", "low", "medium", "high", "xhigh", "max"), options.levels)
        assertFalse(options.fromProvider)
        // The level passes setReasoningEffort validation and also reaches the request
        assertTrue(s.setReasoningEffort(ModelRole.Main, "none"))
        s.modelFor(ModelRole.Main)
        assertEquals("none", setups.last().reasoningEffort)
        // Where the list declares levels, the list wins
        val declared = ProviderConfig("c2", ProviderConfig.Kind.OpenAiCompat, "https://agg.example/v1", "m2", caps)
        val listed = ReasoningOptions.of(declared, ListedModel("m2", reasoningEfforts = listOf("low")))!!
        assertEquals(listOf("low"), listed.levels)
        assertTrue(listed.fromProvider)
        // An address matching no preset (third-party gateway): generic levels are given, so the entry no longer disappears as a whole row
        val custom = ProviderConfig("c3", ProviderConfig.Kind.OpenAiCompat, "https://custom.example/v1", "m3", caps)
        assertFalse(ReasoningOptions.of(custom, ListedModel("m3"))!!.fromProvider)
        // 프리셋에서 뺀 서비스의 주소도 이제 사용자 지정 주소와 같이 다뤄진다
        val removed = ProviderConfig("c4", ProviderConfig.Kind.OpenAiCompat, "https://api.deepseek.com", "m4", caps)
        assertEquals(options.levels, ReasoningOptions.of(removed, ListedModel("m4"))!!.levels)
    }

    /** 목록이 알려 준 단계는 그대로 쓴다. 「끄기(none)」를 문서에 적어 둔 프리셋이 지금은 없어서 덧붙이는 것도 없다. */
    @Test fun listedLevelsAreUsedAsListed() {
        val model = ListedModel("m", reasoningEfforts = listOf("low", "high", "max"))
        for (url in listOf("https://api.mistral.ai/v1", "https://api.deepseek.com", "https://agg.example/v1")) {
            val config = ProviderConfig("d1", ProviderConfig.Kind.OpenAiCompat, url, "m", caps)
            val options = ReasoningOptions.of(config, model)!!
            assertEquals(url, listOf("low", "high", "max"), options.levels)
            assertTrue(url, options.fromProvider)
            assertEquals(listOf("none", "high"), ReasoningOptions.of(config, ListedModel("m", reasoningEfforts = listOf("none", "high")))!!.levels)
            assertEquals(emptyList<String>(), ReasoningOptions.of(config, ListedModel("m", reasoningEfforts = emptyList()))!!.levels)
        }
    }

    // Levels the Anthropic list declares are given as is; a model that only accepts budget-based thinking can think but has no selectable levels, and accepts no level either
    @Test fun anthropicOffersExactlyTheCatalogLevels() {
        val cfg = ProviderConfig("c", ProviderConfig.Kind.Anthropic, "https://api.anthropic.example", "m", caps)
        val adaptive = ListedModel("m", reasoning = true, reasoningEfforts = listOf("low", "medium", "high"),
            thinkingTypes = listOf("adaptive", "enabled"))
        assertEquals(listOf("low", "medium", "high"), ReasoningOptions.of(cfg, adaptive)!!.levels)
        // If it doesn't accept disabled, the list has no none
        assertFalse("none" in ReasoningOptions.of(cfg, adaptive)!!.levels)
        val budgetOnly = ListedModel("m", reasoning = true, reasoningEfforts = emptyList(), thinkingTypes = listOf("enabled", "disabled"))
        assertEquals(emptyList<String>(), ReasoningOptions.of(cfg, budgetOnly)!!.levels)

        val s = store()
        val p = s.connect("A", ProviderConfig.Kind.Anthropic, "https://api.anthropic.example", "k", listOf(budgetOnly))
        s.use(ModelRole.Main, p.id, "m", caps)
        assertFalse(s.setReasoningEffort(ModelRole.Main, "high"))
        assertFalse(s.setReasoningEffort(ModelRole.Main, "none"))
    }

    // Thinking types declared in the list are stored with it and handed to the adapter when building the model; lists saved by old versions don't have this entry: no levels, no error
    @Test fun thinkingTypesSurviveReloadAndOldListsGetNoOptions() {
        val s = store()
        val listed = ListedModel("m", reasoning = true, reasoningEfforts = listOf("none", "high"), thinkingTypes = listOf("adaptive", "disabled"))
        val p = s.connect("A", ProviderConfig.Kind.Anthropic, "https://api.anthropic.example", "k", listOf(listed))
        s.use(ModelRole.Main, p.id, "m", caps)
        assertTrue(s.setReasoningEffort(ModelRole.Main, "high"))
        val reloaded = store()
        assertEquals(listed, reloaded.provider(p.id)!!.models!!.single())
        reloaded.modelFor(ModelRole.Main)
        assertEquals(listOf("adaptive", "disabled"), setups.last().thinkingTypes)
        assertEquals("high", setups.last().reasoningEffort)

        // Remove the new field to simulate a list saved by an old version
        val file = tmp.root.resolve("providers.json")
        file.writeText(file.readText().replace(Regex(""","reasoningEfforts":\[[^]]*]"""), "")
            .replace(Regex(""","thinkingTypes":\[[^]]*]"""), ""))
        val old = store()
        val oldListed = old.provider(p.id)!!.models!!.single()
        assertNull(oldListed.reasoningEfforts)
        assertNull(oldListed.thinkingTypes)
        assertNull(ReasoningOptions.of(old.configFor(ModelRole.Main)!!, oldListed))
    }

    @Test fun metadataRefreshDropsAnUnavailableChoiceAndUsesServerDefault() {
        val s = store()
        val p = connected(s)
        s.use(ModelRole.Main, p.id, "m", caps)
        s.setReasoningEffort(ModelRole.Main, "high")
        s.connect("Responses", ProviderConfig.Kind.OpenAiResponses, "https://example.test/v1", "k",
            listOf(ListedModel("m", reasoning = false)))
        val reloaded = store()
        assertNull(reloaded.roles.value.reasoningEffort(ModelRole.Main))
        assertFalse(reloaded.setReasoningEffort(ModelRole.Main, "high"))
        assertTrue(reloaded.setReasoningEffort(ModelRole.Main, null))
        reloaded.modelFor(ModelRole.Main)
        assertNull(setups.last().reasoningEffort)
    }

    @Test fun chatGptCatalogCannotIntroduceUltraAndAnOldUltraChoiceFallsBackToDefault() {
        val s = store()
        val p = s.connect("ChatGPT", ProviderConfig.Kind.ChatGpt, "https://example.test/v1", "k",
            listOf(ListedModel("m", reasoningEfforts = listOf("low", "ultra", "max"))))
        s.use(ModelRole.Main, p.id, "m", caps)
        val listed = s.provider(p.id)!!.models!!.single()
        assertEquals(listOf("low", "max"), ReasoningOptions.of(s.configFor(ModelRole.Main)!!, listed)!!.levels)
        assertFalse(s.setReasoningEffort(ModelRole.Main, "ultra"))
        assertTrue(s.setReasoningEffort(ModelRole.Main, "low"))
        // Simulate an ultra already persisted by an old version: cleared when read, so it isn't sent on and every call doesn't get HTTP 400.
        val file = tmp.root.resolve("providers.json")
        file.writeText(file.readText().replace("\"reasoningEffort\":\"low\"", "\"reasoningEffort\":\"ultra\""))
        val reloaded = store()
        assertNull(reloaded.roles.value.reasoningEffort(ModelRole.Main))
        reloaded.modelFor(ModelRole.Main)
        assertNull(setups.last().reasoningEffort)
    }

    @Test fun savedRoleEffortReachesRealResponsesAdapter() = runTest {
        MockWebServer().use { server ->
            server.start()
            val s = ProviderStore(tmp.root, AesGcmKeyCipher { key })
            val p = s.connect("Responses", ProviderConfig.Kind.OpenAiResponses, server.url("/v1").toString(), "k",
                listOf(ListedModel("m", reasoningEfforts = listOf("high"))))
            s.use(ModelRole.Main, p.id, "m", caps)
            s.setReasoningEffort(ModelRole.Main, "high")
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody("data: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\",\"output\":[]}}\n\n"))
            s.modelFor(ModelRole.Main)!!.complete("", emptyList(), emptyList())
            val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            assertEquals("high", body["reasoning"]!!.jsonObject["effort"]!!.jsonPrimitive.content)
        }
    }

    @Test fun savedRoleEffortReachesEveryAdapter() = runTest {
        MockWebServer().use { server ->
            server.start()
            val base = server.url("/").toString().trimEnd('/')
            for (protocol in listOf(ModelProtocol.ChatCompletions, ModelProtocol.Messages, ModelProtocol.GenerateContent)) {
                val s = ProviderStore(tmp.newFolder("p-${protocol.wire}"), AesGcmKeyCipher { key })
                val p = s.connect("P", ProviderConfig.Kind.of(protocol), base, "k",
                    listOf(ListedModel("m", endpoint = ModelEndpoint(protocol, base), reasoningEfforts = listOf("high"))))
                s.use(ModelRole.Main, p.id, "m", caps)
                assertTrue(s.setReasoningEffort(ModelRole.Main, "high"))
                val reply = when (protocol) {
                    ModelProtocol.ChatCompletions -> """{"choices":[{"finish_reason":"stop","message":{"content":"ok"}}]}"""
                    ModelProtocol.Messages -> """{"content":[],"stop_reason":"end_turn"}"""
                    else -> """{"candidates":[{"content":{"parts":[]},"finishReason":"STOP"}]}"""
                }
                server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(reply))
                s.modelFor(ModelRole.Main)!!.complete("", emptyList(), emptyList())
                val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
                val sent = when (protocol) {
                    ModelProtocol.ChatCompletions -> body["reasoning_effort"]
                    ModelProtocol.Messages -> body["output_config"]!!.jsonObject["effort"]
                    else -> body["generationConfig"]!!.jsonObject["thinkingConfig"]!!.jsonObject["thinkingLevel"]
                }
                assertEquals("high", sent!!.jsonPrimitive.content.lowercase())
            }
        }
    }

    /**
     * 한국향 포크: 서비스가 공식 문서에 적어 둔 추론 단계를 쓰는 두 규칙. 원본에서는 단계를 적어 둔 프리셋이 하나 있었고 그 프리셋으로 봤다(#563).
     * 그 프리셋을 빼서 지금은 단계를 적어 둔 프리셋이 없다. 규칙은 코드에 남아 있으므로, 문서의 단계를 돌려주는 자리에 가짜 값을 넣어 본다.
     */
    @Test fun documentedLevelsAreUsedWhenAServiceDeclaresThem() {
        val documented = { url: String -> if (url == "https://documented.example") listOf("none", "low", "high", "max") else emptyList() }
        val official = ProviderConfig("d1", ProviderConfig.Kind.OpenAiCompat, "https://documented.example", "m", caps)
        // 목록이 단계를 알려 주지 않으면 문서의 단계를 준다(서비스가 알려 준 것은 아니라고 표시한다)
        val unlisted = ReasoningOptions.of(official, ListedModel("m"), documented)!!
        assertEquals(listOf("none", "low", "high", "max"), unlisted.levels)
        assertFalse(unlisted.fromProvider)
        // 목록이 켜 둔 상태의 강도만 알려 주면(low / high / max) 문서에 있는 끄기(none)를 맨 앞에 덧붙인다
        val listed = ListedModel("m", reasoningEfforts = listOf("low", "high", "max"))
        val options = ReasoningOptions.of(official, listed, documented)!!
        assertEquals(listOf("none", "low", "high", "max"), options.levels)
        assertTrue(options.fromProvider)
        // 주소가 문서의 것과 다르면 목록대로만
        assertEquals(listOf("low", "high", "max"), ReasoningOptions.of(official.copy(baseUrl = "https://documented.example/v1"), listed, documented)!!.levels)
        // 목록에 이미 none이 있거나, 목록이 단계가 없다고 하면 덧붙이지 않는다
        assertEquals(listOf("none", "high"), ReasoningOptions.of(official, ListedModel("m", reasoningEfforts = listOf("none", "high")), documented)!!.levels)
        assertEquals(emptyList<String>(), ReasoningOptions.of(official, ListedModel("m", reasoningEfforts = emptyList()), documented)!!.levels)
        // 문서에 none이 없는 서비스에는 덧붙이지 않는다
        assertEquals(listOf("low", "high", "max"), ReasoningOptions.of(official, listed) { listOf("low", "high") }!!.levels)
        // 목록이 이 모델을 다른 방식(여기서는 Messages)으로 부르게 하면 OpenAI 호환 문서의 none은 해당하지 않는다
        val viaMessages = listed.copy(endpoint = ModelEndpoint(ModelProtocol.Messages, "https://documented.example/anthropic", null))
        assertEquals(listOf("low", "high", "max"), ReasoningOptions.of(official, viaMessages, documented)!!.levels)
        // 앱의 프리셋으로는(인자를 주지 않으면) 어느 주소에도 덧붙지 않는다
        assertEquals(listOf("low", "high", "max"), ReasoningOptions.of(official, listed)!!.levels)
    }
}
