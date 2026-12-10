// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.wangzan101.mika.ui.theme.MikaTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** UI state on page changes: going back to a page still in the stack restores it as it was; entering again after it was popped gives a fresh page. */
@RunWith(AndroidJUnit4::class)
class NavSlideStateTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun backRestoresAndReentryStartsFresh() {
        var stack by mutableStateOf(listOf("root", "list"))
        compose.setContent {
            MikaTheme {
                val states = rememberPageStates()
                NavSlide(stack, depth = { it.size }, states = states, pageKey = { it.last() }) { s ->
                    var taps by rememberSaveable { mutableIntStateOf(0) }
                    Column {
                        Text("${s.last()}:$taps")
                        Button(onClick = { taps++ }) { Text("tap-${s.last()}") }
                    }
                }
            }
        }
        repeat(2) { compose.onNodeWithText("tap-list").performClick() }
        compose.onNodeWithText("list:2").assertIsDisplayed()

        // Go one level down and back: the level above is as it was
        compose.runOnIdle { stack = listOf("root", "list", "detail") }
        compose.onNodeWithText("tap-detail").performClick()
        compose.onNodeWithText("detail:1").assertIsDisplayed()
        compose.runOnIdle { stack = listOf("root", "list") }
        compose.onNodeWithText("list:2").assertIsDisplayed()

        // Entering a popped level again: it starts from scratch
        compose.runOnIdle { stack = listOf("root", "list", "detail") }
        compose.onNodeWithText("detail:0").assertIsDisplayed()

        // Back to the root, then into list from the entry point: it also starts from scratch
        compose.runOnIdle { stack = listOf("root") }
        compose.onNodeWithText("root:0").assertIsDisplayed()
        compose.runOnIdle { stack = listOf("root", "list") }
        compose.onNodeWithText("list:0").assertIsDisplayed()
    }

    @Test
    fun sameTopWithDifferentStackKeepsThePage() {
        // A page below is removed while the top stays the same: no replayed page transition and no two pages with the same name
        var stack by mutableStateOf(listOf("root", "call", "settings"))
        compose.setContent {
            MikaTheme {
                val states = rememberPageStates()
                NavSlide(stack, depth = { it.size }, states = states, pageKey = { it.last() }) { s ->
                    var taps by rememberSaveable { mutableIntStateOf(0) }
                    Column {
                        Text("${s.last()}:$taps")
                        Button(onClick = { taps++ }) { Text("tap-${s.last()}") }
                    }
                }
            }
        }
        compose.onNodeWithText("tap-settings").performClick()
        compose.runOnIdle { stack = listOf("root", "settings") }
        compose.onNodeWithText("settings:1").assertIsDisplayed()
    }
}
