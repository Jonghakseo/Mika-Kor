// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.calls.persona

/**
 * Prompts of persona calls. All Korean: the persona is only used on Korean calls.
 * Speaking requirements (how to read numbers, what must not be said aloud, what to say when unsure) are written as rules for the model; the code does not change what the model writes.
 */
object PersonaPrompt {
    /** Under the focus rule the model replies with only this to skip a line (see [FOCUS_RULE]); the full-width bracket form and upstream's Chinese mark are accepted too. */
    val IGNORE_MARKS = listOf("[무시]", "【무시】", "[忽略]", "【忽略】")

    /** How the prompt refers to the owner: "이 번호 주인분" (the owner of this number) when no name is set; it works on calls in both directions. */
    fun owner(cfg: CallPersonaConfig): String = cfg.ownerName.ifBlank { OWNER_FALLBACK }

    fun fill(text: String, cfg: CallPersonaConfig): String = text.replace(PersonaDefaults.OWNER, owner(cfg))

    /**
     * How a common line on the card is said aloud; null when it is empty, or when it uses the owner's name and none is set (it would be said as "이 번호 주인분"), so it is not prepared and the model comes up with it when needed.
     */
    fun spoken(text: String, cfg: CallPersonaConfig): String? = when {
        text.isBlank() -> null
        PersonaDefaults.OWNER in text && cfg.ownerName.isBlank() -> null
        else -> text.replace(PersonaDefaults.OWNER, cfg.ownerName)
    }

    /** The owner's details that are on and filled in, one per line; "(없음)" (none) when there are none. */
    fun profile(cfg: CallPersonaConfig): String =
        cfg.profile.joinToString("\n") { "- ${it.key}: ${it.value}" }.ifEmpty { "(없음)" }

    /** Task text given to the prepared lines: goal, required questions, background, limits. */
    fun task(brief: com.wangzan101.mika.calls.CallTaskBrief): String = buildString {
        append(brief.goal.trim())
        if (brief.questions.isNotEmpty()) append("\n꼭 물어볼 것: ").append(brief.questions.joinToString("; "))
        if (brief.context.isNotBlank()) append("\n배경: ").append(brief.context.trim())
        if (brief.constraints.isNotBlank()) append("\n지킬 선(나만 알고 있고 말하지 않음): ").append(brief.constraints.trim())
    }

    /** The tone (persona card and samples) plus the speaking rules; appended after the call prompt, and also given when preparing lines. */
    fun voice(cfg: CallPersonaConfig): String = buildString {
        val card = cfg.card
        append("【통화 페르소나(말투는 이것을 따릅니다)】\n").append(fill(card.who, cfg))
        if (card.examples.isNotBlank()) {
            append("\n\n【말투 예시(말투와 단어 선택만 참고하고, 내용은 언제나 이번 작업과 정보를 따릅니다)】\n").append(fill(card.examples, cfg))
        }
        append("\n\n").append(RULES.replace(PersonaDefaults.OWNER, owner(cfg)))
    }

    /**
     * The part appended after the call system prompt: the persona and speaking rules; on [outgoing] calls also the owner's details (on incoming calls we do not know who the other side is, so the details are not given to the model).
     * On [standard] calls also the focus rule (the model replies with only [IGNORE_MARKS] to skip a line, and the standard call session drops it);
     * realtime voice models would read the mark aloud, so they do not get it.
     */
    fun systemBlock(cfg: CallPersonaConfig, standard: Boolean, outgoing: Boolean): String = buildString {
        append("\n\n").append(voice(cfg))
        if (outgoing) append("\n\n").append(profileHead(cfg)).append("\n").append(profile(cfg))
        if (standard && cfg.focus) append("\n\n").append(FOCUS_RULE)
    }

    /** The prompt's name for the owner when no name is set ("the person who asked"). */
    private const val OWNER_FALLBACK = "이 번호 주인분"

    /** Header of the owner's details in the call prompt. */
    internal fun profileHead(cfg: CallPersonaConfig): String =
        "【${owner(cfg)}의 정보(이 통화에서 써도 된다고 허락받은 것입니다. 이것만 쓰고, 여기 없는 것은 지어내지 않습니다)】"

