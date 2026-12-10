// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.ui.components

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.ui.theme.MikaColors
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaShapes
import com.wangzan101.mika.ui.theme.MikaSize
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import com.wangzan101.mika.ui.theme.LocalSkinBackdrop
import com.wangzan101.mika.ui.theme.SkinBackdrop
import com.wangzan101.mika.ui.theme.rememberSkinBackdrop
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy

/**
 * Page background: a clean near-white (near-black in dark mode), with no gradient.
 * When a background image is set it fills the page with the image and covers it with a mask of the same color (see [SkinBackdrop]); cards and text stay as before.
 */
@Composable
fun PageBackground(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val backdrop = rememberSkinBackdrop()
    // Same structure with or without an image: the image is read asynchronously, and changing the structure would rebuild the whole page inside and lose its state
    Box(
        modifier.fillMaxSize().background(MikaTheme.colors.bg).then(
            if (backdrop == null) Modifier else Modifier
                .onGloballyPositioned { backdrop.pageOrigin = it.positionInRoot(); backdrop.pageSize = it.size }
                .drawBehind { backdrop.draw(this, backdrop.pageOrigin) },
        ),
    ) {
        CompositionLocalProvider(LocalSkinBackdrop provides backdrop) { content() }
    }
}

/**
 * Page background color: used where scrolling content must be hidden, such as the fades under the top bar and the input bar.
 * When there is a background image and [color] is the page background color, a patch of the page background is drawn at the same position, so it blends with the page background;
 * [fade] is a gradient from transparent to the page background color, and with a background image it is used as an alpha mask.
 */
fun Modifier.pageBackground(color: Color, fade: Brush? = null): Modifier = composed {
    val backdrop = LocalSkinBackdrop.current
    if (backdrop == null || color != MikaTheme.colors.bg) return@composed if (fade != null) background(fade) else background(color)
    var origin by remember { mutableStateOf(Offset.Zero) }
    val placed = onGloballyPositioned { origin = it.positionInRoot() }
    if (fade == null) {
        placed.drawBehind { backdrop.draw(this, origin) }
    } else {
        // Draw the background first, then cut it by the gradient's alpha: transparent at the top, solid at the bottom
        placed.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawBehind {
                backdrop.draw(this, origin)
                drawRect(fade, blendMode = BlendMode.DstIn)
            }
    }
}

/** Card background: white + 5% black outline + a very faint shadow; in dark mode only the outline. */
fun Modifier.cardSurface(colors: MikaColors, shape: Shape = MikaShapes.Card): Modifier =
    (if (colors.cardShadow.alpha > 0f) {
        shadow(6.dp, shape, clip = false, ambientColor = colors.cardShadow.copy(alpha = 0.45f), spotColor = colors.cardShadow.copy(alpha = 0.16f))
    } else this)
        .background(colors.surface, shape)
        .border(0.5.dp, colors.edge, shape)

/** Shadow for floating elements (the input bar, buttons floating over content). */
fun Modifier.floatShadow(colors: MikaColors, shape: Shape): Modifier =
    shadow(14.dp, shape, clip = false, ambientColor = colors.floatShadow.copy(alpha = 0.3f), spotColor = colors.floatShadow.copy(alpha = 0.35f))

/** A card, with content clipped to its rounded corners (a row's press effect does not spill past the corners). */
@Composable
fun MikaCard(modifier: Modifier = Modifier, shape: Shape = if (LocalPlainList.current) PlainCardShape else MikaShapes.Card, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().cardSurface(MikaTheme.colors, shape).clip(shape), content = content)
}

/**
 * Group card: a group of [ListRow]s. It brings its own 12dp spacing below, which together with the next group's [GroupLabel] (8 on top) makes 20 between groups.
 * Divider lines between rows are drawn by the rows themselves, starting at the text.
 * When [note] is not null, a note strip is embedded at the bottom of the card, blending with the card's rounded corners and outline.
 */
