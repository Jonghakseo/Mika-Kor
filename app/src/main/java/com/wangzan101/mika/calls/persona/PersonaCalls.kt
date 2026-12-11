// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.calls.persona

import android.content.Context
import android.util.Log
import com.wangzan101.mika.BuildConfig
import com.wangzan101.mika.calls.CallPolicy
import com.wangzan101.mika.calls.CallScenes
import com.wangzan101.mika.calls.CallTaskBrief
import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.model.decision.DecisionPolicy
import com.wangzan101.mika.frontdesk.deskModel
import com.wangzan101.mika.frontdesk.phoneEffortCap
import com.wangzan101.mika.settings.DecisionSettings
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Connects the prepared lines of persona calls to the models of this phone. */
internal object PersonaCalls {
    /** Korean fork: the persona is only used on Korean calls (upstream uses it on Chinese calls only); other languages are unchanged. */
    fun appliesTo(languageTag: String?): Boolean = CallPolicy.isKoreanLanguage(languageTag)

    /**
     * The planner for standard outgoing calls with a task: lines are written by the call's thinking model (same effort level as the call), and picked by the decision service.
     * null when no decision service is set up or the thinking model cannot be built; the call then comes up with replies live as usual.
     */
    fun planner(context: Context, cfg: CallPersonaConfig, brief: CallTaskBrief): CallPlanner? {
        val app = context.applicationContext
        val decision = runCatching { DecisionSettings.get(app).createModel() }.getOrNull() ?: return null
        val model = runCatching { deskModel(app, effortCap = phoneEffortCap) }.getOrNull() ?: return null
        return CallPlanner(
            cfg = cfg,
            task = PersonaPrompt.task(brief),
            // Korean calls get the same English hints as the main call prompt (CallPolicy uses commonAsksEn for non-Chinese calls)
            commonAsks = brief.sceneKind?.let(CallScenes::commonAsksEn),
            chat = { system, user ->
                model.complete(system, listOf(Message(Role.User, listOf(Part.Text(user)), Author.User)), emptyList())
                    .parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
            },
            decide = { state, intro, options ->
                val choice = decision.choose(buildJsonObject { state.forEach { (k, v) -> put(k, v) } }, intro, options, null)
                choice.choice to choice.probability
            },
            threshold = DecisionPolicy.MIN_PROBABILITY,
            log = { if (BuildConfig.DEBUG) Log.d("MikaPersona", it) },
        )
    }
}
