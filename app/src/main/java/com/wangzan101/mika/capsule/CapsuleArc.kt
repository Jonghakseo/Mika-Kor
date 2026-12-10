// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.capsule

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.node.RootForTest
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityManager
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import com.wangzan101.mika.capsule.region.pressOrHold
import com.wangzan101.mika.capsule.region.RegionCopy
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaMotion
import com.wangzan101.mika.ui.theme.MikaShapes
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.animationsOff
import kotlin.math.ceil

// Capsule: UI of the arc shortcuts
/**
 * In the arc's window: while the arc is open it is a ring of shortcuts, while collapsing the buttons shrink back into the capsule, and after collapsing nothing (the window is also explicitly hidden, see [syncWindowVisibility]).
 */
@Composable
internal fun CapsuleController.ArcOverlay() {
    if (!arcOpen) return
    val frame = arcFrame ?: return
    val view = LocalView.current
    MikaTheme(reduceMotion = animationsOff(context)) {
        ArcContent(
            arcItems, frame, closing = arcClosing, onItem = ::onArcItem, onItemLong = ::onArcItemLong,
            onClose = { closeArc() }, onClosed = ::arcClosed, onShown = { focusFirstArcEntry(view) },
        )
    }
}

/**
 * How the arc looks (does not touch the controller): [items] top to bottom, button i centered at position i of [frame], its label 8dp away on the side of the button toward the screen,
 * truncated when it does not fit. Status shortcuts have an accent background (green when done), "Ask about this screen" is solid accent, Hide is the faintest; buttons have their own background so they are clear in light and dark themes.
 * Tapping a shortcut (button or its label) goes to [onItem]; tapping elsewhere in this area (including the spot left by the capsule moving aside, see [ArcFrame.cover]) goes to [onClose],
 * and the window catches that tap instead of passing it to the app below.
 * With a screen reader each shortcut is one button reading the full label (including a status shortcut's task name), in top-to-bottom order; each also has a "Collapse" action.
 * On opening, buttons grow out of the capsule center one after another ([ArcFrame.from]); when all are in place [onShown] is called (screen reader focus goes to the first shortcut, see [focusFirstArcEntry]);
 * with [closing] they shrink back in reverse, then hand over to [onClosed], and taps on buttons do not count meanwhile.
 * With reduced motion they appear and collapse instantly.
 */
