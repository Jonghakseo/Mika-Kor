// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.capsule

import kotlinx.coroutines.delay

import androidx.compose.runtime.produceState

import com.wangzan101.mika.chat.ui.KeptPageCopy

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.task.ConfirmationCopy
import com.wangzan101.mika.task.jumpTarget
import com.wangzan101.mika.chat.ui.ScreenCopy
import com.wangzan101.mika.settings.RecommendedTask
import com.wangzan101.mika.core.model.takeWhole
import com.wangzan101.mika.settings.TaskTemplate
import com.wangzan101.mika.ui.components.ButtonSize
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.MikaTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.MikaLogo
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaShapes
import com.wangzan101.mika.ui.theme.MikaTheme

/** The card's base: with [fixed] it is exactly [height] tall (conversation card), otherwise as tall as its content, at most [height] (task card). */
@Composable
internal fun CardFrame(height: Dp, fixed: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    val c = MikaTheme.colors
    Column(
        Modifier.testTag("capsule-card").width(cardWidth()).then(if (fixed) Modifier.height(height) else Modifier.heightIn(max = height))
            .glass(c, CardShape, need = false).padding(12.dp),
        content = content,
    )
}

/** Title bar (dragging it moves the card, see onHandle of [CapsuleCard]): Mika icon on the left, title and status in the middle, collapse on the right. */
@Composable
internal fun Header(title: String, sub: String, actions: CardActions, handle: Modifier) {
    val c = MikaTheme.colors
    Row(handle.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        MikaLogo(28.dp, corner = 14.dp)
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
            Text(title, style = Title, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sub, style = Sub, color = c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(MikaIcons.Power, tr(R.string.quit_title), actions::askQuit)
        IconButton(MikaIcons.Close, CardCopy.COLLAPSE, actions::collapse)
    }
}

/** The few characters used as the title in the title bar: quotes, web page notes and the like are removed; if too long it is cut to [TITLE_MAX] units without splitting a character in two. */
internal fun cardTitle(raw: String?): String = ScreenCopy.plain(raw.orEmpty()).let { if (it.length > TITLE_MAX) it.takeWhole(TITLE_MAX) + "…" else it }

/** Title bar of the idle card: "Continue "..." · New chat" or "New chat · Continue last chat"; with no conversation at all only "New chat". */
@Composable
internal fun IdleHeader(card: CardView.Chat, actions: CardActions, handle: Modifier) {
    val c = MikaTheme.colors
    val continuing = !card.fresh && card.conversationId != null
    Row(handle.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        MikaLogo(28.dp, corner = 14.dp)
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (continuing) tr(R.string.card_continuing, cardTitle(card.title)) else CardCopy.NEW_CHAT,
                Modifier.weight(1f, fill = false), style = Title, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (card.conversationId != null) {
                Text(" · ", style = Sub, color = c.ink3)
                TextLink(if (continuing) CardCopy.NEW_CHAT else CardCopy.CONTINUE_LAST) { actions.freshChat(continuing) }
            }
        }
        IconButton(MikaIcons.Power, tr(R.string.quit_title), actions::askQuit)
        IconButton(MikaIcons.Close, CardCopy.COLLAPSE, actions::collapse)
    }
}

@Composable
private fun IconButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(32.dp).clip(MikaShapes.Pill).clickable(role = Role.Button, onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = MikaTheme.colors.ink3)
    }
}

/**
 * The "Quit Mika completely" confirmation: replaces the card content after the title bar's power button is tapped. Says clearly what happens: background tasks stop, the capsule and notifications go away,
 * and they come back the next time Mika is opened. "Cancel" goes back to the card shown before, "Quit" goes to [CardActions.quit].
 * The card is as tall as its content, at least as tall as a task card, at most [height].
 */