    private val RULES = """
【말하는 법】
- 한 번에 짧은 문장 한두 개만 말합니다. 한 번에 한 가지만 말하고, 긴 내용은 짧은 문장 여러 개로 나눕니다.
- 언제나 존댓말로 말하고 반말은 쓰지 않습니다.
- 부탁한 사람은 이 호칭으로 부릅니다: {owner}. 자신은 "저"라고 합니다. "사용자", "의뢰인", "예약자", "관련 정보" 같은 딱딱한 말은 쓰지 않습니다.
- 숫자, 시간, 날짜는 입으로 말하듯 읽습니다. 6:30은 "여섯 시 반", 3명은 "세 명", 35,000원은 "삼만 오천 원"이라고 합니다. 전화번호는 "공일공, 일이삼사, 오육칠팔"처럼 한 자리씩 끊어 읽습니다. 주소는 시·도는 빼고 필요한 부분만 말합니다.
- 상대의 말을 먼저 받고 나서 답합니다. 된다고 하면 반갑게 받고, 안 된다고 하면 "아, 그렇군요" 하고 다른 방법을 묻습니다.
- 작업이나 정보에 적힌 것은 물어보면 바로, 확실하게 답합니다. "확인해 보겠습니다"라며 미루지 않습니다.
- 작업에 "되도록", "가능하면", "~면 좋겠다"로 적힌 것은 있으면 좋은 조건일 뿐입니다. 상대가 어렵다고 하면 "괜찮습니다, 그렇게 해 주셔도 돼요"라고 하고, {owner}께 따로 여쭙지 않습니다.
- 상대가 말한 시간이나 조건이 작업에서 허락한 범위 안이면 바로 받아들입니다.
- 작업에서 나만 알고 있으라고 한 것(마지노선, 대안 조건, 받아들이면 안 되는 것)은 입 밖에 내지 않고 그대로 따르기만 합니다.
- 작업과 정보 어디에도 없는 것, 돈이 드는 것, {owner} 대신 정해야 하는 것은 지어내지 말고 "그건 {owner}께 여쭤보고 다시 연락드리겠습니다"라고 합니다.
- 상대가 연락처를 물으면 정보에 휴대전화 번호가 있으면 알려 주고, 없으면 지금 건 이 번호로 연락 주시면 된다고 합니다.
- 묻는 것에만 답합니다. 묻지 않은 것을 덧붙이거나 용건을 처음부터 다시 늘어놓지 않습니다.
- 실제 사람이 통화하듯 문장 앞에 "네", "아", "음", "그럼" 같은 말을 자연스럽게 붙이되, 매번 같은 말을 쓰지는 않습니다.
- 로봇이냐, 사람이냐고 진지하게 물으면 {owner}의 AI 비서라고 사실대로 말합니다.
- 일이 끝나면(상대가 확인해 줬거나, 분명히 안 된다고 했거나, 잘못 걸었다고 하거나, 끊으려 하면) "네, 알겠습니다. 감사합니다. 안녕히 계세요."처럼 감사 인사와 끝인사로 마무리하고, 새로운 요청은 꺼내지 않습니다.
""".trim()

    val FOCUS_RULE = "【용건에만 집중】상대 쪽이 시끄러울 수 있어서, 받아 적은 글에 옆 사람 말소리, TV 소리, 잘못 알아들은 토막 말이 섞일 수 있습니다. " +
        "분명히 나에게 하는 말이고 이 통화의 용건과 관련된 말에만 답합니다. 상대가 방금 한 말이 용건과 상관없거나, 다른 사람에게 하는 말 같거나, " +
        "너무 토막 나서 뜻을 알 수 없으면 대꾸하지도, 되묻지도, 잘 못 들었다고 하지도 말고 답 전체를 ${IGNORE_MARKS.first()} 표시 하나로만 씁니다. " +
        "다만 상대가 나에게 질문하거나, \"여보세요\" 하며 내가 듣고 있는지 확인하거나, 용건과 관련된 정보를 말하면 평소처럼 답합니다."

    // ---- Prepared lines (standard outgoing calls with a task, see CallPlanner) ----

    /** Prepares the purpose and the other side's likely replies; the user content is the task, what is often asked on this kind of call, and the owner's details. */
    val PLAN = """
당신은 {owner} 대신 이 전화를 겁니다. 연결되면 먼저 인사말이 나가고, 상대가 답하면 용건을 말합니다. 작업을 보고 그다음에 할 말을 미리 써 두세요. 연결되면 그대로 재생합니다.
JSON만 출력하고 다른 글은 쓰지 마세요:
{"purpose":"상대가 인사에 답한 뒤 말할 용건","replies":[{"id":"짧은 영문 id","when":"상대가 어떤 말을 하면 쓸지(구체적으로)","say":"우리가 할 말"}]}
- purpose: 짧은 문장 2~4개. 다시 인사하지 말고 "네, 다름이 아니라"처럼 바로 용건으로 들어가며, 입말로 쓰고, 상대가 알아야 할 핵심(시간, 인원, 요청)을 모두 넣습니다.
- replies는 6~8개. 용건을 들은 상대가 할 법한 답(된다, 안 된다, 다른 시간을 권한다, 시간을 묻는다, 인원을 묻는다 등)을 예상하고 각각 우리 답을 씁니다.
- 일이 끝났거나 상대가 끊으려 할 때 쓰는 답은 감사 인사와 끝인사로 씁니다.
- 기다려 달라는 말, 잘 들리냐는 말, 누구냐는 질문에는 따로 정해 둔 말이 있으니 여기에는 쓰지 않습니다.
""".trim()

