// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import kotlin.math.exp
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Topic kinds (a fixed set; anything else from the model is never accepted). */
@Serializable
enum class TopicKind(val wire: String) {
    /** Subjects the user seems interested in. */
    @SerialName("interest") Interest("interest"),
    /** Accounts, authors and channels the user follows. */
    @SerialName("follow") Follow("follow"),
    /** Things the user is looking at or wants to buy. */
    @SerialName("shopping") Shopping("shopping"),
    /** Services and subscriptions in use. */
    @SerialName("service") Service("service"),
    /** Recurring personal matters (deliveries, commuting, bills), by category only, without amounts, order numbers or addresses. */
    @SerialName("routine") Routine("routine");

    companion object {
        fun ofWire(s: String?): TopicKind? = entries.firstOrNull { it.wire == s }
    }
}

/**
 * A gathered topic. [label] is a phrase the model learned from untrusted notification text (cleaned and validated), shown only as plain text.
 * [evidence]: app package name → the days (epoch days of the local date, ascending) on which this app confirmed it; evidence is counted per "app × day", not per notification.
 * The app is always the package name of the batch we gave ourselves, never from the model. [opened] and [dismissed] are how many notifications filed under it the user opened or swiped away.
 * No notification text is stored.
 */
@Serializable
data class ObservedTopic(
    val id: String,
    val kind: TopicKind,
    val label: String,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
    val evidence: Map<String, List<Long>> = emptyMap(),
    val opened: Int = 0,
    val dismissed: Int = 0,
    /** Sensitive inference (health, finance, religion, politics, sexual orientation): only present when the user turns on "Sensitive inferences". */
    val sensitive: Boolean = false,
) {
    /** How many distinct "app × day" pieces there are. */
    val evidenceCount: Int get() = evidence.values.sumOf { it.size }

    /** On how many different days it appeared (regardless of app). */
    val days: Int get() = evidence.values.flatten().toSet().size

    /** How many apps confirmed it. */
    val apps: Int get() = evidence.size

    /** Established only once it has appeared on at least [LearnTuning.ESTABLISHED_DAYS] different days; one that appeared on only one day is still uncertain. */
    val established: Boolean get() = days >= LearnTuning.ESTABLISHED_DAYS

    /** Strength: the number of evidence pieces, plus a little for each opened, minus a little for each dismissed, not below 0. */
    val strength: Double
        get() = (evidenceCount + LearnTuning.OPENED_BONUS * opened - LearnTuning.DISMISSED_PENALTY * dismissed).coerceAtLeast(0.0)

    /** Retention: exp(-Δt / S), where Δt is the time since it last appeared, and S = [LearnTuning.STABILITY_DAYS] days × (1 + strength). */
    fun retention(nowMs: Long): Double {
        val dtDays = (nowMs - lastSeenMs).coerceAtLeast(0L).toDouble() / LearnTuning.DAY_MS
        return exp(-dtDays / (LearnTuning.STABILITY_DAYS * (1 + strength)))
    }

    fun score(nowMs: Long): Double = strength * retention(nowMs)
}

/**
 * How the topic pool is persisted to disk: only topic names, kinds, counts and times. [blocked] are fingerprints of topic names the user deleted with "not recorded again"
 * (see [TopicPool.fingerprint]: fingerprints only, no names kept). [merged] maps fingerprints of topic names the user merged away → the id of the topic they were merged into
 * (see [TopicPool.merge]; likewise fingerprints only).
 */
@Serializable
data class TopicPoolData(
    val version: Int = 1,
    val topics: List<ObservedTopic> = emptyList(),
    val blocked: List<String> = emptyList(),
    val merged: Map<String, String> = emptyMap(),
)

/** A validated digest item: cites an existing topic ([topicId]), or starts a new one ([newKind] + [newLabel]). [events] are indices in this batch. There is no app field. */
data class LearnSignal(
    val events: List<Int>,
    val topicId: String? = null,
    val newKind: TopicKind? = null,
    val newLabel: String? = null,
    /** A new topic the model marked sensitive. */
    val sensitive: Boolean = false,
)

