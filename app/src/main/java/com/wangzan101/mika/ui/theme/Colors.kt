// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import com.wangzan101.mika.settings.ThemeAccent

/**
 * Every color the UI uses. Pages always take them from [MikaTheme.colors] and never hard-code color values.
 * Solid colors are used only for emphasis (primary button, selection, switch, user messages) and states (success, needs you, error); icon tiles are always neutral.
 */
@Immutable
class MikaColors(
    /** Page background. */
    val bg: Color,
    /** Cards, groups. */
    val surface: Color,
    /** Light fill: secondary buttons, segmented control background, code block background. */
    val fill: Color,
    /** Three levels of text: body, secondary, tertiary. */
    val ink: Color,
    val ink2: Color,
    val ink3: Color,
    /** Between body and tertiary: text just a little lighter than body (used after a steer message is shrunk to small text). */
    val inkSoft: Color,
    /** Divider lines. */
    val hair: Color,
    /** Card outline. */
    val edge: Color,
    val accent: Color,
    val accentSoft: Color,
    /** Text and icons on the accent color. */
    val onAccent: Color,
    val ok: Color,
    val okSoft: Color,
    /** "Needs you": [warn] for text, [warnSolid] for dots and outlines. */
    val warn: Color,
    val warnSolid: Color,
    val warnSoft: Color,
    val bad: Color,
    val badSoft: Color,
    /** Icon tile background. */
    val neutralSoft: Color,
    /** Background of Mika's answers: a grey just a little darker than the page background, set apart from the user's blue bubbles. */
    val answer: Color,
    /** Grey capsules, switches that are off. */
    val greySoft: Color,
    /** Background and outline of floating glass (the input bar, buttons floating over content). */
    val glass: Color,
    val glassEdge: Color,
    /** Card shadow; transparent in dark mode, where cards rely on the outline alone. */
    val cardShadow: Color,
    /** Shadow of floating elements. */
    val floatShadow: Color,
    /** Switch thumb. */
    val thumb: Color,
    /**
     * Category colors in charts (for example, one per provider), taken in a fixed order; extra categories go into [seriesOther].
     * They color only the graphics; text always uses the three ink levels.
     */
    val series: List<Color>,
    val seriesOther: Color,
    /** Chart grid lines. */
    val grid: Color,
    val isDark: Boolean,
) {
    /** Switch to another accent color, keeping everything else; the alpha of the light tints is the same as before (10% in light mode, 16% in dark mode). */
    fun withAccent(accent: Color, onAccent: Color) = MikaColors(
        bg = bg, surface = surface, fill = fill, ink = ink, ink2 = ink2, ink3 = ink3, inkSoft = inkSoft, hair = hair, edge = edge,
        accent = accent, accentSoft = accent.copy(alpha = if (isDark) 0x29 / 255f else 0x1A / 255f), onAccent = onAccent,
        ok = ok, okSoft = okSoft, warn = warn, warnSolid = warnSolid, warnSoft = warnSoft, bad = bad, badSoft = badSoft,
        neutralSoft = neutralSoft, answer = answer, greySoft = greySoft, glass = glass, glassEdge = glassEdge,
        cardShadow = cardShadow, floatShadow = floatShadow, thumb = thumb, series = series, seriesOther = seriesOther,
        grid = grid, isDark = isDark,
    )

    /**
     * Colors for the chat screen: in light mode the page is pure white, Mika's answers are solid light grey bubbles, and the user's bubbles are a solid light accent color;
     * in dark mode answers are a solid color one step lighter than the page. Solid colors are not overlaid with translucent black, to avoid a greyish, dirty look.
     */
    fun forChat(): MikaColors {
        val page = if (isDark) bg else surface
        return MikaColors(
            bg = page, surface = surface, fill = fill, ink = ink, ink2 = ink2, ink3 = ink3, inkSoft = inkSoft, hair = hair, edge = edge,
            accent = accent, accentSoft = accentSoft, onAccent = onAccent,
            ok = ok, okSoft = okSoft, warn = warn, warnSolid = warnSolid, warnSoft = warnSoft, bad = bad, badSoft = badSoft,
            neutralSoft = neutralSoft, answer = if (isDark) Color(0xFF1C1C1F) else Color(0xFFF4F5F7), greySoft = greySoft,
            glass = if (isDark) glass else Color(0xF5FFFFFF), glassEdge = glassEdge,
            cardShadow = cardShadow, floatShadow = floatShadow, thumb = thumb, series = series, seriesOther = seriesOther,
            grid = grid, isDark = isDark,
        )
    }

    /**
     * Colors for plain list pages (settings, AI calls): pure white groups on a light grey page, with no outline or shadow on the groups.
     * In dark mode the page is pure black and the groups dark grey.
     */
    fun forPlainList(): MikaColors = MikaColors(
        bg = if (isDark) Color(0xFF000000) else Color(0xFFF2F2F4),
        surface = if (isDark) Color(0xFF1C1C1E) else Color(0xFFFFFFFF),
        fill = fill, ink = ink, ink2 = ink2, ink3 = ink3, inkSoft = inkSoft, hair = hair,
        edge = Color.Transparent,
        accent = accent, accentSoft = accentSoft, onAccent = onAccent,
        ok = ok, okSoft = okSoft, warn = warn, warnSolid = warnSolid, warnSoft = warnSoft, bad = bad, badSoft = badSoft,
        neutralSoft = neutralSoft, answer = answer, greySoft = greySoft, glass = glass, glassEdge = glassEdge,
        cardShadow = Color.Transparent, floatShadow = floatShadow, thumb = thumb, series = series, seriesOther = seriesOther,
        grid = grid, isDark = isDark,
    )

    /** Background of the user's bubble: the light accent tint flattened into a solid color. */
    val userBubble: Color
        get() = accent.copy(alpha = if (isDark) 0.24f else 0.09f).compositeOver(if (isDark) bg else surface)
}

