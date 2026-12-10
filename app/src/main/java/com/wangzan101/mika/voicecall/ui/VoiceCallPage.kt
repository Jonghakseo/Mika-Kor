// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voicecall.ui

import com.wangzan101.mika.core.frontdesk.DeskTaskPhase
import android.text.format.DateFormat
import android.view.View
import android.view.ViewParent
import android.view.Window
import android.view.WindowManager
import androidx.compose.animation.animateContentSize
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.delay
import com.wangzan101.mika.capsule.sameFrame
import com.wangzan101.mika.capsule.previewFrames
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.wangzan101.mika.R
import com.wangzan101.mika.chat.ui.ChatCopy
import com.wangzan101.mika.ui.MarkdownModel
import com.wangzan101.mika.ui.MarkdownText
import com.wangzan101.mika.ui.theme.MikaColors
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaShapes
import com.wangzan101.mika.ui.theme.MikaSize
import com.wangzan101.mika.ui.theme.MikaSpace
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import com.wangzan101.mika.voicecall.RouteDevice
import com.wangzan101.mika.voicecall.VoiceCallFeedItem
import com.wangzan101.mika.voicecall.VoiceCallState
import com.wangzan101.mika.voicecall.VoiceCallTurn
import com.wangzan101.mika.voicecall.voiceCallStatusText
import com.wangzan101.mika.chat.ConversationCall
import com.wangzan101.mika.chat.ui.callTime
import kotlin.math.abs
import kotlin.math.sin

/**
 * Voice call page: shows only this call (the whole conversation is on the chat screen, and the sentences said in the call are listed there too). One page in the page stack, following the app's light/dark mode and accent color.
 *
 * Top bar: collapse ⌄ + small dot ball (shape follows the state) + "On a call with Mika" and a status line (Listening / Thinking / Mika is talking /
 * Working on it / Muted; in a final state the ended or error text). The middle is the conversation feed: what you say and what Mika says become bubbles in real time (semi-transparent while half-spoken),
 * work is a step card, an error is a card with "Retry", and before anyone has spoken a big ball sits in the center. Bottom console: level bars + mute / type /
 * hang up (with timer) / speakerphone; after the end the console is replaced by "Back to chat". Call history and call settings are reached from the ⋯ at the top right of the chat screen.
 *
 * The page only reads the state flows in [VoiceCallHolder] and does not depend on the foreground service being there (see [VoiceCallController]).
 */