@Composable
internal fun ArcContent(
    items: List<ArcItem>, frame: ArcFrame, onItem: (ArcItem) -> Unit, onClose: () -> Unit,
    closing: Boolean = false, onClosed: () -> Unit = {}, onShown: () -> Unit = {},
    onItemLong: ((ArcItem) -> Unit)? = null,
) {
    if (items.isEmpty() || items.size != frame.spots.size) return
    val still = MikaTheme.reduceMotion
    val shown = remember { Animatable(if (still) 1f else 0f) }
    val total = ARC_IN_MS + ARC_STAGGER_MS * (items.size - 1).coerceAtLeast(0)
    val pick by rememberUpdatedState(onItem)
    val longPick by rememberUpdatedState(onItemLong)
    val done by rememberUpdatedState(onClosed)
    val shut by rememberUpdatedState(closing)
    val dismiss by rememberUpdatedState(onClose)
    val ready by rememberUpdatedState(onShown)
    LaunchedEffect(closing) {
        if (!closing) {
            // Reopened halfway through folding: keep growing from the current size, covering the rest of the way proportionally
            runOverlayOpen(still) { shown.animateTo(1f, tween((total * (1f - shown.value)).toInt(), easing = LinearEasing)) }
            // When frames stop (the overlay gets no next frame) the animation above cannot finish: jump into place, so no ring of invisible yet tappable buttons is left
            shown.snapTo(1f)
            // Once the in-place frame is drawn and the screen reader's tree has caught up, move the screen reader focus over (the screen reader cannot reach invisible buttons)
            withFrameNanos { }
            ready()
        } else {
            runOverlayClose(still) {
                shown.animateTo(0f, tween((ARC_OUT_MS * shown.value).toInt(), easing = LinearEasing))
                // Draw the fully invisible frame first, then hide the window, so no frame of semi-transparent buttons is left
                withFrameNanos { }
            }
            // Even when frames stop, do not leave an in-between frame on screen
            shown.snapTo(0f)
            done()
        }
    }
    val tap = { item: ArcItem -> if (!shut) pick(item) }
    val density = LocalDensity.current.density
    // The same button radius as [ArcLayout.spots]
    val half = ceil(ArcLayout.BUTTON_DP * density / 2).toInt()
    val pad = with(LocalDensity.current) { CapsuleShadowRoom.roundToPx() }
    val right = frame.side == DockSide.Right
    val close = CustomAccessibilityAction(CardCopy.COLLAPSE) { dismiss(); true }
    // Positions are all computed against the screen ([ArcFrame.spots], which side is toward the screen): no mirroring in right-to-left languages either, otherwise the button and label swap in the row,
    // the button leaves its computed position, and the label ends up on the screen-edge side. The text itself still runs right to left as its content requires
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Layout(
            content = {
                items.forEachIndexed { i, item ->
                    val spot = frame.spots[i]
                    ArcEntry(
                        item, labelFirst = right, order = i, close = close, onClick = { tap(item) },
                        onRegion = longPick?.takeIf { item.isAskScreen() }?.let { handler ->
                            { if (!shut) handler(item) }
                        },
                        modifier = Modifier.graphicsLayer {
                            val p = MikaMotion.Decelerate.transform(((shown.value * total - i * ARC_STAGGER_MS) / ARC_IN_MS).coerceIn(0f, 1f))
                            // Move from the capsule center to its own position while growing and fading in; scaling is centered on the button
                            translationX = (if (right) spot.x - frame.from.x else frame.from.x - spot.x) * (1f - p)
                            translationY = (frame.from.y - spot.y) * (1f - p)
                            val scale = ARC_FROM_SCALE + (1f - ARC_FROM_SCALE) * p
                            scaleX = scale
                            scaleY = scale
                            alpha = (p * 2f).coerceAtMost(1f)
                            val ox = if (size.width > 0f) half / size.width else 0.5f
                            transformOrigin = TransformOrigin(if (right) 1f - ox else ox, 0.5f)
                        },
                    )
                }
            },
            modifier = Modifier.testTag("capsule-arc")
                .semantics { isTraversalGroup = true }
                .pointerInput(Unit) { detectTapGestures { dismiss() } },
        ) { measurables, _ ->
            // Each shortcut (button plus label) is laid out inward from the button's screen-edge side, at most as wide as [ArcFrame.reach]
            val rows = measurables.mapIndexed { i, m ->
                val edge = frame.spots[i].x - half
                m.measure(Constraints(maxWidth = (frame.reach - edge).coerceAtLeast(2 * half)))
            }
            // The spot left by the capsule moving aside is also inside the window ([ArcFrame.cover])
            val width = maxOf(rows.indices.maxOf { frame.spots[it].x - half + rows[it].width } + pad, frame.cover.x)
            val height = maxOf(rows.indices.maxOf { frame.spots[it].y + rows[it].height / 2 } + pad, frame.cover.y)
            layout(width, height) {
                rows.forEachIndexed { i, r ->
                    val s = frame.spots[i]
                    val edge = s.x - half
                    r.place(if (right) width - edge - r.width else edge, s.y - r.height / 2)
                }
            }
        }
    }
}

/** One shortcut: the button and its label together are one button (a tap anywhere counts); the screen reader reads the full label.
 * "Ask about this screen" also has a long press: the whole row can be long-pressed, and when it fires region selection starts right away (like the camera button); releasing afterwards no longer counts as a tap, nor is the touch passed outside to collapse the arc. */
@Composable
private fun ArcEntry(
    item: ArcItem, labelFirst: Boolean, order: Int, close: CustomAccessibilityAction,
    onClick: () -> Unit, onRegion: (() -> Unit)?, modifier: Modifier,
) {
    val text = arcLabel(item)
    val tone = ArcTone.of(item)
    val click = rememberUpdatedState(onClick)
    val longClick = rememberUpdatedState(onRegion)
    val view = LocalView.current
    Row(
        modifier
            .clearAndSetSemantics {
                contentDescription = text
                role = Role.Button
                onClick { click.value(); true }
                if (onRegion != null) onLongClick(label = RegionCopy.action) { longClick.value?.invoke(); true }
                customActions = listOf(close)
                traversalIndex = order.toFloat()
            }
            .then(
                if (onRegion != null) Modifier.pressOrHold(view, onClick = { click.value() }, onLongPress = { longClick.value?.invoke() })
                else Modifier.clickable(remember { MutableInteractionSource() }, indication = null, onClick = { click.value() })
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LABEL_GAP),
    ) {
        if (labelFirst) ArcLabel(text, tone, Modifier.weight(1f, fill = false))
        ArcButton(arcIcon(item), tone)
        if (!labelFirst) ArcLabel(text, tone, Modifier.weight(1f, fill = false))
    }
}

@Composable
private fun ArcButton(icon: ImageVector, tone: ArcTone) {
    val c = MikaTheme.colors
    val (tint, fg) = when (tone) {
        ArcTone.Primary -> c.accent to c.onAccent
        ArcTone.Status -> c.accentSoft to c.accent
        ArcTone.Done -> c.okSoft to c.ok
        ArcTone.Plain -> null to c.ink
        ArcTone.Quiet -> null to c.ink3
    }
    Box(
        Modifier.size(ArcLayout.BUTTON_DP.dp).glass(c, CircleShape, need = false)
            .then(if (tint != null) Modifier.background(tint) else Modifier),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, Modifier.size(22.dp), tint = fg) }
}