/**
 * The topic pool: pure logic, not thread-safe (used on the serial coroutine in ProactiveRuntime).
 * The model can only "add a topic" or "cite a topic"; renaming, merging and deleting are left to the user. The only exception is deliberate: when a new topic from the model is marked sensitive
 * and has the same name as an existing one, the existing one is marked sensitive too (this only ever gets stricter, never looser; topics missed earlier get marked this way).
 * No scheduled cleanup: it is tidied once each time digest results are applied or that page is opened ([maintain]).
 *
 * A topic the user deletes individually is not learned back: a fingerprint of its name is recorded, and a new topic of the same name from the model later (whatever kind it is filed as) is not accepted.
 * Matched by name only: a different wording gets through. "Clear all", "clear one app's", "delete sensitive ones" and forgetting over time are different matters and are not recorded.
 *
 * After the user merges one topic into another ([merge]), the merged-away name is recorded as an alias: a new topic of this name from the model later counts as citing the one it was merged into.
 * "Not recorded again" and an alias are two decisions on the same name, and the later one counts: merging a name away takes it out of "not recorded again"; deleting a topic
 * puts its name and the names merged into it into "not recorded again" (the user deleted the merged one, so those names should not be learned back because the alias is gone).
 *
 * Topic ids are random ([randomId]), not sequential numbers: a sequence number would be issued again after "a new topic was started but not saved" or "the pool couldn't be read and started from empty",
 * and the topics linked from contacts and recorded on events are referenced by id only, so they would link to unrelated topics.
 */
class TopicPool(data: TopicPoolData = TopicPoolData(), private val newId: () -> String = ::randomId) {
    private val topics = LinkedHashMap<String, ObservedTopic>().apply { data.topics.forEach { put(it.id, it) } }
    private val blocked = LinkedHashSet(data.blocked)
    /** Fingerprint of a merged-away topic name → id of the topic it was merged into. Entries pointing to a topic that is gone (forgotten, cleared) don't count; saving and name matching only look at ones still there. */
    private val aliases = LinkedHashMap(data.merged)
    /** Topic ids merged away in this process → the id merged into: requests in flight at the moment of merging still cite the merged-away one. Not persisted to disk (requests don't cross processes). */
    private val moved = HashMap<String, String>()

    fun data(): TopicPoolData =
        TopicPoolData(topics = topics.values.toList(), blocked = blocked.toList(), merged = aliases.filterValues { it in topics })

    /** How many topics are no longer recorded after the user deleted them. */
    val blockedCount: Int get() = blocked.size

    fun all(): List<ObservedTopic> = topics.values.toList()

    operator fun get(id: String): ObservedTopic? = topics[id]

    /**
     * Existing topics shown to the model, [limit] in total, all picked by strength × retention from high to low: first those confirmed by [packageName] (this batch's app), taking up to two thirds of the slots;
     * the remaining slots go to the strongest of the rest (regardless of app; slots its own topics don't fill go here too).
     * The model can only cite what it can see: when the pool has far more topics than [limit], picking by strength alone would mostly leave out the topic this app pushed before,
     * and when it pushes the same thing again, the model could only start another topic with similar wording. One app mostly pushes the same subjects, so its own come first;
     * but not all slots go to it: an app with many topics (a chat app, for example) should not push out all the strong topics of other apps; the same subject also comes from other apps.
     */
    fun strongest(
        nowMs: Long,
        limit: Int = LearnTuning.EXISTING_MAX,
        includeSensitive: Boolean = false,
        packageName: String? = null,
    ): List<ObservedTopic> {
        val byScore = topics.values.filter { includeSensitive || !it.sensitive }.sortedByDescending { it.score(nowMs) }
        val own = if (packageName == null) emptyList() else byScore.filter { packageName in it.evidence }.take(limit * 2 / 3)
        val ownIds = own.mapTo(HashSet()) { it.id }
        return own + byScore.filter { it.id !in ownIds }.take(limit - own.size)
    }

    /** Stats after applying one result. [byEvent]: index in this batch → ids of the topics it was filed under. [blocked]: how many new topics were not accepted because the user had deleted them. */
    data class Applied(val byEvent: Map<Int, Set<String>>, val applied: Int, val missing: Int, val blocked: Int = 0)

