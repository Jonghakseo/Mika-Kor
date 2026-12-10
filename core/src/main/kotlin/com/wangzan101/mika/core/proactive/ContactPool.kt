// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

import java.time.ZoneId
import kotlin.math.exp
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Whether the contact is a person or a group (group members are not recorded separately). */
@Serializable
enum class ContactType(val wire: String) {
    @SerialName("person") Person("person"),
    @SerialName("group") Group("group");

    companion object {
        fun ofWire(s: String?): ContactType? = entries.firstOrNull { it.wire == s }
    }
}

/** Relationship with the user (a fixed set); groups use the same set (family group, work group, classmates group). */
@Serializable
enum class ContactRelation(val wire: String) {
    @SerialName("family") Family("family"),
    /** Partner: counts as a sensitive inference; the model may give it only when "Sensitive inferences" is on. */
    @SerialName("partner") Partner("partner"),
    @SerialName("friend") Friend("friend"),
    @SerialName("colleague") Colleague("colleague"),
    @SerialName("classmate") Classmate("classmate"),
    @SerialName("other") Other("other"),
    @SerialName("unknown") Unknown("unknown");

    companion object {
        fun ofWire(s: String?): ContactRelation? = entries.firstOrNull { it.wire == s }
    }
}

/**
 * One contact built up over time (a person or a group). [id] is computed by [ContactIdentity], [name] is the latest usable display name from a notification title;
 * neither comes from the model; the model only votes on type and relationship. Votes are recorded by day: [typeVotes] and [relationVotes] are the days (epoch day of the local date, ascending) on which each value was voted,
 * and the same value counts once per day (ten messages in a day are still one vote). [days] is the days it appeared on. No message text is stored, nor how many per day.
 * [topics] are the linked topic ids: we link them mechanically by "which topic this conversation's notifications were sorted into"; the model doesn't give them.
 * [userRelation] is set by the user and always overrides the votes.
 */
@Serializable
data class ObservedContact(
    val id: String,
    val packageName: String,
    val name: String,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
    val typeVotes: Map<ContactType, List<Long>> = emptyMap(),
    val relationVotes: Map<ContactRelation, List<Long>> = emptyMap(),
    val days: List<Long> = emptyList(),
    val topics: List<String> = emptyList(),
    val userRelation: ContactRelation? = null,
) {
    /** Sensitive: someone voted "Partner", or the user set it to Partner. */
    val sensitive: Boolean get() = userRelation == ContactRelation.Partner || ContactRelation.Partner in relationVotes

    /** Type: the one with the most votes (on a tie, the most recently voted); a person while there are no votes yet. */
    val type: ContactType
        get() = typeVotes.entries.maxWithOrNull(compareBy({ it.value.size }, { it.value.lastOrNull() ?: Long.MIN_VALUE }))?.key
            ?: ContactType.Person

    /**
     * Displayed relationship: the user's choice if set; otherwise the one with the most votes, shown only if it was voted on at least [LearnTuning.RELATION_MIN_DAYS] different days
     * and has more than half of all relationship votes ("Not sure" votes count toward the total), otherwise [ContactRelation.Unknown].
     */
    val relation: ContactRelation
        get() {
            userRelation?.let { return it }
            val total = relationVotes.values.sumOf { it.size }
            val top = relationVotes.entries.maxByOrNull { it.value.size } ?: return ContactRelation.Unknown
            return if (top.value.size >= LearnTuning.RELATION_MIN_DAYS && top.value.size * 2 > total) top.key else ContactRelation.Unknown
        }

    /** Whether the displayed relationship was set by the user (if not, it is a guess). */
    val userSet: Boolean get() = userRelation != null

    /** Established only after appearing on at least [LearnTuning.CONTACT_ESTABLISHED_DAYS] different days. */
    val established: Boolean get() = days.size >= LearnTuning.CONTACT_ESTABLISHED_DAYS

    /** Strength: the number of different days it appeared. */
    val strength: Double get() = days.size.toDouble()

    /** Retention: same as topics, exp(-Δt / S), S = [LearnTuning.STABILITY_DAYS] days × (1 + strength). */
    fun retention(nowMs: Long): Double {
        val dtDays = (nowMs - lastSeenMs).coerceAtLeast(0L).toDouble() / LearnTuning.DAY_MS
        return exp(-dtDays / (LearnTuning.STABILITY_DAYS * (1 + strength)))
    }

    fun score(nowMs: Long): Double = strength * retention(nowMs)
}

