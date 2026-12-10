// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings.ui

import com.wangzan101.mika.settings.DecisionSettings

/**
 * State of the API key input field on the decision settings page: whether the field shows "a key borrowed from the Gemini provider" or "an explicit key typed by the user".
 *
 * In the borrowed state the field shows the provider's key (so the user can see which one is used), but the explicit key handed to
 * [DecisionSettings.save] / [DecisionSettings.testModel] is an empty string:
 * only when an empty explicit key is stored does the runtime take the "rotate through the Gemini provider's key pool" path.
 * As soon as the user edits the field by hand, it becomes an explicit key and the borrowed state ends.
 */
internal data class JevKeyInput(val text: String, val borrowed: Boolean) {
    /** The explicit key handed to [DecisionSettings]: an empty string in the borrowed state, otherwise the contents of the field. */
    val explicit: String get() = if (borrowed) "" else text

    /** The user edited the field by hand: from now on it is an explicit key. */
    fun typed(value: String): JevKeyInput = JevKeyInput(value, borrowed = false)

    /** The API address changed: the old key must not carry over, so clear it and leave the borrowed state. */
    fun endpointChanged(): JevKeyInput = JevKeyInput("", borrowed = false)

    companion object {
        /** On opening the page: if the stored explicit key is empty and the current preset is Google, borrow from the Gemini provider; otherwise show the stored explicit key. */
        fun atStart(settings: DecisionSettings): JevKeyInput =
            if (JevPreset.of(settings.state.value) == JevPreset.Google && settings.apiKey().isBlank()) {
                JevKeyInput(settings.storedGeminiApiKey(), borrowed = true)
            } else {
                JevKeyInput(settings.apiKey(), borrowed = false)
            }

        /** Switching to the Google preset: when coming from another address, or when no key is in the field yet, show the provider's key and return to the borrowed state. */
        fun onGooglePreset(current: JevKeyInput, storedGemini: String, endpointChanged: Boolean): JevKeyInput =
            if (endpointChanged || current.text.isBlank()) JevKeyInput(storedGemini, borrowed = true) else current

        /** Switching to another preset (the address changed): clear the input field. */
        fun onOtherPreset(current: JevKeyInput, endpointChanged: Boolean): JevKeyInput =
            if (endpointChanged) JevKeyInput("", borrowed = false) else current

        /** After a successful save: a Google preset saved with an empty explicit key keeps borrowing; otherwise show the saved explicit key. */
        fun afterSave(savedExplicit: String, savedIsGoogle: Boolean, storedGemini: String): JevKeyInput =
            if (savedExplicit.isBlank() && savedIsGoogle) JevKeyInput(storedGemini, borrowed = true)
            else JevKeyInput(savedExplicit.trim(), borrowed = false)
    }
}
