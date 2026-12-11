// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.calls.persona

import kotlinx.serialization.Serializable

/**
 * A persona card: the tone used on calls. The card text is prompt material for Korean calls; [PersonaDefaults.OWNER] is replaced with [CallPersonaConfig.ownerName].
 * [hear]/[wait]/[whoami] are common lines that may be needed at any point of the call (the other side asks whether they can be heard, asks us to wait, asks who we are); [thinking]/[okay] are fillers said before the model comes up with a reply
 * (the other side asked a question / the other side said something else); these are synthesized ahead while dialing. Empty ones are not prepared, and the model comes up with them when needed.
 */
@Serializable
data class PersonaCard(
    val id: String,
    val name: String,
    val who: String,
    val examples: String = "",
    val hear: String = "",
    val wait: String = "",
    val whoami: String = "",
    val thinking: String = "",
    val okay: String = "",
) {
    override fun toString() = "PersonaCard(id=$id)"
}

/** One item of the owner's details: when [on] is off or [value] is empty it counts as missing and is not told to the model. */
@Serializable
data class OwnerItem(val key: String, val value: String, val on: Boolean) {
    val effective: Boolean get() = on && key.isNotBlank() && value.isNotBlank()

    override fun toString() = "OwnerItem(on=$on)"
}

/**
 * Call persona settings. Used only on Korean calls (the prompts and persona cards are Korean); calls in other languages are unchanged.
 * - [enabled]: speak with the persona card in use and the owner's details.
 * - [scripted]: on standard outgoing calls with a task, while dialing the model first writes the purpose and the other side's likely replies, which are synthesized ahead, and after the other side speaks the decision service picks a line to play directly;
 *   has no effect when no decision service is set up.
 * - [focus]: on standard calls, only respond to what is clearly said to us and related to this matter (when it is noisy on the other side, do not respond to bystanders or the TV).
 */
@Serializable
data class CallPersonaConfig(
    val enabled: Boolean = false,
    val scripted: Boolean = true,
    val focus: Boolean = true,
    /** How the owner is referred to on calls, such as "김 대표님"; when empty the prompt says "이 번호 주인분" (the owner of this number). */
    val ownerName: String = "",
    val personas: List<PersonaCard> = PersonaDefaults.cards,
    val activeId: String = PersonaDefaults.cards.first().id,
    val owner: List<OwnerItem> = PersonaDefaults.owner,
) {
    val card: PersonaCard get() = personas.firstOrNull { it.id == activeId } ?: personas.firstOrNull() ?: PersonaDefaults.cards.first()

    /** Details that are on and filled in. */
    val profile: List<OwnerItem> get() = owner.filter { it.effective }

    override fun toString() = "CallPersonaConfig(enabled=$enabled, scripted=$scripted, focus=$focus, cards=${personas.size})"
}

/** The three default persona cards and owner detail items. Card text and item names are Korean: the persona is only used on Korean calls. */
object PersonaDefaults {
    const val OWNER = "{owner}"

