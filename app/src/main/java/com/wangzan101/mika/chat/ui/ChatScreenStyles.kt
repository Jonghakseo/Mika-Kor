// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wangzan101.mika.ui.theme.MikaShapes
import com.wangzan101.mika.ui.theme.MikaType

/** How long the jump target row stays highlighted (milliseconds). */
internal const val JUMP_HIGHLIGHT_MS = 1_800L

/** Position of the vertical line (from the left); step dots and spinner centers are all on this line. */
internal val StepRail = 8.dp

/** Side margins of the input bar wrapper; the empty-state recommendation cards also use it to align with the composer left and right. */
internal val ComposerInset = 12.dp

internal val FileTileShape = MikaShapes.Tile
internal val EmptyLead = MikaType.Value
/** Greeting of an empty conversation: one step lighter than the large title (semibold), letter spacing slightly tightened. */
internal val EmptyGreeting = MikaType.LargeTitle.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, letterSpacing = (-0.3).sp)
internal val BubbleText = MikaType.Body.copy(fontSize = 15.sp)
/** Answer: body text size, justified (line ends of a Chinese paragraph are flush, except the last line). */
/** Body of Mika's answer: left-aligned (justification stretches the characters), line height about 1.55x (compact within a paragraph, paragraphs separated by paragraph spacing), slightly loose letter spacing. */
internal val AnswerText = MikaType.Body.copy(fontSize = 15.sp, lineHeight = 23.5.sp, letterSpacing = 0.2.sp, textAlign = TextAlign.Start)
internal val NowText = MikaType.Value
internal val ClockText = MikaType.Hint.copy(fontFeatureSettings = "tnum")
internal val StepText = MikaType.Caption
internal val StepCurrentText = MikaType.Caption.copy(fontWeight = FontWeight.Medium)
/** Small text folded from steers: 14sp, slightly lighter than the body. */
internal val SupplementText = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal)
/** Steer capsule on the right while working: a size smaller than the user bubble, tail corner at the bottom right. */
internal val SteerPillShape = RoundedCornerShape(14.dp, 14.dp, 5.dp, 14.dp)
internal val NoteText = MikaType.Hint
internal val DoneText = MikaType.Caption
internal val NeedTitle = MikaType.Value.copy(fontWeight = FontWeight.SemiBold)
internal val CardBody = MikaType.Body
private val PillText = MikaType.Caption
private val ChipText = MikaType.Hint.copy(fontWeight = FontWeight.Medium)
internal val FileName = MikaType.Body.copy(fontWeight = FontWeight.Medium)
internal val FileMeta = MikaType.Hint

/**
 * Markdown layout of chat answers: body dark gray, bold pure black, paragraph spacing 14 (about half a line more than line spacing), headings not enlarged, list bullets faint,
 * quotes and inline code on a light background one level darker than the answer bubble.
 */
internal fun chatMarkdownLook(c: com.wangzan101.mika.ui.theme.MikaColors): com.wangzan101.mika.ui.MarkdownLook {
    val deeper = if (c.isDark) androidx.compose.ui.graphics.Color(0x14FFFFFF) else androidx.compose.ui.graphics.Color(0xFFE9EBEF)
    return com.wangzan101.mika.ui.MarkdownLook(
        gap = 14,
        flatHeadings = true,
        bodyInk = if (c.isDark) androidx.compose.ui.graphics.Color(0xFFE2E2E6) else androidx.compose.ui.graphics.Color(0xFF2B2E34),
        strongInk = c.ink,
        markerInk = c.ink3,
        quoteFill = deeper,
        codeFill = deeper,
    )
}
