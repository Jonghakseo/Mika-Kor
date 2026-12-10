// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.layout.layout
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.ui.theme.MikaColors
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaMotion
import com.wangzan101.mika.ui.theme.MikaShapes
import com.wangzan101.mika.ui.theme.MikaSize
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Group subheading: 13 / 500, secondary text color. */
@Composable
fun GroupLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(top = 8.dp, bottom = 8.dp), style = MikaType.Label, color = MikaTheme.colors.ink3)
}

/** Note below a group, aligned with the text in the card. */
@Composable
fun FooterNote(text: String, modifier: Modifier = Modifier, color: Color = Color.Unspecified) {
    Text(
        text, modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp),
        style = MikaType.Hint, color = color.takeOrElse { MikaTheme.colors.ink3 },
    )
}

/** One summary line + expandable "Details": by default only [summary] is shown, and tapping "Details" expands the full [detail]. Spacing is given by the caller through [modifier]. */
@Composable
fun DetailNote(summary: String, detail: String, modifier: Modifier = Modifier) {
    var open by rememberSaveable { mutableStateOf(false) }
    val reduce = MikaTheme.reduceMotion
    val chevronAngle by animateFloatAsState(if (open) 90f else 0f, MikaMotion.switch(reduce), label = "detail-chevron")
    Column(modifier) {
        Text(summary, style = MikaType.Hint, color = MikaTheme.colors.ink3)
        if (detail.isNotBlank()) {
            Row(
                Modifier.clickable { open = !open }.padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DirectionalIcon(
                    MikaIcons.Chevron, null,
                    Modifier.size(MikaSize.SmallIcon).rotate(chevronAngle),
                    tint = MikaTheme.colors.accent,
                )
                Text(
                    tr(R.string.details), Modifier.padding(start = 2.dp),
                    style = MikaType.Hint.copy(fontWeight = FontWeight.SemiBold), color = MikaTheme.colors.accent,
                )
            }
            AnimatedVisibility(
                visible = open,
                enter = if (reduce) EnterTransition.None else expandVertically(tween(MikaMotion.PAGE_MS, easing = MikaMotion.Decelerate)) + fadeIn(tween(MikaMotion.SWITCH_MS, easing = MikaMotion.Decelerate)),
                exit = if (reduce) ExitTransition.None else shrinkVertically(tween(MikaMotion.PAGE_MS, easing = MikaMotion.Decelerate)) + fadeOut(tween(MikaMotion.SWITCH_MS, easing = MikaMotion.Decelerate)),
            ) {
                Text(detail, Modifier.padding(top = 6.dp), style = MikaType.Hint, color = MikaTheme.colors.ink2)
            }
        }
    }
}

/**
 * Shared helper to bring an expanded element into view with bottom breathing space.
 * Called only upon explicit user tap, preventing auto-scroll jumps on screen restoration.
 */
@OptIn(ExperimentalFoundationApi::class)
internal suspend fun BringIntoViewRequester.bringExpandedIntoView(
    sizeProvider: () -> IntSize,
    density: Density,
    reduceMotion: Boolean,
    extraBottom: Dp = 28.dp,
) {
    val extraBottomPx = with(density) { extraBottom.toPx() }
    fun currentRect(): Rect? {
        val size = sizeProvider()
        return if (size.width > 0 && size.height > 0) {
            Rect(0f, 0f, size.width.toFloat(), size.height.toFloat() + extraBottomPx)
        } else null
    }
    withFrameNanos { }
    withFrameNanos { }
    bringIntoView(currentRect())
    if (!reduceMotion) {
        delay(MikaMotion.PAGE_MS.toLong() + 32L)
        bringIntoView(currentRect())
    }
}

