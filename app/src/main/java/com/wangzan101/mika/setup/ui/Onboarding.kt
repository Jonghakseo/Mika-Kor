// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.setup.ui

import android.content.Context
import com.wangzan101.mika.settings.ui.models.edit

/** The three steps of first-run onboarding. */
enum class OnboardingStep { Welcome, Model, Phone }

/**
 * Which steps to go through on first launch (pure function, easy to test). Like the phone guide, it decides by "seen it or not" instead of popping up every time:
 * - Welcome and model setup: only when there is no main model yet and no model was set up during onboarding. Anyone who already set up a model (including existing users) skips them.
 * - Phone control: when the system is new enough, phone control is not ready yet and the guide has not been seen.
 */
object Onboarding {
    data class Inputs(
        val hasMainModel: Boolean,
        val modelSetupDone: Boolean,
        /** The system is new enough and phone control is not ready yet. */
        val phoneNeeded: Boolean,
        val phoneGuideSeen: Boolean,
    )

    fun start(i: Inputs): OnboardingStep? = when {
        !i.hasMainModel && !i.modelSetupDone -> OnboardingStep.Welcome
        i.phoneNeeded && !i.phoneGuideSeen -> OnboardingStep.Phone
        else -> null
    }

    /** The step after [step] is done; null when there is none (go to the chat). */
    fun next(step: OnboardingStep, i: Inputs): OnboardingStep? = when (step) {
        OnboardingStep.Welcome -> OnboardingStep.Model
        OnboardingStep.Model -> if (i.phoneNeeded && !i.phoneGuideSeen) OnboardingStep.Phone else null
        OnboardingStep.Phone -> null
    }

    /** Page dots at the bottom: which of the three steps this is. */
    fun dot(step: OnboardingStep): Int = step.ordinal
    const val DOTS = 3
}

/** Whether "model setup" in onboarding is done; stored on this phone. */
class OnboardingState(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun modelSetupDone(): Boolean = prefs.getBoolean(MODEL_DONE, false)

    fun markModelSetupDone() {
        prefs.edit().putBoolean(MODEL_DONE, true).apply()
    }

    private companion object {
        const val PREFS = "onboarding"
        const val MODEL_DONE = "model_setup_done"
    }
}