@Composable
fun VoiceCallPage(
    call: VoiceCallHolder,
    onCollapse: () -> Unit,
    onOpenTask: (VoiceCallFeedItem.Task) -> Unit = {},
    /** This conversation's call history, including this call. */
    calls: List<ConversationCall> = emptyList(),
    /** An entry in the call history (or "Last call" at the top of the page) was tapped: go to the start of that call in the chat. */
    onOpenRecord: (callId: String) -> Unit = {},
) {
    val context = LocalContext.current
    val last = calls.lastOrNull { it.id != call.callId }
    Box(Modifier.fillMaxSize()) {
        val session = call.session
        val state by session.state.collectAsState()
        val turn by session.turn.collectAsState()
        val muted by session.muted.collectAsState()
        val micLevel by session.micLevel.collectAsState()
        val speakerLevel by session.speakerLevel.collectAsState()
        val busy by call.busy.collectAsState()
        val items by call.feed.items.collectAsState()
        val screens by call.screens.collectAsState()
        val device by call.audioRoute.route.collectAsState()
        val clock = rememberCallClock(state)
        val startedAt = rememberStartedAt(state)
        val active = state is VoiceCallState.Active
        val level = when {
            !active -> 0f
            turn == VoiceCallTurn.Speaking -> speakerLevel
            muted -> 0f
            else -> micLevel
        }
        val shape = when {
            state is VoiceCallState.Connecting || state is VoiceCallState.MicCheck -> VoiceCallShape.Web
            busy -> VoiceCallShape.Orbits
            level > VOICE_WAVE_LEVEL -> VoiceCallShape.Wave
            else -> VoiceCallShape.Globe
        }
        val c = MikaTheme.colors
        val ballColors = ballColors(c, failed = state is VoiceCallState.Failed)
        CallPage(
            onCollapse = onCollapse,
            header = {
                VoiceCallBall(shape, level, Modifier.size(34.dp), dotCount = 110, dotRadius = 0.055f, near = ballColors.first, far = ballColors.second)
            },
            status = statusLine(state, turn, muted, busy),
            statusColor = when (state) {
                is VoiceCallState.Active -> c.ok
                is VoiceCallState.Failed -> c.bad
                else -> c.ink3
            },
        ) {
            WatchedScreen(call, items, screens)
            Box(Modifier.weight(1f).fillMaxWidth()) {
                CallFeed(
                    items = items,
                    startedAt = startedAt,
                    failedText = (state as? VoiceCallState.Failed)?.let { voiceCallStatusText(it) },
                    endedText = (state as? VoiceCallState.Ended)?.let { stringResource(R.string.voicecall_ended_after, voiceCallStatusText(it), clock) },
                    onRetry = session::retry,
                    screens = screens,
                    onOpenTask = onOpenTask,
                    onWatch = { call.watching = it },
                    lastCall = last?.let { stringResource(R.string.voicecall_last_call, callTime(context, it.startMs)) to { onOpenRecord(it.id) } },
                )
                // Nobody has spoken yet: put a big ball in the middle so the page is not empty
                if (items.isEmpty() && state !is VoiceCallState.Failed && state !is VoiceCallState.Ended) {
                    VoiceCallBall(
                        shape, level, Modifier.align(Alignment.Center).size(200.dp).testTag("voicecall-ball-${shape.name}"),
                        near = ballColors.first, far = ballColors.second,
                    )
                }
            }
            if (state is VoiceCallState.Ended) {
                PillButton(stringResource(R.string.voicecall_back_to_chat), Modifier.navigationBarsPadding().padding(16.dp).testTag("voicecall-back"), onCollapse)
            } else {
                CallDock(
                    active = active,
                    muted = muted,
                    speakerOn = device == RouteDevice.Speaker,
                    level = level,
                    mikaSpeaking = turn == VoiceCallTurn.Speaking,
                    clock = clock,
                    onMute = { session.setMuted(!muted) },
                    onSpeaker = { call.audioRoute.setSpeakerRequested(device != RouteDevice.Speaker) },
                    onSend = session::sendUserText,
                    onHangup = session::hangup,
                )
            }
        }
    }
}

/** The line in the top bar: once connected it says whose turn it is, otherwise it is the connecting/ended/error text. */
@Composable
private fun statusLine(state: VoiceCallState, turn: VoiceCallTurn, muted: Boolean, busy: Boolean): String = when {
    state !is VoiceCallState.Active -> voiceCallStatusText(state)
    muted -> stringResource(R.string.voicecall_status_muted)
    turn == VoiceCallTurn.Speaking -> stringResource(R.string.voicecall_status_speaking)
    // While working it is waiting for the task, not thinking: prefer "Working on it · keep talking"
    busy -> stringResource(R.string.voicecall_status_working)
    turn == VoiceCallTurn.Thinking -> stringResource(R.string.voicecall_status_thinking)
    else -> stringResource(R.string.voicecall_status_listening)
}

/** Near/far colors of the dot ball: from the accent palette, bright near and blending into the background far; on error switch to the error color. */
private fun ballColors(c: MikaColors, failed: Boolean): Pair<Color, Color> {
    val tone = if (failed) c.bad else c.accent
    return if (c.isDark) lerp(tone, Color.White, 0.45f) to lerp(c.bg, tone, 0.35f)
    else tone to lerp(c.bg, tone, 0.22f)
}

/** Call timer: runs after connecting; on end/failure it stops at the last value (that is the call's duration). */
@Composable
private fun rememberCallClock(state: VoiceCallState): String {
    val last = remember { mutableStateOf("0:00") }
    val clock by produceState(last.value, (state as? VoiceCallState.Active)?.startedAt) {
        val startedAt = (state as? VoiceCallState.Active)?.startedAt ?: return@produceState
        while (true) {
            value = ChatCopy.clock(System.currentTimeMillis() - startedAt)
            last.value = value
            kotlinx.coroutines.delay(250)
        }
    }
    return clock
}

/** The connect time is kept after the final state too (the "Connected · time" line at the top of the feed does not disappear). */
@Composable
private fun rememberStartedAt(state: VoiceCallState): Long? {
    val kept = remember { mutableStateOf<Long?>(null) }
    (state as? VoiceCallState.Active)?.let { kept.value = it.startedAt }
    return kept.value
}