val LightColors = MikaColors(
    bg = Color(0xFFF7F7F8),
    surface = Color(0xFFFFFFFF),
    fill = Color(0x0A000000),
    ink = Color(0xFF1C1C1E),
    ink2 = Color(0xFF5F6068),
    ink3 = Color(0xFF9A9BA3),
    inkSoft = Color(0xFF4A4A50),
    hair = Color(0x12000000),
    edge = Color(0x0D000000),
    accent = Color(0xFF0A7CFF),
    accentSoft = Color(0x1A0A7CFF),
    onAccent = Color(0xFFFFFFFF),
    ok = Color(0xFF1F9D55),
    okSoft = Color(0x1F1F9D55),
    warn = Color(0xFFB86E00),
    warnSolid = Color(0xFFFF9F0A),
    warnSoft = Color(0x1FFF9F0A),
    bad = Color(0xFFE5483D),
    badSoft = Color(0x1AE5483D),
    neutralSoft = Color(0x0B000000),
    answer = Color(0x09000000),
    greySoft = Color(0x1F767680),
    glass = Color(0xB8FFFFFF),
    glassEdge = Color(0x0F000000),
    cardShadow = Color(0xFF000000),
    floatShadow = Color(0xFF000000),
    thumb = Color(0xFFFFFFFF),
    series = listOf(Color(0xFF2A78D6), Color(0xFFEB6834), Color(0xFF1BAF7A)),
    seriesOther = Color(0xFFB4B5BC),
    grid = Color(0x0F000000),
    isDark = false,
)

val DarkColors = MikaColors(
    bg = Color(0xFF0E0E10),
    surface = Color(0xFF1A1A1D),
    fill = Color(0x0FFFFFFF),
    ink = Color(0xFFF2F2F4),
    ink2 = Color(0xFFA4A5AD),
    ink3 = Color(0xFF6C6D75),
    inkSoft = Color(0xFFC6C6CD),
    hair = Color(0x14FFFFFF),
    edge = Color(0x0FFFFFFF),
    accent = Color(0xFF3D97FF),
    accentSoft = Color(0x293D97FF),
    onAccent = Color(0xFFFFFFFF),
    ok = Color(0xFF3CCF7A),
    okSoft = Color(0x243CCF7A),
    warn = Color(0xFFFFB340),
    warnSolid = Color(0xFFFF9F0A),
    warnSoft = Color(0x29FF9F0A),
    bad = Color(0xFFFF6961),
    badSoft = Color(0x24FF6961),
    neutralSoft = Color(0x12FFFFFF),
    answer = Color(0x0DFFFFFF),
    greySoft = Color(0x38767680),
    glass = Color(0xB81A1A1D),
    glassEdge = Color(0x14FFFFFF),
    cardShadow = Color.Transparent,
    floatShadow = Color(0xFF000000),
    thumb = Color(0xFFFFFFFF),
    series = listOf(Color(0xFF3987E5), Color(0xFFD95926), Color(0xFF199E70)),
    seriesOther = Color(0xFF5A5B62),
    grid = Color(0x12FFFFFF),
    isDark = true,
)

/** Get the full set of colors for light/dark mode and the accent color. Blue is [LightColors] / [DarkColors] themselves; other colors only replace the three accent entries. */
fun palette(dark: Boolean, accent: ThemeAccent): MikaColors {
    val base = if (dark) DarkColors else LightColors
    if (accent == ThemeAccent.Blue) return base
    val (color, on) = accentTone(accent, dark)
    return base.withAccent(color, on)
}

/**
 * Value of the accent color in light / dark mode, and the color of text and icons on it.
 * The text contrast is no lower than with the default blue, and the contrast against the page background is at least 3:1 (see `AccentPaletteTest`).
 */
fun accentTone(accent: ThemeAccent, dark: Boolean): Pair<Color, Color> = when (accent) {
    ThemeAccent.Blue -> (if (dark) DarkColors else LightColors).let { it.accent to it.onAccent }
    ThemeAccent.Indigo -> Color(if (dark) 0xFF7D7AFF else 0xFF5856D6) to Color.White
    ThemeAccent.Purple -> Color(if (dark) 0xFFBF5AF2 else 0xFF9B3FD9) to Color.White
    ThemeAccent.Pink -> Color(if (dark) 0xFFFF4F80 else 0xFFE0306A) to Color.White
    ThemeAccent.Teal -> Color(if (dark) 0xFF1E9E97 else 0xFF0A8F8A) to Color.White
    // In dark mode graphite is light grey, with dark text on it
    ThemeAccent.Graphite -> if (dark) Color(0xFFE5E5EA) to Color(0xFF1C1C1E) else Color(0xFF3A3A3C) to Color.White
}

/** Light mode when not wrapped in [MikaTheme] (for example, in UI tests). */
val LocalMikaColors = staticCompositionLocalOf { LightColors }
