// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.channel

import com.wangzan101.mika.core.capability.Capability
import com.wangzan101.mika.core.capability.CapabilityKey
import com.wangzan101.mika.core.capability.CapabilityStatus
import com.wangzan101.mika.core.capability.PromptEnv
import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.tool.AgentTool
import com.wangzan101.mika.core.tool.Args
import com.wangzan101.mika.core.tool.Risk
import com.wangzan101.mika.core.tool.ToolContext
import com.wangzan101.mika.core.tool.ToolDef
import com.wangzan101.mika.core.tool.ToolExecution
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.tool.str
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The outlet that delivers task results to the messaging channels the owner bound (WeChat, Telegram, Discord, Slack);
 * binding checks, deduplication and the actual sending are all on the app side; core only knows this interface.
 */
interface ChannelOwnerPort {
    /** IDs of the channels the owner has bound and that can receive messages now; the first one is the default target when no channel is given. */
    fun channels(): List<String>

    /** When [channel] is empty, send to the default channel; a channel that is given but not bound is reported truthfully as unavailable. */
    suspend fun send(text: String, channel: String? = null): ChannelOwnerResult
}

/**
 * The outcome of one push. [Uncertain] means "handed to the channel but no confirmation received"; like a failure it is told to the model truthfully, and neither may be resent automatically;
 * [message] is the plain truth for the model (failure reason, why unavailable), passed into the result as is.
 */
data class ChannelOwnerResult(val status: Status, val message: String? = null) {
    enum class Status { Delivered, Uncertain, Failed, Unavailable }
}

/**
 * The gate pattern for one language: only when a send verb and an owner-channel target both appear, and no negation word comes before the verb, does it count as an explicit request to send.
 * [negationAnywhere]: 한국어처럼 부정이 동사 뒤에 붙는 말(보내지 마)은 부정이 문장 어디에 있든 요청이 아닌 것으로 본다.
 */
private class GatePattern(val verb: Regex, val target: Regex, val negation: Regex, val negationAnywhere: Boolean = false)

/** Channel names: WeChat ("微信"), Telegram ("电报"), Discord, Slack. Add new channels here later. */
private const val CHANNEL_NAMES = "微信|wechat|telegram|电报|discord|slack"

/** 한국어에서 부르는 채널 이름(영문 표기도 받는다). */
private const val CHANNEL_NAMES_KO = "텔레그램|디스코드|슬랙|위챗|telegram|discord|slack|wechat"

/** Table of explicit-intent patterns per language; add one line here for a new language later. */
private val GATE_PATTERNS = listOf(
    GatePattern(
        verb = Regex("发送|发到|发给|推送|推给|推到|转发|传给|发"),
        target = Regex("我的?\\s*(?:$CHANNEL_NAMES)", RegexOption.IGNORE_CASE),
        negation = Regex("不|别|无需"),
    ),
    GatePattern(
        verb = Regex("\\b(?:send|deliver|forward|push)\\b", RegexOption.IGNORE_CASE),
        target = Regex("\\bmy (?:wechat|telegram|discord|slack)\\b", RegexOption.IGNORE_CASE),
        negation = Regex("\\b(?:don't|do not|never)\\b", RegexOption.IGNORE_CASE),
    ),
    // 한국향 포크: 한국어. 「내 텔레그램으로 보내 줘」「제 슬랙에 올려 주세요」「나한테 디스코드로 보내 줘」.
    // 채널 이름 뒤에 「으로·로·에」가 붙어 보낼 곳으로 쓰였을 때만 본다(「내 텔레그램 메시지 읽어 줘」는 아니다).
    // 「내·제·나한테」 앞이 한글이면 다른 낱말의 끝이다(사내 슬랙, 숙제, 누나한테). 조사는 채널 이름에 붙여 쓴 것만 보고,
    // 조사 뒤가 한글이면 조사가 아니다(「에서」는 가져올 곳, 「로그인」의 로). 「에다」「로도」「으로만」처럼 조사가 더 붙은 꼴은 받는다
    GatePattern(
        verb = Regex("보내|보낼|전송|전달|발송|올려|남겨"),
        target = Regex(
            "(?<![가-힣])(?:(?:내|제|나의|저의)\\s*(?:" + CHANNEL_NAMES_KO + ")|(?:나한테|저한테|나에게|저에게|내게|제게)\\s*(?:" + CHANNEL_NAMES_KO + "))" +
                "(?:으로|로|에다가|에다|에)(?:도|만|는)?(?![가-힣])",
            RegexOption.IGNORE_CASE,
        ),
        negation = Regex(
            "(?:보내|전송하|전달하|발송하|올리|남기)지\\s*(?:마|말|않)|안\\s*(?:보내|전송|전달|발송|올려|남겨)|" +
                "(?:보낼|전송할|전달할|발송할|올릴|남길)\\s*필요\\s*(?:는|가)?\\s*없",
        ),
        negationAnywhere = true,
    ),
)

