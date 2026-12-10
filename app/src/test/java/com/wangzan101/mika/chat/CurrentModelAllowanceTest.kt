// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat

import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.GroupMember
import com.wangzan101.mika.core.model.ListedModel
import com.wangzan101.mika.core.model.ModelGroup
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.settings.AesGcmKeyCipher
import com.wangzan101.mika.settings.ModelChoice
import com.wangzan101.mika.settings.Provider
import com.wangzan101.mika.settings.ProviderConfig
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.RoleChoices
import com.wangzan101.mika.settings.connect
import com.wangzan101.mika.settings.ensureConfig
import com.wangzan101.mika.settings.saveGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import javax.crypto.KeyGenerator

/** Resolving the "Current model" section of the usage panel: which path a specific model, a model group and no main model each take; when this conversation picks its own main model, it follows the conversation. */
class CurrentModelAllowanceTest {
    @get:Rule val tmp = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private fun caps(tools: Boolean = true) = Capabilities(toolCalls = tools, vision = false, contextTokens = 64_000, reasoning = false)
    private fun provider(id: String, name: String = id) = Provider(id = id, name = name, kind = ProviderConfig.Kind.OpenAiCompat, baseUrl = "https://$id.example.com")
    private fun config(id: String, providerId: String, name: String = "", model: String = "$id-model") =
        ProviderConfig(id = id, kind = ProviderConfig.Kind.OpenAiCompat, baseUrl = "https://$providerId.example.com", model = model, capabilities = caps(), name = name, providerId = providerId)

    private val providers = listOf(provider("p1", "DeepSeek"), provider("p2", "Kimi"), provider("p3", "智谱"))

    @Test fun concreteModelShowsItsModelIdAndOnlyItsProvider() {
        // Display matches the model row in settings: uses the model identifier; name is ignored (for configs built by use(), name is the provider name)
        val info = currentModelAllowance(
            RoleChoices(main = "c1"), listOf(config("c1", "p1", name = "服务商起的名字")), emptyList(), providers,
        )
        assertEquals(CurrentModelAllowance("c1-model", listOf(providers[0])), info)
    }

    @Test fun groupShowsItsNameAndDistinctProvidersOfEnabledMembers() {
        val group = ModelGroup(
            id = "g1", name = "备份组", strategy = com.wangzan101.mika.core.model.GroupStrategy.Failover,
            members = listOf(
                GroupMember("c1", enabled = true),
                GroupMember("c2", enabled = true),
                GroupMember("c3", enabled = true),
                GroupMember("c4", enabled = false),
                GroupMember("missing", enabled = true),
            ),
        )
        // c1 and c2 both belong to p1 and are deduplicated into one; c3 is p2; the disabled c4 (p3) and members whose config cannot be found do not count
        val info = currentModelAllowance(
            RoleChoices(mainGroup = "g1"),
            listOf(config("c1", "p1"), config("c2", "p1"), config("c3", "p2"), config("c4", "p3")),
            listOf(group), providers,
        )
        assertEquals(CurrentModelAllowance("备份组", listOf(providers[0], providers[1])), info)
    }

    @Test fun noMainModelHidesTheSection() {
        assertNull(currentModelAllowance(RoleChoices(), emptyList(), emptyList(), providers))
        assertNull(currentModelAllowance(RoleChoices(), listOf(config("c1", "p1")), emptyList(), providers))
    }

    @Test fun staleReferencesFallBackToNothing() {
        // Config already deleted (not in configs) or provider gone (prune): neither is shown, so a stale balance does not mislead
        assertNull(currentModelAllowance(RoleChoices(main = "gone"), emptyList(), emptyList(), providers))
        val info = currentModelAllowance(
            RoleChoices(main = "c1"), listOf(config("c1", "gone-provider")), emptyList(), providers,
        )
        assertNull(info)
        assertNull(currentModelAllowance(RoleChoices(mainGroup = "gone"), emptyList(), emptyList(), providers))
    }

    // ---- This conversation's main model choice (the main model entry point above the composer) ----

