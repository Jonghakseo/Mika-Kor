// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.settings.RecommendedTask
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaMotion
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalTime

/**
 * Empty conversation: the app nebula on top; below it the greeting, a one-line value proposition, and an example that changes with the nebula (promotions come out first, in order).
 * When the keyboard is up, the nebula stops and fades, the example under the greeting collapses, and nothing shows above the composer. Tapping an example or an icon in the nebula fills its prompt into the composer.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EmptyState(
    conversation: String?,
    modifier: Modifier = Modifier,
    reduceMotion: Boolean = false,
    /** The composer has focus at this moment: the instant it loses focus the nebula brightens and the examples come back, without waiting for the keyboard-hide animation to finish. */
    fieldFocused: Boolean = false,
    onPick: (RecommendedTask) -> Unit,
) {
    val c = MikaTheme.colors
    val context = LocalContext.current
    val hour = remember(conversation) { LocalTime.now().hour }
    // A different arrangement each time an empty conversation is opened
    val seed = remember(conversation) { System.nanoTime() }
    val ideas by produceState<EmptyIdeas?>(null, seed) {
        value = withContext(Dispatchers.IO) { loadEmptyIdeas(context, kotlin.random.Random(seed)) }
    }
    val density = LocalDensity.current
    // Target height of the keyboard animation: when hiding starts it becomes 0 first (focus is still there); the page comes back at that moment, together with the keyboard-hide animation
    val keyboardStaying = WindowInsets.imeAnimationTarget.getBottom(density) > 0
    // Typing: focused and the keyboard is not hiding. Dimming the nebula and collapsing the examples use the same signal, so they move together on leaving focus, without waiting for the keyboard to finish hiding
    val active = fieldFocused && keyboardStaying
    val dim by animateFloatAsState(if (active) 0.32f else 1f, if (reduceMotion) snap() else tween(360, easing = MikaMotion.Decelerate), label = "nebula-dim")
    var linked by remember(conversation) { mutableStateOf<Linked?>(null) }
    Column(modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth().graphicsLayer { alpha = dim }) {
            ideas?.takeIf { it.apps.isNotEmpty() }?.let { all ->
                // The nebula appears only after the icons are loaded: it fades in and scales up slightly, instead of popping out in one frame
                val enter = remember(all) { Animatable(if (reduceMotion) 1f else 0f) }
                LaunchedEffect(all) { enter.animateTo(1f, tween(520)) }
                AppNebula(
                    all.apps, all.promos, paused = active, reduceMotion = reduceMotion,
                    onShow = { idea, promo, tint -> linked = Linked(idea, promo) },
                    onTap = { app -> app.idea?.let { onPick(it.task) } },
                    modifier = Modifier.fillMaxSize().graphicsLayer {
                        alpha = enter.value
                        scaleX = 0.96f + 0.04f * enter.value
                        scaleY = scaleX
                    },
                )
            }
        }
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp).graphicsLayer { alpha = 0.35f + 0.65f * (dim - 0.32f) / 0.68f },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(ChatCopy.greeting(hour), style = EmptyGreeting, color = c.ink, textAlign = TextAlign.Center)
            Text(ChatCopy.EMPTY_VALUE, Modifier.padding(top = 6.dp), style = EmptyLead, color = c.ink3, textAlign = TextAlign.Center)
            Box(Modifier.padding(top = 16.dp).heightIn(min = 40.dp), contentAlignment = Alignment.Center) {
                // Collapsed while typing; no example is left above the composer
                LinkedIdea(linked.takeIf { !active }, reduceMotion) { l ->
                    l.promo?.let { PromoSeen.mark(context, it.id) }
                    onPick(l.idea.task)
                }
            }
        }
        Spacer(Modifier.weight(0.2f))
    }
}

/** The line below the greeting: whichever app was just lit up by the light, its example is shown. */
private data class Linked(val idea: Idea, val promo: Promo?)

@Composable
private fun LinkedIdea(linked: Linked?, reduceMotion: Boolean, onPick: (Linked) -> Unit) {
    val c = MikaTheme.colors
    AnimatedContent(
        linked,
        transitionSpec = {
            if (reduceMotion) EnterTransition.None togetherWith ExitTransition.None
            else (fadeIn(tween(320, delayMillis = 140)) + slideInVertically(tween(320, delayMillis = 140)) { it / 4 }) togetherWith fadeOut(tween(180))
        },
        contentAlignment = Alignment.Center,
        label = "linked-idea",
    ) { item ->
        if (item == null) return@AnimatedContent
        val shape = RoundedCornerShape(20.dp)
        Row(
            Modifier.widthIn(max = 340.dp).clip(shape)
                .background(c.fill)
                .clickable(role = Role.Button) { onPick(item) }
                .padding(start = 7.dp, end = 10.dp, top = 7.dp, bottom = 7.dp)
                .testTag("empty-linked-idea"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppMark(item.idea, 26.dp)
            Spacer(Modifier.width(8.dp))
            Text(item.idea.task.title, Modifier.weight(1f, fill = false), style = MikaType.Hint, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Icon(MikaIcons.Chevron, null, Modifier.padding(start = 4.dp).size(12.dp), tint = c.ink3)
        }
    }
}

/** App icon; when the phone has no matching app, a line icon on a light gray tile. */
@Composable
private fun AppMark(idea: Idea, size: androidx.compose.ui.unit.Dp, tile: Color = MikaTheme.colors.fill) {
    val c = MikaTheme.colors
    val shape = RoundedCornerShape(size * 0.26f)
    val app = idea.app
    if (app != null) {
        Image(app, null, Modifier.size(size).clip(shape))
    } else {
        val site = idea.site
        Box(Modifier.size(size).clip(shape).background(tile), contentAlignment = Alignment.Center) {
            // Site logos are monochrome and follow the text color, so they turn white in dark mode naturally
            if (site != null) Icon(painterResource(site), null, Modifier.size(size * 0.58f), tint = c.ink)
            else Icon(idea.fallback, null, Modifier.size(size * 0.5f), tint = c.ink2)
        }
    }
}

// ---------- Question and answer ----------