    /**
     * Applies one batch's digest to the pool. [packageName] is this batch's app (we made the batch ourselves), and evidence is recorded only under it.
     * A cited topic that the user deleted while the request was in flight is dropped, not revived; one the user merged into another counts as citing that one.
     * A new topic with the same kind and name as an existing one (ignoring case, full/half width and whitespace) counts as citing it; with no same-named one, a name the user merged away (of any kind) counts as citing the one it was merged into;
     * if neither applies but the name is one the user deleted (whatever kind it was then), it is not accepted.
     * The same notification counts only once as opened/dismissed for the same topic.
     *
     * One reply records at most one day of evidence per topic: several digest items landing on the same topic are combined, recorded on the day the newest of the notifications they cite was posted.
     * So a batch spanning midnight (last night's and this morning's caught up after unlocking in the morning) can't make a topic "established" from a single judgment. The day is the day the notification was posted, not the day of the judgment.
     */
    fun apply(
        packageName: String,
        events: List<LearnEvent>,
        signals: List<LearnSignal>,
        nowMs: Long,
        zone: ZoneId,
        allowSensitive: Boolean = false,
    ): Applied {
        // The notifications (indices) that cite each topic this time, and whether any of them marked it sensitive
        val cites = LinkedHashMap<String, LinkedHashSet<Int>>()
        val flagged = HashSet<String>()
        var applied = 0
        var missing = 0
        var refused = 0
        for (s in signals) {
            val cited = s.events.distinct().filter { it in events.indices }
            if (cited.isEmpty()) continue
            // When "Sensitive inferences" is off: new topics marked sensitive are not accepted, and existing sensitive topics get no evidence added (using the switch as it is at the moment the result is applied)
            if (!allowSensitive && s.sensitive) { missing++; continue }
            val id = when {
                s.topicId != null -> (moved[s.topicId] ?: s.topicId).takeIf { it in topics }
                // First match an existing topic with the same name (kept ones are used as usual), then names the user merged away; only when starting a new one, check whether the user deleted this name
                s.newKind != null && s.newLabel != null -> findSame(s.newKind, s.newLabel)?.id
                    ?: aliases[fingerprint(s.newLabel)]?.takeIf { it in topics }
                    ?: if (fingerprint(s.newLabel) in blocked) { refused++; continue } else create(s.newKind, s.newLabel, s.sensitive, nowMs)
                else -> null
            }
            if (id == null || (!allowSensitive && topics.getValue(id).sensitive)) { missing++; continue }
            cites.getOrPut(id) { LinkedHashSet() } += cited
            if (s.sensitive) flagged += id
            applied++
        }
        val byEvent = HashMap<Int, MutableSet<String>>()
        for ((id, cited) in cites) {
            val t = topics.getValue(id)
            val seen = cited.maxOf { events[it].postedAtMs }.coerceAtMost(nowMs)
            topics[id] = t.copy(
                evidence = addDays(t.evidence, packageName, listOf(dayOf(seen, zone))),
                lastSeenMs = maxOf(t.lastSeenMs, seen),
                opened = t.opened + cited.count { events[it].outcome == LearnOutcome.Opened },
                dismissed = t.dismissed + cited.count { events[it].outcome == LearnOutcome.Dismissed },
                sensitive = t.sensitive || id in flagged,
            )
            cited.forEach { byEvent.getOrPut(it) { HashSet() } += id }
        }
        maintain(nowMs)
        // No longer point to topics dropped during tidying
        return Applied(byEvent.mapValues { (_, ids) -> ids.filterTo(HashSet()) { it in topics } }, applied, missing, refused)
    }

    /**
     * A digested notification was opened/dismissed only later: add that to the topics it was filed under. Returns true if anything changed.
     * When "Sensitive inferences" is off ([allowSensitive] false), sensitive topics are left alone: off means nothing more is added to them.
     */
    fun addOutcome(ids: Set<String>, outcome: LearnOutcome, allowSensitive: Boolean = false): Boolean {
        var changed = false
        for (id in ids) {
            val t = topics[id] ?: continue
            if (t.sensitive && !allowSensitive) continue
            topics[id] = when (outcome) {
                LearnOutcome.Opened -> t.copy(opened = t.opened + 1)
                LearnOutcome.Dismissed -> t.copy(dismissed = t.dismissed + 1)
                LearnOutcome.None -> continue
            }
            changed = true
        }
        return changed
    }

