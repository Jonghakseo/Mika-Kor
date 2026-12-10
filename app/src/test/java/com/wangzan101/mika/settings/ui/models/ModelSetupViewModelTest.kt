// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings.ui.models

import com.wangzan101.mika.core.model.ApiKeyText
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.ListFailure
import com.wangzan101.mika.core.model.ListedModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelEndpoint
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.model.ModelListResult
import com.wangzan101.mika.core.model.ModelProtocol
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.StopReason
import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.i18n.ChineseTexts
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.settings.AesGcmKeyCipher
import com.wangzan101.mika.settings.BaseUrlUpdate
import com.wangzan101.mika.settings.ClientSetup
import com.wangzan101.mika.settings.FeatureFlagsCapsuleTest.MemoryPrefs
import com.wangzan101.mika.settings.KeyCipher
import com.wangzan101.mika.settings.ProviderConfig
import com.wangzan101.mika.settings.ProviderPresets
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.RoleChoice
import com.wangzan101.mika.settings.apiKey
import com.wangzan101.mika.settings.choose
import com.wangzan101.mika.settings.configFor
import com.wangzan101.mika.settings.connect
import com.wangzan101.mika.settings.markTyped
import com.wangzan101.mika.settings.markVerified
import com.wangzan101.mika.settings.providerKey
import com.wangzan101.mika.settings.rememberModels
import com.wangzan101.mika.settings.save
import com.wangzan101.mika.voice.SpeechChoice
import com.wangzan101.mika.voice.SpeechSettings
import com.wangzan101.mika.voice.model.MemoryVoiceCatalogBackend
import com.wangzan101.mika.voice.model.SttBinding
import com.wangzan101.mika.voice.model.SttProtocol
import com.wangzan101.mika.voice.model.SttSelection
import com.wangzan101.mika.voice.model.SttSelectionController
import com.wangzan101.mika.voice.model.VoiceAccount
import com.wangzan101.mika.voice.model.VoiceAccountManager
import com.wangzan101.mika.voice.model.VoiceCapability
import com.wangzan101.mika.voice.model.VoiceCatalogStore
import com.wangzan101.mika.voice.model.VoiceCredentialBackend
import com.wangzan101.mika.voice.model.VoiceCredentialStore
import com.wangzan101.mika.voice.model.VoiceModel
import com.wangzan101.mika.voice.model.VoiceModelRef
import com.wangzan101.mika.voice.model.VoiceService
import com.wangzan101.mika.voice.model.voiceTestEnvironment
import javax.crypto.KeyGenerator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class ModelSetupViewModelTest {
    @get:Rule val texts = ChineseTexts()

    @get:Rule val tmp = TemporaryFolder()

    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    /** Model listing results by address; addresses not given list an empty table. */
    private val listing = mutableMapOf<String, ModelListResult>()
    private val listCalls = mutableListOf<Triple<ProviderConfig.Kind, String, String?>>()
    private val listHeaders = mutableListOf<Map<String, String>>()
    /** The next model listing throws this; used to confirm the exception is turned into a failure and doesn't take down the test coroutine. */
    private var listBoom: Throwable? = null
    private var ids = 0

    private fun store() = ProviderStore(
        tmp.root, AesGcmKeyCipher { key },
        newId = { "id${++ids}" },
        userAgent = "Mika/1.2.3",
        modelFactory = { cfg, _, _, setup -> built += cfg.model to setup; Fake(cfg.capabilities) { reply() } },
        modelLister = { kind, url, apiKey, headers ->
            listBoom?.let { throw it }
            listCalls += Triple(kind, url, apiKey)
            listHeaders += headers
            listing[url] ?: ModelListResult.Ok(emptyList())
        },
    )

    /** Models built (model name, request headers etc.); the result of explicit probes is decided by [reply]. */
    private val built = mutableListOf<Pair<String, ClientSetup>>()
    private var reply: suspend () -> ModelReply = { ModelReply(listOf(Part.ToolCall("c1", "get_time", "{}")), StopReason.ToolUse, null) }
    private val probes = mutableListOf<Triple<String, List<Message>, List<ToolSpec>>>()

    private inner class Fake(override val capabilities: Capabilities, private val answer: suspend () -> ModelReply) : ChatModel {
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            probes += Triple(system, messages, tools)
            return answer()
        }
    }

    // 한국향 포크에서는 목록의 첫 서비스가 OpenAI다. 아래 테스트들은 원본에서 처음 뜨는 폼이 OpenAI 호환 서비스(DeepSeek)라고 보고
    // 쓰였다. 그 프리셋을 뺐으므로, 성질이 가장 비슷한 OpenAI 호환 프리셋(Groq: 이미지 입력 없음, 모델 낱말 없음)으로 폼을 맞춰 놓고
    // 시작한다. 둘째 서비스로 쓰이던 중국 서비스 프리셋 자리에는 OpenRouter를 쓴다. 모델 이름은 지어낸 것이다.
    // 처음 뜨는 폼이 무엇인지는 [firstFormIsTheFirstPreset]이 따로 본다
    private fun TestScope.vm(s: ProviderStore = store()) =
        ModelSetupViewModel(s, backgroundScope, io = StandardTestDispatcher(testScheduler)).also { it.selectPreset("Groq") }

    @Test fun firstFormIsTheFirstPreset() = runTest {
        val fresh = ModelSetupViewModel(store(), backgroundScope, io = StandardTestDispatcher(testScheduler))
        assertEquals(ProviderPresets.all.first().label, fresh.state.value.form.preset)
        assertEquals("OpenAI", fresh.state.value.form.preset)
    }

    private val groqUrl = "https://api.groq.com/openai/v1"
    private val openRouterUrl = "https://openrouter.ai/api/v1"
    private val groqModels = ModelListResult.Ok(
        listOf(ListedModel("demo-chat"), ListedModel("demo-reasoner"), ListedModel("demo-coder", toolCalls = false)),
    )

    @Test fun migratedSpeechSelectionWritesCatalogWithoutLegacyDetection() = runTest {
        val catalog = VoiceCatalogStore(MemoryVoiceCatalogBackend(), migrated = true)
        catalog.upsertService(VoiceService("provider:p1", "Provider", VoiceAccount.ExistingProvider("p1")))
        catalog.upsertModel(VoiceModel("provider:p1", "whisper-1", "Whisper", stt = SttBinding(SttProtocol.AudioTranscriptions)))
        val ref = VoiceModelRef("provider:p1", "whisper-1", VoiceCapability.STT)
        val controller = voiceTestEnvironment(catalog).stt
        val legacy = SpeechSettings(MemoryPrefs())
        val vm = ModelSetupViewModel(
            store(), backgroundScope, io = StandardTestDispatcher(testScheduler), speech = legacy, stt = controller,
        )
        var picked = 0

        vm.pickSpeechModel("p1", "whisper-1") { picked++ }
        runCurrent()

        assertEquals(SttSelection.Model(ref), controller.current())
        assertEquals(SpeechChoice.Auto, legacy.choice.value)
        assertEquals(1, picked)
        vm.pickSttModel(ref) { picked++ }
        runCurrent()
        assertEquals(2, picked)
        legacy.noteSystemSilent()
        legacy.noteSystemSilent()
        assertTrue(legacy.systemSilent.value)
        vm.pickSpeech(SpeechChoice.System)
        runCurrent()
        assertEquals(SttSelection.Model(SttSelectionController.SYSTEM_STT_REF), controller.current())
        assertEquals(SpeechChoice.Auto, legacy.choice.value)
        assertFalse(legacy.systemSilent.value)
    }

    /** Model names don't restrict roles; only the main model is probed once first (no more probes once verified). */
    @Test fun modelNamesDoNotRestrictExplicitRoleChangesAndOnlyMainIsProbed() = runTest {
        val store = store()
        val id = "fishaudio/drama-3-int4"
        val provider = store.connect("Speech", ProviderConfig.Kind.OpenAiCompat, "https://tts.test/v1", null, listOf(ListedModel(id)))
        val vm = vm(store)
        for (role in listOf(ModelRole.Vision, ModelRole.Light, ModelRole.Main)) {
            vm.pick(role, provider.id, id)
            runCurrent()
            assertEquals(id, store.configFor(role)?.model)
        }
        assertEquals("只有主模型试调用", listOf(id), built.map { it.first })
        assertEquals(setOf(id), store.provider(provider.id)?.verifiedModels)
    }

    /** Main model probe failed (no tool call, model not found): the previous main model stays and the reason is given; vision and light aren't probed. */
    @Test fun failedMainProbeKeepsThePreviousMain() = runTest {
        val store = store()
        val p = store.connect("Relay", ProviderConfig.Kind.OpenAiCompat, "https://relay.test/v1", "k", listOf(ListedModel("a"), ListedModel("b")))
        assertTrue(store.use(ModelRole.Main, p.id, "a", ProviderPresets.custom.capabilities))
        val vm = vm(store)
        reply = { ModelReply(listOf(Part.Text("hi")), StopReason.EndTurn, null) }
        var picked = 0
        vm.pick(ModelRole.Main, p.id, "b") { picked++ }
        assertEquals(ListState.Running, vm.state.value.manualPick[p.id])
        runCurrent()
        assertEquals(0, picked)
        assertEquals("a", store.configFor(ModelRole.Main)?.model)
        assertEquals(ListState.Failed(tr(com.wangzan101.mika.R.string.model_probe_no_tools_pick, "b")), vm.state.value.manualPick[p.id])
        reply = { throw ModelError.ModelNotFound("b") }
        vm.pick(ModelRole.Main, p.id, "b"); runCurrent()
        assertEquals("a", store.configFor(ModelRole.Main)?.model)
        assertTrue((vm.state.value.manualPick[p.id] as ListState.Failed).message.contains("「b」"))
        assertTrue(store.provider(p.id)!!.verifiedModels.isEmpty())
        assertEquals(listOf("b", "b"), built.map { it.first })
        vm.pick(ModelRole.Light, p.id, "b"); runCurrent()
        assertEquals("b", store.configFor(ModelRole.Light)?.model)
        assertEquals("轻量不试调用", 2, built.size)
    }

    /** A typed light model is probed first: on failure (not found, no tool call) the previous light stays, and it isn't recorded as typed; ones picked from the list aren't probed. */
    @Test fun typedLightModelWithFailingProbeKeepsThePreviousLight() = runTest {
        val store = store()
        val p = store.connect("Relay", ProviderConfig.Kind.OpenAiCompat, "https://relay.test/v1", "k", listOf(ListedModel("a"), ListedModel("b")))
        assertTrue(store.use(ModelRole.Light, p.id, "a", ProviderPresets.custom.capabilities))
        val vm = vm(store)
        reply = { throw ModelError.ModelNotFound("typo") }
        var picked = 0
        vm.pickManual(ModelRole.Light, p.id, " typo ") { picked++ }
        assertEquals(ListState.Running, vm.state.value.manualPick[p.id])
        runCurrent()
        assertEquals(0, picked)
        assertEquals("a", store.configFor(ModelRole.Light)?.model)
        assertTrue((vm.state.value.manualPick[p.id] as ListState.Failed).message.contains("「typo」"))
        reply = { ModelReply(listOf(Part.Text("hi")), StopReason.EndTurn, null) }
        vm.pickManual(ModelRole.Light, p.id, "typo2"); runCurrent()
        assertEquals(ListState.Failed(tr(com.wangzan101.mika.R.string.model_probe_no_tools_pick, "typo2")), vm.state.value.manualPick[p.id])
        assertEquals("a", store.configFor(ModelRole.Light)?.model)
        assertTrue(store.provider(p.id)!!.typedModels.isEmpty())
        vm.pick(ModelRole.Light, p.id, "b"); runCurrent()
        assertEquals("b", store.configFor(ModelRole.Light)?.model)
        assertEquals("列表里选的轻量不试调用", listOf("typo", "typo2"), built.map { it.first })
    }

    /** A typed vision model that only replies without calling tools passes too (vision doesn't rely on tools): used, and recorded as typed and verified. */
    @Test fun typedVisionModelThatOnlyRepliesIsAccepted() = runTest {
        val store = store()
        val p = store.connect("Relay", ProviderConfig.Kind.OpenAiCompat, "https://relay.test/v1", "k", listOf(ListedModel("a")))
        val vm = vm(store)
        reply = { ModelReply(listOf(Part.Text("hi")), StopReason.EndTurn, null) }
        var picked = 0
        vm.pickManual(ModelRole.Vision, p.id, "vl-typed") { picked++ }
        runCurrent()
        assertEquals(1, picked)
        assertNull(vm.state.value.manualPick[p.id])
        assertEquals("vl-typed", store.configFor(ModelRole.Vision)?.model)
        assertEquals(setOf("vl-typed"), store.provider(p.id)?.typedModels)
        assertEquals(setOf("vl-typed"), store.provider(p.id)?.verifiedModels)
        assertEquals(listOf("vl-typed"), built.map { it.first })
    }

    /** A typed fallback is probed once and set only if it works; fallbacks picked from the list aren't probed. */
    @Test fun typedFallbackProbesOnce() = runTest {
        val store = store()
        val p = store.connect("Relay", ProviderConfig.Kind.OpenAiCompat, "https://relay.test/v1", "k", listOf(ListedModel("a"), ListedModel("b")))
        assertTrue(store.use(ModelRole.Main, p.id, "a", ProviderPresets.custom.capabilities))
        val vm = vm(store)
        var picked = 0
        vm.pickFallbackManual(ModelRole.Main, 0, p.id, "backup-typed") { picked++ }
        runCurrent()
        assertEquals(1, picked)
        assertEquals(listOf("backup-typed"), store.list().filter { it.id in store.roles.value.mainFallbacks }.map { it.model })
        assertEquals(setOf("backup-typed"), store.provider(p.id)?.typedModels)
        assertEquals(listOf("backup-typed"), built.map { it.first })
        reply = { throw ModelError.ModelNotFound("nope") }
        vm.pickFallbackManual(ModelRole.Light, 0, p.id, "nope"); runCurrent()
        assertTrue(vm.state.value.manualPick[p.id] is ListState.Failed)
        assertTrue(store.roles.value.lightFallbacks.isEmpty())
        vm.pickFallback(ModelRole.Light, 0, p.id, "b"); runCurrent()
        assertEquals(1, store.roles.value.lightFallbacks.size)
        assertEquals("列表里选的备援不试调用", listOf("backup-typed", "nope"), built.map { it.first })
    }

    /** A light model typed in "Use as" is probed first, and on failure the previous light stays; ones from the list are used directly without a request. */
    @Test fun typedLightViaUseAsIsProbedButListedLightIsNot() = runTest {
        val store = store()
        val p = store.connect("Relay", ProviderConfig.Kind.OpenAiCompat, "https://relay.test/v1", "k", listOf(ListedModel("a"), ListedModel("b")))
        assertTrue(store.use(ModelRole.Light, p.id, "a", ProviderPresets.custom.capabilities))
        val vm = vm(store)
        reply = { throw ModelError.ModelNotFound("typo") }
        var done = 0
        vm.useFromProvider(ModelRole.Light, p.id, "typo") { done++ }
        runCurrent()
        assertEquals(0, done)
        assertTrue(vm.state.value.manualPick[p.id] is ListState.Failed)
        assertEquals("a", store.configFor(ModelRole.Light)?.model)
        assertEquals(listOf("typo"), built.map { it.first })
        vm.useFromProvider(ModelRole.Light, p.id, "b") { done++ }
        runCurrent()
        assertEquals(1, done)
        assertEquals("b", store.configFor(ModelRole.Light)?.model)
        assertEquals("列表里的不试调用", 1, built.size)
    }

    /** A provider saved by skipping the test: a main model fallback picked from its list is probed first too; on failure that slot is untouched. Vision fallbacks aren't probed. */
    @Test fun mainFallbackFromAnUntestedProviderIsProbed() = runTest {
        val store = store()
        val listed = store.connect("Relay", ProviderConfig.Kind.OpenAiCompat, "https://relay.test/v1", "k", listOf(ListedModel("a"), ListedModel("b")))
        assertTrue(store.use(ModelRole.Main, listed.id, "a", ProviderPresets.custom.capabilities))
        val untested = store.connect("Local", ProviderConfig.Kind.OpenAiCompat, "http://127.0.0.1:8000/v1", null, emptyList(), untested = true)
        store.markTyped(untested.id, "local-m")
        assertTrue(store.provider(untested.id)!!.savedUntested)
        val vm = vm(store)
        vm.pickFallback(ModelRole.Main, 0, listed.id, "b"); runCurrent()
        assertTrue("列表里、测过的那家不试", built.isEmpty())
        vm.clearFallback(ModelRole.Main, 0); runCurrent()
        reply = { throw ModelError.ModelNotFound("local-m") }
        vm.pickFallback(ModelRole.Main, 0, untested.id, "local-m"); runCurrent()
        assertTrue(vm.state.value.manualPick[untested.id] is ListState.Failed)
        assertTrue(store.roles.value.mainFallbacks.isEmpty())
        assertEquals(listOf("local-m"), built.map { it.first })
        reply = { ModelReply(listOf(Part.ToolCall("c1", "get_time", "{}")), StopReason.ToolUse, null) }
        vm.pickFallback(ModelRole.Main, 0, untested.id, "local-m"); runCurrent()
        assertEquals(listOf("local-m"), store.list().filter { it.id in store.roles.value.mainFallbacks }.map { it.model })
        vm.pickFallback(ModelRole.Vision, 0, untested.id, "local-m"); runCurrent()
        assertEquals("看图备援不试", 2, built.size)
    }

    /** "Use as → Main model" probes first; on failure the previous main model stays; it switches only when the probe passes. */
    @Test fun useFromProviderProbesMainFirst() = runTest {
        val store = store()
        val p = store.connect("Relay", ProviderConfig.Kind.OpenAiCompat, "https://relay.test/v1", "k", listOf(ListedModel("xxx-tts-proxy")))
        assertTrue(store.use(ModelRole.Main, p.id, "old-main", ProviderPresets.custom.capabilities))
        val vm = vm(store)
        runCurrent()
        reply = { throw ModelError.ModelNotFound("xxx-tts-proxy") }
        var done = 0
        vm.useFromProvider(ModelRole.Main, p.id, "xxx-tts-proxy") { done++ }
        runCurrent()
        assertEquals(0, done)
        assertTrue(vm.state.value.manualPick[p.id] is ListState.Failed)
        assertEquals("old-main", store.configFor(ModelRole.Main)?.model)
        reply = { ModelReply(listOf(Part.ToolCall("c1", "get_time", "{}")), StopReason.ToolUse, null) }
        vm.useFromProvider(ModelRole.Main, p.id, "xxx-tts-proxy") { done++ }
        runCurrent()
        assertEquals(1, done)
        assertEquals("xxx-tts-proxy", store.configFor(ModelRole.Main)?.model)
        assertEquals(setOf("xxx-tts-proxy"), store.provider(p.id)?.verifiedModels)
        assertEquals(2, built.size)
    }

    private val localSpeechUrl = "http://192.168.2.231:8091/v1"

    /** First provider, no main model yet: with a model name typed in, only that one is tried, and made main if it works. */
    @Test fun firstProviderProbesOnlyTheTypedModelBeforeMakingItMain() = runTest {
        val models = listOf(ListedModel("fishaudio/drama-3-int4"), ListedModel("vendor/model-123"))
        listing[localSpeechUrl] = ModelListResult.Ok(models)
        val store = store()
        val vm = vm(store)
        vm.selectPreset(ProviderPresets.custom.label)
        vm.setBaseUrl(localSpeechUrl)
        vm.setManual(true)
        vm.setModel("private-tts")
        vm.testAndSave()
        runCurrent()

        val p = store.providers.value.single()
        assertEquals(models, p.models)
        assertEquals(setOf("private-tts"), p.typedModels)
        assertEquals(setOf("private-tts"), p.verifiedModels)
        assertEquals(listOf("private-tts"), built.map { it.first })
        assertEquals("private-tts", store.configFor(ModelRole.Main)?.model)
        assertFalse(vm.state.value.showForm)
        assertNull(vm.state.value.probeNote)
    }

    /** With a main model already set, "Test and save" only lists models: no chat request, main model unchanged. */
    @Test fun savingAnotherProviderOnlyListsModels() = runTest {
        val store = store()
        val first = store.connect("Relay", ProviderConfig.Kind.OpenAiCompat, "https://relay.test/v1", "k", listOf(ListedModel("a")))
        assertTrue(store.use(ModelRole.Main, first.id, "a", ProviderPresets.custom.capabilities))
        listing[groqUrl] = groqModels
        val vm = vm(store)
        vm.setApiKey("sk"); vm.testAndSave(); runCurrent()
        assertEquals(2, store.providers.value.size)
        assertEquals("a", store.configFor(ModelRole.Main)?.model)
        assertEquals(1, listCalls.size)
        assertTrue(built.isEmpty())
    }

    /** When model listing fails (for any reason), the typed model is probed directly instead: if the call fails, show the reason and don't save; if it works, save. */
    @Test fun settingsCatalogErrorsFallBackToProbingTheManualModel() = runTest {
        for ((i, failure) in listOf(ListFailure.Auth, ListFailure.Network).withIndex()) {
            val url = "http://192.168.2.${231 + i}:8091/v1"
            val store = store()
            val vm = vm(store)
            vm.selectPreset(ProviderPresets.custom.label)
            vm.setBaseUrl(url)
            vm.setManual(true)
            vm.setModel("fishaudio/drama-3-int4")
            listing[url] = ModelListResult.Failed(failure)
            reply = { throw ModelError.ModelNotFound("fishaudio/drama-3-int4") }
            vm.testAndSave()
            runCurrent()

            assertTrue(vm.state.value.form.test is ListState.Failed)
            assertTrue(store.providers.value.none { it.baseUrl == url })

            reply = { ModelReply(listOf(Part.ToolCall("c1", "get_time", "{}")), StopReason.ToolUse, null) }
            vm.testAndSave()
            runCurrent()

            val p = store.providers.value.single { it.baseUrl == url }
            assertEquals(setOf("fishaudio/drama-3-int4"), p.typedModels)
            assertEquals(setOf("fishaudio/drama-3-int4"), p.verifiedModels)
            if (i == 0) assertEquals("fishaudio/drama-3-int4", store.configFor(ModelRole.Main)?.model)
        }
    }

    @Test fun settingsWithNoCatalogCanSaveAManualModelWithoutTesting() = runTest {
        listing[localSpeechUrl] = ModelListResult.Failed(ListFailure.NotSupported)
        val store = store()
        val vm = vm(store)
        vm.selectPreset(ProviderPresets.custom.label)
        vm.setBaseUrl(localSpeechUrl)
        vm.testAndSave()
        runCurrent()
        assertTrue(vm.state.value.form.noList)
        vm.setModel("fishaudio/drama-3-int4")

        vm.saveWithoutTest()
        runCurrent()

        val p = store.providers.value.single()
        assertTrue(p.savedUntested)
        assertEquals(setOf("fishaudio/drama-3-int4"), p.typedModels)
        assertNull(store.roles.value.main)
        assertTrue(built.isEmpty())
    }

    @Test fun reconnectingSavesMixedCatalogWithoutProbing() = runTest {
        val models = listOf(
            ListedModel("fishaudio/drama-3-int4"),
            ListedModel("vendor/opaque-speech", unsupportedApis = listOf("/v1/audio/speech")),
            ListedModel("vendor/opaque-marked"),
            ListedModel("vendor/chat"),
        )
        listing[localSpeechUrl] = ModelListResult.Ok(models)
        val store = store()
        val p = store.connect("192.168.2.231", ProviderConfig.Kind.OpenAiCompat, localSpeechUrl, null, emptyList())
        val other = store.connect("Relay", ProviderConfig.Kind.OpenAiCompat, "https://relay.test/v1", "k", listOf(ListedModel("a")))
        assertTrue(store.use(ModelRole.Main, other.id, "a", ProviderPresets.custom.capabilities))
        val vm = vm(store)
        vm.selectPreset(ProviderPresets.custom.label)
        vm.setBaseUrl(localSpeechUrl)
        vm.testAndSave()
        runCurrent()

        assertTrue(built.isEmpty())
        assertEquals("a", store.configFor(ModelRole.Main)?.model)
        val saved = store.provider(p.id)!!
        assertEquals(models, saved.models)
    }

    /** A model in the catalog that Mika can't call (only other APIs listed): must be probed before being set as vision/light; not set if it fails. */
    @Test fun listedModelMikaCannotCallIsProbedBeforeBecomingVisionOrLight() = runTest {
        val store = store()
        val p = store.connect(
            "Relay", ProviderConfig.Kind.OpenAiCompat, "https://relay.test/v1", "k",
            listOf(ListedModel("vendor/chat"), ListedModel("vendor/opaque-image", unsupportedApis = listOf("/v1/images/generations"))),
        )
        val vm = vm(store)
        reply = { throw ModelError.ModelNotFound("no chat endpoint") }
        var done = 0
        vm.useFromProvider(ModelRole.Vision, p.id, "vendor/opaque-image") { done++ }
        runCurrent()
        assertEquals("没通过不落", 0, done)
        assertTrue(vm.state.value.manualPick[p.id] is ListState.Failed)
        assertNull(store.configFor(ModelRole.Vision))
        assertEquals(listOf("vendor/opaque-image"), built.map { it.first })
    }

    /** The model recommended during onboarding fails: the provider is still saved without a main model, the reason is given along with "Choose main model"; probing happens when one is chosen. */
    @Test fun onboardingKeepsTheProviderWithoutAMainWhenTheCandidateFails() = runTest {
        val model = ListedModel("fishaudio/drama-3-int4")
        listing[localSpeechUrl] = ModelListResult.Ok(listOf(model, ListedModel("vendor/chat")))
        reply = { ModelReply(listOf(Part.Text("hi")), StopReason.EndTurn, null) }
        val store = store()
        val vm = vm(store)
        vm.selectPreset(ProviderPresets.custom.label)
        vm.setBaseUrl(localSpeechUrl)
        vm.testAndSave()
        runCurrent()

        val p = store.providers.value.single()
        assertEquals(2, p.models?.size)
        assertEquals("只试一个", 1, built.size)
        assertNull(store.roles.value.main)
        assertFalse(vm.state.value.canNext)
        assertFalse(vm.state.value.showForm)
        val tried = built.single().first
        assertEquals(
            tr(com.wangzan101.mika.R.string.model_saved_no_main, tr(com.wangzan101.mika.R.string.model_probe_no_tools_pick, tried)),
            vm.state.value.probeNote,
        )
        assertEquals(p.id, vm.state.value.pickToProbe)
        reply = { ModelReply(listOf(Part.ToolCall("c1", "get_time", "{}")), StopReason.ToolUse, null) }
        vm.pick(ModelRole.Main, p.id, "vendor/chat"); runCurrent()
        assertEquals("vendor/chat", store.configFor(ModelRole.Main)?.model)
        assertNull(vm.state.value.probeNote)
        assertNull(vm.state.value.pickToProbe)
        assertTrue(vm.state.value.canNext)
    }

    /** The typed model is one the list says Mika can't call: don't try it, try the recommended chat model instead. */
    @Test fun onboardingSkipsATypedModelMikaCannotCallAndProbesAChatModel() = runTest {
        val model = ListedModel("vendor/opaque-speech", unsupportedApis = listOf("/v1/audio/speech"))
        listing[localSpeechUrl] = ModelListResult.Ok(listOf(model, ListedModel("vendor/chat")))
        val store = store()
        val vm = vm(store)
        vm.selectPreset(ProviderPresets.custom.label)
        vm.setBaseUrl(localSpeechUrl)
        vm.setManual(true)
        vm.setModel(model.id)
        vm.testAndSave()
        runCurrent()

        assertEquals(listOf("vendor/chat"), built.map { it.first })
        assertEquals("vendor/chat", store.configFor(ModelRole.Main)?.model)
        assertEquals(setOf("vendor/chat"), store.providers.value.single().verifiedModels)
    }

    /** First provider: saved as soon as models are listed, then the recommended one makes one tool call, and becomes main if it works. */
    @Test fun testAndSaveProbesTheRecommendedModelForTheFirstMain() = runTest {
        listing[groqUrl] = groqModels
        val store = store()
        val vm = vm(store)
        runCurrent()
        assertTrue("还没有服务商时表单展开", vm.state.value.showForm)
        assertFalse(vm.state.value.form.canTest)
        assertFalse(vm.state.value.canNext)
        vm.setApiKey("sk-1")
        assertTrue(vm.state.value.form.canTest)
        vm.testAndSave()
        assertEquals(ListState.Running, vm.state.value.form.test)
        runCurrent()
        assertEquals(Triple(ProviderConfig.Kind.OpenAiCompat, groqUrl, "sk-1"), listCalls.single())
        val p = store.providers.value.single()
        assertEquals("Groq", p.name)
        assertEquals(3, p.models?.size)
        assertEquals("sk-1", store.providerKey(p.id))
        assertEquals(listOf("demo-chat"), built.map { it.first })
        assertEquals("demo-chat", store.configFor(ModelRole.Main)?.model)
        assertEquals(1, store.list().size)
        val s = vm.state.value
        assertEquals(setOf("demo-chat"), s.providers.single().verifiedModels)
        assertFalse("保存后表单收起", s.showForm)
        assertEquals("", s.form.apiKey)
        assertEquals(ListState.Idle, s.form.test)
        assertNull(s.probeNote)
        assertTrue(s.canNext)
    }

    @Test fun failedTestShowsReasonAndSavesNothing() = runTest {
        listing[groqUrl] = ModelListResult.Failed(ListFailure.Auth)
        val store = store()
        val vm = vm(store)
        vm.setApiKey("bad"); vm.testAndSave(); runCurrent()
        assertEquals(ListState.Failed(ListFailure.Auth.text), vm.state.value.form.test)
        assertTrue(store.providers.value.isEmpty())
        assertTrue(store.list().isEmpty())
        assertFalse(vm.state.value.canNext)
        assertTrue(vm.state.value.showForm)
        vm.setApiKey("good")
        assertEquals(ListState.Idle, vm.state.value.form.test)
        assertEquals("good", vm.state.value.form.apiKey)
    }

    @Test fun providerSessionHeaderIsRememberedWhenListingWithoutAChatProbe() = runTest {
        val go = ProviderPresets.all.first { it.sessionHeader != null }
        listing[go.baseUrl] = ModelListResult.Ok(listOf(ListedModel("glm-x", toolCalls = true)))
        val store = store()
        val vm = vm(store)
        vm.selectPreset(go.label)
        vm.setApiKey("k")
        vm.testAndSave()
        runCurrent()

        assertEquals(go.sessionHeader, store.providers.value.single().sessionHeader)
        assertTrue(listHeaders.single()[go.sessionHeader].orEmpty().isNotEmpty())
        assertEquals(listOf("glm-x"), built.map { it.first })
    }

    /** When the Cloudflare Workers AI catalog isn't available, enter the account and model ID and save directly. */
    @Test fun cloudflarePresetFullFlowFromAccountIdToSavedProvider() = runTest {
        val cf = ProviderPresets.all.first { it.label == "Cloudflare Workers AI" }
        val store = store()
        val vm = vm(store)

        vm.selectPreset(cf.label)
        var form = vm.state.value.form
        assertTrue(form.isCloudflare)
        assertFalse("Cloudflare 单独展示 Account ID 输入项", form.urlEditable)
        assertFalse(form.canTest)
        assertEquals(tr(com.wangzan101.mika.R.string.model_url_account_id), form.urlProblem)

        // User enters Account ID and API Key
        val actualUrl = "https://api.cloudflare.com/client/v4/accounts/my_acc_123/ai/v1"
        vm.setAccountId("my_acc_123")
        vm.setApiKey("cf_token_xyz")
        form = vm.state.value.form
        assertEquals("my_acc_123", form.accountId)
        assertEquals(actualUrl, form.baseUrl)
        assertNull(form.urlProblem)
        assertTrue(form.canTest)

        // Cloudflare provides no model listing API (GET /models returns 405/NotSupported)
        listing[actualUrl] = ModelListResult.Failed(ListFailure.NotSupported)
        vm.testAndSave(); runCurrent()

        form = vm.state.value.form
        assertTrue(form.noList)
        assertFalse("Requires model name to probe", form.canTest)

        // User enters the model name @cf/openai/gpt-oss-20b
        vm.setModel("@cf/openai/gpt-oss-20b")
        assertTrue(vm.state.value.form.canTest)

        vm.saveWithoutTest(); runCurrent()
        assertFalse("保存后关闭表单", vm.state.value.showForm)
        val saved = store.providers.value.single()
        assertEquals("Cloudflare Workers AI (my_a…_123)", saved.name)
        assertEquals(actualUrl, saved.baseUrl)
        assertEquals(setOf("@cf/openai/gpt-oss-20b"), saved.typedModels)
        assertTrue(saved.verifiedModels.isEmpty())
        assertNull(store.roles.value.main)
        assertTrue(built.isEmpty())
    }

    /** Custom form filled in with a provider's official address: suggest that provider's preset; when the address is the preset's but the API type differs, say that too; the key is kept when switching. */
    @Test fun officialHostSuggestsThePreset() = runTest {
        val vm = vm()
        vm.selectPreset(ProviderPresets.custom.label)
        vm.setBaseUrl("https://models.example.com/v1")
        assertNull(vm.state.value.form.suggestedPreset)
        vm.setBaseUrl("https://generativelanguage.googleapis.com")
        vm.setApiKey("gk")
        val f = vm.state.value.form
        assertEquals("Gemini", f.suggestedPreset?.label)
        assertTrue(f.presetKindMismatch)
        assertEquals(
            "这是「Gemini」的官方地址，用它的预设更省事：地址和接口类型都已填好。接口类型也对不上：「Gemini」用的是 Gemini 接口，这里选的是 OpenAI 兼容。",
            ModelSetupCopy.presetSuggestion(f),
        )
        assertEquals(ProviderConfig.Kind.Gemini, f.exampleKind)
        // Another path on the same host (such as its compatible API): still suggested, but without saying the API type is wrong
        vm.setBaseUrl("https://generativelanguage.googleapis.com/v1beta/openai")
        assertEquals("Gemini", vm.state.value.form.suggestedPreset?.label)
        assertFalse(vm.state.value.form.presetKindMismatch)
        vm.setKind(ProviderConfig.Kind.Gemini)
        vm.setBaseUrl("https://api.anthropic.com")
        assertEquals("Anthropic", vm.state.value.form.suggestedPreset?.label)
        assertTrue(vm.state.value.form.presetKindMismatch)
        vm.selectPreset("Anthropic")
        val after = vm.state.value.form
        assertEquals(ProviderConfig.Kind.Anthropic, after.kind)
        assertEquals("gk", after.apiKey)
        assertNull("选了预设就不再建议", after.suggestedPreset)
    }

    /** Typed in: the main model is probed first (just this one), and if it works recorded as typed and verified; fallbacks aren't probed. */
    /** A provider that offers no list: the main model is probed first; a main model fallback not in the catalog (typed in) is probed once too; a light fallback picked from the list isn't. */
    @Test fun manualMainIsProbedOnceAndUnlistedMainFallbackIsProbedToo() = runTest {
        val store = store()
        val provider = store.connect("Local", ProviderConfig.Kind.OpenAiCompat, "https://chat.test/v1", "", emptyList())
        val vm = vm(store)
        var picked = 0
        vm.pick(ModelRole.Main, provider.id, " qwen3 ") { picked++ }
        vm.pickFallback(ModelRole.Main, 0, provider.id, "ignored-while-running") { picked++ }
        runCurrent()
        vm.pickFallback(ModelRole.Main, 0, provider.id, "qwen3-backup") { picked++ }
        runCurrent()

        assertEquals(2, picked)
        assertEquals("qwen3", store.configFor(ModelRole.Main)?.model)
        assertEquals(listOf("qwen3-backup"), store.list().filter { it.id in store.roles.value.mainFallbacks }.map { it.model })
        assertEquals(setOf("qwen3", "qwen3-backup"), store.provider(provider.id)?.typedModels)
        assertEquals(setOf("qwen3", "qwen3-backup"), store.provider(provider.id)?.verifiedModels)
        assertEquals(listOf("qwen3", "qwen3-backup"), built.map { it.first })
        assertEquals(2, probes.size)
    }

    /** Providers without a list saved by old versions (typed models never tried): warn; when "Test again" works the warning goes away and it is recorded; if not, give the reason. */
    @Test fun unverifiedManualModelsWarnUntilRetested() = runTest {
        val store = store()
        val p = store.connect("generativelanguage.googleapis.com", ProviderConfig.Kind.OpenAiCompat, "https://generativelanguage.googleapis.com", "k", emptyList())
        store.use(ModelRole.Main, p.id, "gemini", ProviderPresets.custom.capabilities)
        val vm = vm(store)
        runCurrent()
        assertEquals(listOf("gemini"), vm.state.value.unverified(vm.state.value.providers.single()))
        store.use(ModelRole.Light, p.id, "backup", ProviderPresets.custom.capabilities)
        runCurrent()
        reply = { throw ModelError.ModelNotFound("gemini") }
        vm.retestModel(p.id, "gemini"); runCurrent()
        assertEquals(
            ListState.Failed("模型「gemini」不存在。要填服务商文档里完整的模型 ID（例如 gemini-flash-latest）。"),
            vm.state.value.retest[p.id to "gemini"],
        )
        assertEquals(setOf("gemini", "backup"), vm.state.value.unverified(vm.state.value.providers.single()).toSet())
        reply = { ModelReply(listOf(Part.ToolCall("c1", "get_time", "{}")), StopReason.ToolUse, null) }
        vm.retestModel(p.id, "gemini"); runCurrent()
        assertNull(vm.state.value.retest[p.id to "gemini"])
        assertEquals(listOf("backup"), vm.state.value.unverified(vm.state.value.providers.single()))
        assertEquals(listOf("gemini", "gemini"), built.map { it.first })
        // Providers with a list get no warning
        listing[groqUrl] = groqModels
        vm.openForm(); vm.selectPreset("Groq"); vm.setApiKey("sk"); vm.testAndSave(); runCurrent()
        val ds = vm.state.value.providers.first { it.name == "Groq" }
        vm.pick(ModelRole.Light, ds.id, "demo-coder"); runCurrent()
        assertEquals(emptyList<String>(), vm.state.value.unverified(vm.state.value.providers.first { it.name == "Groq" }))
    }

    /** Plain http: no hint for this phone or the local network; a warning for other addresses, and testing is still possible. */
    @Test fun plainHttpToARemoteHostWarnsButDoesNotBlock() = runTest {
        val vm = vm()
        vm.selectPreset(ProviderPresets.custom.label)
        vm.setBaseUrl("http://192.168.1.10:11434/v1")
        assertNull(vm.state.value.form.unencryptedWarning)
        vm.setBaseUrl("https://models.example.com/v1")
        assertNull(vm.state.value.form.unencryptedWarning)
        vm.setBaseUrl("http://models.example.com/v1")
        assertEquals("这个地址不加密，API Key 和对话内容可能被同一网络里的人看到。", vm.state.value.form.unencryptedWarning)
        vm.setApiKey("k")
        assertTrue(vm.state.value.form.canTest)
    }

    @Test fun addingTwoProvidersInARowKeepsTheFirstMain() = runTest {
        listing[groqUrl] = groqModels
        listing[openRouterUrl] = ModelListResult.Ok(listOf(ListedModel("other-vl", vision = true), ListedModel("other-max")))
        val store = store()
        val vm = vm(store)
        vm.setApiKey("sk"); vm.testAndSave(); runCurrent()
        vm.pick(ModelRole.Main, store.providers.value.single().id, "demo-chat"); runCurrent()
        val main = store.roles.value.main
        vm.openForm()
        assertTrue(vm.state.value.showForm)
        vm.selectPreset("OpenRouter")
        vm.setApiKey("qk"); vm.testAndSave(); runCurrent()
        assertEquals(listOf("Groq", "OpenRouter"), vm.state.value.providers.map { it.name })
        assertEquals(listOf("sk", "qk"), store.providers.value.map { store.providerKey(it.id) })
        assertEquals("第二家不改主模型", main, store.roles.value.main)
        assertEquals(1, store.list().size)
        assertFalse(vm.state.value.showForm)
    }

    @Test fun visionCanComeFromAnotherProvider() = runTest {
        listing[groqUrl] = groqModels
        listing[openRouterUrl] = ModelListResult.Ok(listOf(ListedModel("other-max"), ListedModel("other-plain", toolCalls = false)))
        val store = store()
        val vm = vm(store)
        vm.setApiKey("sk"); vm.testAndSave(); runCurrent()
        vm.pick(ModelRole.Main, store.providers.value.single().id, "demo-chat"); runCurrent()
        vm.openForm(); vm.selectPreset("OpenRouter"); vm.setApiKey("qk"); vm.testAndSave(); runCurrent()
        val second = vm.state.value.providers.first { it.name == "OpenRouter" }
        // The picker lists all models of all providers, not filtered by capability
        assertEquals(listOf(3, 2), vm.state.value.providers.map { vm.state.value.options(it).size })
        vm.pick(ModelRole.Vision, second.id, "other-plain"); runCurrent()
        val vision = store.configFor(ModelRole.Vision)!!
        assertEquals("other-plain", vision.model)
        assertEquals(second.id, vision.providerId)
        assertTrue("选了看图就记看图", vision.capabilities.vision)
        assertEquals("qk", store.apiKey(vision.id))
        assertEquals("demo-chat", store.configFor(ModelRole.Main)?.model)
        assertTrue(vm.state.value.picked(ModelRole.Vision, second.id, "other-plain"))
        assertEquals(listOf(ModelRole.Vision), vm.state.value.rolesOf(second))
        // Use main model: vision uses the main model, and there is no separate vision config any more
        vm.choose(ModelRole.Vision, RoleChoice.SameAsMain); runCurrent()
        assertEquals("demo-chat", store.configFor(ModelRole.Vision)?.model)
        assertFalse(vm.state.value.picked(ModelRole.Vision, second.id, "other-plain"))
        assertEquals(1, store.list().size)
        assertEquals(emptyList<ModelRole>(), vm.state.value.rolesOf(second))
        // None
        vm.choose(ModelRole.Vision, RoleChoice.Off); runCurrent()
        assertNull(store.configFor(ModelRole.Vision))
        assertEquals(RoleChoice.Off, vm.state.value.roles.vision)
    }

    @Test fun pickingMainMarksToolCallsAndSwitchesProvider() = runTest {
        listing[groqUrl] = groqModels
        val store = store()
        val vm = vm(store)
        vm.setApiKey("sk"); vm.testAndSave(); runCurrent()
        val p = store.providers.value.single()
        vm.pick(ModelRole.Main, p.id, "demo-coder"); runCurrent()
        val main = store.configFor(ModelRole.Main)!!
        assertEquals("demo-coder", main.model)
        assertTrue(main.capabilities.toolCalls)
        vm.pick(ModelRole.Main, p.id, "demo-chat"); runCurrent()
        assertEquals("demo-chat", store.configFor(ModelRole.Main)?.model)
        assertEquals("没人用的配置删掉", 1, store.list().size)
    }

    @Test fun nextNeedsAMainModel() = runTest {
        val store = store()
        val vm = vm(store)
        vm.selectPreset("自定义")
        vm.setBaseUrl("http://192.168.1.5:8000/v1")
        assertTrue("自定义的 OpenAI 兼容接口可以不填 Key", vm.state.value.form.canTest)
        listing["http://192.168.1.5:8000/v1"] = ModelListResult.Failed(ListFailure.NotSupported)
        vm.testAndSave(); runCurrent()
        // Service provides no list: a model name is needed first, nothing saved
        assertTrue(store.providers.value.isEmpty())
        assertFalse(vm.state.value.canNext)
        // The typed model can be saved directly. The next step requires explicitly choosing a main model.
        vm.setModel("chatty"); vm.saveWithoutTest(); runCurrent()
        val p = store.providers.value.single()
        assertEquals("192.168.1.5", p.name)
        assertEquals(emptyList<ListedModel>(), p.models)
        assertFalse(vm.state.value.canNext)
        vm.pick(ModelRole.Main, p.id, " qwen3 "); runCurrent()
        assertEquals("qwen3", store.configFor(ModelRole.Main)?.model)
        assertTrue(vm.state.value.canNext)
        assertEquals(listOf("qwen3"), built.map { it.first })
        assertEquals(setOf("qwen3", "chatty"), vm.state.value.options(vm.state.value.providers.single()).map { it.id }.toSet())
    }

    @Test fun pickerListsProvidersWithoutRememberedListOnce() = runTest {
        val store = store()
        store.save(ProviderConfig("old", ProviderConfig.Kind.Anthropic, "https://api.anthropic.com", "claude-x",
            Capabilities(true, true, 200_000, false), "Anthropic"), "ak")
        store.choose(ModelRole.Main, RoleChoice.Model("old"))
        listing["https://api.anthropic.com"] = ModelListResult.Ok(listOf(ListedModel("claude-x"), ListedModel("claude-y")))
        val vm = vm(store)
        runCurrent()
        val p = vm.state.value.providers.single()
        assertNull(p.models)
        assertEquals(listOf("claude-x"), vm.state.value.options(p).map { it.id })
        vm.ensureListed(); runCurrent()
        vm.ensureListed(); runCurrent()
        assertEquals(1, listCalls.size)
        assertEquals("ak", listCalls.single().third)
        assertEquals(listOf("claude-x", "claude-y"), vm.state.value.options(vm.state.value.providers.single()).map { it.id })
        assertTrue("已有的配置保留它的能力", vm.state.value.options(vm.state.value.providers.single()).first().capabilities.vision)
    }

    @Test fun refreshFailureIsShownAndRemovingProviderDropsItsRoles() = runTest {
        listing[groqUrl] = groqModels
        val store = store()
        val vm = vm(store)
        vm.setApiKey("sk"); vm.testAndSave(); runCurrent()
        val p = store.providers.value.single()
        listing[groqUrl] = ModelListResult.Failed(ListFailure.Network)
        vm.refresh(p.id); runCurrent()
        assertEquals(ListState.Failed(ListFailure.Network.text), vm.state.value.listing[p.id])
        assertEquals("失败时保留原来的列表", 3, store.providers.value.single().models?.size)
        vm.changeKey(p.id, "sk2"); runCurrent()
        assertEquals("sk2", store.providerKey(p.id))
        vm.removeProvider(p.id); runCurrent()
        assertTrue(store.providers.value.isEmpty())
        assertTrue(store.list().isEmpty())
        assertEquals(com.wangzan101.mika.settings.RoleChoices(), store.roles.value)
        assertFalse(vm.state.value.canNext)
        assertTrue(vm.state.value.showForm)
    }

    @Test fun copyTagsMarkGuessedCapabilities() {
        val o = com.wangzan101.mika.settings.ModelOptions.merge(
            listOf(ListedModel("a"), ListedModel("b", toolCalls = true, contextTokens = 64_000), ListedModel("c", toolCalls = false)),
            Capabilities(true, false, 64_000, false),
        )
        assertEquals(listOf("工具调用 · 未确认" to false), ModelSetupCopy.tags(o[0]))
        assertEquals(listOf("工具调用" to true, "64K" to false), ModelSetupCopy.tags(o[1]))
        assertEquals(listOf("不支持工具调用" to false), ModelSetupCopy.tags(o[2]))
    }

    /** Custom providers can be named (leading and trailing whitespace trimmed); when left empty, the address's host name is used. The same address with different names is two providers. */
    @Test fun customProviderUsesTheGivenNameOrFallsBackToTheHost() = runTest {
        val url = "https://relay.example.com/v1"
        listing[url] = ModelListResult.Ok(listOf(ListedModel("m1")))
        val store = store()
        val vm = vm(store)
        vm.selectPreset(ProviderPresets.custom.label); vm.setBaseUrl(url); vm.setApiKey("k1")
        assertEquals("relay.example.com", vm.state.value.form.defaultName)
        vm.setName("  我的中转  ")
        vm.testAndSave(); runCurrent()
        assertEquals(listOf("我的中转"), store.providers.value.map { it.name })
        assertEquals("", vm.state.value.form.name)

        vm.openForm()
        vm.selectPreset(ProviderPresets.custom.label); vm.setBaseUrl(url); vm.setApiKey("k2"); vm.setName("   ")
        vm.testAndSave(); runCurrent()
        val names = store.providers.value.map { it.name }
        assertEquals(listOf("我的中转", "relay.example.com"), names)
        assertEquals(listOf("k1", "k2"), store.providers.value.map { store.providerKey(it.id) })
    }

    /** Names have a length cap; cleared when switching to a preset; if the address is a preset's, the default name is the preset name; preset names are unaffected by the name in the form. */
    @Test fun customNameIsCappedAndOnlyAppliesToCustom() = runTest {
        val vm = vm()
        vm.selectPreset(ProviderPresets.custom.label)
        vm.setName("名".repeat(ModelSetupViewModel.MAX_NAME + 8))
        assertEquals(ModelSetupViewModel.MAX_NAME, vm.state.value.form.name.length)
        // Cut by character: an emoji isn't cut in half
        vm.setName("😀".repeat(ModelSetupViewModel.MAX_NAME + 3))
        val capped = vm.state.value.form.name
        assertEquals(ModelSetupViewModel.MAX_NAME, capped.codePointCount(0, capped.length))
        assertEquals("😀".repeat(ModelSetupViewModel.MAX_NAME), capped)
        vm.setBaseUrl(groqUrl)
        assertEquals("Groq", vm.state.value.form.defaultName)
        vm.selectPreset("Groq")
        assertEquals("", vm.state.value.form.name)
        assertEquals("Groq", vm.state.value.form.copy(name = "别的名字").providerName)
    }

    /** When model listing errors, show the reason and open the manual field; testing again after typing probes this model, and saves it if it works. */
    @Test fun listErrorShowsTheReasonAndOpensTheModelField() = runTest {
        for ((i, failure) in listOf(ListFailure.Auth, ListFailure.Server, ListFailure.BadResponse).withIndex()) {
            val url = "https://relay$i.example.com/v1"
            listing[url] = ModelListResult.Failed(failure)
            val store = store()
            val vm = vm(store)
            vm.selectPreset(ProviderPresets.custom.label); vm.setBaseUrl(url); vm.setApiKey("k")
            vm.testAndSave(); runCurrent()
            val f = vm.state.value.form
            assertEquals(ListState.Failed(failure.text), f.test)
            assertTrue("出错后可以手填", f.showModel)
            assertTrue(store.providers.value.none { it.baseUrl == url })
            vm.setModel("plan-model"); vm.testAndSave(); runCurrent()
            val p = store.providers.value.single { it.baseUrl == url }
            assertEquals(setOf("plan-model"), p.typedModels)
            assertEquals(setOf("plan-model"), p.verifiedModels)
            assertEquals("plan-model", built.last().first)
        }
    }

    /** When the list already has the model, its catalog record is used. */
    @Test fun typedModelThatIsListedIsNotMarkedTyped() = runTest {
        listing[groqUrl] = groqModels
        val store = store()
        val vm = vm(store)
        vm.setApiKey("sk"); vm.setManual(true); vm.setModel("demo-reasoner"); vm.testAndSave(); runCurrent()
        assertEquals(listOf("demo-reasoner"), built.map { it.first })
        val p = store.providers.value.single()
        assertEquals(emptySet<String>(), p.typedModels)
        assertEquals("demo-reasoner", store.configFor(ModelRole.Main)?.model)
        // Collapsing "Enter a model name yourself" drops the typed one
        vm.openForm(); vm.setApiKey("sk"); vm.setManual(true); vm.setModel("x"); vm.setManual(false)
        assertEquals("", vm.state.value.form.typedModel)
    }

    /** A provider with a list can also be typed into on the picker; if it works it is recorded as typed, survives a list refresh, and is labeled "Typed in". */
    @Test fun pickerAllowsTypingAModelForAListedProvider() = runTest {
        val store = store()
        val p = store.connect("Groq", ProviderConfig.Kind.OpenAiCompat, groqUrl, "sk", groqModels.models)
        val vm = vm(store)
        runCurrent()
        vm.pick(ModelRole.Light, p.id, "demo-v9"); runCurrent()
        assertEquals(setOf("demo-v9"), store.provider(p.id)?.typedModels)
        assertEquals("存进文件", setOf("demo-v9"), store().provider(p.id)?.typedModels)
        store.rememberModels(p.id, groqModels.models)
        vm.pick(ModelRole.Light, p.id, "demo-chat"); runCurrent()
        val options = vm.state.value.options(store.provider(p.id)!!)
        assertTrue(options.single { it.id == "demo-v9" }.typed)
        assertFalse(options.single { it.id == "demo-chat" }.typed)
        // Picking from the list isn't recorded as typed
        vm.pick(ModelRole.Main, p.id, "demo-chat"); runCurrent()
        assertEquals(setOf("demo-v9"), store.provider(p.id)?.typedModels)
    }

    // ---------- Save directly without testing ----------

    /** Not a single network call: no model listing, no probe, only storing the address, the key and the fact that it is "untested". */
    @Test fun saveWithoutTestStoresProviderWithoutListingOrProbe() = runTest {
        val store = store()
        val vm = vm(store)
        vm.setApiKey("sk-1"); vm.saveWithoutTest(); runCurrent()
        assertTrue("一次列模型都没调", listCalls.isEmpty())
        assertTrue("一次试调用都没有", built.isEmpty())
        val p = store.providers.value.single()
        assertEquals("Groq", p.name)
        assertEquals("sk-1", store.providerKey(p.id))
        assertEquals(emptyList<ListedModel>(), p.models)
        assertEquals(emptySet<String>(), p.verifiedModels)
        assertTrue("标成没测过", p.savedUntested)
        // Still there in the file
        assertTrue(store().provider(p.id)!!.savedUntested)
        // Left for the user to choose a main model explicitly.
        assertNull(store.roles.value.main)
        val s = vm.state.value
        assertFalse("保存后表单收起", s.showForm)
        assertEquals("", s.form.apiKey)
        assertEquals(ListState.Idle, s.form.test)
        assertTrue("存好后说清它没测过", s.probeNote?.contains(p.name) == true)
    }

    /** A typed model saved by skipping the test: after reopening, choosing it as the main model probes it once first, and it is used only if it works (and the provider no longer counts as untested). */
    @Test fun savedManualModelIsProbedOnceBeforeBecomingMainAfterReload() = runTest {
        val store = store()
        val vm = vm(store)
        vm.setApiKey("sk")
        vm.setManual(true)
        vm.setModel("demo-v9")
        vm.saveWithoutTest()
        runCurrent()
        assertTrue(listCalls.isEmpty())
        val p = store.providers.value.single()
        assertEquals(setOf("demo-v9"), p.typedModels)
        assertNull(store.roles.value.main)

        val reloaded = store()
        val again = vm(reloaded)
        again.pick(ModelRole.Main, p.id, "demo-v9")
        runCurrent()

        assertEquals("demo-v9", reloaded.configFor(ModelRole.Main)?.model)
        assertFalse(reloaded.provider(p.id)!!.savedUntested)
        assertEquals(setOf("demo-v9"), reloaded.provider(p.id)!!.verifiedModels)
        assertEquals(listOf("demo-v9"), built.map { it.first })
    }

    /** With a main model already set, saving another provider by skipping the test: main model unchanged. */
    @Test fun saveWithoutTestKeepsTheCurrentMainModel() = runTest {
        listing[groqUrl] = groqModels
        val store = store()
        val vm = vm(store)
        vm.setApiKey("sk-1"); vm.testAndSave(); runCurrent()
        vm.pick(ModelRole.Main, store.providers.value.single().id, "demo-chat"); runCurrent()
        val main = store.configFor(ModelRole.Main)
        assertEquals("demo-chat", main?.model)
        vm.openForm(); vm.selectPreset(ProviderPresets.custom.label)
        vm.setBaseUrl("http://127.0.0.1:11434/v1"); vm.setManual(true); vm.setModel("local-model")
        vm.saveWithoutTest(); runCurrent()
        assertEquals(main, store.configFor(ModelRole.Main))
    }

    /** Address malformed, or a required key missing: nothing is saved. */
    @Test fun saveWithoutTestRefusesAnInvalidForm() = runTest {
        val store = store()
        val vm = vm(store)
        assertFalse("还没填 Key", vm.state.value.form.canSaveUntested)
        vm.saveWithoutTest(); runCurrent()
        assertTrue(store.providers.value.isEmpty())
        vm.selectPreset(ProviderPresets.custom.label)
        vm.setBaseUrl("api.example.com")
        vm.setApiKey("sk")
        assertFalse("地址没写协议", vm.state.value.form.canSaveUntested)
        vm.saveWithoutTest(); runCurrent()
        assertTrue(store.providers.value.isEmpty())
        // Self-run services need no key and can be saved
        vm.setBaseUrl("http://127.0.0.1:11434/v1")
        vm.setApiKey("")
        assertTrue(vm.state.value.form.canSaveUntested)
    }

    @Test fun updateBaseUrlUpdatesStateAndRefreshesModelsFromNewHost() = runTest {
        val s = store()
        val p = s.connect(
            "Ollama", ProviderConfig.Kind.OpenAiCompat, "http://192.168.1.10:11434/v1", "k1",
            listOf(ListedModel("llama3")),
        )
        listing["http://machine.local:11434/v1"] = ModelListResult.Ok(listOf(ListedModel("qwen3")))
        val vm = vm(s)
        runCurrent()

        assertEquals(BaseUrlUpdate.Updated, vm.updateBaseUrl(p.id, "http://machine.local:11434/v1/"))
        assertEquals("http://machine.local:11434/v1", vm.state.value.providers.single().baseUrl)
        runCurrent()

        assertEquals(listOf("http://machine.local:11434/v1"), listCalls.map { it.second })
        assertEquals(listOf("qwen3"), vm.state.value.providers.single().models?.map { it.id })
    }

    @Test fun updateBaseUrlRejectsInvalidAndDuplicateWithoutRefreshing() = runTest {
        val s = store()
        val a = s.connect("Ollama", ProviderConfig.Kind.OpenAiCompat, "http://192.168.1.10:11434/v1", "k1", emptyList())
        val b = s.connect("Ollama", ProviderConfig.Kind.OpenAiCompat, "http://192.168.1.20:11434/v1", "k2", emptyList())
        val vm = vm(s)
        runCurrent()

        assertEquals(BaseUrlUpdate.Invalid, vm.updateBaseUrl(a.id, "ftp://invalid"))
        assertEquals(BaseUrlUpdate.Duplicate, vm.updateBaseUrl(b.id, "http://192.168.1.10:11434/v1"))
        runCurrent()

        assertTrue(listCalls.isEmpty())
        assertEquals("http://192.168.1.10:11434/v1", s.provider(a.id)!!.baseUrl)
        assertEquals("http://192.168.1.20:11434/v1", s.provider(b.id)!!.baseUrl)
    }

    @Test fun baseUrlProblemAcceptsLanHostnamesAndFlagsMalformedUrls() {
        assertNull(baseUrlProblem("http://machine.local:11434/v1"))
        assertNull(baseUrlProblem("http://nas:8000/v1"))
        assertEquals(tr(com.wangzan101.mika.R.string.model_url_scheme), baseUrlProblem("machine.local:11434"))
        assertEquals(tr(com.wangzan101.mika.R.string.provider_url_invalid), baseUrlProblem("http://"))
        assertEquals(tr(com.wangzan101.mika.R.string.provider_url_invalid), baseUrlProblem("http://bad host/v1"))
        for (bad in listOf(
            "http://nas.local:11434/v1?profile=lan",
            "http://nas.local:11434/v1?",
            "http://nas.local:11434/v1#api",
            "http://nas.local:11434/v1#",
        )) {
            assertEquals(bad, tr(com.wangzan101.mika.R.string.provider_url_invalid), baseUrlProblem(bad))
            val form = AddForm.of(ProviderPresets.custom).copy(baseUrl = bad, apiKey = "k")
            assertFalse(bad, form.canTest)
            assertFalse(bad, form.canSaveUntested)
        }
    }

    @Test fun updateBaseUrlClearsCachedEndpointsEvenWhenRefreshFails() = runTest {
        val s = store()
        val p = s.connect(
            "Gateway", ProviderConfig.Kind.OpenAiCompat, "http://192.168.1.10:8080/v1", "k1",
            listOf(ListedModel("m1", endpoint = ModelEndpoint(ModelProtocol.ChatCompletions, "http://192.168.1.10:8080/inference/v1"))),
        )
        assertTrue(s.use(ModelRole.Main, p.id, "m1", Capabilities(toolCalls = true, vision = false, contextTokens = 64_000, reasoning = false)))
        listing["http://192.168.1.20:8080/v1"] = ModelListResult.Failed(ListFailure.Network)
        val vm = vm(s)
        runCurrent()

        assertEquals(BaseUrlUpdate.Updated, vm.updateBaseUrl(p.id, "http://192.168.1.20:8080/v1"))
        runCurrent()

        val updatedModel = s.provider(p.id)!!.models!!.single()
        assertNull(updatedModel.endpoint)
        assertTrue(vm.state.value.listing[p.id] is ListState.Failed)
        assertEquals(
            ProviderConfig.Kind.OpenAiCompat to "http://192.168.1.20:8080/v1",
            ProviderStore.adapterFor(s.configFor(ModelRole.Main)!!, updatedModel.endpoint),
        )
    }

    @Test fun addFormDeduplicatesAgainstLegacyMixedCaseDefaultPortProvider() = runTest {
        val s = store()
        val legacy = s.connect("Ollama", ProviderConfig.Kind.OpenAiCompat, "http://NAS.local:80/v1", "k1", emptyList())
        val legacyCustom = s.connect("api.example.com", ProviderConfig.Kind.OpenAiCompat, "https://API.Example.com:443/v1", "k2", emptyList())
        val reloaded = store()
        listing["http://nas.local/v1"] = ModelListResult.Ok(listOf(ListedModel("llama3", toolCalls = true)))
        val vm = vm(reloaded)
        runCurrent()

        vm.openForm()
        vm.selectPreset("Ollama")
        vm.setBaseUrl("http://nas.local/v1")
        vm.testAndSave()
        runCurrent()

        assertEquals(2, reloaded.providers.value.size)
        assertEquals(legacy.id, reloaded.providers.value.first().id)

        vm.openForm()
        vm.selectPreset(ProviderPresets.custom.label)
        vm.setBaseUrl("https://api.example.com/v1")
        vm.setApiKey("k2-new")
        vm.saveWithoutTest()
        runCurrent()

        assertEquals(2, reloaded.providers.value.size)
        assertEquals("k2-new", reloaded.providerKey(legacyCustom.id))
    }

    @Test fun updateBaseUrlAppliesAndClearsPresetSessionHeaderOnImmediateRefresh() = runTest {
        val go = ProviderPresets.all.first { it.sessionHeader != null }
        val goHeader = go.sessionHeader!!
        val s = store()
        val p = s.connect("Gateway", ProviderConfig.Kind.OpenAiCompat, "http://192.168.1.10:8080/v1", "k1", emptyList())
        listing[go.baseUrl] = ModelListResult.Ok(listOf(ListedModel("m1")))
        listing["http://192.168.1.20:8080/v1"] = ModelListResult.Ok(listOf(ListedModel("m2")))
        val vm = vm(s)
        runCurrent()

        assertEquals(BaseUrlUpdate.Updated, vm.updateBaseUrl(p.id, go.baseUrl))
        runCurrent()
        assertEquals(goHeader, s.provider(p.id)!!.sessionHeader)
        assertTrue(listHeaders.last()[goHeader].orEmpty().isNotEmpty())

        assertEquals(BaseUrlUpdate.Updated, vm.updateBaseUrl(p.id, "http://192.168.1.20:8080/v1"))
        runCurrent()
        assertNull(s.provider(p.id)!!.sessionHeader)
        assertNull(listHeaders.last()[goHeader])
    }

    /** Saving an already tested provider again by skipping the test: no duplicate provider, the key is replaced with the new one, verified models are kept. */
    @Test fun saveWithoutTestKeepsExistingProviderAndItsVerifiedModels() = runTest {
        listing[groqUrl] = groqModels
        val store = store()
        val vm = vm(store)
        vm.setApiKey("sk-1"); vm.testAndSave(); runCurrent()
        val p = store.providers.value.single()
        store.markVerified(p.id, "demo-chat")
        assertFalse(p.savedUntested)
        // 저장하고 나면 폼이 목록의 첫 서비스로 돌아간다. 같은 서비스(Groq)를 다시 넣는 경우를 보려면 다시 고른다
        vm.openForm(); vm.selectPreset("Groq"); vm.setApiKey("sk-2"); vm.saveWithoutTest(); runCurrent()
        assertEquals("不重复添加", 1, store.providers.value.size)
        val after = store.provider(p.id)!!
        assertEquals("sk-2", store.providerKey(p.id))
        assertEquals("列过的列表留着", listOf("demo-chat", "demo-reasoner", "demo-coder"), after.models!!.map { it.id })
        assertEquals(setOf("demo-chat"), after.verifiedModels)
        assertFalse("核实过的模型让这家不算没测过", after.savedUntested)
    }

    // ---------- Pasted key contains newlines, zero-width or non-ASCII characters ----------

    /** A newline in the middle is left as is, marked red at once, and neither save action sends a request or saves. */
    @Test fun newlineInTheKeyIsRejectedAndNotSaved() = runTest {
        listing[groqUrl] = groqModels
        val store = store()
        val vm = vm(store)
        vm.setApiKey("sk-ab\ncd")
        val form = vm.state.value.form
        assertEquals("sk-ab\ncd", form.apiKey)
        assertEquals(ApiKeyText.Notice.IllegalCharacters, form.keyNotice)
        assertFalse(form.canTest)
        assertFalse(form.canSaveUntested)
        vm.testAndSave(); runCurrent()
        vm.saveWithoutTest(); runCurrent()
        assertTrue(listCalls.isEmpty())
        assertTrue(built.isEmpty())
        assertTrue(store.providers.value.isEmpty())
        assertTrue(vm.state.value.showForm)
    }

    /** `\r` and `\r\n` are left the same way, not rewritten, and nothing crashes. */
    @Test fun crlfInTheKeyIsRejectedAndDoesNotCrash() = runTest {
        listing[groqUrl] = groqModels
        val store = store()
        val vm = vm(store)
        vm.setApiKey("sk-ab\r\ncd")
        assertEquals("sk-ab\r\ncd", vm.state.value.form.apiKey)
        assertEquals(ApiKeyText.Notice.IllegalCharacters, vm.state.value.form.keyNotice)
        assertFalse(vm.state.value.form.canTest)
        assertFalse(vm.state.value.form.canSaveUntested)
        vm.testAndSave(); runCurrent()
        vm.saveWithoutTest(); runCurrent()
        assertTrue(listCalls.isEmpty())
        assertTrue(store.providers.value.isEmpty())
        vm.setApiKey("sk-\rcd")
        assertEquals("sk-\rcd", vm.state.value.form.apiKey)
        assertEquals(ApiKeyText.Notice.IllegalCharacters, vm.state.value.form.keyNotice)
        assertFalse(vm.state.value.form.canSaveUntested)
    }

    /** A Chinese prefix is left as is, marked red at once; neither testing nor direct saving sends a request or saves. Once fixed, the hint goes away. */
    @Test fun chinesePrefixIsRejectedAndNotSaved() = runTest {
        listing[groqUrl] = groqModels
        val store = store()
        val vm = vm(store)
        vm.setApiKey("密钥：sk-abc123")
        val form = vm.state.value.form
        assertEquals("密钥：sk-abc123", form.apiKey)
        assertEquals(ApiKeyText.Notice.IllegalCharacters, form.keyNotice)
        assertFalse(form.canTest)
        assertFalse(form.canSaveUntested)
        vm.testAndSave(); runCurrent()
        vm.saveWithoutTest(); runCurrent()
        assertTrue(listCalls.isEmpty())
        assertTrue(built.isEmpty())
        assertTrue(store.providers.value.isEmpty())
        assertTrue(vm.state.value.showForm)
        vm.setApiKey("sk-abc123")
        assertEquals(ApiKeyText.Notice.None, vm.state.value.form.keyNotice)
        assertTrue(vm.state.value.form.canTest)
    }

    /** Clearing is like deleting the whole thing: the red text and "remove invisible characters" both go away, and while it is empty both save actions stay disabled. */
    @Test fun clearingTheKeyDropsHintsAndLeavesSaveDisabled() = runTest {
        val store = store()
        val vm = vm(store)
        vm.setApiKey("密钥：sk-\nabc")
        assertEquals(ApiKeyText.Notice.IllegalCharacters, vm.state.value.form.keyNotice)
        vm.setApiKey("")
        assertEquals("", vm.state.value.form.apiKey)
        assertEquals(ApiKeyText.Notice.None, vm.state.value.form.keyNotice)
        assertFalse(vm.state.value.form.canTest)
        assertFalse(vm.state.value.form.canSaveUntested)
        vm.testAndSave(); runCurrent()
        vm.saveWithoutTest(); runCurrent()
        assertTrue(listCalls.isEmpty())
        assertTrue(store.providers.value.isEmpty())

        vm.setApiKey("sk-\u200Babc")
        assertEquals("sk-abc", vm.state.value.form.apiKey)
        assertEquals(ApiKeyText.Notice.InvisibleRemoved, vm.state.value.form.keyNotice)
        assertTrue(vm.state.value.form.canTest)
        vm.setApiKey("")
        assertEquals("", vm.state.value.form.apiKey)
        assertEquals(ApiKeyText.Notice.None, vm.state.value.form.keyNotice)
        assertFalse(vm.state.value.form.canTest)
        assertFalse(vm.state.value.form.canSaveUntested)
    }

    /** Zero-width spaces are stripped and it is used as a normal key, not marked as illegal characters. */
    @Test fun zeroWidthSpaceIsStrippedAndTreatedAsANormalKey() = runTest {
        listing[groqUrl] = groqModels
        val store = store()
        val vm = vm(store)
        vm.setApiKey("sk-\u200Babc")
        assertEquals("sk-abc", vm.state.value.form.apiKey)
        assertEquals(ApiKeyText.Notice.InvisibleRemoved, vm.state.value.form.keyNotice)
        assertTrue(vm.state.value.form.canTest)
        vm.testAndSave(); runCurrent()
        assertEquals("sk-abc", listCalls.single().third)
        assertEquals("sk-abc", store.providerKey(store.providers.value.single().id))
    }

    /** An ordinary space in the middle isn't an illegal character: it is still sent to the provider, and failure goes the usual "Connection failed" way. */
    @Test fun spaceInsideTheKeyStillHitsTheProvider() = runTest {
        listing[groqUrl] = ModelListResult.Failed(ListFailure.Auth)
        val store = store()
        val vm = vm(store)
        vm.setApiKey("sk-1 2")
        assertEquals(ApiKeyText.Notice.None, vm.state.value.form.keyNotice)
        assertTrue(vm.state.value.form.canTest)
        vm.testAndSave(); runCurrent()
        assertEquals("sk-1 2", listCalls.single().third)
        assertEquals(ListState.Failed(ListFailure.Auth.text), vm.state.value.form.test)
        assertTrue(store.providers.value.isEmpty())
    }

    /** Changing the key goes the same way: newlines and Chinese prefixes are neither saved nor trigger relisting models. After zero-width characters are stripped it can be changed. */
    @Test fun changeKeyRefusesNewlinesAndIllegalCharacters() = runTest {
        listing[groqUrl] = groqModels
        val store = store()
        val vm = vm(store)
        vm.setApiKey("sk"); vm.testAndSave(); runCurrent()
        val id = store.providers.value.single().id
        val listed = listCalls.size
        vm.changeKey(id, "sk-\n2"); runCurrent()
        assertEquals("换行的 Key 不存", "sk", store.providerKey(id))
        assertEquals("换行的 Key 不重新列模型", listed, listCalls.size)
        vm.changeKey(id, "密钥：sk-3"); runCurrent()
        assertEquals("没存非法的 Key", "sk", store.providerKey(id))
        assertEquals("非法的 Key 不重新列模型", listed, listCalls.size)
        vm.changeKey(id, "sk-\u200B2"); runCurrent()
        assertEquals("sk-2", store.providerKey(id))
        assertEquals(listed + 1, listCalls.size)
        assertEquals("sk-2", listCalls.last().third)
    }

    /** The header value still throws during model listing: turned into a failure, doesn't take down the coroutine, and doesn't expose the exception text (which may contain the key). */
    @Test fun listingExceptionDoesNotCrashAndHidesTheHeaderValue() = runTest {
        listing[groqUrl] = groqModels
        val store = store()
        val vm = vm(store)
        vm.setApiKey("sk"); vm.testAndSave(); runCurrent()
        val id = store.providers.value.single().id
        listBoom = IllegalArgumentException("Unexpected char 0x0a in Authorization value: Bearer sk-\nabc")
        vm.refresh(id); runCurrent()
        val failed = vm.state.value.listing[id] as ListState.Failed
        assertEquals("Key 里有无法使用的字符，请只粘贴密钥本身。", failed.message)
        assertFalse(failed.message.contains("Bearer"))
        assertEquals("sk", store.providerKey(id))
    }

    /** Before deleting a provider, preview the voice models that depend on it: capability references are returned truthfully, so the confirmation panel can state the impact. */
    @Test fun providerDeletionPreviewsDependentVoiceModels() = runTest {
        val catalog = VoiceCatalogStore(MemoryVoiceCatalogBackend(), migrated = true)
        catalog.upsertService(VoiceService("provider:p1", "One", VoiceAccount.ExistingProvider("p1")))
        catalog.upsertService(VoiceService("local", "Local", VoiceAccount.None))
        catalog.upsertModel(VoiceModel("provider:p1", "m1", "M1", stt = SttBinding(SttProtocol.AudioTranscriptions)))
        catalog.upsertModel(VoiceModel("provider:p1", "m2", "M2", tts = com.wangzan101.mika.voice.model.TtsBinding(com.wangzan101.mika.voice.model.TtsProtocol.OpenAiSpeech)))
        catalog.upsertModel(VoiceModel("local", "m3", "M3", stt = SttBinding(SttProtocol.FunAsrStreaming)))
        val store = store()
        val manager = VoiceAccountManager(catalog, voiceCredentialStore())
        val vm = ModelSetupViewModel(
            store, backgroundScope, io = StandardTestDispatcher(testScheduler), voiceAccounts = manager,
        )

        val usage = vm.providerVoiceUsage("p1")

        assertEquals(
            setOf(
                VoiceModelRef("provider:p1", "m1", VoiceCapability.STT),
                VoiceModelRef("provider:p1", "m2", VoiceCapability.TTS),
            ),
            usage.toSet(),
        )
        assertEquals("本地服务商的模型不算进来", emptyList<VoiceModelRef>(), vm.providerVoiceUsage("local"))
    }

    private fun voiceCredentialStore(): VoiceCredentialStore = VoiceCredentialStore(
        object : VoiceCredentialBackend {
            override fun read(secretId: String): String? = null
            override fun write(secretId: String, value: String): Boolean = true
            override fun delete(secretId: String) {}
        },
        object : KeyCipher {
            override fun encrypt(plain: ByteArray): ByteArray = plain.reversedArray()
            override fun decrypt(data: ByteArray): ByteArray = data.reversedArray()
        },
    )
}
