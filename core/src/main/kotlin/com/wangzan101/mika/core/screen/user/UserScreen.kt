// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.user

/** One line of text on the screen: [x]/[y] is its center, in the same 0–999 coordinates as taps (top-left is 0,0). */
data class ScreenLine(val text: String, val x: Int, val y: Int)

/**
 * The "screen at this moment" sent by the user: the screen the user was looking at on the main screen when they double-tapped the capsule or pressed the screenshot button in a card.
 * It is not the same as an image picked from the gallery or files: it says "I'm looking at this right now", and carries the foreground app, the moment it was captured and the text on screen.
 * [packageName]/[appLabel] are the foreground app (null when not readable); when [blocked], the page doesn't allow screenshots (screenshot protection), there is no frame and [lines] is empty too;
 * [lines] is the text on screen (from the accessibility tree, topped up with recognized text when the tree isn't enough); when [fromOcr], some of it is recognized text.
 */
data class UserScreen(
    val id: String,
    val takenAt: Long,
    val packageName: String?,
    val appLabel: String?,
    val blocked: Boolean = false,
    val lines: List<ScreenLine> = emptyList(),
    val fromOcr: Boolean = false,
) {
    /** What to call that app: its name if it has one, otherwise the package name. */
    val app: String get() = appLabel?.takeIf(String::isNotBlank) ?: packageName ?: UNKNOWN_APP

    companion object {
        const val UNKNOWN_APP = "某个 App"
    }
}

/** Get a screen the user sent in this conversation by ID: both the description and the screenshot may already be gone (null when not readable). */
interface UserScreenSource {
    suspend fun screen(id: String): UserScreen?

    /** The captured frame (JPEG or PNG); null for pages that don't allow screenshots or when it can't be read. */
    suspend fun image(id: String): ByteArray?
}

/** A captured screen not yet sent: the frame ([jpeg], null when screenshots aren't allowed) and the description ([screen]; its ID is only fixed when it is saved into the conversation). */
class CapturedScreen(val jpeg: ByteArray?, val screen: UserScreen, val sourcePackages: Set<String> = setOfNotNull(screen.packageName))