@Composable
internal fun QuitCard(actions: CardActions, height: Dp = Dp.Unspecified) {
    val c = MikaTheme.colors
    val quitLabel = tr(R.string.quit_title)
    CardFrame(height, fixed = false) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MikaLogo(28.dp, corner = 14.dp)
            Text(tr(R.string.quit_title), Modifier.weight(1f), style = Title, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconButton(MikaIcons.Close, CardCopy.COLLAPSE, actions::collapse)
        }
        Text(tr(R.string.quit_confirm_body), Modifier.padding(top = 10.dp), style = Body, color = c.ink2)
        Row(Modifier.padding(top = 12.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier.weight(1f).height(40.dp).testTag("capsule-quit-cancel").clip(MikaShapes.Pill).background(c.fill)
                    .clickable(role = Role.Button, onClickLabel = tr(R.string.cancel)) { actions.cancelQuit() },
                contentAlignment = Alignment.Center,
            ) { Text(tr(R.string.cancel), style = Strong, color = c.ink) }
            // Same as "Close page": light red background, red text, kept apart from the other actions
            Box(
                Modifier.weight(1f).height(40.dp).testTag("capsule-quit").clip(MikaShapes.Pill).background(c.badSoft)
                    .clickable(role = Role.Button, onClickLabel = quitLabel) { actions.quit() },
                contentAlignment = Alignment.Center,
            ) { Text(tr(R.string.quit_confirm_action), style = Strong, color = c.bad) }
        }
    }
}

/**
 * Small list of saved tasks ("Saved tasks" tapped in the arc): replaces the card content like [QuitCard], as tall as its content, at most [height], and the list scrolls when it does not fit.
 * Each row is a task title, with what a tap does on the right ("Send now" or "Fill in first", see [CapsuleLauncher.savedAction]); tapping a row goes to [onPick];
 * when there are none it says so and offers an entry point to add some in Mika ([onManage]). With a screen reader each row is one button that reads the title and the text on the right.
 */
