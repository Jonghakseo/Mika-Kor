// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui

import android.widget.Toast
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.ui.MarkdownText
import com.wangzan101.mika.ui.theme.MikaShapes
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import kotlinx.coroutines.launch

/**
 * The rows of a front desk turn in the conversation (per the prototype): the user's words (absent in a report turn) and the front desk's reply (a light gray block like other answers, optionally with a small tool label on top).
 * Tasks the front desk dispatched get no card in the conversation; they show in the progress bar above the composer. When one needs you there is a question card at the end of the conversation; when a report carries files exported by the task, a row of file cards follows below.
 * Row keys match [chatItemKeys].
 */
internal fun LazyListScope.deskExchange(
    index: Int, ex: Exchange, conversationId: String?, reduceMotion: Boolean, highlightKey: String?,
    joinedAbove: Boolean, joinedBelow: Boolean, vm: ChatViewModel,
) {
    if (ex.goal.isNotEmpty()) item("u$index") {
        JumpHighlight(highlightKey == "u$index", reduceMotion) {
            UserBubble(ex.goal, conversationId, key = "u$index", edited = ex.edited, editHistory = ex.editHistory, turnIndex = index)
        }
    }
    item("r$index") {
        JumpHighlight(highlightKey == "r$index", reduceMotion) { DeskReply(ex, "r$index", conversationId, reduceMotion, joinedAbove, joinedBelow) }
    }
    // The report row carries files exported by the background task (saved to "Download/Mika"), shown as file cards like under a task card
    // The report row carries mini apps the background task created or wrote into: shows mini app cards and "Recorded in… · Undo" like under a task card
    // The report row carries images and videos the background task generated in this turn (recorded in the report turn): shown as a photo grid and video cards like a normal turn;
    // the files are in the task child conversation's workspace and are read from there; ones already quoted in the reply text (drawn above) are not drawn again
    val owner = ex.deskRef ?: conversationId
    val photos = ex.deskPhotos
    val videos = ex.deskVideos
    if (photos.isNotEmpty()) item("p$index") {
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) { GeneratedPhotos(photos, owner, 292.dp) }
    }
    if (videos.isNotEmpty()) item("vi$index") { GeneratedVideoCards(videos, vm, owner) }
    if (ex.miniapps.isNotEmpty()) item("ma$index") { com.wangzan101.mika.miniapp.ui.MiniAppCards(ex.miniapps) }
    if (ex.files.isNotEmpty()) item("f$index") {
        JumpHighlight(highlightKey == "f$index", reduceMotion) { FileCards(ex.files) }
    }
}

/**
 * The front desk's reply: a light gray block, fitting the text when short and full width when long; while thinking the block has three dots plus "Thinking", and it grows as it speaks (with a cursor at the end);
 * once done, the `/workspace/...` images and files quoted in the reply (drawn images, made spreadsheets) are laid out under the block, like the answer of a task card;
 * a report turn (no user words) is the background task's result text, and the files are in that task child conversation's workspace and are read from there.
 * A turn that wrapped up without saying anything (only dispatched) draws no row at all.
 */
@Composable
private fun DeskReply(ex: Exchange, key: String, conversationId: String?, reduceMotion: Boolean, joinedAbove: Boolean, joinedBelow: Boolean) {
    if (!deskReplyShown(ex)) return
    val c = MikaTheme.colors
    val text = ex.deskReply.orEmpty()
    val working = ex.status == ExchangeStatus.Working
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxWidth().padding(bottom = if (joinedBelow) JoinedReplyGap else ReplyGap).testTag("desk-reply")) {
        ex.deskTool?.let { tool ->
            Text(
                tool, Modifier.padding(bottom = 4.dp).background(c.fill, MikaShapes.Chip).padding(horizontal = 8.dp, vertical = 1.dp),
                style = MikaType.Micro, color = c.ink3, maxLines = 1,
            )
        }
        when {
            text.isNotBlank() && working -> MarkdownText(text, AnswerText.copy(color = c.ink), Modifier.answerSurface(joinedAbove), streaming = true)
            text.isNotBlank() -> AnswerArea(key, text, Modifier.answerSurface(joinedAbove)) { MarkdownText(text, AnswerText.copy(color = c.ink)) }
            working -> Thinking(reduceMotion)
        }
        if (!working && remember(text) { outputRefsParsed(text).hasAttachments }) Box(Modifier.padding(top = 6.dp)) {
            val owner = ex.deskRef ?: conversationId
            OutputRefs(text, owner) { item ->
                val id = owner ?: return@OutputRefs
                scope.launch { if (!AttachFiles.openSent(context, id, item.path)) Toast.makeText(context, AttachCopy.GONE, Toast.LENGTH_SHORT).show() }
            }
        }
        if (ex.status is ExchangeStatus.Failed) {
            Text(stringResource(R.string.desk_reply_failed), Modifier.padding(top = 2.dp), style = MikaType.Caption, color = c.ink3)
        }
    }
}

/** Not speaking yet: three bobbing dots in a gray block plus "Thinking". */
@Composable
private fun Thinking(reduceMotion: Boolean) {
    val c = MikaTheme.colors
    Row(Modifier.answerSurface(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ThinkingDots(reduceMotion)
        Text(stringResource(R.string.desk_thinking), style = MikaType.Caption, color = c.ink3, maxLines = 1)
    }
}

/** The front desk is thinking: three small dots bobbing in turn; still when animations are off. */
@Composable
private fun ThinkingDots(reduceMotion: Boolean) {
    val c = MikaTheme.colors
    Row(
        Modifier.padding(vertical = 6.dp, horizontal = 2.dp).clearAndSetSemantics {},
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        repeat(3) { i ->
            val phase = if (reduceMotion) 1f else rememberInfiniteTransition(label = "desk-think").animateFloat(
                0f, 1f,
                infiniteRepeatable(tween(600, easing = FastOutSlowInEasing), RepeatMode.Reverse, StartOffset(i * 150)),
                label = "desk-think-$i",
            ).value
            Box(
                Modifier.size(6.dp).graphicsLayer {
                    alpha = 0.25f + 0.75f * phase
                    translationY = -3.dp.toPx() * phase
                }.background(c.ink3, CircleShape),
            )
        }
    }
}

/** Images and videos drawn under the front desk row: the ones recorded in this turn, minus those already quoted as `/workspace/...` in the reply text (those are already drawn under the reply). */
internal val Exchange.deskPhotos: List<com.wangzan101.mika.core.agent.GeneratedPhoto> get() = notInReply(photos, deskReply) { it.path }
internal val Exchange.deskVideos: List<com.wangzan101.mika.core.agent.GeneratedVideo> get() = notInReply(videos, deskReply) { it.path }

private fun <T> notInReply(items: List<T>, reply: String?, path: (T) -> String): List<T> {
    if (items.isEmpty() || reply.isNullOrBlank()) return items
    val refs = com.wangzan101.mika.ui.MarkdownModel.workspaceRefs(reply)
        .mapNotNull { com.wangzan101.mika.core.workspace.SandboxPaths.normalize(it) }.toSet()
    if (refs.isEmpty()) return items
    return items.filterNot { (com.wangzan101.mika.core.workspace.SandboxPaths.normalize(path(it)) ?: path(it)) in refs }
}
