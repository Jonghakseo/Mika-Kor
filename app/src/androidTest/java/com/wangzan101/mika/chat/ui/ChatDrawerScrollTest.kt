// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wangzan101.mika.ChineseUi
import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.chat.ConversationSummary
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.settings.Prerequisites
import com.wangzan101.mika.takeover.Takeover
import com.wangzan101.mika.ui.theme.MikaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Sidebar scroll position: reopening keeps the previous position, going from empty to non-empty for the first time stays at the top, switching to search and archive shows them from the top without disturbing the normal list position. */
@RunWith(AndroidJUnit4::class)
class ChatDrawerScrollTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.cacheDir, "drawer-scroll-" + UUID.randomUUID())
    private val store = ConversationStore(dir)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val actions = object : TaskActions {
        override fun start(goal: String, conversationId: String) {}
        override fun cancel() {}
        override fun resume() {}
        override fun takeOver() {}
        override fun handBack() {}
        override fun finishedMyself() {}
        override fun skip() {}
        override fun answer(text: String) {}
        override fun approve(key: Int) {}
        override fun decline(key: Int) {}
    }

    @After
    fun cleanUp() {
        scope.cancel()
        dir.deleteRecursively()
    }

    private fun seedConversations(activeCount: Int, archivedCount: Int = 0): List<ConversationSummary> {
        val baseTime = 1_700_000_000_000L
        val active = (1..activeCount).map { i ->
            val id = "c-%02d".format(i)
            val title = "历史对话 %02d".format(i)
            store.append(id, Turn(title, "回复 $i", "succeeded"))
            store.setTitle(id, title)
            ConversationSummary(id = id, title = title, updatedAt = baseTime - i * 60_000L)
        }
        val archived = (1..archivedCount).map { i ->
            val id = "a-%02d".format(i)
            val title = "归档对话 %02d".format(i)
            store.append(id, Turn(title, "归档回复 $i", "succeeded"))
            store.setTitle(id, title)
            store.setArchived(id, true)
            ConversationSummary(
                id = id,
                title = title,
                updatedAt = baseTime - (activeCount + i) * 60_000L,
                archivedAt = baseTime - i * 60_000L,
            )
        }
        return active + archived
    }

    private fun drawerList() = compose.onNode(hasScrollAction() and hasAnyAncestor(hasTestTag("drawer")))

    @Test
    fun reopeningDrawerAfterOpeningOldConversationKeepsScrollPosition() {
        val summaries = seedConversations(activeCount = 30)
        val vm = ChatViewModel(
            scope, MutableStateFlow(TaskState.Idle), MutableStateFlow(Takeover.Stage.None), actions, store,
            io = Dispatchers.Main.immediate,
        )
        var resetKey by mutableIntStateOf(0)
        compose.setContent {
            MikaTheme {
                Box(Modifier.width(360.dp).height(640.dp)) {
                    ChatWithDrawer(
                        vm, Prerequisites.Check(emptyList()), reduceMotion = true,
                        conversations = { summaries }, conversationChanges = store.changes,
                        conversationTitle = store::title,
                        onSettings = {},
                        onRegularChat = { resetKey++ },
                        resetKey = resetKey,
                    ) { open ->
                        Button(open, Modifier.testTag("open-drawer")) { Text("菜单") }
                    }
                }
            }
        }
        compose.waitForIdle()

        compose.onNodeWithTag("open-drawer").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag("conversation-row") and hasText("历史对话 01")).fetchSemanticsNodes().isNotEmpty()
        }
        drawerList().performScrollToNode(hasText("历史对话 22"))
        compose.onNode(hasTestTag("conversation-row") and hasText("历史对话 22")).assertIsDisplayed()
        compose.onNode(hasTestTag("conversation-row") and hasText("历史对话 01")).assertDoesNotExist()

        compose.onNode(hasTestTag("conversation-row") and hasText("历史对话 22")).performClick()
        compose.waitUntil(5_000) { vm.ui.value.conversationId == "c-22" }
        compose.onNodeWithTag("drawer").assertIsNotDisplayed()

        compose.onNodeWithTag("open-drawer").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("drawer").assertIsDisplayed()
        compose.onNode(hasTestTag("conversation-row") and hasText("历史对话 22")).assertIsDisplayed()
        compose.onNode(hasTestTag("conversation-row") and hasText("历史对话 01")).assertDoesNotExist()
        assertEquals("c-22", vm.ui.value.conversationId)
    }

    @Test
    fun initialLoadFromEmptyStartsAtTop() {
        var sections by mutableStateOf(DrawerSections(emptyList(), emptyList()))
        compose.setContent {
            MikaTheme {
                Box(Modifier.width(320.dp).height(480.dp)) {
                    ChatDrawer(
                        check = Prerequisites.Check(emptyList()),
                        sections = sections,
                        showProjectsSection = false,
                        onNew = {},
                        onSettings = {},
                        onOpen = {},
                    )
                }
            }
        }
        compose.waitForIdle()

        val rows = (1..30).map { i ->
            DrawerConversation(
                id = "c-%02d".format(i),
                title = "历史对话 %02d".format(i),
                subtitle = "",
                running = false,
                current = false,
                enabled = true,
            )
        }
        compose.runOnUiThread { sections = DrawerSections(emptyList(), rows) }
        compose.waitForIdle()

        compose.onNode(hasTestTag("conversation-row") and hasText("历史对话 01")).assertIsDisplayed()
        compose.onNode(hasTestTag("conversation-row") and hasText("历史对话 30")).assertDoesNotExist()
    }

    @Test
    fun switchingSearchAndArchiveStartsAtTopAndPreservesNormalScroll() {
        val summaries = seedConversations(activeCount = 30, archivedCount = 15)
        val vm = ChatViewModel(
            scope, MutableStateFlow(TaskState.Idle), MutableStateFlow(Takeover.Stage.None), actions, store,
            io = Dispatchers.Main.immediate,
        )
        compose.setContent {
            MikaTheme {
                Box(Modifier.width(360.dp).height(640.dp)) {
                    ChatWithDrawer(
                        vm, Prerequisites.Check(emptyList()), reduceMotion = true,
                        conversations = { summaries }, conversationChanges = store.changes,
                        conversationTitle = store::title,
                        search = store.search,
                        onSettings = {},
                        reopen = true,
                    ) { open ->
                        Button(open, Modifier.testTag("open-drawer")) { Text("菜单") }
                    }
                }
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag("conversation-row") and hasText("历史对话 01")).fetchSemanticsNodes().isNotEmpty()
        }

        // Scroll to the middle first; switching into search should show results from the top, and clearing returns to the previous normal list position
        drawerList().performScrollToNode(hasText("历史对话 22"))
        compose.onNode(hasTestTag("conversation-row") and hasText("历史对话 22")).assertIsDisplayed()

        compose.onNodeWithTag("drawer-search").performClick().performTextInput("历史对话")
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("搜索结果")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("搜索结果").assertIsDisplayed()
        compose.onNodeWithTag("drawer-search-clear").performClick()
        compose.waitForIdle()
        compose.onNode(hasTestTag("conversation-row") and hasText("历史对话 22")).assertIsDisplayed()

        // Scroll to the bottom and enter the archive view: the archive page starts at the top, and after leaving it the normal list is still near the bottom
        drawerList().performScrollToNode(hasTestTag("drawer-archive"))
        compose.onNodeWithTag("drawer-archive").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("drawer-archive-back").assertIsDisplayed()
        compose.onNode(hasTestTag("conversation-row") and hasText("归档对话 01")).assertIsDisplayed()

        compose.onNodeWithTag("drawer-archive-back").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("drawer-archive").assertIsDisplayed()
        compose.onNode(hasTestTag("conversation-row") and hasText("历史对话 01")).assertDoesNotExist()
    }
}