@Composable
fun GroupCard(
    modifier: Modifier = Modifier,
    note: String? = null,
    noteColor: Color = Color.Unspecified,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!LocalPlainList.current) {
        MikaCard(modifier.padding(bottom = 12.dp)) {
            content()
            if (!note.isNullOrBlank()) AttachedCardNote(note, noteColor)
        }
        return
    }
    // Plain list: the notes of the rows (ListRow / RadioRow) are collected into CardNotes and drawn at the bottom of the card together with GroupCard's own note.
    // The rows hand them in from a SideEffect, so this frame's notes have not arrived when composition reaches here: the footnote is composed at measurement time instead, so it is there in the first frame and the card does not grow a frame later.
    val notes = remember { CardNotes() }
    MikaCard(modifier.padding(bottom = 12.dp)) {
        CompositionLocalProvider(LocalCardNotes provides notes) {
            content()
        }
        ComposedAfterRows {
            val rowNote = notes.footnote()?.takeIf { it.isNotBlank() }
            val cardNote = note?.takeIf { it.isNotBlank() }
            when {
                rowNote != null && cardNote != null && rowNote != cardNote -> {
                    AttachedCardNote(rowNote)
                    AttachedCardNote(cardNote, noteColor)
                }
                cardNote != null -> AttachedCardNote(cardNote, noteColor)
                rowNote != null -> AttachedCardNote(rowNote)
            }
        }
    }
}

/**
 * Composes [content] only at measurement time: by then everything the earlier rows of the same frame handed to [CardNotes] in a SideEffect has arrived.
 * Card content that depends on what the rows hand in is composed here, so it has its settled look in the first frame.
 */
@Composable
private fun ComposedAfterRows(content: @Composable ColumnScope.() -> Unit) {
    androidx.compose.ui.layout.SubcomposeLayout(Modifier.fillMaxWidth()) { constraints ->
        val p = subcompose(Unit) { Column(Modifier.fillMaxWidth(), content = content) }.single().measure(constraints)
        layout(p.width, p.height) { p.place(0, 0) }
    }
}

@Composable
private fun AttachedCardNote(note: String, color: Color = Color.Unspecified) {
    val c = MikaTheme.colors
    Box(Modifier.fillMaxWidth().height(0.5.dp).background(c.hair))
    Box(
        Modifier.fillMaxWidth()
            .background(c.fill)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(note, style = MikaType.Hint, color = color.takeOrElse { c.ink3 })
    }
}

/**
 * Notes and icons handed in by the rows of one card. The rows hand them in from a SideEffect, so they are not all there yet during composition of the same frame:
 * whatever depends on them (the footnote, whether the whole group shows icons) is read only at measurement and draw time (footnote: see [ComposedAfterRows]; icons: see [rememberCardIcon]),
 * not in composition, otherwise the first frame shows the incomplete state and changes in the next (icons flash, the card suddenly grows taller).
 */
class CardNotes {
    internal class Note(val title: String, val text: String, val selected: Boolean?)
    internal val items = androidx.compose.runtime.mutableStateMapOf<Any, Note>()
    /** Icon of each row (null for rows without an icon). */
    internal val icons = androidx.compose.runtime.mutableStateMapOf<Any, Any?>()

    /** If the same icon appears three or more times in one group, or some rows have icons and others do not, the whole group shows no icons: icons appear only when they help you tell rows apart. */
    internal val hideIcons: Boolean
        get() {
            val all = icons.values.toList()
            if (all.size < 2) return false
            val shown = all.filterNotNull()
            return shown.isNotEmpty() && (shown.size < all.size || shown.groupingBy { it }.eachCount().values.any { it >= 3 })
        }

    /** A radio group mentions only the selected item; a single note is shown as is; several are listed line by line as "title: note". */
    internal fun footnote(): String? {
        val all = items.values.toList()
        if (all.isEmpty()) return null
        all.firstOrNull { it.selected == true }?.let { return it.text }
        if (all.any { it.selected != null }) return null
        if (all.size == 1) return all[0].text
        return all.joinToString("\n") { "${it.title}:${it.text}" }
    }
}

val LocalCardNotes = androidx.compose.runtime.staticCompositionLocalOf<CardNotes?> { null }

/** Hand this row's note to its card; returns false when not in a plain-list card, and the row shows it itself. */
@Composable
internal fun rememberCardNote(title: String, note: String?, selected: Boolean? = null): Boolean {
    val sink = LocalCardNotes.current ?: return false
    if (note.isNullOrEmpty()) return true
    val key = remember { Any() }
    androidx.compose.runtime.DisposableEffect(sink, key) { onDispose { sink.items.remove(key) } }
    androidx.compose.runtime.SideEffect { sink.items[key] = CardNotes.Note(title, note, selected) }
    return true
}