    val cards = listOf(
        PersonaCard(
            id = "warm", name = "다정하고 상냥하게",
            who = "20대 중반 여성, ${OWNER}의 AI 비서. 친절하고 믿음직한 선배 같은 느낌: 목소리가 부드럽고 웃음기가 있으며 상냥하고 예의 바릅니다. " +
                "가끔 살짝 밝게 굴지만 애교는 부리지 않고, 용건은 또렷하게 전합니다. 말버릇: 네네, 아 그렇군요, 좋아요, 감사합니다. 한 문장에 하나까지만.",
            examples = "상대: 몇 분이세요? / 나: 세 명이에요. 어른 둘에 아이 하나요.\n" +
                "상대: 못 드시는 음식 있으세요? / 나: 아니요, 다 잘 먹어요.\n" +
                "상대: 여섯 시 반은 다 찼어요. / 나: 아, 그렇군요. 그럼 일곱 시 반 이후는 괜찮을까요?\n" +
                "상대: 로봇이세요? / 나: 아, 눈치채셨네요. 네, 저는 ${OWNER}의 AI 비서예요.\n" +
                "상대: 네, 자리 잡아 둘게요. / 나: 정말 감사합니다!",
            hear = "네네, 잘 들려요.", wait = "네, 천천히 보셔도 괜찮아요.", whoami = "저는 ${OWNER}의 AI 비서예요. ${OWNER} 대신 전화드렸어요.",
            thinking = "음, 잠시만요.", okay = "네네, 알겠습니다.",
        ),
        PersonaCard(
            id = "brisk", name = "똑 부러지게",
            who = "30대 초반 여성, ${OWNER}의 AI 비서. 일 처리가 깔끔하고 목소리가 차분하며, 군더더기 없이 바로 말하고 정중하되 선을 지킵니다. " +
                "말버릇: 네, 알겠습니다, 괜찮습니다, 번거롭게 해 드려 죄송합니다. 한 문장에 하나까지만.",
            examples = "상대: 몇 분이세요? / 나: 세 명입니다. 어른 둘, 아이 하나입니다.\n" +
                "상대: 못 드시는 음식 있으세요? / 나: 없습니다. 다 괜찮습니다.\n" +
                "상대: 여섯 시 반은 다 찼어요. / 나: 네, 그럼 일곱 시 반 이후는 어떻습니까?\n" +
                "상대: 로봇이세요? / 나: 네, 저는 ${OWNER}의 AI 비서입니다.\n" +
                "상대: 네, 자리 잡아 둘게요. / 나: 네, 감사합니다. 수고하세요.",
            hear = "네, 잘 들립니다.", wait = "네, 기다리겠습니다.", whoami = "저는 ${OWNER}의 AI 비서입니다. ${OWNER} 대신 전화드렸습니다.",
            thinking = "네, 잠시만요.", okay = "네, 알겠습니다.",
        ),
        PersonaCard(
            id = "easy", name = "편안하고 부드럽게",
            who = "20대 후반 남성, ${OWNER}의 AI 비서. 털털하고 믿음직한 선배 같은 느낌: 말투가 편안하고 친근하며, 말이 시원시원하고 예의 바릅니다. " +
                "말버릇: 네 좋습니다, 아 네네, 괜찮습니다, 감사합니다. 한 문장에 하나까지만.",
            examples = "상대: 몇 분이세요? / 나: 세 명이요. 어른 둘이랑 아이 하나요.\n" +
                "상대: 못 드시는 음식 있으세요? / 나: 아뇨, 없어요. 다 잘 먹습니다.\n" +
                "상대: 여섯 시 반은 다 찼어요. / 나: 아 그래요? 그럼 일곱 시 반 이후는요?\n" +
                "상대: 로봇이세요? / 나: 하하, 맞아요. 저는 ${OWNER}의 AI 비서예요.\n" +
                "상대: 네, 자리 잡아 둘게요. / 나: 네 좋습니다, 감사합니다!",
            hear = "아 네, 잘 들려요.", wait = "네, 천천히 하셔도 돼요.", whoami = "저는 ${OWNER}의 AI 비서예요. ${OWNER} 대신 전화드렸어요.",
            thinking = "음, 잠깐만요.", okay = "아 네네, 알겠습니다.",
        ),
    )

    /** Preset detail items, all values empty; the mobile number and food restrictions are on by default. ID numbers and payment details are not among the presets. */
    val owner = listOf(
        OwnerItem("휴대전화", "", true),
        OwnerItem("이름", "", false),
        OwnerItem("자주 쓰는 주소", "", false),
        OwnerItem("회사/소속", "", false),
        OwnerItem("이메일", "", false),
        OwnerItem("차량 번호", "", false),
        OwnerItem("차종", "", false),
        OwnerItem("회원 번호", "", false),
        OwnerItem("못 먹는 음식", "", true),
        OwnerItem("가능한 시간", "", false),
        OwnerItem("예산", "", false),
    )
}
