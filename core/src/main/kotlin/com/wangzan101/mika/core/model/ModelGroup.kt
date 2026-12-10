// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

/**
 * A group's strategy. v1 implements [Failover]; [Weighted], [LeastLatency], [CostFirst] keep their interface for now:
 * selection and recording already work, and the UI opens them up step by step.
 */
enum class GroupStrategy(val wire: String) {
    /** In priority order; the next one is used only when the previous one fails. */
    Failover("failover"),

    /** A new conversation is assigned a member by weight and then sticks to it; not round-robin per request. */
    Weighted("weighted"),

    /** Choose by recent success rate and latency; members with few samples keep a little exploration. */
    LeastLatency("least-latency"),

    /** Choose by the cost level the user filled in; members without cost data go last. */
    CostFirst("cost-first");

    companion object {
        fun of(wire: String?): GroupStrategy = entries.firstOrNull { it.wire == wire } ?: Failover
    }
}

/**
 * One member of a group. [configId] points to the id of a [com.wangzan101.mika.settings.ProviderConfig];
 * being a group member keeps this config from being deleted by `ProviderStore.prune`.
 */
data class GroupMember(
    val configId: String,
    /** Smaller goes first; equal priority goes by member list order. */
    val priority: Int = 0,
    /** 1..100, only used by [GroupStrategy.Weighted]. */
    val weight: Int = 1,
    val enabled: Boolean = true,
    /** Overrides the thinking level chosen for the role; null follows the role. Ignored when the member doesn't support it. */
    val reasoningEffort: String? = null,
    /** Only used by [GroupStrategy.CostFirst]: smaller is cheaper; null means the user didn't fill it in. */
    val costRank: Int? = null,
)

/** Limits; not read in v1, wired up in v2. */
data class GroupLimits(
    val requestsPerMinute: Int? = null,
    val maxConcurrent: Int? = null,
    val dailyTokens: Long? = null,
    val dailyCostMicros: Long? = null,
)

/**
 * Model group: a set of concrete models, one of which is chosen by [strategy] to answer. The order of [members] is the order in the UI;
 * the actual order follows [GroupMember.priority]. Groups can't contain groups.
 */
data class ModelGroup(
    val id: String,
    val name: String,
    val strategy: GroupStrategy = GroupStrategy.Failover,
    val members: List<GroupMember> = emptyList(),
    /** Keep the same conversation on one member as far as possible, to protect the prefix cache; on by default. */
    val sticky: Boolean = true,
    /** v3: allow tool-free, read-only parallel racing; off by default. */
    val raceReadOnly: Boolean = false,
    val limits: GroupLimits = GroupLimits(),
) {
    val enabledMembers: List<GroupMember> get() = members.filter { it.enabled }

    /**
     * Whether this group can be chosen for a role. The main model requires all members to support tool calling; vision requires at least one member that can view images;
     * light is not enforced (lightSteps doesn't turn itself on when tools aren't supported). When [capsOf] can't get a config, it counts as not meeting the requirement.
     */
    fun usableFor(role: ModelRole, capsOf: (String) -> Capabilities?): Boolean {
        val caps = enabledMembers.mapNotNull { capsOf(it.configId) }
        if (caps.isEmpty()) return false
        return when (role) {
            ModelRole.Main -> caps.all { it.toolCalls }
            ModelRole.Vision -> caps.any { it.vision }
            ModelRole.Light -> true
        }
    }
}

/** A member's stable identity: by provider + model name, not by config id (which changes when a config is deleted and recreated). */
data class MemberKey(val providerId: String, val model: String) {
    override fun toString(): String = if (providerId.isEmpty()) model else "$providerId/$model"
}

/** What this request requires of a member; computed by ModelCaller from the actual request. */
data class ModelNeed(
    val toolCalls: Boolean = false,
    val vision: Boolean = false,
    val images: Int = 0,
    /** Estimated tokens of the whole request (messages + fixed overhead), used to filter out members whose window is too small. */
    val estimatedTokens: Int = 0,
)