    /** Tidy: drops those with retention below [LearnTuning.FORGET_BELOW]; when there are more than [LearnTuning.POOL_CAP], drops the ones lowest in strength × retention. Returns the dropped ids. */
    fun maintain(nowMs: Long): Set<String> {
        val dropped = HashSet<String>()
        topics.values.filter { it.retention(nowMs) < LearnTuning.FORGET_BELOW }.forEach { dropped += it.id }
        dropped.forEach(topics::remove)
        if (topics.size > LearnTuning.POOL_CAP) {
            topics.values.sortedBy { it.score(nowMs) }.take(topics.size - LearnTuning.POOL_CAP).forEach {
                dropped += it.id
                topics.remove(it.id)
            }
        }
        return dropped
    }

    /** The user deletes one: topics with the same name are not recorded again from now on (only a fingerprint of the name is kept); likewise the names merged into it. */
    fun delete(id: String): Boolean {
        val t = topics.remove(id) ?: return false
        // Its own name goes last (when the list is full, the oldest is dropped first)
        val names = aliases.filterValues { it == id }.keys + fingerprint(t.label)
        for (f in names) {
            // This name is no longer anyone's alias (likewise if another topic of the same name was merged away before: the later decision counts)
            aliases.remove(f)
            blocked.remove(f)
            blocked += f
        }
        while (blocked.size > LearnTuning.TOPIC_BLOCKED_CAP) blocked.remove(blocked.first())
        return true
    }

    /**
     * The user merges [fromId] into [intoId]: the two are really the same thing (the model started another under a different wording). Afterwards only [intoId] is left, and its name and kind are used:
     * evidence is combined per "app × day" (the same app on the same day on both sides counts once), open and dismiss counts are added (a notification counted on both sides is counted one extra time;
     * that can't be told apart and is left alone), it is sensitive if either one is (this only gets stricter), and the first and last appearance times take the earliest and the latest across both.
     * The name of [fromId] is recorded as an alias (see the class comment); names merged into [fromId] before are pointed at [intoId] along with it.
     * When the two are the same, or one of them is already gone (the page showed an earlier state), nothing is done and false is returned. It can't be split again: there is no reverse operation.
     */
    fun merge(fromId: String, intoId: String): Boolean {
        if (fromId == intoId) return false
        val from = topics[fromId] ?: return false
        val into = topics[intoId] ?: return false
        topics.remove(fromId)
        val union = LinkedHashMap<String, List<Long>>()
        for (pkg in into.evidence.keys + from.evidence.keys) {
            union[pkg] = (into.evidence[pkg].orEmpty() + from.evidence[pkg].orEmpty()).toSortedSet().toList().takeLast(LearnTuning.DAYS_PER_APP)
        }
        // When there are too many apps, keep the ones that appeared most recently
        val kept = union.entries.sortedByDescending { it.value.lastOrNull() ?: Long.MIN_VALUE }.take(LearnTuning.APPS_PER_TOPIC).map { it.key }.toSet()
        topics[intoId] = into.copy(
            firstSeenMs = minOf(into.firstSeenMs, from.firstSeenMs),
            lastSeenMs = maxOf(into.lastSeenMs, from.lastSeenMs),
            evidence = union.filterKeys { it in kept },
            opened = into.opened + from.opened,
            dismissed = into.dismissed + from.dismissed,
            sensitive = into.sensitive || from.sensitive,
        )
        // Remove aliases whose topic is already gone while we are at it; names merged into from before now point to into
        aliases.values.removeAll { it != fromId && it !in topics }
        aliases.replaceAll { _, id -> if (id == fromId) intoId else id }
        val f = fingerprint(from.label)
        aliases.remove(f)
        aliases[f] = intoId
        blocked.remove(f)
        while (aliases.size > LearnTuning.TOPIC_MERGED_CAP) aliases.remove(aliases.keys.first())
        moved.replaceAll { _, id -> if (id == fromId) intoId else id }
        moved[fromId] = intoId
        return true
    }