/** Full-screen Dialog that cannot be dismissed by tapping outside; status bar/navigation bar icons follow light/dark. */
@Composable
private fun CallDialog(content: @Composable () -> Unit) {
    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val dark = MikaTheme.colors.isDark
        val bg = MikaTheme.colors.bg
        val view = LocalView.current
        SideEffect {
            val window = view.dialogWindow() ?: return@SideEffect
            // The whole page is opaque and nothing behind needs dimming: remove the dim flag (setting the dim amount to 0 is not enough; when the system sees a dimming window it forces the status bar icons to white),
            // and paint the system bars in the page background color so a dimmed strip of the old screen no longer shows
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            @Suppress("DEPRECATION")
            window.statusBarColor = bg.toArgb()
            @Suppress("DEPRECATION")
            window.navigationBarColor = bg.toArgb()
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
        content()
    }
}

/** Walk up to find the Dialog window that hosts this Compose content; there may be several container layers in between, so looking only at the direct parent is not enough. */
private fun View.dialogWindow(): Window? {
    var p: ViewParent? = parent
    while (p != null) {
        if (p is DialogWindowProvider) return p.window
        p = p.parent
    }
    return null
}

/** Page skeleton: app background + top bar (collapse, [header] small image, title, status line) + a thin divider, with [content] below. */
@Composable
private fun CallPage(
    onCollapse: () -> Unit,
    header: @Composable () -> Unit,
    status: String?,
    statusColor: Color,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = MikaTheme.colors
    Column(Modifier.fillMaxSize().background(c.bg)) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().height(MikaSize.TopBar).padding(horizontal = MikaSpace.S8),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(MikaSize.IconButton).clip(CircleShape)
                    .clickable(onClickLabel = stringResource(R.string.voicecall_collapse), onClick = onCollapse)
                    .testTag("voicecall-collapse"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(MikaIcons.Chevron, stringResource(R.string.voicecall_collapse), Modifier.size(MikaSize.Icon).graphicsLayer { rotationZ = 90f }, tint = c.ink2)
            }
            Box(Modifier.padding(start = MikaSpace.S4).size(40.dp).background(c.fill, CircleShape), contentAlignment = Alignment.Center) { header() }
            Column(Modifier.weight(1f).padding(start = MikaSpace.S12)) {
                Text(stringResource(R.string.voicecall_title), style = MikaType.BodyStrong, color = c.ink, maxLines = 1)
                if (status != null) {
                    Row(Modifier.testTag("voicecall-status"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(7.dp).background(statusColor, CircleShape))
                        Text(
                            status, style = MikaType.Caption,
                            color = if (statusColor == c.bad) c.bad else c.ink2,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.hair))
        Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) { content() }
    }
}

/** Conversation feed: connected line + bubbles + step cards; the error card and the end line hang at the end. Scrolls to the bottom automatically when new content arrives. */
@Composable
private fun CallFeed(
    items: List<VoiceCallFeedItem>,
    startedAt: Long?,
    failedText: String?,
    endedText: String?,
    onRetry: () -> Unit,
    screens: Set<String> = emptySet(),
    onOpenTask: (VoiceCallFeedItem.Task) -> Unit = {},
    onWatch: (String) -> Unit = {},
    /** The text of the "Last call · 9:20 ›" line at the top of the page and what tapping it does; null if this conversation has had no other call. */
    lastCall: Pair<String, () -> Unit>? = null,
) {
    val list = rememberLazyListState()
    val lastText = (items.lastOrNull() as? VoiceCallFeedItem.Said)?.text
    LaunchedEffect(items.size, lastText, failedText, endedText) {
        val count = list.layoutInfo.totalItemsCount
        if (count > 0) list.animateScrollToItem(count - 1)
    }
    val context = LocalContext.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val bubbleMax = maxWidth * 0.8f
        LazyColumn(
            Modifier.fillMaxSize().testTag("voicecall-feed"),
            state = list,
            contentPadding = PaddingValues(horizontal = MikaSpace.Page, vertical = MikaSpace.S12),
            verticalArrangement = Arrangement.spacedBy(MikaSpace.S8),
        ) {
            // Only this call: from the "Connected" line down; earlier ones are on the chat screen and in "Call history"
            if (lastCall != null) item("last-call") { LastCallLink(lastCall.first, lastCall.second) }
            if (startedAt != null) item("connected") {
                SystemPill(stringResource(R.string.voicecall_connected_at, DateFormat.getTimeFormat(context).format(startedAt)))
            }
            items(items, key = { it.id }) { item ->
                when (item) {
                    is VoiceCallFeedItem.Said -> SaidBubble(item, bubbleMax)
                    is VoiceCallFeedItem.Task -> TaskCard(item, hasScreen = item.running && item.taskId in screens, onOpen = { onOpenTask(item) }, onWatch = { onWatch(item.taskId) })
                }
            }
            if (failedText != null) item("failed") { FailedCard(failedText, onRetry) }
            if (endedText != null) item("ended") { SystemPill(endedText) }
        }
    }
}