/**
 * Shared expandable row with smooth expand/collapse, rotating chevron pill, right-aligned trailing text
 * (never fighting the title for weight), and bring-into-view triggered only on user interaction.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FoldRow(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tone: TileTone = TileTone.Neutral,
    subtitle: String? = null,
    trailingText: String? = null,
    trailingTone: ValueTone = ValueTone.Plain,
    first: Boolean = false,
    enabled: Boolean = true,
    bottomBreathingSpace: Dp = 28.dp,
    headerModifier: Modifier = Modifier,
    stateLabel: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = MikaTheme.colors
    val reduce = MikaTheme.reduceMotion
    val requester = remember { BringIntoViewRequester() }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    Column(
        modifier
            .fillMaxWidth()
            .onSizeChanged { boxSize = it }
            .bringIntoViewRequester(requester),
    ) {
        Row(
            headerModifier
                .fillMaxWidth()
                .topHairline(first, if (icon != null) TextStartWithIcon else TextStartPlain, c.hair)
                .clickable(
                    enabled = enabled,
                    role = Role.Button,
                    onClick = {
                        val willOpen = !expanded
                        onToggle()
                        if (willOpen) {
                            scope.launch {
                                requester.bringExpandedIntoView({ boxSize }, density, reduce, bottomBreathingSpace)
                            }
                        }
                    },
                )
                .then(if (stateLabel != null) Modifier.semantics { stateDescription = stateLabel } else Modifier)
                .heightIn(min = MikaSize.RowMin)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                IconTile(icon, tone)
                Spacer(Modifier.width(RowGap))
            }
            Column(Modifier.weight(1f).padding(vertical = 11.dp)) {
                Text(title, style = MikaType.Body, color = if (enabled) c.ink else c.ink3)
                if (!subtitle.isNullOrEmpty()) {
                    Text(subtitle, Modifier.padding(top = 2.dp), style = MikaType.Caption, color = c.ink3)
                }
            }
            Row(
                Modifier.padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!trailingText.isNullOrEmpty()) {
                    val valColor = when (trailingTone) {
                        ValueTone.Plain -> c.ink3
                        ValueTone.Ok -> if (LocalPlainList.current) c.ink3 else c.ok
                        ValueTone.Warn -> c.warn
                        ValueTone.Bad -> c.bad
                        ValueTone.Link -> c.accent
                    }
                    Text(
                        trailingText,
                        Modifier.widthIn(max = 160.dp),
                        style = MikaType.Value,
                        fontWeight = if (trailingTone == ValueTone.Link) FontWeight.Medium else FontWeight.Normal,
                        color = valColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                FoldExpandPill(expanded, reduce)
            }
        }
        AnimatedVisibility(
            visible = expanded,
            enter = if (reduce) EnterTransition.None else expandVertically(tween(MikaMotion.PAGE_MS, easing = MikaMotion.Decelerate)) + fadeIn(tween(MikaMotion.SWITCH_MS, easing = MikaMotion.Decelerate)),
            exit = if (reduce) ExitTransition.None else shrinkVertically(tween(MikaMotion.PAGE_MS, easing = MikaMotion.Decelerate)) + fadeOut(tween(MikaMotion.SWITCH_MS, easing = MikaMotion.Decelerate)),
        ) {
            Column(Modifier.fillMaxWidth(), content = content)
        }
    }
}

@Composable
private fun FoldExpandPill(expanded: Boolean, reduceMotion: Boolean) {
    val c = MikaTheme.colors
    val angle by animateFloatAsState(if (expanded) -90f else 90f, MikaMotion.switch(reduceMotion), label = "fold-chevron")
    val bg by animateColorAsState(if (expanded) c.accentSoft else c.fill, MikaMotion.switch(reduceMotion), label = "fold-pill-bg")
    val tint by animateColorAsState(if (expanded) c.accent else c.ink3, MikaMotion.switch(reduceMotion), label = "fold-pill-fg")
    Box(
        Modifier.size(26.dp)
            .background(bg, CircleShape)
            .border(0.5.dp, c.edge, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(MikaIcons.Chevron, null, Modifier.size(13.dp).rotate(angle), tint = tint)
    }
}

/** Background and glyph colors of an icon tile. Neutral by default; only states get color. */
enum class TileTone {
    Neutral, Accent, Ok, Warn, Bad;

    fun colors(c: MikaColors): Pair<Color, Color> = when (this) {
        Neutral -> c.neutralSoft to c.ink
        Accent -> c.accentSoft to c.accent
        Ok -> c.okSoft to c.ok
        Warn -> c.warnSoft to c.warn
        Bad -> c.badSoft to c.bad
    }
}

/**
 * Icon tile on the left of a row: 30dp, corner radius 9, with an 18dp glyph inside.
 * When [brandTile] is not null it is a self-colored brand mark: it is used as the background (the same in both modes), and the glyph keeps its own colors.
 */