    /** Allow deleted topics again (all at once). */
    fun allowAgain(): Boolean {
        if (blocked.isEmpty()) return false
        blocked.clear()
        return true
    }

    /** Clear all: this is a fresh start and is not recorded in "not recorded again" (what is already recorded stays); merged-away names are no longer kept either. */
    fun clear() {
        topics.clear()
        aliases.clear()
        moved.clear()
    }

    /** Deletes all sensitive topics (the user turned off "Sensitive inferences" and chose to delete). Returns the deleted ids. */
    fun deleteSensitive(): Set<String> {
        val ids = topics.values.filter { it.sensitive }.map { it.id }.toSet()
        ids.forEach(topics::remove)
        return ids
    }

    /** Removes all evidence from one app; topics left without evidence because of it are deleted. Returns the deleted topic ids. */
    fun clearApp(packageName: String): Set<String> {
        val dropped = HashSet<String>()
        for (t in topics.values.toList()) {
            if (packageName !in t.evidence) continue
            val left = t.evidence - packageName
            if (left.isEmpty()) {
                topics.remove(t.id)
                dropped += t.id
            } else {
                topics[t.id] = t.copy(evidence = left)
            }
        }
        return dropped
    }

    private fun findSame(kind: TopicKind, label: String): ObservedTopic? {
        val n = normalize(label)
        return topics.values.firstOrNull { it.kind == kind && normalize(it.label) == n }
    }

    private fun create(kind: TopicKind, label: String, sensitive: Boolean, nowMs: Long): String {
        var id = newId()
        while (id in topics) id = newId()
        topics[id] = ObservedTopic(id, kind, label, firstSeenMs = nowMs, lastSeenMs = nowMs, sensitive = sensitive)
        return id
    }

    companion object {
        /** Id of a new topic: `k` plus 12 random hexadecimal digits. */
        fun randomId(): String = "k" + UUID.randomUUID().toString().replace("-", "").take(12)

        private val SPACES = Regex("[\\s\\p{Z}\\u200B\\uFEFF]+")

        /** Fingerprint of a topic name: computed from the name after [normalize], regardless of kind. It is stored instead of the name: what the user deleted should not be kept verbatim. */
        fun fingerprint(label: String): String = NoticeDedup.idOf("topic:" + normalize(label))

        /**
         * The other topics listed for the user to pick from in "Merge": those with names similar to [of] come first (the more identical adjacent character pairs, the higher; the one to merge is most likely one with similar wording,
         * and with many topics the user should not have to look from the top), the rest by strength × retention from high to low.
         */
        fun mergeCandidates(of: ObservedTopic, all: List<ObservedTopic>, nowMs: Long): List<ObservedTopic> {
            val pairs = pairsOf(of.label)
            return all.filter { it.id != of.id }
                .sortedWith(compareByDescending<ObservedTopic> { t -> pairsOf(t.label).count { it in pairs } }.thenByDescending { it.score(nowMs) })
        }

        private fun pairsOf(label: String): Set<String> = normalize(label).windowed(2).toSet()

        /** For comparing topic names: full/half width and compatibility characters unified, case-insensitive, whitespace ignored. */
        fun normalize(label: String): String =
            SPACES.replace(Normalizer.normalize(label, Normalizer.Form.NFKC).lowercase(Locale.ROOT), "")

        fun dayOf(ms: Long, zone: ZoneId): Long = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toEpochDay()

        /** Adds days for this app (deduplicated, ascending, only the latest [LearnTuning.DAYS_PER_APP] days kept); when there are too many apps, drops the one not seen for longest. */
        internal fun addDays(evidence: Map<String, List<Long>>, packageName: String, days: List<Long>): Map<String, List<Long>> {
            val merged = (evidence[packageName].orEmpty() + days).toSortedSet().toList().takeLast(LearnTuning.DAYS_PER_APP)
            val out = LinkedHashMap(evidence)
            out[packageName] = merged
            while (out.size > LearnTuning.APPS_PER_TOPIC) {
                val stalest = out.entries.filter { it.key != packageName }.minByOrNull { it.value.lastOrNull() ?: Long.MIN_VALUE } ?: break
                out.remove(stalest.key)
            }
            return out
        }
    }
}