@Composable
private fun ArcLabel(text: String, tone: ArcTone, modifier: Modifier) {
    val c = MikaTheme.colors
    Text(
        text, modifier.glass(c, MikaShapes.Pill, need = false).padding(horizontal = 10.dp, vertical = 5.dp),
        style = ArcText, color = if (tone == ArcTone.Quiet) c.ink2 else c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
}

/** Button backgrounds: "Ask about this screen" stands out most, status shortcuts carry the accent color (green when done), Hide is the faintest, the rest use the normal glass background. */
private enum class ArcTone {
    Primary, Status, Done, Plain, Quiet;

    companion object {
        fun of(item: ArcItem): ArcTone = when (item) {
            is ArcItem.Status -> if (item.kind == CapsuleKind.Done) Done else Status
            is ArcItem.Result -> of(item.status)
            is ArcItem.Slot -> if (item.slot.entry == LaunchEntry.AskScreen) Primary else Plain
            ArcItem.Hide -> Quiet
        }
    }
}

/** The text next to a shortcut (the screen reader reads it too). */
internal fun arcLabel(item: ArcItem): String = when (item) {
    is ArcItem.Status -> CapsuleLauncher.statusLabel(item)
    is ArcItem.Result -> CapsuleLauncher.statusLabel(item.status)
    is ArcItem.Slot -> item.label
    ArcItem.Hide -> tr(R.string.capsule_arc_hide)
}

private fun arcIcon(item: ArcItem): ImageVector = when (item) {
    is ArcItem.Status -> when (item.kind) {
        CapsuleKind.Done -> MikaIcons.Check
        CapsuleKind.Failed -> MikaIcons.Exclaim
        CapsuleKind.Cancelled -> MikaIcons.Stop
        CapsuleKind.KeptPage -> MikaIcons.Globe
        CapsuleKind.Notice -> MikaIcons.Bell
        else -> MikaIcons.Spark
    }
    is ArcItem.Result -> arcIcon(item.status)
    is ArcItem.Slot -> launchIcon(item.slot.entry)
    ArcItem.Hide -> MikaIcons.EyeOff
}

/** Icon of a shortcut in the four fixed slots (shared by the arc and the settings page). */
internal fun launchIcon(entry: LaunchEntry): ImageVector = when (entry) {
    LaunchEntry.AskScreen -> MikaIcons.Camera
    LaunchEntry.Talk -> MikaIcons.Mic
    LaunchEntry.Type -> MikaIcons.Keyboard
    LaunchEntry.Favorites -> MikaIcons.Star
    LaunchEntry.NewChat -> MikaIcons.New
    LaunchEntry.VoiceCall -> MikaIcons.Handset
    LaunchEntry.Teach -> MikaIcons.Hand
    LaunchEntry.OpenMika -> MikaIcons.External
    LaunchEntry.Saved -> MikaIcons.Bookmark
    LaunchEntry.MiniApp -> MikaIcons.Apps
}

private val ArcText = TextStyle(fontSize = 12.5.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold)
private val LABEL_GAP = 8.dp
/** How long each button takes to grow, the gap between one and the next, how small it starts; how long the whole ring takes to shrink back (faster than opening). */
private const val ARC_IN_MS = 260
private const val ARC_OUT_MS = 180
private const val ARC_STAGGER_MS = 26
private const val ARC_FROM_SCALE = 0.3f

/**
 * When a screen reader is on and the arc opens, screen reader focus goes to the top shortcut (first in screen reader order) instead of staying on the capsule or the app below,
 * so the user need not feel around the whole screen for the ring of buttons that just appeared; swiping left/right then goes through the shortcuts top to bottom. With no screen reader on, or that shortcut not found, do nothing and return false.
 * [view] is the Compose view in the arc window (LocalView).
 */
internal fun focusFirstArcEntry(view: View): Boolean {
    val a11y = view.context.getSystemService(AccessibilityManager::class.java) ?: return false
    if (!a11y.isEnabled || !a11y.isTouchExplorationEnabled) return false
    val first = firstArcEntry(view) ?: return false
    // The virtual node IDs Compose gives the screen reader are the semantics node IDs
    return view.accessibilityNodeProvider?.performAction(first.id, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) == true
}

/** The first shortcut in screen reader order in the arc (a button whose [traversalIndex] is 0); null when it is not a Compose view or not laid out yet. */
internal fun firstArcEntry(view: View): SemanticsNode? {
    fun find(node: SemanticsNode): SemanticsNode? {
        val c = node.config
        if (c.getOrNull(SemanticsProperties.Role) == Role.Button && c.getOrNull(SemanticsProperties.TraversalIndex) == 0f) return node
        return node.children.firstNotNullOfOrNull(::find)
    }
    return (view as? RootForTest)?.semanticsOwner?.unmergedRootSemanticsNode?.let(::find)
}
