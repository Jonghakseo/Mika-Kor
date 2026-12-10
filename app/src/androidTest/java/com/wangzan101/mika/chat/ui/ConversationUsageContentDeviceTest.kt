// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.wangzan101.mika.ChineseUi
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ListedModel
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.settings.AesGcmKeyCipher
import com.wangzan101.mika.settings.ModelChoice
import com.wangzan101.mika.settings.Provider
import com.wangzan101.mika.settings.ProviderConfig
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.connect
import com.wangzan101.mika.settings.ensureConfig
import com.wangzan101.mika.ui.theme.MikaTheme
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.KeyGenerator
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/**
 * Usage panel body: with a main model selected, it shows the current model and its provider's balance; tapping "View token usage" both closes the panel and sends the navigation;
 * when this conversation has its own main model set, it shows this conversation's own model.
 */
@RunWith(AndroidJUnit4::class)
class ConversationUsageContentDeviceTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val caps = Capabilities(toolCalls = true, vision = false, contextTokens = 64_000, reasoning = false)
    private val dismissed = AtomicBoolean(false)
    private val opened = AtomicBoolean(false)

    private fun store(): ProviderStore {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return ProviderStore(tmp.root, AesGcmKeyCipher { key })
    }

    /** Connects a provider with only one model; returns (provider, model config id). */
    private fun ProviderStore.oneModel(name: String, host: String, model: String): Pair<Provider, String> {
        val p = connect(name, ProviderConfig.Kind.OpenAiCompat, "https://$host.test/v1", "key", listOf(ListedModel(model)))
        return p to ensureConfig(p.id, model, caps)!!
    }

    private fun show(store: ProviderStore?) {
        compose.setContent {
            MikaTheme(dark = false) {
                ConversationUsageContent(null, onDismiss = { dismissed.set(true) }, onOpenUsage = { opened.set(true) }, store = store)
            }
        }
    }

    @Test
    fun selectedMainModelShowsItsProviderAllowanceAndTheLinkJumpsToUsage() {
        val s = store()
        val provider = s.connect("测试服务商", ProviderConfig.Kind.OpenAiCompat, "https://example.test/v1", "key-1",
            listOf(ListedModel("m-x")))
        assertTrue(s.use(ModelRole.Main, provider.id, "m-x", caps))
        show(s)
        compose.onNodeWithText("当前模型").assertIsDisplayed()
        compose.onNodeWithText("测试服务商").assertIsDisplayed()
        // The provider address in the temp directory can't reach a balance lookup: label it truthfully "Allowance lookup unavailable for this connection", don't guess a number
        compose.onNodeWithText("未接入额度查询").assertIsDisplayed()
        compose.onNodeWithTag("conversation-usage-open-detail").assertIsDisplayed().performClick()
        assertTrue(dismissed.get())
        assertTrue(opened.get())
    }

    @Test
    fun conversationOverrideShowsTheConversationsOwnModelNotTheGlobalOne() {
        val s = store()
        val global = s.oneModel("全局服务商", "global", "m-x").first
        assertTrue(s.use(ModelRole.Main, global.id, "m-x", caps))
        val ownConfig = s.oneModel("本对话服务商", "own", "m-y").second
        val override = mutableStateOf<ModelChoice?>(null)
        compose.setContent {
            MikaTheme(dark = false) {
                ConversationUsageContent(null, onDismiss = {}, onOpenUsage = {}, store = s, mainOverride = override.value)
            }
        }

        // Following global: shows the global main model and its provider
        compose.onNodeWithText("m-x").assertIsDisplayed()
        compose.onNodeWithText("全局服务商").assertIsDisplayed()
        // This conversation set m-y in its own main model entry point: the panel switches to it and its provider, and the global one no longer appears
        compose.runOnIdle { override.value = ModelChoice.Model(ownConfig) }
        compose.onNodeWithText("m-y").assertIsDisplayed()
        compose.onNodeWithText("本对话服务商").assertIsDisplayed()
        compose.onNodeWithText("m-x").assertDoesNotExist()
        compose.onNodeWithText("全局服务商").assertDoesNotExist()
    }

    @Test
    fun withoutAMainModelTheSectionHidesButTheUsageLinkStays() {
        show(store())
        compose.onNodeWithText("当前模型").assertDoesNotExist()
        compose.onNodeWithTag("conversation-usage-open-detail").assertIsDisplayed()
    }
}