/** A line of small light text at the top of the page, "Last call · 9:20 ›"; tapping it goes to that part of the chat. */
@Composable
private fun LastCallLink(text: String, onClick: () -> Unit) {
    val c = MikaTheme.colors
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Text(
            "$text ›",
            Modifier.clip(MikaShapes.Chip).clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 4.dp).testTag("voicecall-last-call"),
            style = MikaType.Hint, color = c.accent,
        )
    }
}

@Composable
private fun SystemPill(text: String) {
    val c = MikaTheme.colors
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Text(
            text, Modifier.background(c.fill, MikaShapes.Chip).padding(horizontal = 10.dp, vertical = 4.dp),
            style = MikaType.Hint, color = c.ink3,
        )
    }
}

/** Bubble for one sentence: what you said on the right on a light accent background (same as your bubbles in chat), what Mika said on the left on a card background; semi-transparent while half-spoken. */
@Composable
private fun SaidBubble(item: VoiceCallFeedItem.Said, max: androidx.compose.ui.unit.Dp) {
    val c = MikaTheme.colors
    val mine = item.speaker == VoiceCallFeedItem.Speaker.User
    Box(Modifier.fillMaxWidth(), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
        val shape = if (mine) MikaShapes.UserBubble else MikaShapes.AnswerBubble
        val base = Modifier.widthIn(max = max).alpha(if (item.partial) PARTIAL_ALPHA else 1f).animateContentSize()
        if (mine) {
            // What you said/typed is shown as is
            Text(
                if (item.partial) item.text + "…" else item.text,
                base.background(c.accent.copy(alpha = 0.14f), shape).padding(horizontal = 14.dp, vertical = 10.dp).testTag("voicecall-said-user"),
                style = MikaType.Body, color = c.ink,
            )
        } else {
            // Mika's answer may contain Markdown (the result of a typed request is the task's written reply); render it as in chat so asterisks do not show
            MarkdownText(
                item.text, MikaType.Body.copy(color = c.ink),
                base.background(c.surface, shape).border(1.dp, c.hair, shape).padding(horizontal = 14.dp, vertical = 10.dp).testTag("voicecall-said-mika"),
                streaming = item.partial,
            )
        }
    }
}

/**
 * One task dispatched by the front desk: title and current phase; earlier steps are ticked, the last step spins while in progress and is ticked when done.
 * With many steps only the latest [VISIBLE_STEPS] show, older ones are scrolled up inside the card, and new progress scrolls back to the bottom automatically.
 * One tap opens that task's "How it went" screen (the call shrinks to a small ball and keeps going); while in progress and with a screen there is also "View screen", which shows the screen on the call page.
 */
@Composable
private fun TaskCard(item: VoiceCallFeedItem.Task, hasScreen: Boolean, onOpen: () -> Unit, onWatch: () -> Unit) {
    val c = MikaTheme.colors
    Column(
        Modifier.fillMaxWidth().clip(MikaShapes.Card)
            .background(c.surface, MikaShapes.Card).border(1.dp, c.hair, MikaShapes.Card)
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.voicecall_task_open), onClick = onOpen)
            .padding(horizontal = 14.dp, vertical = 12.dp).animateContentSize().testTag("voicecall-task"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    item.title, style = MikaType.Label, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(
                    stringResource(phaseText(item.phase)), style = MikaType.Label, color = c.ink2,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            if (hasScreen) {
                Row(
                    Modifier.padding(start = 8.dp).clip(MikaShapes.Chip).background(c.accent.copy(alpha = 0.12f), MikaShapes.Chip)
                        .clickable(role = Role.Button, onClick = onWatch)
                        .padding(horizontal = 8.dp, vertical = 3.dp).testTag("voicecall-task-screen"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(MikaIcons.Screens, null, Modifier.size(13.dp), tint = c.accent)
                    Text(stringResource(R.string.voicecall_task_screen), Modifier.padding(start = 4.dp), style = MikaType.Hint, color = c.accent)
                }
            }
            Icon(MikaIcons.Chevron, null, Modifier.padding(start = 6.dp).size(14.dp), tint = c.ink3)
        }
        TaskSteps(item)
    }
}