@Composable
fun IconTile(icon: ImageVector, tone: TileTone = TileTone.Neutral, brandTile: Color? = null) {
    val (bg, fg) = if (brandTile != null) (brandTile to Color.Unspecified) else tone.colors(MikaTheme.colors)
    // Plain list: draw the icon directly, without a tile behind it; the reserved width is unchanged, so divider lines and text stay aligned
    if (brandTile == null && LocalPlainList.current) {
        Box(Modifier.size(MikaSize.Tile), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(22.dp), tint = if (tone == TileTone.Neutral || tone == TileTone.Ok) MikaTheme.colors.ink else fg)
        }
        return
    }
    Box(Modifier.size(MikaSize.Tile).background(bg, MikaShapes.Tile), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(MikaSize.TileIcon), tint = fg)
    }
}

/** Divider line between rows, drawn from [start] to the right edge; not drawn for the first row of a group ([first]). */
private fun Modifier.topHairline(first: Boolean, start: Dp, color: Color): Modifier = topHairline(first, color) { start }

/** Divider line whose start is decided only at draw time (the start follows whether icons are shown, which the enclosing group decides only after measurement). */
private fun Modifier.topHairline(first: Boolean, color: Color, start: () -> Dp): Modifier =
    if (first) this
    else drawBehind {
        val y = 0.25.dp.toPx()
        drawLine(color, Offset(start().toPx(), y), Offset(size.width, y), strokeWidth = 0.5.dp.toPx())
    }

/** When [shown] is false this block takes no space and is not drawn. It is read during measurement, so the group's decision based on its rows takes effect in the first frame. */
private fun Modifier.collapsedUnless(shown: () -> Boolean): Modifier = layout { measurable, constraints ->
    if (!shown()) layout(0, 0) {}
    else {
        val p = measurable.measure(constraints)
        layout(p.width, p.height) { p.placeRelative(0, 0) }
    }
}

/** Where text starts when there is an icon tile: left padding 16 + icon tile 30 + gap 14. */
private val TextStartWithIcon = 60.dp
private val TextStartPlain = 16.dp

/**
 * List row: optional icon tile on the left, title and description in the middle, [trailing] on the right (value, capsule, switch, chevron).
 * [detail] is one more line of small text below the description (such as "Last result"), colored by [detailColor].
 * When [first] marks the first row of a group no divider is drawn above it; when [onClick] is null the row is not clickable.
 */
@Composable
fun ListRow(
    icon: ImageVector?,
    title: String,
    subtitle: String? = null,
    first: Boolean = false,
    titleColor: Color = Color.Unspecified,
    tone: TileTone = TileTone.Neutral,
    brandTile: Color? = null,
    detail: String? = null,
    detailColor: Color = Color.Unspecified,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    /** Maximum number of title lines, with ellipsis beyond that (use 1 for long titles in lists). */
    titleMaxLines: Int = Int.MAX_VALUE,
    /** Note explaining what this row is: in the plain list it is moved below the card as a footnote, elsewhere it shows under the title as before. */
    note: String? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val c = MikaTheme.colors
    val noteInCard = rememberCardNote(title, note)
    // Whether the enclosing group allows drawing icons is decided only at measurement time (see rememberCardIcon); here we only care whether there is an icon
    val iconShown = if (brandTile != null) AlwaysShowIcon else rememberCardIcon(icon)
    val sub = listOfNotNull(subtitle?.takeIf { it.isNotEmpty() }, note?.takeIf { !noteInCard && it.isNotEmpty() }).joinToString("\n").ifEmpty { null }
    Row(
        modifier.fillMaxWidth()
            .topHairline(first, c.hair) { if (icon != null && iconShown()) TextStartWithIcon else TextStartPlain }
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .heightIn(min = MikaSize.RowMin)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Row(Modifier.collapsedUnless(iconShown), verticalAlignment = Alignment.CenterVertically) {
                IconTile(icon, tone, brandTile)
                Spacer(Modifier.width(RowGap))
            }
        }
        Column(Modifier.weight(1f).padding(vertical = 11.dp)) {
            Text(title, style = MikaType.Body, color = titleColor.takeOrElse { c.ink },
                maxLines = titleMaxLines, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (!sub.isNullOrEmpty()) Text(sub, Modifier.padding(top = 2.dp), style = MikaType.Caption, color = c.ink3)
            if (!detail.isNullOrEmpty()) Text(detail, Modifier.padding(top = 2.dp), style = MikaType.Hint, color = detailColor.takeOrElse { c.ink3 })
        }
        // The trailing part takes at most a little over half the width available next to the title: however long the value, only the value gets an ellipsis and the title is not squeezed out
        Row(
            Modifier.trailingSlot(TrailingMaxFraction, RowGap),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RowGap),
            content = trailing,
        )
    }
}

