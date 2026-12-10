// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.capability.PromptEnv
import com.wangzan101.mika.core.capability.PromptSections
import com.wangzan101.mika.core.prompt.PersonaPrompt
import com.wangzan101.mika.core.prompt.Prompts

/**
 * System prompt: P0 identity (prompts/system/identity.md), P1 general principles (system/principles.md, names no tools),
 * followed by the overall rules for general tools (capabilities/general.md; general tools are always present), then the sections given by the core itself and by each capability.
 * A section is present only when that group of tools appears in the tool list sent to the model for this task: the explanation and the tools come from the same decision.
 * Assembled once at task start, and not a single character changes within the task.
 */
object SystemPrompt {
    /**
     * [assistant] is what the assistant calls itself (the "Nickname" in the persona), Mika by default; it is cleaned here by [PersonaPrompt.nickname] before entering the prompt.
     * When it is not Mika, the identity sentence uses it, followed immediately by a note: Mika is the name of the app it lives in, and Mika in the rest of the prompt and in tool descriptions refers to this app and to itself.
     * When it is Mika, the result is byte-for-byte the same as before this parameter existed.
     */
    fun identity(assistant: String = PersonaPrompt.DEFAULT_NICKNAME): String {
        // The name sits outside the fence, so it is cleaned again here, without relying on the caller having cleaned it
        val name = PersonaPrompt.nickname(assistant)
        return listOfNotNull(
            Prompts.fill(Prompts.system("identity"), mapOf("assistant" to name)),
            if (name == PersonaPrompt.DEFAULT_NICKNAME) null else Prompts.fill(Prompts.read("persona/renamed.md"), mapOf("assistant" to name)),
            Prompts.system("principles"),
            read(GENERAL),
        ).joinToString("\n\n")
    }

    /** Append the persona layer after the identity, principles and general rules; returned as is when there is no persona. */
    fun withPersona(base: String, layer: String?): String = if (layer == null) base else "$base\n\n$layer"

    /**
     * Build the language directive section from the language preference.
     * When a specific language is chosen (e.g. English, Chinese), instruct the model to use that language for its thinking, step descriptions, tool intents and final reply.
     * When empty or following the system, instruct the model to strictly follow the language of the user's prompt.
     */
    fun languageDirective(languageTag: String?): String {
        val tag = languageTag?.trim()?.lowercase()
        return when {
            tag == null || tag.isEmpty() || tag == "system" ->
                "## Communication & Reasoning Language\nAlways mirror the language of the user's prompt for all internal thinking, progress notes, tool call reasons, and final replies."
            tag.startsWith("en") ->
                "## Communication & Reasoning Language\nYou must think, formulate all progress notes, tool call reasons, and final replies in English."
            tag.startsWith("zh") ->
                "## 语言设定\n所有思考过程、动作用意、执行进度与最终回复均使用中文。"
            tag.startsWith("ja") ->
                "## 言語設定\nすべての思考、進捗メモ、ツールの理由、および回答は日本語で行ってください。"
            tag.startsWith("es") ->
                "## Directiva de idioma\nDebes pensar, formular todas las notas de progreso, motivos de llamadas a herramientas y respuestas finales en español."
            tag.startsWith("ko") ->
                "## 언어 설정\n모든 생각, 진행 상황 메모, 도구 호출 이유 및 최종 답변은 한국어로 작성해야 합니다."
            tag.startsWith("ar") ->
                "## توجيه اللغة\nيجب عليك التفكير وكتابة جميع ملاحظات التقدم وأسباب استخدام الأدوات والردود النهائية باللغة العربية."
            tag.startsWith("fa") ->
                "## راهنمای زبان\nباید تمام افکار، یادداشت‌های پیشرفت، دلایل فراخوانی ابزارها و پاسخ‌های نهایی را به فارسی بنویسید."
            tag.startsWith("pt") ->
                "## Diretriz de idioma\nVocê deve pensar, formular todas as notas de progresso, motivos de chamada de ferramentas e respostas finais em português."
            tag.startsWith("id") || tag.startsWith("in") ->
                "## Arahan Bahasa\nAnda harus berpikir, menulis semua catatan kemajuan, alasan pemanggilan alat, dan balasan akhir dalam bahasa Indonesia."
            tag.startsWith("ru") ->
                "## Языковая директива\nВы должны думать, формулировать все заметки о ходе выполнения, причины вызова инструментов и окончательные ответы на русском языке."
            tag.startsWith("tr") ->
                "## Dil Yönergesi\nTüm düşünceleri, ilerleme notlarını, araç çağrı nedenlerini ve nihai yanıtları Türkçe olarak oluşturmalısınız."
            else ->
                "## Communication & Reasoning Language\nAlways mirror the language of the user's prompt for all internal thinking, progress notes, tool call reasons, and final replies."
        }
    }

    /** Append the language directive layer after the base prompt. */
    fun withLanguage(base: String, languageTag: String?): String {
        val directive = languageDirective(languageTag)
        return if (directive.isBlank()) base else "$base\n\n$directive"
    }

    /**
     * The group-chat turn: explains that this is a group chat and whether the person speaking now is the user themselves. When it is not, write the other person's id in this group ([member]),
     * so that the model does not take a group member for the user or tell the user's affairs to group members.
     */
    fun inGroup(base: String, owner: Boolean, member: String): String = "$base\n\n" +
        if (owner) Prompts.system("group_owner") else Prompts.fill(Prompts.system("group_member"), mapOf("member" to member))

    fun assemble(identity: String, sections: List<String>): String = (listOf(identity) + sections).joinToString("\n\n")

    private const val GENERAL = "general"

    /** A capability description. */
    internal fun read(name: String): String = Prompts.capability(name)
}

/**
 * The core's own sections, placed before the capabilities: which entry tool opens each group that is opened only when used (groups; lists only those whose entry tool this task was given; they stay after opening, so the system prompt changes less);
 * with two or more screens, how to choose and how to coordinate between them (channels); handing a screen to the user after opening it, and the check before placing an order or sending (handover);
 * how to read the screen that comes with an action result (inline-screen); multi-step batch (batch).
 */
internal object CoreSections : PromptSections {
    override fun sections(env: PromptEnv): List<String> = listOfNotNull(
        env.gate(SystemPrompt.read("groups")).takeIf { it.lines().size > 1 },
        SystemPrompt.read("channels").takeIf { env.screens >= 2 },
        SystemPrompt.read("handover").takeIf { env.openScreens >= 1 },
        SystemPrompt.read("inline-screen").takeIf { env.inlineScreen && env.openScreens >= 1 },
        SystemPrompt.read("batch").takeIf { DO_STEPS_TOOL in env.offered },
    ).map(env::gate)
}
