// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings.ui.models

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.i18n.trPlural

/**
 * The places in the key pool text of the model settings whose wording depends on the number of keys (pure functions, for testing).
 * Static text written only once uses stringResource directly in the UI.
 */
object KeyPoolCopy {
    /** "N keys"; the other wordings with a count all refer to it, and each language inflects it by its own plural rules. */
    fun keys(count: Int): String = trPlural(R.plurals.model_keys_count, count)

    /** Title of the key section in provider details: one each for no key configured, one key, and several keys. */
    fun sectionTitle(count: Int): String = when (count) {
        0 -> tr(R.string.model_keys_title)
        1 -> tr(R.string.model_keys_pool_one)
        else -> tr(R.string.model_keys_pool_many, keys(count))
    }

    /** Footnote under the key section: with one key, suggests adding more; with several, explains the rotation rule; none when no key is configured. */
    fun footerNote(count: Int): String? = when {
        count > 1 -> tr(R.string.model_keys_rotate_note)
        count == 1 -> tr(R.string.model_keys_add_more_note)
        else -> null
    }

    /** Feedback when several keys are pasted in the add-key dialog. */
    fun detectedAdd(count: Int): String = tr(R.string.model_keys_detected_add, keys(count))

    /** Feedback when several keys are pasted in the change-key dialog. */
    fun detectedChange(count: Int): String = trPlural(R.plurals.model_keys_detected_change, count)

    /** Feedback when several keys are pasted into the key field of the setup wizard. */
    fun detectedSetup(count: Int): String = tr(R.string.model_keys_detected_setup, keys(count))

    /** Confirm button of the add-key dialog: with several keys it states the count, with one it is just "Save". */
    fun addConfirm(count: Int, save: String): String =
        if (count > 1) trPlural(R.plurals.model_key_add_count, count) else save

    /** Subtitle of a row in the provider list: when the pool has several keys, the key pool note is added after [line]; with at most one key it is just [line]. */
    fun providerLine(line: String, count: Int): String =
        if (count > 1) tr(R.string.model_provider_line_pool, line, keys(count)) else line

    /**
     * Subtitle of the providers entry: three cases, no provider connected, several keys in the pool, or just the provider count.
     * The provider count follows the current language's plural rules, so with only one provider but several keys in the pool it no longer says "1 providers".
     */
    fun providersSubtitle(providers: Int, keysInPool: Int): String {
        if (providers == 0) return tr(R.string.model_providers_none)
        val count = trPlural(R.plurals.models_providers_count, providers)
        return if (keysInPool > 1) tr(R.string.model_providers_keys_in_pool, count, keys(keysInPool)) else count
    }
}