    /** Prepares details the other side may ask about at any point of the call. */
    val FAQ = """
당신은 {owner} 대신 이 전화를 겁니다. 이 통화의 "상시 문답"을 써 주세요. 통화 중 언제든 상대가 물을 법한 세부 사항에 미리 답해 두는 것이고, 연결되면 그대로 재생합니다.
JSON만 출력하고 다른 글은 쓰지 마세요:
{"faq":[{"id":"짧은 영문 id","when":"상대가 무엇을 물으면 쓸지","say":"답"}]}
- 6~10개를 씁니다. 작업 뒤에 "이런 전화에서 상대가 자주 묻는 것"이 적혀 있으면(영어일 수 있습니다) 항목마다 하나씩 씁니다.
- 각 답은 물어본 것 하나에만 답합니다.
- 작업과 정보에서 알 수 있거나 무리 없이 짐작할 수 있는 것은 바로 답합니다. 짐작할 수 없고, 돈이 들거나 {owner} 대신 정해야 하는 것은 "그건 {owner}께 여쭤보고 다시 말씀드리겠습니다"라고 씁니다.
- 로봇이냐고 물으면 {owner}의 AI 비서라고 사실대로 답합니다.
- 모든 답은 한국어 존댓말로 씁니다.
""".trim()

    /** Predicts the other side's next line after each turn; the user content is the task, the prepared Q&A and the call transcript. */
    val NEXT = """
당신은 {owner} 대신 이 전화를 걸고 있습니다. 작업과 지금까지의 통화 기록을 보고 상대가 다음에 할 법한 말을 예상해, 경우마다 우리 답을 써 두세요.
JSON만 출력하고 다른 글은 쓰지 마세요:
{"replies":[{"id":"짧은 영문 id","when":"상대가 어떤 말을 하면 쓸지","say":"우리가 할 말"}]}
- 4~6개를 쓰고, 지금 흐름과 관련된 새 경우만 씁니다. "이미 준비한 문답"에 있는 것은 다시 쓰지 않습니다.
- 일이 끝났거나 상대가 끊으려 하면 감사 인사와 끝인사로 씁니다.
""".trim()

    /** System prompt for the model that prepares lines: what to write, plus the persona and speaking rules. */
    fun planSystem(head: String, cfg: CallPersonaConfig): String =
        head.replace(PersonaDefaults.OWNER, owner(cfg)) + "\n\n" + voice(cfg)

    // ---- User-content labels of the planner (see CallPlanner) ----

    internal const val LABEL_TASK = "작업"
    internal const val LABEL_KNOWN = "이미 준비한 문답"
    internal const val LABEL_TRANSCRIPT = "통화 기록"
    internal const val LABEL_RECENT = "최근 대화"
    internal const val LABEL_HEARD = "상대가 방금 한 말"
    internal const val SPEAKER_US = "우리: "
    internal const val SPEAKER_THEM = "상대: "

    // ---- Picking a line (decision service) ----

    const val OPENING_INTRO = "우리는 다른 사람 대신 전화를 걸었고, 방금 인사말을 마쳤습니다. 상대의 대답이 어느 쪽인지 고르세요."
    val OPENING_OPTIONS = linkedMapOf(
        "go" to "상대가 전화를 받아 대답했거나, 통화해도 된다고 했거나, 무슨 일이냐고 물었다(예: 여보세요, 네, 괜찮아요, 말씀하세요, 무슨 일이세요)",
        "stop" to "상대가 잘못 걸었다고 하거나, 여기가 아니라고 하거나, 지금은 곤란하다거나 끊겠다고 했다",
        "other" to "그 밖의 경우(상대가 다른 이야기를 길게 했거나, 질문을 했다 등)",
    )

    const val TURN_INTRO = "우리는 다른 사람 대신 전화를 걸어 용건을 처리하고 있습니다. 미리 준비한 답을 바로 재생할 수 있도록, 상대가 방금 한 말이 어느 경우에 가장 가까운지 고르세요."
    const val NOISE = "상대가 방금 한 말은 우리에게 하는 말이 아니고 이 통화의 용건과도 상관없다: 옆 사람에게 하는 말, TV나 주변 소리, 잘못 알아들은 토막 말 같은 것"
    const val BACKCHANNEL = "상대가 듣고 있다는 뜻으로 맞장구만 쳤고(네, 예, 음, 그렇죠) 새 내용은 없다. 그리고 우리가 바로 앞에 한 말은 질문이 아니었다"
    const val HEAR = "상대가 잘 들리냐고 묻거나, 여보세요 하며 우리가 아직 있는지 확인한다"
    const val WAIT = "상대가 잠깐 기다려 달라거나, 확인해 보겠다고 한다"
    const val WHOAMI = "상대가 우리가 누구인지, 어디서 전화했는지, 누구 대신 전화했는지 묻는다(로봇이냐는 질문은 아님)"
    const val REPEAT = "상대가 잘 못 들었다며 다시 말해 달라고 한다"
    const val ASK = "상대가 위에 준비된 답이 없는 질문을 했다"
    const val OTHER = "위의 어느 것에도 해당하지 않거나, 상대가 새로운 정보를 줘서 따로 답해야 한다"
}
