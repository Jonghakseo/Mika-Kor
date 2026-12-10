// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.proactive

import android.content.SharedPreferences
import com.wangzan101.mika.core.proactive.TriageConsent

/**
 * Proactive's few small pieces of state: when the feature was turned on, the last lock time, the dedup table (only hashes of notification keys and times, no notification content and no raw keys),
 * the provider ID and model name the user approved; the sub-switches and each app's source level; deletions of learned data not yet persisted ([LearnPurges]:
 * package names, the "sensitive" marker, and the individually deleted ones: random IDs of topics and lines, the dates of days, weeks and months, contacts' identity IDs.
 * A contact's identity ID is a hash computed from the app and conversation name, the same kind of thing as the notification key hashes in the dedup table: it does not contain the name itself, but it is not random);
 * which conversation is today's notice conversation (conversation ID and day). The inbox and triage results are not persisted;
 * notification text is written into that conversation only when the user opens a notice (see [NoticeTalks]), not here.
 */
class ProactivePrefs(private val prefs: SharedPreferences) : LearnPurges, AllowRevokes {
    var enabledAtMs: Long
        get() = prefs.getLong(ENABLED_AT, 0L)
        set(v) { prefs.edit().putLong(ENABLED_AT, v).apply() }

    var lastLockedAtMs: Long
        get() = prefs.getLong(LAST_LOCKED_AT, 0L)
        set(v) { prefs.edit().putLong(LAST_LOCKED_AT, v).apply() }

    var dedup: String?
        get() = prefs.getString(DEDUP, null)
        set(v) { prefs.edit().putString(DEDUP, v).apply() }

    fun clearDedup() { prefs.edit().remove(DEDUP).apply() }

    /**
     * Which provider's which model the user approved sending notification text to (used by both triage and digests); null if never approved, or after the main switch is turned off.
     * Without it nothing is sent.
     */
    var consent: TriageConsent?
        get() {
            val provider = prefs.getString(CONSENT_PROVIDER, null) ?: return null
            val model = prefs.getString(CONSENT_MODEL, null) ?: return null
            return TriageConsent(provider, model)
        }
        set(v) {
            val e = prefs.edit()
            if (v == null) e.remove(CONSENT_PROVIDER).remove(CONSENT_MODEL)
            else e.putString(CONSENT_PROVIDER, v.providerId).putString(CONSENT_MODEL, v.model)
            e.commit()
        }

    /** "Sensitive inferences" (health, finance, religion, politics, sexual orientation); off by default. */
    var learnSensitive: Boolean
        get() = prefs.getBoolean(LEARN_SENSITIVE, false)
        set(v) { prefs.edit().putBoolean(LEARN_SENSITIVE, v).commit() }

    /**
     * "Daily digest": off by default. While on, the notification text of digested apps is stored encrypted on this phone (at most two days, see [NoticeJournalFile]);
     * turning it off deletes the stored text too (lines already digested and the digests at each level stay). It has its own explanation and is not turned on automatically by the main switch's approval.
     */
    var learnDigest: Boolean
        get() = prefs.getBoolean(LEARN_DIGEST, false)
        set(v) { prefs.edit().putBoolean(LEARN_DIGEST, v).commit() }

    /** How far Mika goes (see [com.wangzan101.mika.core.proactive.LearnLevel]); stores its name, defaulting to the most cautious level. */
    var learnLevel: String?
        get() = prefs.getString(LEARN_LEVEL, null)
        set(v) { prefs.edit().putString(LEARN_LEVEL, v).commit() }

    /** Apps whose source level is set to "High" (package names only); "Low" ones are in [learnOptOut], and those in neither are "Medium". */
    var learnHigh: Set<String>
        get() = prefs.getStringSet(LEARN_HIGH, null)?.toSet().orEmpty()
        set(v) { prefs.edit().putStringSet(LEARN_HIGH, HashSet(v)).commit() }

    /** Apps whose source level is "Low" (package names only): their notifications are read, triaged and used for notices, but not digested. Empty by default. */
    var learnOptOut: Set<String>
        get() = prefs.getStringSet(LEARN_OPT_OUT, null)?.toSet().orEmpty()
        set(v) { prefs.edit().putStringSet(LEARN_OPT_OUT, HashSet(v)).commit() }