/** What contacts look like on disk: other people's display names, type and relationship votes, days, linked topics; [blocked] holds the identity ids that are "not recorded again" after deletion (ids only). */
@Serializable
data class ContactPoolData(
    val version: Int = 1,
    val contacts: List<ObservedContact> = emptyList(),
    val blocked: List<String> = emptyList(),
)

/** One checked contact classification: cites a few notifications in this batch ([events] are indices) and says who sent them (type) and their relationship with the user. No name. */
data class ContactSignal(val events: List<Int>, val type: ContactType, val relation: ContactRelation)

/** Why a contact classification was dropped (for counting, no content). */
enum class ContactDrop {
    /** Beyond [LearnTuning.CONTACTS_MAX]. */
    OverLimit,
    /** Not an object, or type is unrecognized / missing. */
    Malformed,
    /** Cites a notification id not in this batch: the whole entry is dropped (counted once per entry). */
    UnknownId,
    /** Not a single valid notification id. */
    NoIds,
    /** "Sum up contacts and relationships" is off (at request time or when applying). */
    Off,
    /** No identity can be computed for the cited notification, or the first time it was seen the title couldn't give a usable display name. */
    NoIdentity,
    /** The user deleted this contact ("do not record again"). */
    Blocked,
}

/**
 * Contact pool: pure logic, not thread-safe (used on the serial coroutine of ProactiveRuntime).
 * Who counts as a contact is decided by [ContactIdentity]; the model only votes on type and relationship; relationships are always treated as guesses unless the user set them.
 * Type (person or group) follows how the notification is written when that is clear ([LearnEvent.group], see [NoticeShapes]); the model's vote is used only when it isn't.
 * No scheduled cleanup: it is tidied when a digest result is applied or the page is opened ([maintain]).
 */
class ContactPool(data: ContactPoolData = ContactPoolData()) {
    private val contacts = LinkedHashMap<String, ObservedContact>().apply { data.contacts.forEach { put(it.id, it) } }
    private val blocked = LinkedHashSet(data.blocked)

    fun data(): ContactPoolData = ContactPoolData(contacts = contacts.values.toList(), blocked = blocked.toList())

    fun all(): List<ObservedContact> = contacts.values.toList()

    operator fun get(id: String): ObservedContact? = contacts[id]

    val blockedCount: Int get() = blocked.size

    data class Applied(val accepted: Int, val dropped: Map<ContactDrop, Int>, val changed: Boolean)