/** Gap between the icon tile, the title and the trailing part in a row. */
private val RowGap = 14.dp

/** Maximum share of the width outside the icon tile that the trailing part ([ListRow]'s trailing) may take. */
private const val TrailingMaxFraction = 0.52f

/**
 * Placement of the trailing part: its width is at most [fraction] of the maximum width the parent gives (ignored when the width is unbounded), with [gap] in front of it when it has content;
 * with no content the whole block takes no space (as before, the title runs to the end of the row). One measurement pass, no subcomposition.
 */
private fun Modifier.trailingSlot(fraction: Float, gap: Dp) = layout { measurable, constraints ->
    val gapPx = gap.roundToPx()
    val c = if (constraints.hasBoundedWidth) {
        val max = ((constraints.maxWidth * fraction).roundToInt() - gapPx).coerceAtLeast(0)
        constraints.copy(minWidth = 0, maxWidth = max)
    } else constraints.copy(minWidth = 0)
    val p = measurable.measure(c)
    if (p.width == 0) layout(0, p.height) {}
    else layout(p.width + gapPx, p.height) { p.placeRelative(gapPx, 0) }
}

enum class ValueTone { Plain, Ok, Warn, Bad, Link }

/** Value at the end of a row. When it does not fit it gets an ellipsis, giving room first to a switch or chevron at the end of the same row. */
@Composable
fun RowScope.RowValue(text: String, tone: ValueTone = ValueTone.Plain, modifier: Modifier = Modifier) {
    val c = MikaTheme.colors
    Text(
        text, modifier.weight(1f, fill = false), style = MikaType.Value,
        fontWeight = if (tone == ValueTone.Link) FontWeight.Medium else FontWeight.Normal,
        color = when (tone) {
            ValueTone.Plain -> c.ink3
            // In the plain list "normal" gets no color; only what needs you gets a color
            ValueTone.Ok -> if (LocalPlainList.current) c.ink3 else c.ok
            ValueTone.Warn -> c.warn
            ValueTone.Bad -> c.bad
            ValueTone.Link -> c.accent
        },
        maxLines = 1,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
    )
}

/** Small chevron at the end of a row: tapping leads to another page. */
@Composable
fun RowChevron() {
    DirectionalIcon(MikaIcons.Chevron, null, Modifier.size(MikaSize.SmallIcon), tint = MikaTheme.colors.ink3)
}

/** Radio row: a circle on the left, filled with the accent color when selected. The divider line starts at the text. */
@Composable
fun RadioRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    subtitle: String? = null,
    first: Boolean = false,
    enabled: Boolean = true,
    titleStyle: TextStyle = MikaType.Body,
    /** Extra content below the title (for example, small capability tags). */
    below: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
    /** Note for this item: in the plain list it shows below the card only when selected, elsewhere it shows under the title. */
    note: String? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val c = MikaTheme.colors
    val noteInCard = rememberCardNote(title, note, selected)
    val sub = listOfNotNull(subtitle?.takeIf { it.isNotEmpty() }, note?.takeIf { !noteInCard && it.isNotEmpty() }).joinToString("\n").ifEmpty { null }
    Row(
        modifier.fillMaxWidth()
            .topHairline(first, 50.dp, c.hair)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioMark(selected, enabled)
        Column(Modifier.weight(1f).padding(vertical = 9.dp)) {
            Text(title, style = titleStyle, color = if (enabled) c.ink else c.ink3)
            if (!sub.isNullOrEmpty()) Text(sub, Modifier.padding(top = 2.dp), style = MikaType.Caption, color = c.ink3)
            if (below != null) Box(Modifier.padding(top = 4.dp)) { below() }
        }
        trailing()
    }
}

