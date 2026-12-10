// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

import com.wangzan101.mika.core.model.ChatModel

/** The provider and model triage will actually use (the light model, not the main model); [providerName] is only for the UI to say which provider it is. */
data class TriageTarget(val providerId: String, val providerName: String, val model: String)

/**
 * Which kind of background model request this is. Reply lengths differ widely: triage and topic digests reply with a few short marks; segment, daily, weekly and monthly digests reply with
 * a dozen or so lines of over a hundred characters each ([long]). The reply limit is set from this when building the model; one limit can't fit them all.
 */
enum class ProactiveCall(val long: Boolean) {
    Triage(false), Learn(false), Notes(true), Day(true), Span(true),
}

/** The built model and the provider and model it uses: both come from the same configuration read, and consent is checked against this [target] before sending a request. */
class TargetedModel(val target: TriageTarget, val model: ChatModel)

/** Which provider's which model the user agreed to send notification text to. Only the provider id and model name are recorded, without any notification content. */
data class TriageConsent(val providerId: String, val model: String) {
    /** Whether the [target] actually to be used is the one agreed to; no model does not count. */
    fun covers(target: TriageTarget?): Boolean = target != null && target.providerId == providerId && target.model == model

    companion object {
        fun of(target: TriageTarget) = TriageConsent(target.providerId, target.model)

        /**
         * How consent changes when the main switch is toggled. Turning it off (or it being unavailable on this version) clears it: turning it on again needs a new confirmation, the last one is not reused.
         * When turning it on, if the user tapped agree in the confirmation dialog ([confirmed] is the provider and model shown in the dialog), that is recorded;
         * when there is nothing to confirm on turning it on (no model set up yet), [current] is kept; once a model is set up later, it is confirmed on the page.
         */
        fun afterSwitch(on: Boolean, confirmed: TriageTarget?, current: TriageConsent?): TriageConsent? = when {
            !on -> null
            confirmed != null -> of(confirmed)
            else -> current
        }
    }
}

/** Whether background model requests (triage and digests) may be sent now. */
enum class TriageGate {
    Off,
    /** On, but no model is set up. */
    NoModel,
    /** On, but the provider or model actually to be used differs from the one agreed to: stop, and wait for the user to confirm again. */
    NeedsConsent,
    Ready;

    companion object {
        fun of(on: Boolean, consent: TriageConsent?, target: TriageTarget?): TriageGate = when {
            !on -> Off
            target == null -> NoModel
            consent?.covers(target) != true -> NeedsConsent
            else -> Ready
        }
    }
}