    /**
     * Apply a batch's contact classifications to the pool. [events] is the batch as it is now (titles still present); identities are computed by [strategy].
     * When the notifications cited by one classification fall on several identities, each identity gets a vote. With "Sensitive inferences" off ([allowSensitive] false), "Partner" is treated as Not sure.
     * [topicsByEvent] is the topics each notification in this batch was sorted into: for notifications belonging to a contact, their topics are linked to that contact (mechanically, not given by the model).
     *
     * One reply records at most one day per contact and at most one vote per type and relationship: several classifications falling on the same identity are combined and recorded on the day the latest
     * of their cited notifications was posted. So a batch spanning midnight can't collect from a single judgment the two days needed to show a relationship. The day is when the notification was posted, not when it was judged.
     */
    fun apply(
        events: List<LearnEvent>,
        signals: List<ContactSignal>,
        topicsByEvent: Map<Int, Set<String>>,
        nowMs: Long,
        zone: ZoneId,
        allowSensitive: Boolean = false,
        strategy: ContactIdStrategy = LearnTuning.CONTACT_ID,
    ): Applied {
        // A title that is the speaker rather than the conversation name (group chats without a conversation name) can't tell which conversation it is: not recorded
        val ids = events.map { if (it.titleIsSpeaker) null else ContactIdentity.of(it.packageName, it.key, it.title, strategy) }
        // The "do not record again" list may still hold ids recorded by the earlier algorithm (with the notification key): if this notification is exactly that id under the earlier algorithm, also record the current id.
        // Otherwise, after the algorithm change, contacts the user deleted would quietly come back
        // The list growing because of this also counts as a change: it must be saved. Otherwise, once the process restarts and the notification key changes again, the earlier id no longer matches and the deleted ones come back
        var carried = false
        if (strategy != ContactIdStrategy.KeyAndTitle) events.forEachIndexed { i, e ->
            val now = ids[i]?.id ?: return@forEachIndexed
            if (now in blocked) return@forEachIndexed
            // There is already a contact on the current id (switched over from the entry the user kept, or newly recorded after the notification key changed): don't carry it over. If carried, it would be both in the list
            // and in the contacts: it would stay on the page but never change again, with no explanation. If the user doesn't want it, they can delete it again; this time it is recorded by conversation name, which holds even when the key changes
            if (now in contacts) return@forEachIndexed
            val before = ContactIdentity.of(e.packageName, e.key, e.title, ContactIdStrategy.KeyAndTitle)?.id
            // Replace with the current id rather than adding another: the old one will no longer be used (the current id holds even when the notification key changes); keeping both
            // would make one deletion take two places in the list, and when the list is full, each switch would push out another deletion that hasn't been switched yet
            if (before != null && before in blocked) { blocked.remove(before); block(now); carried = true }
        }
        // The display name uses the latest one this conversation can give in this batch; if none, keep the old one; one that can't give a name the first time it is seen is not recorded
        fun nameOf(id: String): String? = events.indices.filter { ids[it]?.id == id }.sortedBy { events[it].postedAtMs }
            .mapNotNull { ids[it]?.name }.lastOrNull()
        val dropped = LinkedHashMap<ContactDrop, Int>()
        fun drop(d: ContactDrop) { dropped[d] = (dropped[d] ?: 0) + 1 }
        // For each identity in this round, the notifications (indices) that cite it, and the types and relationships voted for
        class Cite {
            val cited = LinkedHashSet<Int>()
            val types = LinkedHashSet<ContactType>()
            val relations = LinkedHashSet<ContactRelation>()
        }
        val cites = LinkedHashMap<String, Cite>()
        var accepted = 0
        for (s in signals) {
            val cited = s.events.distinct().filter { it in events.indices }
            val relation = if (!allowSensitive && s.relation == ContactRelation.Partner) ContactRelation.Unknown else s.relation
            var used = false
            for ((id, idx) in cited.groupBy { ids[it]?.id }) {
                if (id == null) { drop(ContactDrop.NoIdentity); continue }
                if (id in blocked) { drop(ContactDrop.Blocked); continue }
                if (id !in contacts && nameOf(id) == null) { drop(ContactDrop.NoIdentity); continue }
                val c = cites.getOrPut(id) { Cite() }
                c.cited += idx
                // Group or person: when how the notification is written makes it clear (all cited ones agree), follow that and ignore the model; only when unclear use what the model gave
                c.types += knownType(idx.map { events[it].group }) ?: s.type
                c.relations += relation
                used = true
            }
            if (used) accepted++
        }
        var changed = false
        for ((id, cite) in cites) {
            val name = nameOf(id)
            val first = cite.cited.minOf { events[it].postedAtMs }.coerceAtMost(nowMs)
            val seen = cite.cited.maxOf { events[it].postedAtMs }.coerceAtMost(nowMs)
            val day = listOf(TopicPool.dayOf(seen, zone))
            val c = contacts[id] ?: ObservedContact(id, events[cite.cited.first()].packageName, name!!, firstSeenMs = first, lastSeenMs = seen)
            contacts[id] = c.copy(
                name = name ?: c.name,
                firstSeenMs = minOf(c.firstSeenMs, first),
                lastSeenMs = maxOf(c.lastSeenMs, seen),
                days = addDays(c.days, day),
                typeVotes = cite.types.fold(c.typeVotes) { votes, type -> vote(votes, type, day) },
                relationVotes = cite.relations.fold(c.relationVotes) { votes, relation -> vote(votes, relation, day) },
            )
            changed = true
        }
        // Link topics to contacts: for notifications in this batch belonging to a contact (currently in the pool), the topics they were sorted into
        for ((i, topicIds) in topicsByEvent) {
            val id = ids.getOrNull(i)?.id ?: continue
            val c = contacts[id] ?: continue
            val next = (c.topics - topicIds + topicIds).takeLast(LearnTuning.CONTACT_TOPICS)
            if (next != c.topics) { contacts[id] = c.copy(topics = next); changed = true }
        }
        return Applied(accepted, dropped, changed || carried)
    }