    private fun store() = ProviderStore(tmp.root, AesGcmKeyCipher { key })

    /** Connects a provider and lists its models, without choosing any role. */
    private fun connected(s: ProviderStore, name: String, host: String, vararg models: String): Provider =
        s.connect(name, ProviderConfig.Kind.OpenAiCompat, "https://$host.test/v1", "key", models.map { ListedModel(it) })

    /** A provider with only one model, with the model config built along the way; returns (provider, config id). */
    private fun ownModel(s: ProviderStore, name: String, host: String, model: String, tools: Boolean = true): Pair<Provider, String> {
        val p = connected(s, name, host, model)
        return p to s.ensureConfig(p.id, model, caps(tools))!!
    }

    @Test fun conversationOverrideReplacesTheGlobalMainModel() {
        val s = store()
        val global = connected(s, "全局服务商", "global", "m-a")
        assertTrue(s.use(ModelRole.Main, global.id, "m-a", caps()))
        val (own, ownConfig) = ownModel(s, "本对话服务商", "own", "m-b")

        // Following global: shows the global main model and its provider as before
        assertEquals(CurrentModelAllowance("m-a", listOf(global)), currentModelAllowance(s))
        assertEquals(CurrentModelAllowance("m-a", listOf(global)), currentModelAllowance(s, null))
        // This conversation picks a different model: shows it and its provider; the global one does not appear
        assertEquals(CurrentModelAllowance("m-b", listOf(own)), currentModelAllowance(s, ModelChoice.Model(ownConfig)))
    }

    @Test fun conversationGroupOverrideShowsTheGroupAndItsProviders() {
        val s = store()
        val global = connected(s, "全局服务商", "global", "m-a")
        assertTrue(s.use(ModelRole.Main, global.id, "m-a", caps()))
        val kimi = connected(s, "Kimi", "kimi", "k1", "k2")
        val deepseek = connected(s, "DeepSeek", "deepseek", "d1")
        val k1 = s.ensureConfig(kimi.id, "k1", caps())!!
        val k2 = s.ensureConfig(kimi.id, "k2", caps())!!
        val d1 = s.ensureConfig(deepseek.id, "d1", caps())!!
        assertTrue(s.saveGroup(ModelGroup("g", "本对话的组", members = listOf(GroupMember(k1), GroupMember(k2), GroupMember(d1)))))

        // Group name + providers of enabled members, deduplicated: the two Kimi members count as one
        assertEquals(CurrentModelAllowance("本对话的组", listOf(kimi, deepseek)), currentModelAllowance(s, ModelChoice.Group("g")))
    }

    @Test fun invalidConversationOverrideFallsBackToTheGlobalMainModel() {
        val s = store()
        val global = connected(s, "全局服务商", "global", "m-a")
        assertTrue(s.use(ModelRole.Main, global.id, "m-a", caps()))
        val (_, noTools) = ownModel(s, "不支持工具的", "notools", "m-c", tools = false)

        // The config it points to is gone (Key deleted, config cleared), the group no longer exists, or that model cannot serve as main model:
        // the next task in this conversation will actually use the global main model, so the panel must show that one too
        val expected = CurrentModelAllowance("m-a", listOf(global))
        assertEquals(expected, currentModelAllowance(s, ModelChoice.Model("gone")))
        assertEquals(expected, currentModelAllowance(s, ModelChoice.Group("gone")))
        assertEquals(expected, currentModelAllowance(s, ModelChoice.Model(noTools)))
    }

    @Test fun conversationOverrideCountsEvenWithoutAGlobalMainModel() {
        val s = store()
        val (own, ownConfig) = ownModel(s, "本对话服务商", "own", "m-b")

        // With no global main model this section is normally not shown; if this conversation picks a usable one, that is the model this conversation will use
        assertNull(currentModelAllowance(s))
        assertEquals(CurrentModelAllowance("m-b", listOf(own)), currentModelAllowance(s, ModelChoice.Model(ownConfig)))
    }
}
