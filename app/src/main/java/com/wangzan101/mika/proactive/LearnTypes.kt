// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.proactive

import com.wangzan101.mika.core.proactive.ContactDrop
import com.wangzan101.mika.core.proactive.ContactPoolData
import com.wangzan101.mika.core.proactive.DigestData
import com.wangzan101.mika.core.proactive.LearnDrop
import com.wangzan101.mika.core.proactive.LearnTuning
import com.wangzan101.mika.core.proactive.NoticeEntry
import com.wangzan101.mika.core.proactive.NoticeJournal
import com.wangzan101.mika.core.proactive.NoticeJournalData
import com.wangzan101.mika.core.proactive.ObservedContact
import com.wangzan101.mika.core.proactive.TopicPoolData

enum class LearnStatus {
    Off,
    /** Learning is on, but Proactive isn't watching (while fully exited). */
    Paused,
    NoModel,
    NeedsConsent,
    /** The "App access" settings can't be read: we don't know which apps are off limits, so we hold; nothing gathered is touched. */
    Suspended,
    Locked,
    /** A task is running; wait for it to finish. */
    Busy,
    BudgetUsedUp,
    /** The topic pool can't be read (keystore briefly unavailable and the like): send nothing, try again the next time something happens. */
    StoreUnavailable,
    /** There is something waiting to be learned, but no app is due yet; or the last batch couldn't be learned and we are holding (see [LearnTuning.FAILURE_HOLD_MS]). */
    Waiting,
    Sending,
    Idle,
}

/**
 * Counters for one app (in memory only, no content at all): how many accepted, learned, batches sent, batches failed, accepted by the model, and dropped by reason;
 * how many contact classifications were accepted and dropped by reason (counted apart from topics).
 */
data class LearnFeed(
    val captured: Int = 0,
    val distilled: Int = 0,
    val batches: Int = 0,
    val failed: Int = 0,
    val accepted: Int = 0,
    val dropped: Map<LearnDrop, Int> = emptyMap(),
    val contactsAccepted: Int = 0,
    val contactDropped: Map<ContactDrop, Int> = emptyMap(),
) {
    val droppedTotal: Int get() = dropped.values.sum()
    val contactDroppedTotal: Int get() = contactDropped.values.sum()
}

/** Contacts as shown on the page: who they are, and how many are "not recorded again" (only the count). */
data class ContactsView(val contacts: List<ObservedContact> = emptyList(), val blocked: Int = 0)

data class LearnState(
    val status: LearnStatus = LearnStatus.Off,
    val buffered: Int = 0,
    val pending: Int = 0,
    val lastDistilledAtMs: Long? = null,
    val feed: Map<String, LearnFeed> = emptyMap(),
    /** How many segments of notification text the journal holds now (0 while "Daily digest" is off). */
    val journal: Int = 0,
    /** Which apps the kept notification text came from (package names only): an app with nothing learned yet must also be clearable on its own, see "Clear what came from it". */
    val journalApps: Set<String> = emptySet(),
)

/** On the page, opening a segment digest line to see which notifications it was written from ([LearnRunner.rawFor]). */
sealed interface RawNotices {
    /** The segments still stored (possibly none: past the retention period, or cleared). */
    data class Found(val entries: List<NoticeEntry>) : RawNotices
    /** The master switch or "Daily digest" is off: the notification text was deleted at that point. */
    data object Off : RawNotices
    /** Can't be read right now (storage or "App access" can't be read). */
    data object Unavailable : RawNotices
}

/**
 * Where the topic pool lives and how it is read and written: [TopicPoolFile] in production, an in-memory one in tests. Read, write and delete errors are all thrown and caught by [LearnRunner].
 */
interface TopicPoolStore {
    fun load(): TopicPoolData
    fun save(data: TopicPoolData)
    /** Delete the old files renamed aside when they couldn't be read: the user deleted something, and those hidden copies may still hold it. */
    fun dropBroken()
    /** Delete everything (the file, the temp file, the old files renamed aside): "Clear everything" works even when it can't be read. */
    fun wipe()
}

/**
 * Where contacts live and how they are read and written: [ContactPoolFile] in production. Kept apart from the topic pool: contacts that can't be read don't hold up topic learning,
 * and contact actions on the page don't wait for the topic pool. The reverse doesn't hold: when the topic pool can't be read, the batch isn't sent (contacts ride on the same request).
 */
interface ContactPoolStore {
    fun load(): ContactPoolData
    fun save(data: ContactPoolData)
    /** Same as [TopicPoolStore.dropBroken]. */
    fun dropBroken()
    /** Same as [TopicPoolStore.wipe]. */
    fun wipe()
}

/**
 * Where the notification journal (notification text, see [NoticeJournal]) lives: [NoticeJournalFile] in production. Null when there is nothing to read; read, write and delete errors are all thrown and caught by [LearnRunner].
 */
interface NoticeJournalStore {
    fun load(): NoticeJournalData?
    fun save(data: NoticeJournalData)
    /** Delete everything; works even when it can't be read. */
    fun wipe()
}

/** Where the lines gathered by the daily digest live: [DigestFile] in production. Empty when there is nothing to read; read, write and delete errors are all thrown and caught by [LearnRunner]. */
interface DigestStore {
    fun load(): DigestData
    fun save(data: DigestData)
    /** Delete everything; works even when it can't be read. */
    fun wipe()
}

/**
 * Deletions not yet persisted to disk: the user asked to delete something (turning off "Sensitive inferences" and choosing to delete, clearing an app's, deleting a single topic or contact, a line, or a day's, week's or month's digest),
 * but that copy couldn't be read at the time, or it was deleted but not saved. Record it: redo it first once it can be read and at the next start, crossing it off only once saved.
 * Without the record, if it was deleted but not saved and the process died, the file would still hold the old data and the deleted things would come back at the next start.
 *
 * Production uses [ProactivePrefs] (still remembered after the process dies). It holds package names (clear this app's) and marks starting with a colon (package names never contain colons):
 * [LearnRunner.PURGE_SENSITIVE], and the single deletions (only IDs and days, no content; topic and line IDs are random,
 * contact IDs are hashes computed from the app and conversation name; the preferences file isn't encrypted, so this entry sits there for a while until saved). Recording this is best effort:
 * if saving to disk fails, storage is most likely full, and then the preferences most likely can't be written either.
 *
 * The topic and contact sets are kept in recorded order (the set's iteration order is the order), and redoing follows that order: for the same topic name,
 * between "delete" and "merge into another" the later one wins, and a merge target must exist before the step that merges into it. Implementations must store the order too.
 */
interface LearnPurges {
    /** Not yet persisted to disk for the topic pool, in recorded order. */
    var topicPurges: Set<String>
    /** Not yet persisted to disk for contacts, in recorded order. */
    var contactPurges: Set<String>

    /**
     * Append the same mark to the end of both the topic and contact sets (a merge changes both). The production implementation ([ProactivePrefs]) persists it in one write:
     * with two writes, a process death in between records only half, and on redo the topics get merged but the contact links don't follow.
     * The default here writes twice (contacts first) and is only for test doubles.
     */
    fun addToTopicsAndContacts(mark: String) {
        contactPurges = contactPurges - mark + mark
        topicPurges = topicPurges - mark + mark
    }
    /** Not yet persisted to disk for segment digest lines and the digests at each level. */
    var digestPurges: Set<String>
    /** Not yet persisted to disk for the notification text: package names of apps whose text is to be removed entirely, and marks for "a notification key's segments during a stretch" (only the key's hash and time). */
    var journalPurges: Set<String>
}