    /** Today's notice conversation (see [NoticeTalks]): the conversation ID, and which day it was opened (epoch day of the local date). null if never opened. */
    var hintTalk: Pair<String, Long>?
        get() {
            val id = prefs.getString(HINT_TALK_ID, null) ?: return null
            return id to prefs.getLong(HINT_TALK_DAY, Long.MIN_VALUE)
        }
        set(v) {
            val e = prefs.edit()
            if (v == null) e.remove(HINT_TALK_ID).remove(HINT_TALK_DAY) else e.putString(HINT_TALK_ID, v.first).putLong(HINT_TALK_DAY, v.second)
            e.apply()
        }

    /** Deletions and merges on the topic pool not yet done (see [LearnPurges]), in the order recorded. */
    override var topicPurges: Set<String>
        get() = ordered(LEARN_PURGE_TOPICS)
        set(v) { prefs.edit().putOrdered(LEARN_PURGE_TOPICS, v).commit() }

    /** Those on contacts not yet done, in the order recorded. */
    override var contactPurges: Set<String>
        get() = ordered(LEARN_PURGE_CONTACTS)
        set(v) { prefs.edit().putOrdered(LEARN_PURGE_CONTACTS, v).commit() }

    /** Both are persisted at once: if the process dies in between, it never ends up only half recorded. */
    override fun addToTopicsAndContacts(mark: String) {
        prefs.edit()
            .putOrdered(LEARN_PURGE_TOPICS, topicPurges - mark + mark)
            .putOrdered(LEARN_PURGE_CONTACTS, contactPurges - mark + mark)
            .commit()
    }

    /**
     * Read in the order recorded. String sets in preferences don't keep order, so the order is stored separately as a one-per-line string ([key] plus [ORDER]), written together with the set.
     * When the two don't match (an older version that only knew the set changed it later), only the set counts, and the order is lost.
     */
    private fun ordered(key: String): Set<String> {
        val set = prefs.getStringSet(key, null)?.toSet().orEmpty()
        val order = prefs.getString(key + ORDER, null)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty()
        return if (order.size == set.size && order.toSet() == set) LinkedHashSet(order) else set
    }

    private fun SharedPreferences.Editor.putOrdered(key: String, v: Set<String>): SharedPreferences.Editor =
        putStringSet(key, HashSet(v)).putString(key + ORDER, v.joinToString("\n"))

    /** Deletions on lines and on digests at each level not yet persisted (package names, and the markers of individual deletions: line IDs, the dates of days, weeks and months). */
    override var digestPurges: Set<String>
        get() = prefs.getStringSet(LEARN_PURGE_DIGEST, null)?.toSet().orEmpty()
        set(v) { prefs.edit().putStringSet(LEARN_PURGE_DIGEST, HashSet(v)).commit() }

    /** Per-app deletions of notification text not yet persisted (package names). */
    override var journalPurges: Set<String>
        get() = prefs.getStringSet(LEARN_PURGE_JOURNAL, null)?.toSet().orEmpty()
        set(v) { prefs.edit().putStringSet(LEARN_PURGE_JOURNAL, HashSet(v)).commit() }

    /** Apps the user set to "Not read" whose list file was not written (package names only); redone at startup ([AllowEdits.replay]). */
    override var allowRevoked: Set<String>
        get() = prefs.getStringSet(ALLOW_REVOKED, null)?.toSet().orEmpty()
        set(v) { prefs.edit().putStringSet(ALLOW_REVOKED, HashSet(v)).commit() }

    companion object {
        const val FILE = "proactive"
        private const val ENABLED_AT = "enabled_at_ms"
        private const val LAST_LOCKED_AT = "last_locked_at_ms"
        private const val DEDUP = "dedup_v2"
        // The key names only say triage, but what is stored is the one approval shared by triage and digests
        private const val CONSENT_PROVIDER = "triage_consent_provider"
        private const val CONSENT_MODEL = "triage_consent_model"
        private const val LEARN_OPT_OUT = "learn_opt_out"
        private const val LEARN_SENSITIVE = "learn_sensitive"
        private const val LEARN_DIGEST = "learn_digest"
        private const val LEARN_LEVEL = "learn_level"
        private const val LEARN_HIGH = "learn_high"
        private const val LEARN_PURGE_TOPICS = "learn_purge_topics"
        /** The order of the recorded ones (see [ordered]): the key name is the set's key plus this. */
        private const val ORDER = "_order"
        private const val HINT_TALK_ID = "hint_talk_id"
        private const val HINT_TALK_DAY = "hint_talk_day"
        private const val LEARN_PURGE_CONTACTS = "learn_purge_contacts"
        private const val LEARN_PURGE_DIGEST = "learn_purge_digest"
        private const val LEARN_PURGE_JOURNAL = "learn_purge_journal"
        private const val ALLOW_REVOKED = "allow_revoked"
    }
}