@Composable
private fun RadioMark(selected: Boolean, enabled: Boolean = true) {
    val c = MikaTheme.colors
    val reduce = MikaTheme.reduceMotion
    val active = selected && enabled
    val fillTarget = if (active) (if (LocalPlainList.current) c.ink else c.accent) else Color.Transparent
    val borderTarget = if (active) fillTarget else c.hair
    val fill by animateColorAsState(fillTarget, MikaMotion.switch(reduce), label = "radio-fill")
    val borderColor by animateColorAsState(borderTarget, MikaMotion.switch(reduce), label = "radio-border")
    val dotScale by animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = if (reduce) snap() else spring(dampingRatio = 0.72f, stiffness = 580f),
        label = "radio-dot",
    )
    Box(
        Modifier.size(22.dp)
            .background(fill, CircleShape)
            .border(1.6.dp, borderColor, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (dotScale > 0.01f) {
            Box(
                Modifier.size(10.dp)
                    .graphicsLayer { scaleX = dotScale; scaleY = dotScale }
                    .background(if (LocalPlainList.current) c.surface else c.onAccent, CircleShape),
            )
        }
    }
}

/**
 * Input row in a card: a fixed-width title on the left and a single-line input field on the right (showing [placeholder] when empty).
 * When [secret] is true it is shown as a password; [trailing] goes to the right of the input field (for example, "Show").
 * When [onClear] is not null and the input field has text, a clear button goes to the right of the text (the same as the search field's x).
 */
@Composable
fun InputRow(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    first: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text,
    secret: Boolean = false,
    labelWidth: Dp = 84.dp,
    modifier: Modifier = Modifier,
    onClear: (() -> Unit)? = null,
    clearDescription: String = "",
    clearModifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = MikaTheme.colors
    Row(
        Modifier.fillMaxWidth().topHairline(first, TextStartPlain, c.hair).keepsKeyboard()
            .heightIn(min = MikaSize.RowMin).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.width(labelWidth), style = MikaType.Body, color = c.ink)
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text(placeholder, style = MikaType.Body, color = c.ink3, maxLines = 1)
            BasicTextField(
                value, onChange, modifier.fillMaxWidth(), singleLine = true,
                textStyle = MikaType.Body.copy(color = c.ink, textDirection = androidx.compose.ui.text.style.TextDirection.Content),
                cursorBrush = SolidColor(c.accent),
                keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false),
                visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            )
        }
        if (onClear != null && value.isNotEmpty()) {
            FieldClearButton(clearDescription, onClear, clearModifier.padding(start = 4.dp))
        }
        if (trailing != null) Box(Modifier.padding(start = 8.dp)) { trailing() }
    }
}

/**
 * Picker row laid out in one column with [InputRow] in a card: a title of the same width on the left, the current value starting where the text of an input field starts, and a small chevron at the end;
 * on tap the caller shows the picker. Use it when one card has both input rows and picker rows, so the contents of both kinds of row line up.
 */
@Composable
fun PickRow(
    label: String,
    value: String,
    onClick: () -> Unit,
    first: Boolean = false,
    labelWidth: Dp = 84.dp,
    modifier: Modifier = Modifier,
) {
    val c = MikaTheme.colors
    Row(
        modifier.fillMaxWidth().topHairline(first, TextStartPlain, c.hair)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = MikaSize.RowMin).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.width(labelWidth), style = MikaType.Body, color = c.ink)
        Text(
            value, Modifier.weight(1f), style = MikaType.Body, color = c.ink,
            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
        RowChevron()
    }
}

/** The x at the end of an input field: tap to clear. Same size and color as the search field's clear button; the caller shows it only when there is content. */
@Composable
fun FieldClearButton(description: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.size(30.dp).clip(CircleShape)
            .clickable(role = Role.Button, onClickLabel = description) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(MikaIcons.Close, description, Modifier.size(14.dp), tint = MikaTheme.colors.ink3)
    }
}

/** Divider line between self-laid-out blocks in a card, drawn from [start] to the right edge. */
@Composable
fun Hairline(start: Dp = TextStartWithIcon) {
    Box(Modifier.fillMaxWidth().padding(start = start).height(0.5.dp).background(MikaTheme.colors.hair))
}