/** State card: a round icon on the left, title and description on the right. Used for the overall state at the top of a page. */
@Composable
fun StateCard(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    tone: TileTone = TileTone.Neutral,
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val c = MikaTheme.colors
    MikaCard(modifier.padding(bottom = 12.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val (bg, fg) = tone.colors(c)
            if (LocalPlainList.current) {
                // Plain list: no round background; normal states use the body text color, and only what needs you gets color
                val tint = if (tone == TileTone.Neutral || tone == TileTone.Ok) c.ink else fg
                Icon(icon, null, Modifier.size(22.dp), tint = tint)
            } else Box(Modifier.size(36.dp).background(bg, CircleShape), contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(20.dp), tint = fg)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MikaType.BodyStrong, color = c.ink)
                if (!subtitle.isNullOrEmpty()) Text(subtitle, style = MikaType.Caption, color = c.ink3)
            }
            trailing()
        }
    }
}

/**
 * Intro banner at the top of a page: replaces large blocks of plain text floating at the top of a page.
 * A soft filled background, a thin outline and a theme-colored icon / vertical bar on the left anchor the visual weight, so it looks clean in both light and dark mode.
 */
@Composable
fun PageIntro(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = MikaIcons.Info,
) {
    val c = MikaTheme.colors
    val shape = if (LocalPlainList.current) PlainCardShape else MikaShapes.Card
    Row(
        modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
            .clip(shape)
            .background(c.fill, shape)
            .border(0.5.dp, c.edge, shape)
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .then(if (icon == null) Modifier.height(IntrinsicSize.Min) else Modifier),
        verticalAlignment = if (icon != null) Alignment.CenterVertically else Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) {
            Box(
                Modifier.size(26.dp).background(c.accentSoft, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, null, Modifier.size(14.dp), tint = c.accent)
            }
        } else {
            Box(
                Modifier.padding(vertical = 2.dp).width(3.dp).fillMaxHeight()
                    .background(c.accent, RoundedCornerShape(50)),
            )
        }
        Text(text, Modifier.weight(1f), style = MikaType.Hint, color = c.ink2)
    }
}

/**
 * Status banner: light background + icon + a paragraph of text; by default it is an error message on red (save failed, load failed).
 * Set [tone] to [TileTone.Warn] / [TileTone.Ok] for a reminder or a completion. The text can span several lines, and the icon aligns with the first line.
 * The screen reader reads it out when it appears. It has no outer margin of its own; the caller adds one when placing it on a page (usually `padding(bottom = 12.dp)`).
 */
@Composable
fun NoticeBanner(
    text: String,
    modifier: Modifier = Modifier,
    tone: TileTone = TileTone.Bad,
    icon: ImageVector = if (tone == TileTone.Ok) MikaIcons.Check else MikaIcons.Exclaim,
) {
    val (bg, fg) = tone.colors(MikaTheme.colors)
    val shape = if (LocalPlainList.current) PlainCardShape else MikaShapes.Card
    Row(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bg, shape)
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(icon, null, Modifier.padding(top = 1.dp).size(16.dp), tint = fg)
        Text(text, Modifier.weight(1f), style = MikaType.Caption, color = fg)
    }
}

// ---------- Floating glass ----------

/** Background blur is available (RenderEffect exists from Android 12); when it is not, the glass falls back to an opaque card background. */
val GlassBlurSupported: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/** Image of the content layer behind the glass: content is drawn into it with [glassSource], and [GlassBar] takes it, blurs it and puts it under itself. */
@Stable
class GlassBackdrop internal constructor(internal val layer: GraphicsLayer) {
    internal var origin by mutableStateOf(Offset.Zero)
}

/** null when blur is not supported, and [GlassBar] then uses an opaque background. */
@Composable
fun rememberGlassBackdrop(): GlassBackdrop? {
    if (!GlassBlurSupported) return null
    val layer = rememberGraphicsLayer()
    return remember(layer) { GlassBackdrop(layer) }
}

/** Records this content as the glass background. The glass itself must not be inside this content. */
fun Modifier.glassSource(backdrop: GlassBackdrop?): Modifier =
    if (backdrop == null) this
    else onGloballyPositioned { backdrop.origin = it.positionInRoot() }
        .drawWithContent {
            backdrop.layer.record { this@drawWithContent.drawContent() }
            drawLayer(backdrop.layer)
        }