/**
 * Whether the user's opening sentence ([goal]) explicitly said "send the result to my WeChat / Telegram / Discord / Slack".
 * The verb and the target are each matched against the whole sentence, with no character-distance window (long sentences are common in real requests); a negation word only matters if it appears before the send verb;
 * when unsure, do not let it through: this gate only decides whether the tool is offered, so better none than a wrong one.
 */
fun explicitOwnerChannelRequest(goal: String): Boolean = GATE_PATTERNS.any { p ->
    val verb = p.verb.find(goal) ?: return@any false
    if (!p.target.containsMatchIn(goal)) return@any false
    p.negation.find(goal)?.let { p.negationAnywhere || it.range.first < verb.range.first } != true
}

/**
 * Owner-channel push capability: only when the user says outright in the task "send it to my WeChat / Telegram..." and the app side has a delivery outlet is the model given channel_send_owner.
 * When the port is null, no tool and no section (the assembly layer decides from this whether to install it; see the anonymous Provider wrapping it in TaskTools).
 */
internal class ChannelOwnerCapability(private val port: ChannelOwnerPort?) : Capability {
    override val id: String = CHANNEL_OWNER

    override fun status(): CapabilityStatus =
        if (port != null) CapabilityStatus.Available else CapabilityStatus.Unavailable("owner push channel not bound")

    override fun tools(): List<AgentTool> = if (port == null) emptyList() else channelOwnerAgentTools

    override fun sections(env: PromptEnv): List<String> {
        if (port == null || !env.isOpen(id) || SEND_OWNER !in env.offered) return emptyList()
        val bound = port.channels()
        val where = if (bound.isEmpty()) "No channel is bound right now; a send will report unavailable. "
            else "Bound channels: ${bound.joinToString()} (default: ${bound.first()}). "
        return listOf(SECTION_HEAD + where + SECTION_TAIL)
    }

    override fun onTaskStart(ctx: ToolContext) {
        port?.let { ctx[KEY] = it }
    }

    companion object {
        const val CHANNEL_OWNER = "channel_owner"
        const val SEND_OWNER = "channel_send_owner"
        /** Upper limit (characters) of one push's body text. Each channel splits it into its own per-message lengths. */
        const val TEXT_MAX = 4000
        val KEY = CapabilityKey<ChannelOwnerPort>(CHANNEL_OWNER)

        /** Rules of conduct: given with the system prompt when the tool is offered. */
        private const val SECTION_HEAD = "Owner channel push: the user explicitly asked for this task's result to be sent to their bound messaging chat " +
            "(WeChat, Telegram, Discord or Slack). "
        private const val SECTION_TAIL =
            "Call channel_send_owner once, when the task is done, with only the final result and any honest uncertainty; " +
            "pass channel only when the user named one. " +
            "A delivered status means the channel accepted the text, not that the owner has read it. " +
            "If delivery fails or is uncertain, report exactly that and never resend on your own. " +
            "Never use a messaging app or a browser chat as a substitute for this tool."
    }
}

/** All tools of this capability; stateless, the port enters the tool context through [ChannelOwnerCapability.KEY] at the start of the task. */
internal val channelOwnerAgentTools: List<AgentTool> = listOf(ChannelSendOwner())

private class ChannelSendOwner : AgentTool {
    override val capability = ChannelOwnerCapability.CHANNEL_OWNER
    override val verb = Verb.ChannelSendOwner
    override val risk = Risk.Write
    override val offScreen = true
    override val logged = true
    override val def = ToolDef(
        ChannelOwnerCapability.SEND_OWNER,
        Prompts.tool(ChannelOwnerCapability.SEND_OWNER),
        mapOf(
            "text" to str("Final result text to deliver to the owner's bound chat."),
            "channel" to str("Which bound channel to use; omit for the default.", listOf("wechat", "telegram", "discord", "slack")),
        ),
        listOf("text"),
    )

    /** When the capability was not assembled (no outlet), the tool is absent; a double check. */
    override fun available(ctx: ToolContext) = ctx[ChannelOwnerCapability.KEY] != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val port = ctx[ChannelOwnerCapability.KEY]
            ?: return ToolExecution(buildJsonObject {
                put("ok", false)
                put("error", "channel_owner_unavailable")
                put("status", ChannelOwnerResult.Status.Unavailable.name.lowercase())
            })
        val text = a.str("text", min = 1, max = ChannelOwnerCapability.TEXT_MAX)!!
        val result = port.send(text, a.str("channel"))
        return ToolExecution(buildJsonObject {
            put("ok", result.status == ChannelOwnerResult.Status.Delivered)
            put("status", result.status.name.lowercase())
            result.message?.let { put("text", it) }
        })
    }
}