/** Steps in the card: with more than [VISIBLE_STEPS], the window is only as tall as the latest few and scrolls inside; new progress scrolls to the bottom. */
@Composable
private fun TaskSteps(item: VoiceCallFeedItem.Task) {
    val c = MikaTheme.colors
    val steps = item.steps
    if (steps.isEmpty()) return
    val scroll = rememberScrollState()
    val heights = remember(item.taskId) { mutableStateMapOf<Int, Int>() }
    val density = LocalDensity.current
    val windowed = steps.size > VISIBLE_STEPS
    val window = if (windowed) {
        val tail = (steps.size - VISIBLE_STEPS until steps.size).map { heights[it] }
        if (tail.all { it != null }) with(density) { tail.sumOf { it ?: 0 }.toDp() } else null
    } else null
    LaunchedEffect(steps.size, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
    Column(
        (if (windowed) Modifier.then(if (window != null) Modifier.height(window) else Modifier.heightIn(max = STEPS_WINDOW_FALLBACK)).verticalScroll(scroll) else Modifier)
            .fillMaxWidth().testTag("voicecall-task-steps"),
    ) {
        steps.forEachIndexed { index, step ->
            val running = item.running && index == steps.lastIndex
            Row(Modifier.onSizeChanged { heights[index] = it.height }.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                    if (running) {
                        CircularProgressIndicator(Modifier.size(14.dp), color = c.accent, strokeWidth = 2.dp)
                    } else {
                        Box(Modifier.size(16.dp).background(c.okSoft, CircleShape), contentAlignment = Alignment.Center) {
                            Icon(MikaIcons.Check, null, Modifier.size(11.dp), tint = c.ok)
                        }
                    }
                }
                // A step line may be the start of the task's reply, with Markdown; no layout in one line of small text, so strip the symbols and join into one line
                val plain = remember(step) { MarkdownModel.toPlainText(step).replace(LINE_BREAKS, " ") }
                Text(
                    plain, Modifier.padding(start = 10.dp), style = MikaType.Body,
                    color = if (running) c.ink else c.ink2, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun FailedCard(text: String, onRetry: () -> Unit) {
    val c = MikaTheme.colors
    Row(
        Modifier.fillMaxWidth().background(c.badSoft, MikaShapes.Card).padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f), style = MikaType.Body, color = c.bad)
        Box(
            Modifier.clip(MikaShapes.Button).background(c.bad).clickable(onClick = onRetry)
                .padding(horizontal = 16.dp, vertical = 8.dp).testTag("voicecall-retry"),
        ) {
            Text(stringResource(R.string.voicecall_retry), style = MikaType.Label, color = Color.White)
        }
    }
}

/**
 * Bottom console: level bars (accent color while you speak, secondary ink while Mika speaks, flat when muted), an expandable typing line,
 * and a row of buttons: mute, type, hang up (with timer), speakerphone. Before connecting, mute and type are disabled.
 */
@Composable
private fun CallDock(
    active: Boolean,
    muted: Boolean,
    speakerOn: Boolean,
    level: Float,
    mikaSpeaking: Boolean,
    clock: String,
    onMute: () -> Unit,
    onSpeaker: () -> Unit,
    onSend: (String) -> Unit,
    onHangup: () -> Unit,
) {
    val c = MikaTheme.colors
    var typing by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().navigationBarsPadding().imePadding()
            .padding(horizontal = MikaSpace.S12, vertical = MikaSpace.S8)
            .background(c.surface, MikaShapes.Sheet).border(1.dp, c.hair, MikaShapes.Sheet)
            .padding(MikaSpace.S12),
    ) {
        LevelBars(level, color = if (mikaSpeaking) c.ink2 else if (muted) c.ink3 else c.accent, Modifier.fillMaxWidth().height(30.dp))
        if (typing && active) TypeLine(onSend, Modifier.padding(top = MikaSpace.S8))
        Row(Modifier.fillMaxWidth().padding(top = MikaSpace.S8), verticalAlignment = Alignment.CenterVertically) {
            RoundToggle(
                if (muted) MikaIcons.MicOff else MikaIcons.Mic,
                stringResource(if (muted) R.string.voicecall_unmute else R.string.voicecall_mute),
                on = muted, enabled = active, tag = "voicecall-mute", onClick = onMute,
            )
            Spacer(Modifier.size(MikaSpace.S8))
            RoundToggle(
                MikaIcons.Keyboard, stringResource(R.string.voicecall_keyboard),
                on = typing && active, enabled = active, tag = "voicecall-keyboard",
            ) { typing = !typing }
            Spacer(Modifier.weight(1f))
            Row(
                Modifier.height(48.dp).clip(CircleShape).background(c.bad)
                    .clickable(onClickLabel = stringResource(R.string.voicecall_hangup), onClick = onHangup)
                    .padding(horizontal = 20.dp).testTag("voicecall-hangup"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(MikaIcons.HangUp, stringResource(R.string.voicecall_hangup), Modifier.size(22.dp), tint = Color.White)
                Text(clock, Modifier.padding(start = 6.dp).testTag("voicecall-clock"), style = MikaType.BodyStrong, color = Color.White)
            }
            Spacer(Modifier.weight(1f))
            Spacer(Modifier.size(48.dp + MikaSpace.S8))
            RoundToggle(MikaIcons.Sound, stringResource(R.string.voicecall_speaker), on = speakerOn, enabled = true, tag = "voicecall-speaker", onClick = onSpeaker)
        }
    }
}

/** Round toggle button: normally a light background with an ink icon; when on, inverted (ink background, background-colored icon). */
@Composable
private fun RoundToggle(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    on: Boolean,
    enabled: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    val c = MikaTheme.colors
    Box(
        Modifier.size(48.dp).alpha(if (enabled) 1f else 0.4f).clip(CircleShape)
            .background(if (on) c.ink else c.fill)
            .clickable(enabled = enabled, onClickLabel = label, onClick = onClick)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, Modifier.size(MikaSize.Icon), tint = if (on) c.bg else c.ink)
    }
}

/** Typing line: typing goes the same way as speaking; what is sent enters the conversation feed just like speech. */
@Composable
private fun TypeLine(onSend: (String) -> Unit, modifier: Modifier = Modifier) {
    val c = MikaTheme.colors
    var text by remember { mutableStateOf("") }
    Row(
        modifier.fillMaxWidth().background(c.fill, MikaShapes.Composer).padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) {
            if (text.isEmpty()) Text(stringResource(R.string.voicecall_input_hint), style = MikaType.Body, color = c.ink3, maxLines = 1)
            BasicTextField(
                text, { text = it }, Modifier.fillMaxWidth().testTag("voicecall-input"),
                textStyle = MikaType.Body.copy(color = c.ink), cursorBrush = SolidColor(c.accent), maxLines = 3,
            )
        }
        val canSend = text.isNotBlank()
        Box(
            Modifier.size(34.dp).clip(CircleShape).background(if (canSend) c.accent else Color.Transparent)
                .clickable(enabled = canSend, onClickLabel = stringResource(R.string.chat_send)) {
                    onSend(text)
                    text = ""
                }
                .testTag("voicecall-send"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(MikaIcons.Up, stringResource(R.string.chat_send), Modifier.size(18.dp), tint = if (canSend) c.onAccent else c.ink3)
        }
    }
}

/** Level bars: a row of vertical bars, tall in the middle and short at the sides, heights following [level]; when the system turns animations off they change only with the level, no motion of their own. */
@Composable
private fun LevelBars(level: Float, color: Color, modifier: Modifier = Modifier) {
    val reduceMotion = MikaTheme.reduceMotion
    var timeNanos by remember { mutableLongStateOf(0L) }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, reduceMotion) {
        if (reduceMotion) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) withFrameNanos { timeNanos = it }
        }
    }
    val smooth = remember { floatArrayOf(0f) }
    Canvas(modifier) {
        smooth[0] += (level - smooth[0]) * 0.3f
        val t = timeNanos / 1e9f
        val bars = BAR_COUNT
        val barW = 3.dp.toPx()
        val gap = 3.dp.toPx()
        val total = bars * barW + (bars - 1) * gap
        val startX = (size.width - total) / 2f
        val minH = 4.dp.toPx()
        for (i in 0 until bars) {
            val centerFall = 1f - abs(i - (bars - 1) / 2f) / (bars / 1.6f)
            val wobble = if (reduceMotion) 1f else 0.45f + 0.55f * abs(sin(i * 1.7f + t * 9f))
            val h = (minH + smooth[0] * 2.2f * centerFall * wobble * size.height).coerceIn(minH, size.height)
            drawRoundRect(
                color, Offset(startX + i * (barW + gap), (size.height - h) / 2f), Size(barW, h),
                cornerRadius = CornerRadius(barW / 2f),
            )
        }
    }
}