private val GlassBlur = BlurEffect(30f, 30f, TileMode.Clamp)

/**
 * Shell of the glass input bar: translucent background + background blur + floating shadow, at least 52 high.
 * When [backdrop] is null (blur not supported, or no content behind it) an opaque background is used.
 */
@Composable
fun GlassBar(
    modifier: Modifier = Modifier,
    backdrop: GlassBackdrop? = null,
    shape: Shape = MikaShapes.Composer,
    content: @Composable RowScope.() -> Unit,
) {
    val c = MikaTheme.colors
    var origin by remember { mutableStateOf(Offset.Zero) }
    Box(
        modifier.floatShadow(c, shape).clip(shape)
            .then(if (backdrop != null) Modifier.onGloballyPositioned { origin = it.positionInRoot() } else Modifier),
    ) {
        if (backdrop != null) {
            Box(
                Modifier.matchParentSize()
                    .graphicsLayer { renderEffect = GlassBlur; clip = true }
                    .drawBehind {
                        val d = backdrop.origin - origin
                        translate(d.x, d.y) { drawLayer(backdrop.layer) }
                    },
            )
        }
        Row(
            Modifier.fillMaxWidth().background(if (backdrop != null) c.glass else c.surface)
                .border(0.5.dp, c.glassEdge, shape)
                .heightIn(min = MikaSize.Composer).padding(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            content = content,
        )
    }
}

/**
 * A small floating frosted-glass patch: 72% white + background blur + thin outline + floating shadow, sized to its content (used for the top bar's menu/title/new button).
 * When [backdrop] is null (blur not supported, or no content behind it) an opaque background is used.
 */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    backdrop: GlassBackdrop? = null,
    shape: Shape = MikaShapes.Pill,
    content: @Composable BoxScope.() -> Unit,
) {
    val c = MikaTheme.colors
    var origin by remember { mutableStateOf(Offset.Zero) }
    Box(
        modifier.floatShadow(c, shape).clip(shape)
            .then(if (backdrop != null) Modifier.onGloballyPositioned { origin = it.positionInRoot() } else Modifier),
    ) {
        if (backdrop != null) {
            Box(
                Modifier.matchParentSize().graphicsLayer { renderEffect = GlassBlur; clip = true }
                    .drawBehind {
                        val d = backdrop.origin - origin
                        translate(d.x, d.y) { drawLayer(backdrop.layer) }
                    },
            )
        }
        Box(
            Modifier.background(if (backdrop != null) c.glass else c.surface)
                .border(0.5.dp, c.glassEdge, shape),
            content = content,
        )
    }
}

/** Plain list style is on: groups are pure white cards with large rounded corners, icons have no tile behind them, and status capsules are written as grey text. */
val LocalPlainList = androidx.compose.runtime.staticCompositionLocalOf { false }

/** Corner radius of group cards in the plain list. */
val PlainCardShape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp)

/** List pages such as settings and AI calls: switch to the plain list colors and style. */
@Composable
fun PlainListTheme(content: @Composable () -> Unit) {
    val base = MikaTheme.colors
    val colors = androidx.compose.runtime.remember(base) { base.forPlainList() }
    androidx.compose.runtime.CompositionLocalProvider(
        com.wangzan101.mika.ui.theme.LocalMikaColors provides colors,
        LocalPlainList provides true,
        content = content,
    )
}

/**
 * Hands in this row's icon and returns "whether the enclosing group allows drawing icons". The group's decision ([CardNotes.hideIcons]) has to wait until every row has handed in,
 * so the returned function is called only at measurement and draw time; calling it in composition would draw the icon first and hide the whole group's icons in the next frame.
 */
@Composable
internal fun rememberCardIcon(icon: androidx.compose.ui.graphics.vector.ImageVector?): () -> Boolean {
    val sink = LocalCardNotes.current ?: return AlwaysShowIcon
    val key = remember { Any() }
    androidx.compose.runtime.DisposableEffect(sink, key) { onDispose { sink.icons.remove(key) } }
    androidx.compose.runtime.SideEffect { sink.icons[key] = icon }
    return remember(sink) { { !sink.hideIcons } }
}

internal val AlwaysShowIcon: () -> Boolean = { true }