@Composable
internal fun SavedCard(
    tasks: List<RecommendedTask>, onPick: (RecommendedTask) -> Unit, onManage: () -> Unit, onClose: () -> Unit, height: Dp = Dp.Unspecified,
) {
    val c = MikaTheme.colors
    CardFrame(height, fixed = false) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MikaLogo(28.dp, corner = 14.dp)
            Text(tr(R.string.recommendations_title), Modifier.weight(1f), style = Title, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconButton(MikaIcons.Close, CardCopy.COLLAPSE, onClose)
        }
        if (tasks.isEmpty()) {
            Text(tr(R.string.capsule_arc_saved_empty), Modifier.padding(top = 10.dp), style = Body, color = c.ink2)
            Box(Modifier.padding(top = 12.dp).testTag("capsule-saved-add")) { Action(tr(R.string.capsule_arc_saved_add), ButtonKind.Tonal, onManage) }
        } else Column(Modifier.testTag("capsule-saved").padding(top = 6.dp).weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            tasks.forEachIndexed { i, task ->
                if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(c.hair))
                val fill = CapsuleLauncher.savedAction(task) == SavedAction.Fill
                Row(
                    // clickable merges the row's text into one button
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(MikaShapes.Chip).clickable(role = Role.Button) { onPick(task) }
                        .padding(horizontal = 4.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(task.title, Modifier.weight(1f), style = Body, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        tr(if (fill) R.string.capsule_arc_saved_fill else R.string.capsule_arc_saved_send),
                        style = Sub, color = if (fill) c.accent else c.ink3, maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * Fill in the blanks of a saved task (the "Fill in first" row tapped in the list, or the one swapped into the four fixed slots): replaces the card content like [SavedCard].
 * One named input field per blank, with the same rules as the fill-in form in the chat screen ([SavedFill]): send can be tapped only when every blank is filled, and what is sent is the filled-in prompt.
 * [focusable] says whether the card window can take focus right now (see [CapsuleController.openInput]): if it can, the first field gets focus and the keyboard comes up;
 * when a field gets focus, [onFocus] lets the window take focus.
 */
@Composable
internal fun FillCard(
    fill: SavedFill, focusable: Boolean, onValue: (Int, String) -> Unit, onFocus: () -> Unit, onSend: () -> Unit, onClose: () -> Unit,
    height: Dp = Dp.Unspecified,
) {
    val c = MikaTheme.colors
    val first = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    CardFrame(height, fixed = false) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MikaLogo(28.dp, corner = 14.dp)
            Text(fill.task.title, Modifier.weight(1f), style = Title, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconButton(MikaIcons.Close, CardCopy.COLLAPSE, onClose)
        }
        Column(Modifier.testTag("capsule-fill").padding(top = 8.dp).weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            val last = fill.fields.lastIndex
            fill.fields.forEachIndexed { i, field ->
                MikaTextField(
                    fill.values[i], { onValue(i, it) },
                    Modifier.fillMaxWidth().padding(top = if (i == 0) 0.dp else 8.dp).testTag("capsule-fill-$i")
                        .then(if (i == 0) Modifier.focusRequester(first) else Modifier)
                        .onFocusChanged { if (it.isFocused) onFocus() },
                    label = { Text(field) }, maxLines = 4,
                    keyboardOptions = KeyboardOptions(imeAction = if (i == last) ImeAction.Send else ImeAction.Next),
                    keyboardActions = KeyboardActions(onSend = { if (fill.text != null) onSend() }),
                )
            }
            if (fill.tooMany) Text(
                tr(R.string.task_fields_too_many, TaskTemplate.MAX_FIELDS), Modifier.padding(top = 8.dp), style = Sub, color = c.bad,
            )
        }
        MikaButton(
            CardCopy.SEND, onSend, Modifier.padding(top = 12.dp).fillMaxWidth().testTag("capsule-fill-send"),
            kind = ButtonKind.Primary, size = ButtonSize.Medium, enabled = fill.text != null,
        )
    }
    LaunchedEffect(focusable) {
        if (focusable && fill.fields.isNotEmpty()) {
            first.requestFocus()
            keyboard?.show()
        }
    }
}

/** Task card: the item currently operating an app or web page; as tall as its content, the middle part takes the taller of the small view on the left and the text on the right (steps at most as tall as the small view). */
@Composable
internal fun Detail(
    card: CardView.Detail, preview: Bitmap?, actions: CardActions, elapsed: @Composable (Long?) -> String?,
    height: Dp, handle: Modifier, input: @Composable () -> Unit, queuedCount: Int = 0, onQueued: (() -> Unit)? = null,
) {
    val c = MikaTheme.colors
    val r = card.run
    val sub = listOfNotNull(CapsuleCards.status(r.kind), elapsed(r.startedAt)).joinToString(" · ")
    CardFrame(height, fixed = false) {
        Header(ScreenCopy.plain(r.run.goal).ifBlank { "Mika" }, sub, actions, handle)
        val screen = preview?.takeIf { CapsuleCards.showsScreen(card.content) }
        // Height limit of the steps part = height of the small view; before a frame exists the same height is computed from the main screen's aspect ratio, so nothing jumps when the frame arrives
        val config = LocalConfiguration.current
        val stepsMax = ScreenWidth / (screen?.let(::ratio) ?: ratio(config.screenWidthDp, config.screenHeightDp))
        Row(Modifier.padding(top = 10.dp).weight(1f, fill = false).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (screen != null) MiniScreen(screen) { actions.zoom(true) }
            Column(Modifier.weight(1f)) {
                val content = card.content
                // Steps while working are laid out separately (they scroll on their own, at most as tall as the small view), with no buttons for you to tap
                if (content is CardContent.Working) Steps(content.steps, stepsMax) else {
                    // Text that does not fit scrolls within this part; the buttons you need to tap stay below and do not scroll away
                    Column(
                        Modifier.testTag("capsule-scroll").weight(1f, fill = false).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        when (content) {
                            // Working is laid out separately above
                            is CardContent.Working -> Unit
                            is CardContent.Takeover -> {
                                Text(content.need, style = Strong, color = c.warn)
                                if (content.body.isNotEmpty()) Text(content.body, style = Body, color = c.ink2)
                                content.queueLine?.let { Text(it, style = Sub, color = c.ink3) }
                            }
                            is CardContent.Confirm -> {
                                Text(content.title, style = Strong, color = c.warn)
                                Text(content.body, style = Body, color = c.ink2)
                                Text(ConfirmationCopy.NOTE, style = Sub, color = c.ink3)
                            }
                            is CardContent.Question -> Text(content.prompt, style = Body, color = c.ink)
                            is CardContent.Held -> Text(content.why, style = Body, color = c.ink2)
                            // Finished items use the conversation card, not this
                            is CardContent.Result -> Unit
                        }
                    }
                    Pinned(content, r.run.key, actions)
                }
            }
        }
        QueuedLine(queuedCount, onQueued)
        input()
        FooterLinks(actions, CardCopy.SEE_PROCESS to { actions.openMika(r.run.state.jumpTarget(r.run.conversationId)) })
    }
}

/**
 * Card of the page kept running in the background: title "Background page · 1 h 52 min left", live view (the latest frame of its display, tap to enlarge),
 * the site and which conversation it came from, then "Open chat" and "Close page" below. As tall as its content. The time left updates every minute.
 */
@Composable
internal fun KeptCard(card: CardView.Kept, preview: Bitmap?, actions: CardActions, height: Dp, handle: Modifier) {
    val c = MikaTheme.colors
    val p = card.page
    val now by produceState(System.currentTimeMillis(), p.id) {
        while (true) {
            delay(KEPT_TICK_MS)
            value = System.currentTimeMillis()
        }
    }
    CardFrame(height, fixed = false) {
        Header(tr(R.string.kept_card_title), tr(R.string.kept_card_left, KeptPageCopy.duration(p.closesAt - now)), actions, handle)
        Column(Modifier.padding(top = 10.dp).weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (preview != null) {
                val image = remember(preview) { preview.asImageBitmap() }
                Box(
                    Modifier.testTag("kept-live").fillMaxWidth().aspectRatio(ratio(preview)).clip(ScreenShape)
                        .border(1.dp, c.glassEdge, ScreenShape).background(Color.Black)
                        .clickable(role = Role.Image, onClickLabel = CardCopy.SCREEN) { actions.zoom(true) }
                        .semantics { contentDescription = tr(R.string.kept_card_live) },
                ) {
                    Image(image, null, Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
                }
            }
            Text(p.host, style = Strong, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOf(tr(R.string.kept_card_from, cardTitle(p.goal)), tr(R.string.kept_card_live))
                    .joinToString(" · "),
                style = Sub, color = c.ink2, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        Row(Modifier.padding(top = 12.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f).testTag("kept-open")) { Action(tr(R.string.kept_open_chat), ButtonKind.Tonal) { actions.openMika(p.conversationId) } }
            // Close is a light red button with red text, kept apart from the other buttons
            Box(
                Modifier.weight(1f).height(40.dp).testTag("kept-close").clip(MikaShapes.Pill).background(c.badSoft)
                    .clickable(role = Role.Button, onClick = actions::closeKeptPage),
                contentAlignment = Alignment.Center,
            ) { Text(tr(R.string.kept_close), style = Strong, color = c.bad) }
        }
    }
}

private const val KEPT_TICK_MS = 30_000L

/** Buttons you need to tap (take over, approve, options, continue), fixed below the middle part of the card and not scrolling with it. */
@Composable
internal fun Pinned(content: CardContent?, key: String, actions: CardActions) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (content) {
            is CardContent.Takeover -> {
                Spacer(Modifier.height(0.dp))
                if (content.canTakeOver) Action(CardCopy.TAKE_OVER, ButtonKind.Primary) { actions.takeOver(key) }
                Action(CardCopy.STOP, ButtonKind.Tonal) { actions.stop(key) }
            }
            is CardContent.Confirm -> {
                Spacer(Modifier.height(0.dp))
                Action(CardCopy.APPROVE_ONCE_ONLY, ButtonKind.Primary) { actions.approve(key, content.key) }
                if (content.taskWide) Action(CardCopy.APPROVE_FOR_TASK, ButtonKind.Tonal) { actions.approveForTask(key, content.key) }
                Action(CardCopy.DECLINE, ButtonKind.Tonal) { actions.decline(key, content.key) }
            }
            is CardContent.Question -> if (content.options.isNotEmpty()) {
                Spacer(Modifier.height(0.dp))
                content.options.forEach { o -> Action(o, ButtonKind.Tonal) { actions.answer(key, o) } }
            }
            is CardContent.Held -> if (content.resumable) {
                Spacer(Modifier.height(0.dp))
                Action(CardCopy.RESUME, ButtonKind.Primary) { actions.resume(key) }
            }
            else -> Unit
        }
    }
}
