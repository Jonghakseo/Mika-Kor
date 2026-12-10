// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

/** How much the background image is blurred. */
enum class SkinBlur {
    Off, Light, Strong;

    companion object {
        fun parse(s: String?): SkinBlur = entries.firstOrNull { it.name == s } ?: Light
    }
}

/**
 * Settings for the background image (skin). The image itself is in `files/skin/` (see `ui/theme/SkinImage.kt`); this is only how it is shown.
 *
 * - [version]: 0 means no image (plain background); each new image gets a new value, and the UI reloads the image based on it.
 * - [scrim]: the page-colour overlay on top of the image, as a percentage, limited to [MIN_SCRIM]–[MAX_SCRIM]; it keeps text readable.
 * - [focus]: which part of the image shows when it is cropped: -1 top, 0 centre, 1 bottom.
 * - When [accentFromImage] is on and a colour was taken on import ([hue], hue 0–360), the accent colour follows the image instead of the one chosen in settings.
 */
data class SkinSpec(
    val version: Long = 0L,
    val scrim: Int = DEFAULT_SCRIM,
    val blur: SkinBlur = SkinBlur.Light,
    val focus: Float = 0f,
    val accentFromImage: Boolean = true,
    val hue: Float? = null,
) {
    val active: Boolean get() = version != 0L

    /** The hue of the image colour when it is to be used as the accent colour at this moment; otherwise null. */
    val accentHue: Float? get() = hue.takeIf { active && accentFromImage }

    companion object {
        const val MIN_SCRIM = 75
        const val MAX_SCRIM = 92
        const val DEFAULT_SCRIM = 82
    }
}
