// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.trigger

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** Machine result of a condition check; neither an unparseable result nor a failed run may be treated as the condition not holding. */
sealed interface ConditionOutcome {
    /** [value] is the key value to compare next time (such as "lowest ¥620"); null when the check did not give one. */
    data class Checked(val met: Boolean, val evidence: String?, val value: String? = null) : ConditionOutcome
    data class Error(val reason: String) : ConditionOutcome

    companion object {
        const val VALUE_MAX = 80
        private const val EVIDENCE_MAX = 500

        fun parse(answer: String): ConditionOutcome {
            val raw = answer.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
            val body = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                ?: return Error("条件检查没有返回可读取的结果")
            val met = (body["met"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
                ?: return Error("条件检查结果缺少 met 状态")
            val evidence = text(body["evidence"])?.let { cut(it, EVIDENCE_MAX) }
            val value = text(body["value"])?.let(::normalize)?.ifEmpty { null }
            return Checked(met, evidence, value)
        }

        /** Strings, numbers and booleans are taken as is; JSON null, objects and arrays count as absent. */
        private fun text(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content

        private val FORMAT = Regex("\\p{Cf}")
        // Android's regex (ICU) doesn't accept inline flags such as (?U); \p{Z} covers full-width spaces, no-break spaces and line/paragraph separators
        private val BLANK = Regex("[\\s\\p{Cc}\\p{Z}]+")

        /** The observed value goes into the plans page and the next check's instructions: remove format characters, collapse whitespace and control characters into one space, and cut to [VALUE_MAX] characters (code points). */
        private fun normalize(raw: String): String {
            val flat = raw.replace(FORMAT, "").replace(BLANK, " ").trim()
            return cut(flat, VALUE_MAX).trimEnd()
        }

        /** Cuts to [max] characters (code points), so surrogate pairs such as emoji are not cut in half. */
        private fun cut(s: String, max: Int): String =
            if (s.codePointCount(0, s.length) <= max) s else s.substring(0, s.offsetByCodePoints(0, max))
    }
}