private const val BAR_COUNT = 28
private val LINE_BREAKS = Regex("\\s*\\n+\\s*")

@Composable
private fun PillButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = MikaTheme.colors
    Box(
        modifier.clip(MikaShapes.Button).background(c.accent).clickable(onClick = onClick)
            .padding(horizontal = 28.dp, vertical = 12.dp),
    ) {
        Text(label, style = MikaType.BodyStrong, color = c.onAccent)
    }
}

/**
 * The gate before entering a call: no permission, permission denied before, no credentials configured, configured protocol does not support calls, each has its own page;
 * all offer buttons on the page and do not pop up the system dialog automatically.
 */
enum class VoiceCallGateStage { NeedPermission, PermissionDenied, NeedCredentials, UnsupportedProtocol, NeedListenSpeak }

/**
 * Gate page: the same skeleton as the call page (app background, same top bar), with a quiet ball + explanation + primary button in the middle.
 * [stage] decides the text and the primary button: request permission / open settings / set up.
 */
@Composable
fun VoiceCallGate(
    stage: VoiceCallGateStage,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit,
    onGoConfigure: () -> Unit,
    onCollapse: () -> Unit,
) {
    CallDialog {
        val c = MikaTheme.colors
        val ballColors = ballColors(c, failed = false)
        CallPage(
            onCollapse = onCollapse,
            header = { VoiceCallBall(VoiceCallShape.Globe, 0f, Modifier.size(34.dp), dotCount = 110, dotRadius = 0.055f, near = ballColors.first, far = ballColors.second) },
            status = null,
            statusColor = c.ink3,
        ) {
            val title: String
            val body: String
            val action: String
            val go: () -> Unit
            when (stage) {
                VoiceCallGateStage.NeedPermission -> {
                    title = stringResource(R.string.voicecall_mic_needed_title)
                    body = stringResource(R.string.voicecall_mic_needed_body)
                    action = stringResource(R.string.voicecall_mic_allow)
                    go = onRequestPermission
                }
                VoiceCallGateStage.PermissionDenied -> {
                    title = stringResource(R.string.voicecall_mic_needed_title)
                    body = stringResource(R.string.voicecall_mic_denied_body)
                    action = stringResource(R.string.voice_permission_open)
                    go = onOpenSettings
                }
                VoiceCallGateStage.NeedCredentials -> {
                    title = stringResource(R.string.voicecall_setup_title)
                    body = stringResource(R.string.voicecall_setup_body)
                    action = stringResource(R.string.voicecall_go_setup)
                    go = onGoConfigure
                }
                VoiceCallGateStage.NeedListenSpeak -> {
                    title = stringResource(R.string.voicecall_standard_title)
                    body = stringResource(R.string.voicecall_standard_body)
                    action = stringResource(R.string.voicecall_go_setup)
                    go = onGoConfigure
                }
                VoiceCallGateStage.UnsupportedProtocol -> {
                    title = stringResource(R.string.voicecall_protocol_title)
                    body = stringResource(R.string.voicecall_protocol_body)
                    action = stringResource(R.string.voicecall_go_setup)
                    go = onGoConfigure
                }
            }
            Column(
                Modifier.weight(1f).fillMaxWidth().navigationBarsPadding().padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                VoiceCallBall(VoiceCallShape.Globe, 0f, Modifier.size(160.dp).alpha(0.7f), near = ballColors.first, far = ballColors.second)
                Text(title, Modifier.padding(top = MikaSpace.S24), style = MikaType.Title, color = c.ink, textAlign = TextAlign.Center)
                Text(body, Modifier.padding(top = 10.dp), style = MikaType.Body, color = c.ink2, textAlign = TextAlign.Center)
                PillButton(action, Modifier.padding(top = MikaSpace.S20).testTag("voicecall-gate-action"), go)
            }
        }
    }
}