    /**
     * Tidy up: remove links pointing to topics that no longer exist (not checked when [liveTopics] is null: the topic pool couldn't be read); drop those with retention below [LearnTuning.FORGET_BELOW] (except ones whose relationship the user set);
     * above [LearnTuning.CONTACT_CAP], drop those with the lowest strength × retention (again not ones whose relationship the user set). Returns true if anything changed.
     */
    fun maintain(nowMs: Long, liveTopics: Set<String>?): Boolean {
        var changed = liveTopics != null && forgetTopicsWhere { it !in liveTopics }
        val auto = contacts.values.filter { it.userRelation == null }
        auto.filter { it.retention(nowMs) < LearnTuning.FORGET_BELOW }.forEach { contacts.remove(it.id); changed = true }
        if (contacts.size > LearnTuning.CONTACT_CAP) {
            contacts.values.filter { it.userRelation == null }.sortedBy { it.score(nowMs) }
                .take(contacts.size - LearnTuning.CONTACT_CAP).forEach { contacts.remove(it.id); changed = true }
        }
        return changed
    }

    /** The user merged topic [from] into [into]: links to it now point to the other one (keeping their position; when both were linked, only one is kept). Returns true if anything changed. */
    fun remapTopic(from: String, into: String): Boolean {
        var changed = false
        for (c in contacts.values.toList()) {
            if (from !in c.topics) continue
            contacts[c.id] = c.copy(topics = c.topics.map { if (it == from) into else it }.distinct())
            changed = true
        }
        return changed
    }

    /** A topic was deleted: contacts no longer link to it. Returns true if anything changed. */
    fun forgetTopics(ids: Set<String>): Boolean = ids.isNotEmpty() && forgetTopicsWhere { it in ids }

    private fun forgetTopicsWhere(gone: (String) -> Boolean): Boolean {
        var changed = false
        for (c in contacts.values.toList()) {
            if (c.topics.none(gone)) continue
            contacts[c.id] = c.copy(topics = c.topics.filterNot(gone))
            changed = true
        }
        return changed
    }

    /** The user sets the relationship; null hands it back to guessing by votes. */
    fun setRelation(id: String, relation: ContactRelation?): Boolean {
        val c = contacts[id] ?: return false
        if (c.userRelation == relation) return false
        contacts[id] = c.copy(userRelation = relation)
        return true
    }

    /**
     * The user deletes one: the same conversation is not recorded again afterwards (only the id is recorded). When the deleted one was stored by the earlier algorithm (redoing a deletion that wasn't saved before),
     * the id it should have under the current algorithm is recorded too—entries with the same name will next be merged into one ([adoptIdentities]), and it must not come back through the algorithm change.
     */
    fun delete(id: String, strategy: ContactIdStrategy = LearnTuning.CONTACT_ID): Boolean {
        val c = contacts.remove(id) ?: return false
        block(id)
        if (fromAnOlderStrategy(id)) ContactIdentity.ofStored(c.packageName, c.name, strategy)?.let(::block)
        return true
    }

    /**
     * Redo a remembered deletion ([id] is the contact deleted back then): if it is still there, delete as usual; if not, still record [id] in "do not record again".
     * It can be missing: after earlier entries were switched to current identities ([adoptIdentities]) it wasn't saved, the user then deleted the switched entry, which also wasn't saved,
     * and the process died—the next read gets the file from before the switch, which lacks this id. If it were just skipped, the next identity switch would bring the deleted one back.
     * Returns true if anything changed.
     */
    fun forget(id: String, strategy: ContactIdStrategy = LearnTuning.CONTACT_ID): Boolean {
        if (delete(id, strategy)) return true
        if (id in blocked) return false
        block(id)
        return true
    }

    private fun block(id: String) {
        blocked.remove(id)
        blocked += id
        while (blocked.size > LearnTuning.CONTACT_BLOCKED_CAP) blocked.remove(blocked.first())
    }

