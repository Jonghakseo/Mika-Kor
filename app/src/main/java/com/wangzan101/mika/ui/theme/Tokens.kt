// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The "Mika" wordmark always uses this weight: one step lighter than titles, so the top bar, sidebar and answer header look like the same name. */
val WordmarkWeight = FontWeight.Medium

/** Font sizes and weights. Only size, weight and line height are set; color is given where they are used. */
object MikaType {
    /** Large title: empty states, welcome page. */
    val LargeTitle = TextStyle(fontSize = 28.sp, lineHeight = 35.sp, fontWeight = FontWeight.Bold)
    /** Page title: top bar. */
    val Title = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
    /** Body text, row titles. */
    val Body = TextStyle(fontSize = 15.5.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal)
    /** Body text that needs emphasis, such as card titles. */
    val BodyStrong = TextStyle(fontSize = 15.5.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
    /** Description text. */
    val Caption = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal)
    /** Group subheadings. */
    val Label = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
    /** Hints, footers. */
    val Hint = TextStyle(fontSize = 12.sp, lineHeight = 17.sp, fontWeight = FontWeight.Normal)
    /** Value at the end of a row. */
    val Value = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal)
    /** Badges, tags, tiny counts. */
    val Micro = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Normal)
    /** Extra-large numbers: big numbers shown for totals, verification codes and the like. */
    val Display = TextStyle(fontSize = 34.sp, lineHeight = 40.sp, fontWeight = FontWeight.Bold)
}

/** Spacing. Pages leave [Page] on both sides. */
object MikaSpace {
    val S4 = 4.dp
    val S8 = 8.dp
    val S12 = 12.dp
    val S16 = 16.dp
    val S20 = 20.dp
    val S24 = 24.dp
    val Page = 16.dp
}

/** Sizes of the various elements. */
object MikaSize {
    val TopBar = 56.dp
    val IconButton = 40.dp
    val RowMin = 52.dp
    val Button = 52.dp
    val Composer = 52.dp
    val Icon = 22.dp
    /** Icon tile on the left of a list row; the glyph inside is [TileIcon]. */
    val Tile = 30.dp
    val TileIcon = 18.dp
    /** Small icons such as the chevron at the end of a row. */
    val SmallIcon = 16.dp
    const val IconStroke = 1.7f
}

/** Corner radii. */
object MikaRadius {
    /** Tiny: badges, dots. */
    val Micro = 4.dp
    val BubbleTail = 6.dp
    val Tile = 9.dp
    /** Small cards, images, chips. */
    val Chip = 12.dp
    val Button = 14.dp
    val Card = 16.dp
    val Bubble = 20.dp
    /** Corner radius of the user and answer bubbles in chat. */
    val ChatBubble = 16.dp
    /** Large cards, dialogs, bottom sheets. */
    val Sheet = 24.dp
}

/** Common shapes; top-level constants, not recreated on recomposition. */
object MikaShapes {
    val Micro = RoundedCornerShape(MikaRadius.Micro)
    val Card = RoundedCornerShape(MikaRadius.Card)
    val Chip = RoundedCornerShape(MikaRadius.Chip)
    val Sheet = RoundedCornerShape(MikaRadius.Sheet)
    /** Bottom sheet: the two top corners rounded, the bottom ones square. */
    val SheetTop = RoundedCornerShape(topStart = MikaRadius.Bubble, topEnd = MikaRadius.Bubble)
    /** User message bubble: the bottom right is the tail corner. */
    val UserBubble = RoundedCornerShape(MikaRadius.ChatBubble, MikaRadius.ChatBubble, MikaRadius.BubbleTail, MikaRadius.ChatBubble)
    /** Mika's answer: the bottom left is the tail corner, mirroring the user's bubble. */
    val AnswerBubble = RoundedCornerShape(MikaRadius.ChatBubble, MikaRadius.ChatBubble, MikaRadius.ChatBubble, MikaRadius.BubbleTail)
    /** Later messages when Mika sends several in a row: the top left corner joined to the previous one is also made smaller. */
    val AnswerBubbleJoined = RoundedCornerShape(MikaRadius.BubbleTail, MikaRadius.ChatBubble, MikaRadius.ChatBubble, MikaRadius.BubbleTail)
    val Button = RoundedCornerShape(MikaRadius.Button)
    val Tile = RoundedCornerShape(MikaRadius.Tile)
    /** Input bar shell: fixed corner radius that stays the same with multiple lines (unlike [Pill], which gets rounder with height). */
    val Composer = RoundedCornerShape(MikaRadius.Sheet)
    val Pill = CircleShape
}