/** The few words for the phase on a task card. */
private fun phaseText(phase: DeskTaskPhase): Int = when (phase) {
    DeskTaskPhase.Running, DeskTaskPhase.Queued -> R.string.voicecall_task_running
    DeskTaskPhase.NeedsYou -> R.string.voicecall_see_task_page
    DeskTaskPhase.Done -> R.string.voicecall_task_done
    DeskTaskPhase.Failed -> R.string.voicecall_task_failed
    DeskTaskPhase.Cancelled -> R.string.voicecall_task_cancelled
}

/** Content that existed before the call was opened (and half-spoken sentences) is drawn lighter, to set it apart from what is said in this call. */
private const val PARTIAL_ALPHA = 0.6f

/** Number of steps normally shown on a task card. */
private const val VISIBLE_STEPS = 2

/** Before the height of the latest few steps has been measured, the steps window uses this height. */
private val STEPS_WINDOW_FALLBACK = 64.dp

/** When the watched task no longer has frames (done, display released), the panel stays on the last frame this long before collapsing. */
private const val SCREEN_LINGER_MS = 2_000L

/**
 * Virtual display panel at the top of the call page: appears only after the user taps "View screen" on a task card; view only, no tapping;
 * the title is that task, × closes it. When that task no longer has frames, it stays on the last frame for [SCREEN_LINGER_MS] and then collapses by itself.
 */
