// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.core.prompt.Prompts

/**
 * Lets test models tell "a step of the task's main flow" from "a separate background request" (titling, writing the stop wrap-up note, judging intent, checking, outcome scoring, task stages...).
 *
 * It doesn't compare whole prompts verbatim: side prompts may get language instructions appended before or after and have their examples switched to another language, so a verbatim comparison stops recognizing them after any change,
 * and an unrecognized request eats a step the script meant for the main flow, throwing the whole rest of the sequence out of step. Instead it recognizes them by structure:
 * - main flow system prompts all start with the identity statement ([com.wangzan101.mika.core.agent.SystemPrompt.identity]),
 *   and the name can be changed, so it takes the part after the name;
 * - a side request is recognized by the first sentence of its role prompt (language instructions and examples are never in the first sentence).
 * A new kind of side request needs no registration here: it isn't the main flow, [reply] gives it an answer that yields no result, and the caller falls back to the default as usual.
 */
object SideCalls {
    private val MAIN_MARK by lazy { Prompts.system("identity").substringAfter("{{assistant}}").lineSequence().first().trim() }

    /** A step of the task's main flow (the kind the script has to feed). */
    fun isMain(system: String): Boolean = MAIN_MARK in system

    /** Whether this is the request of role [role] (prompts/roles/[role].md). */
    fun isRole(system: String, role: String): Boolean = head(role) in system

    /** Fixed answers for side requests: the smallest reply each can parse; anything else gets empty JSON, which the caller treats as "got no result". */
    fun reply(system: String): String = when {
        isRole(system, "task_stages") -> "[]"
        isRole(system, "conversation_title") -> "测试对话"
        isRole(system, "intent_gate") -> "ACT"
        isRole(system, "verifier") -> ScriptedModel.PASS
        else -> "{}"
    }

    private fun head(role: String) = Prompts.role(role).lineSequence().first { it.isNotBlank() }.trim()
}