    /**
     * Switch contacts stored by the earlier algorithm (with the notification key) to the current identity ([strategy], conversation name only): entries with the same name in the same app merge into one.
     * Earlier, the same group got one more stored entry each time its notification key changed; this merges them back. Entries whose current identity can't be computed (empty name) are left as is until they fade out.
     * When merging: days seen and type and relationship votes take the union; name and user-set relationship come from the entry seen most recently, or the other one if it has none set;
     * linked topics are all kept (the most recent ones when over the limit). Entries whose current identity is in "do not record again" are not kept.
     * Does nothing when all are already current identities. Returns true if anything changed. Call after redoing remembered deletions (those deletions recorded the earlier ids).
     */
    fun adoptIdentities(strategy: ContactIdStrategy = LearnTuning.CONTACT_ID): Boolean {
        if (strategy != ContactIdStrategy.Title || contacts.keys.none(::fromAnOlderStrategy)) return false
        val out = LinkedHashMap<String, ObservedContact>()
        for (c in contacts.values) {
            val id = if (fromAnOlderStrategy(c.id)) ContactIdentity.ofStored(c.packageName, c.name, strategy) ?: c.id else c.id
            if (id in blocked) continue
            val moved = if (id == c.id) c else c.copy(id = id)
            out[id] = out[id]?.let { merge(it, moved) } ?: moved
        }
        contacts.clear()
        contacts.putAll(out)
        return true
    }

    /** Allow deleted contacts again (all at once). */
    fun allowAgain(): Boolean {
        if (blocked.isEmpty()) return false
        blocked.clear()
        return true
    }

    /** Clear everything: a fresh start, not recorded in "do not record again". */
    fun clear(): Boolean {
        if (contacts.isEmpty()) return false
        contacts.clear()
        return true
    }

    /** Clear those of one app: likewise not recorded in "do not record again". */
    fun clearApp(packageName: String): Boolean = contacts.values.removeAll { it.packageName == packageName }

    /**
     * "Sensitive inferences" turned off with delete chosen: remove "Partner" votes (ones the user set are left alone; that isn't an inference). Returns true if anything changed.
     */
    fun deleteSensitive(): Boolean {
        var changed = false
        for (c in contacts.values.toList()) {
            if (ContactRelation.Partner !in c.relationVotes) continue
            contacts[c.id] = c.copy(relationVotes = c.relationVotes - ContactRelation.Partner)
            changed = true
        }
        return changed
    }

    companion object {
        /** The type when all the notifications say group (or all say private chat); null if any is unclear or they disagree. */
        private fun knownType(groups: List<Boolean?>): ContactType? = when {
            groups.isEmpty() || groups.any { it == null } -> null
            groups.all { it == true } -> ContactType.Group
            groups.none { it == true } -> ContactType.Person
            else -> null
        }

        // An id given by the earlier algorithm (key plus title, the only one used in released versions): its letter plus a hex hash. Compared character by character, without a regex
        private fun fromAnOlderStrategy(id: String): Boolean {
            val prefix = ContactIdStrategy.KeyAndTitle.prefix
            return id.length == prefix.length + NoticeDedup.ID_HEX && id.startsWith(prefix) &&
                id.drop(prefix.length).all { it in '0'..'9' || it in 'a'..'f' }
        }

        /** Two entries are really the same contact: merge into one (rules in [adoptIdentities]). id and app come from [a]. */
        private fun merge(a: ObservedContact, b: ObservedContact): ObservedContact {
            val (older, newer) = if (b.lastSeenMs >= a.lastSeenMs) a to b else b to a
            fun <K> votes(x: Map<K, List<Long>>, y: Map<K, List<Long>>): Map<K, List<Long>> =
                (x.keys + y.keys).associateWith { addDays(x[it].orEmpty(), y[it].orEmpty()) }
            return a.copy(
                name = newer.name,
                firstSeenMs = minOf(a.firstSeenMs, b.firstSeenMs),
                lastSeenMs = maxOf(a.lastSeenMs, b.lastSeenMs),
                typeVotes = votes(a.typeVotes, b.typeVotes),
                relationVotes = votes(a.relationVotes, b.relationVotes),
                days = addDays(a.days, b.days),
                // Keep the most recent when over the limit: topics linked on both sides take their position from the newer entry (the same rule as when links are normally refreshed)
                topics = (older.topics - newer.topics.toSet() + newer.topics).distinct().takeLast(LearnTuning.CONTACT_TOPICS),
                userRelation = newer.userRelation ?: older.userRelation,
            )
        }

        private fun addDays(old: List<Long>, days: List<Long>): List<Long> =
            (old + days).toSortedSet().toList().takeLast(LearnTuning.CONTACT_DAYS)

        /** One vote per value per day: the votes are the days voted. */
        private fun <T> vote(votes: Map<T, List<Long>>, value: T, days: List<Long>): Map<T, List<Long>> {
            val out = LinkedHashMap(votes)
            out[value] = addDays(votes[value].orEmpty(), days)
            return out
        }
    }
}