@Composable
private fun WatchedScreen(call: VoiceCallHolder, items: List<VoiceCallFeedItem>, screens: Set<String>) {
    val watching = call.watching ?: return
    val source = remember(watching) { call.frames(watching) }
    val live = watching in screens && source != null
    LaunchedEffect(watching, live) {
        if (!live) {
            if (source != null) delay(SCREEN_LINGER_MS)
            if (call.watching == watching) call.watching = null
        }
    }
    if (source == null) return
    val c = MikaTheme.colors
    val title = items.filterIsInstance<VoiceCallFeedItem.Task>().firstOrNull { it.taskId == watching }?.title.orEmpty()
    val frames = remember(source) { source.filterNotNull().previewFrames(same = ::sameFrame) }
    val frame by frames.collectAsState(initial = null)
    Column(
        Modifier.fillMaxWidth().padding(start = MikaSpace.Page, end = MikaSpace.Page, top = MikaSpace.S8)
            .clip(MikaShapes.Card).background(c.surface, MikaShapes.Card).border(1.dp, c.hair, MikaShapes.Card)
            .testTag("voicecall-screen-panel"),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(MikaIcons.Screens, null, Modifier.size(14.dp), tint = c.accent)
            Text(
                title, Modifier.weight(1f).padding(start = 6.dp), style = MikaType.Label, color = c.ink,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Box(
                Modifier.size(MikaSize.IconButton).clip(CircleShape)
                    .clickable(onClickLabel = stringResource(R.string.voicecall_screen_close)) { call.watching = null }
                    .testTag("voicecall-screen-close"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(MikaIcons.Close, stringResource(R.string.voicecall_screen_close), Modifier.size(16.dp), tint = c.ink2)
            }
        }
        Box(
            Modifier.fillMaxWidth().height(SCREEN_PANEL_HEIGHT).padding(start = 8.dp, end = 8.dp, bottom = 8.dp)
                .clip(MikaShapes.Tile).background(c.fill),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = frame
            if (bmp == null) {
                CircularProgressIndicator(Modifier.size(20.dp), color = c.accent, strokeWidth = 2.dp)
            } else {
                Image(bmp.asImageBitmap(), title, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            }
        }
    }
}

/** Height of the frame in the virtual display panel on the call page. */
private val SCREEN_PANEL_HEIGHT = 260.dp
