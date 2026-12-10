// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.proactive

import android.service.notification.NotificationListenerService
import com.wangzan101.mika.core.proactive.ContactPool
import com.wangzan101.mika.core.proactive.ContactPoolData
import com.wangzan101.mika.core.proactive.DayDigest
import com.wangzan101.mika.core.proactive.DigestData
import com.wangzan101.mika.core.proactive.DigestNote
import com.wangzan101.mika.core.proactive.DigestPool
import com.wangzan101.mika.core.proactive.LearnBuffer
import com.wangzan101.mika.core.proactive.LearnOutcome
import com.wangzan101.mika.core.proactive.LearnTuning
import com.wangzan101.mika.core.proactive.NoticeJournal
import com.wangzan101.mika.core.proactive.NoticeJournalData
import com.wangzan101.mika.core.proactive.SpanDigest
import com.wangzan101.mika.core.proactive.SpanKind
import com.wangzan101.mika.core.proactive.NoticeMessage
import com.wangzan101.mika.core.proactive.NoticeRecord
import com.wangzan101.mika.core.proactive.ObservedTopic
import com.wangzan101.mika.core.proactive.TopicPool
import com.wangzan101.mika.core.proactive.TriageConsent
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Scheduling for "learn from notifications". Like [TriageRunner] it runs on the serial coroutine of [ProactiveRuntime], and is alive only while watching ([watch]).
 *
 * Power saving: no timers and no polling at all. It only takes a look ([evaluate]) when something happens: the buffer changed (one notification accepted), the lock state changed,
 * [TriageHooks.busy] changed, or the switch/approval/budget/apps not to learn from changed ([poke]). "The oldest one is over 30 minutes old" is also only checked at those moments.
 * When locked, the request in flight is cancelled and that batch stays waiting to be learned.
 * Only one batch at a time, and a batch holds only one app, at most 12 notifications. After a batch fails to be learned (one failure recorded) it holds for a while before the next batch, longer the more failures in a row
 * ([LearnTuning.FAILURE_HOLD_MS]): otherwise, once the model has a problem, every due app would send batch after batch and fail. When the hold ends it also waits for the next event before looking.
 * The batch itself: if the model returns an error, times out or the reply can't be understood, drop it without retrying (learning is just gathering statistics anyway); if the model couldn't be reached at all (the model is only on the home network,
 * the user is out, and so on) keep it and send once it can be reached. Budget used up: stop quietly, keep the events, send nothing more that day (only recounted if the budget is changed).
 * The log ([log]) only records categories and counts, never notification text or topic names.
 *
 * Contacts and relationships ride on the same request (when contacts can be read, the request says the model may return them); no separate request. When applying the result, identities are computed from this batch's events (titles still present)
 * and then linked to topics; after that the titles and bodies are cleared as before.
 *
 * Switches and what is stored: [on] is the master switch, [digest] is "Daily digest". Turning either off only stops accepting and sending, and deletes the notification text;
 * what was already learned (topics, contacts, segment digest lines, digests at each level) stays until the user deletes it or it expires. So the clear, delete and expire paths
 * still run while the switches are off; don't assume "off means nothing is stored".
 */
internal class LearnRunner(
    internal val hooks: TriageHooks,
    internal val on: () -> Boolean,
    internal val consent: () -> TriageConsent?,
    internal val budgetLimit: () -> Long,
    internal val language: () -> String,
    /**
     * Whether this app can be learned from right now: it is selected and not set to "don't learn from it". Only used to decide whether to accept and send;
     * not used to delete what is stored (when the list can't be read every app is "ineligible", which is not the user's choice); deletion is done by name through [forgetApps].
     */
    internal val eligible: (String) -> Boolean,
    /**
     * "App access" can't be read: we don't know which apps are off limits, so everything stops: nothing accepted, nothing sent, nothing carried into tasks; nothing gathered is deleted either,
     * and work carries on once it can be read. (Not merged into [on] and [eligible]: when those are false, the text is deleted and the events waiting to be learned are cleared.)
     */
    internal val suspended: () -> Boolean = { false },
    /** The request slot shared with triage (one background request at a time); if not given, it gets one of its own. */
    internal val slot: RequestSlot = RequestSlot(),
    /** Whether "Sensitive inferences" is on (off by default). */
    internal val sensitive: () -> Boolean,
    internal val store: TopicPoolStore,
    internal val contactStore: ContactPoolStore = NoContacts,
    internal val purges: LearnPurges = MemoryPurges(),
    /** Whether "Daily digest" is on (off by default): only then is notification text recorded in the journal and saved to disk. */
    internal val digest: () -> Boolean = { false },
    internal val journalStore: NoticeJournalStore = NoJournal,
    internal val digestStore: DigestStore = NoDigest,
    /** The app's name (read from the system by package name): used in the daily digest input so the model can say "in WeChat". */
    internal val appLabel: (String) -> String = { it },
    internal val clock: () -> Long = System::currentTimeMillis,
    internal val zone: () -> ZoneId = ZoneId::systemDefault,
    internal val log: (String) -> Unit = {},
) {
    internal val buffer = LearnBuffer()
    internal var pool: TopicPool? = null
    internal var contactPool: ContactPool? = null
    internal val feed = HashMap<String, LearnFeed>()
    internal var lastDistilledAtMs: Long? = null
    internal var budgetOutDay: Long? = null
    /** How many batches in a row failed to be learned, and how long we hold because of it (see [held]). */
    internal var failures = 0
    internal var holdUntilMs = 0L
    /** Redone deletions already applied in memory but not yet saved (see [purge]): crossed off the remembered ones the moment they are saved. */
    internal var topicPurgesApplied: Set<String> = emptySet()
    /** Ids of the topics in the file (recorded when read and on every save): extra ones in memory (just learned, not saved yet) are not in it. */
    internal var savedTopics: Set<String> = emptySet()
    internal var contactPurgesApplied: Set<String> = emptySet()
    internal var digestPurgesApplied: Set<String> = emptySet()
    internal var journalPurgesApplied: Set<String> = emptySet()
    /**
     * The digests failed to save last time: memory is newer than the file. Save them before sending another segment, daily, weekly or monthly digest request,
     * and if they still can't be saved don't send: the result couldn't be kept, so sending would just waste a model call.
     */
    internal var digestUnsaved = false
    /** The notification journal: read when first needed ([loadedJournal]); [journalUnsaved] is the number of changes not yet saved to disk. */
    internal var journal: NoticeJournal? = null
    internal var journalUnsaved = 0
    /** Lines gathered by segment digests: read when first needed ([loadedDigest]). */
    internal var digestPool: DigestPool? = null
    /** Which app the segment-digest batch in flight belongs to (null when none is in flight); it shares [inFlight] with the topic-learning batch, one at a time. */
    internal var notesApp: String? = null
    /** Which day the daily digest being made is for (null when none is being made); it also occupies [inFlight]. */
    internal var dayInFlight: Long? = null
    /** The user tapped "Sum up today so far" and it isn't done yet. */
    internal var todayWanted = false
    /** How many times each day's daily digest has been tried in this process (so we don't keep trying when the reply can never be understood). */
    internal val dayTries = HashMap<Long, Int>()
    /**
     * How many times the "so far" one (automatic or user-requested) has failed in this process, counted separately: it can't count toward [dayTries],
     * or else, if today's automatic attempts all came back unreadable, tomorrow the complete one for today would not be tried, and the days after it would wait behind it too.
     */
    internal val partialTries = HashMap<Long, Int>()
    internal val daysFlow = MutableStateFlow<List<DayDigest>>(emptyList())
    /** The daily digest of each day, newest first. */
    val digestDays: StateFlow<List<DayDigest>> = daysFlow.asStateFlow()
    /** Which week (month) the weekly (monthly) digest being made is for (null when none is being made); it also occupies [inFlight]. */
    internal var spanInFlight: Pair<SpanKind, Long>? = null
    /** The user tapped "Sum up this week (month) so far" and it isn't done yet. */
    internal var weekWanted = false
    internal var monthWanted = false
    /** How many times each week's and month's digest has been tried in this process. */
    internal val spanTries = HashMap<Pair<SpanKind, Long>, Int>()
    internal val weeksFlow = MutableStateFlow<List<SpanDigest>>(emptyList())
    internal val monthsFlow = MutableStateFlow<List<SpanDigest>>(emptyList())
    /** The weekly digest of each week and the monthly digest of each month, newest first. */
    val digestWeeks: StateFlow<List<SpanDigest>> = weeksFlow.asStateFlow()
    val digestMonths: StateFlow<List<SpanDigest>> = monthsFlow.asStateFlow()
    internal val removedFlow = MutableStateFlow<Set<Pair<SpanKind, Long>>>(emptySet())
    /** Weekly (monthly) digests the user deleted, which are no longer made automatically. */
    val digestRemoved: StateFlow<Set<Pair<SpanKind, Long>>> = removedFlow.asStateFlow()
    internal val removedDaysFlow = MutableStateFlow<Set<Long>>(emptySet())
    /** The days whose daily digest the user deleted (epoch days): they won't be made automatically again, and the page has to say so. */
    val digestRemovedDays: StateFlow<Set<Long>> = removedDaysFlow.asStateFlow()
    internal val topicsBlockedFlow = MutableStateFlow(0)
    /** How many topics are no longer recorded after the user deleted them. */
    val topicsBlocked: StateFlow<Int> = topicsBlockedFlow.asStateFlow()
    internal val notesFlow = MutableStateFlow<List<DigestNote>>(emptyList())
    /** The gathered segment digests (empty while "Daily digest" is off or not read yet). */
    val digestNotes: StateFlow<List<DigestNote>> = notesFlow.asStateFlow()
    internal var status = LearnStatus.Off

    internal val mutable = MutableStateFlow(LearnState())
    val state: StateFlow<LearnState> = mutable.asStateFlow()
    internal val topicsFlow = MutableStateFlow<List<ObservedTopic>>(emptyList())
    /** The topic pool as it is now; empty before the page is opened ([open]) or when it can't be read. */
    val topics: StateFlow<List<ObservedTopic>> = topicsFlow.asStateFlow()
    internal val contactsFlow = MutableStateFlow(ContactsView())
    /** The contacts as they are now; empty before the page is opened or when they can't be read. */
    val contactsView: StateFlow<ContactsView> = contactsFlow.asStateFlow()

    internal var host: CoroutineScope? = null
    internal var readLocked: () -> Boolean = { true }
    internal var inFlight: Job? = null

    internal val requestActive: Boolean get() = inFlight?.isActive == true

    suspend fun watch(locked: StateFlow<Boolean>, readLocked: () -> Boolean) {
        var mine: CoroutineScope? = null
        try {
            coroutineScope {
                mine = this
                inFlight?.cancel()
                inFlight = null
                slot.release(this@LearnRunner)
                slot.listen(this@LearnRunner) { evaluate() }
                // Also clear the "whose request is in flight" left from the previous watch: if kept, another request sent this time would be taken for it and wrongly cancelled
                notesApp = null
                dayInFlight = null
                spanInFlight = null
                buffer.abort()
                host = this
                this@LearnRunner.readLocked = readLocked
                launch { buffer.state.collect { evaluate() } }
                launch { locked.collect { evaluate() } }
                // The notification journal has no timer: on every lock and unlock, delete what has expired and save what is unsaved (the process is most likely reclaimed by the system after the screen locks)
                launch { locked.collect { tendJournal() } }
                launch { hooks.busy.collect { evaluate() } }
                awaitCancellation()
            }
        } finally {
            if (host === mine) {
                host = null
                inFlight = null
                notesApp = null
                dayInFlight = null
                spanInFlight = null
                // No longer watching (fully exiting): save what is unsaved in the journal
                if (on() && digest()) saveJournal()
                buffer.abort()
                publish(if (on()) LearnStatus.Paused else LearnStatus.Off)
                slot.unlisten(this)
                slot.release(this)
                slot.wakeOthers(this)
            }
        }
    }

    /**
     * The inbox accepted a notification (already cleaned, filtered, deduplicated). Not accepted while the master switch is off or this app isn't learned from; also not accepted while the user hasn't yet approved sending notifications to the model:
     * without approval nothing is gathered for learning and no text is persisted to disk (when the master switch is on but no model is configured, waiting for the user to confirm).
     * If it was approved and only the provider or model changed and is waiting to be confirmed again, accept as usual: learning carries on after confirmation.
     */
    fun capture(record: NoticeRecord, newMessages: List<NoticeMessage> = emptyList()) {
        if (!on() || suspended() || consent() == null || !eligible(record.packageName)) return
        // The notification journal only takes what learning takes, and only while "Daily digest" is on
        if (digest()) record(record)
        if (buffer.capture(record, newMessages)) bump(record.packageName) { it.copy(captured = it.captured + 1) }
    }

    /**
     * This notification key is really a status display that is reposted over and over (navigation prompts and the like, see [LiveUpdates]): drop the ones accepted since [sinceMs] (this stretch of reposts)
     * that haven't been learned yet, and drop them from the notification text too. Earlier ones on the same key are left alone; many apps share one notification key for all their pushes.
     */
    fun dropLive(key: String, packageName: String, sinceMs: Long) {
        // The request in flight may contain these: the batch writing a segment digest for this app, or this key's events from this stretch in the topic-learning batch.
        // Cancel it (same as when clearing an app): otherwise, when the reply comes back, the lines written from them and the topics learned from them would still be saved.
        // After cancelling, the topic-learning batch goes back to waiting to be learned, and these events are removed from it below (otherwise a lock screen or similar cancelling again would send them out once more); the rest are sent again as usual
        val stopped = notesApp == packageName || buffer.sending().any { it.key == key && it.postedAtMs >= sinceMs }
        if (stopped) stopRequest()
        buffer.forgetKey(key, sinceMs)
        if (on() && digest()) {
            // In the notification text: record it first, the same as deleting by app (see [LearnPurges.journalPurges]). If it can't be read now, or was removed but not saved,
            // redo it once it can be read; otherwise they still count as not learned and the next segment digest sends them to the model again
            val keyId = com.wangzan101.mika.core.proactive.NoticeDedup.idOf(key)
            val mark = MARK_KEY + keyId + KEY_SINCE + sinceMs
            val j = loadedJournal()
            if (j == null) {
                purges.journalPurges = purges.journalPurges + mark
            } else if (j.removeKey(keyId, sinceMs, sinceMs + LIVE_WINDOW_MS)) {
                purges.journalPurges = purges.journalPurges + mark
                journalPurgesApplied = journalPurgesApplied + mark
                saveJournal()
            }
        }
        if (stopped && host != null) evaluate()
    }

    /** A remembered "remove this notification key's stretch": the key's hash and since when; null if it isn't this kind of mark or is malformed. */
    internal fun keyIn(mark: String): Pair<String, Long>? {
        if (!mark.startsWith(MARK_KEY)) return null
        val parts = mark.removePrefix(MARK_KEY).split(KEY_SINCE)
        val since = parts.getOrNull(1)?.toLongOrNull()
        return if (parts.size == 2 && parts[0].isNotEmpty() && since != null) parts[0] to since else null
    }

    /** Record into the notification journal; save once [JOURNAL_FLUSH_EVERY] unsaved segments have gathered (if the process dies between two saves, at most that many segments are lost, or those since the last lock). */
    internal fun record(record: NoticeRecord) {
        val j = loadedJournal() ?: return
        val added = j.add(record)
        if (added == 0) return
        journalUnsaved += added
        if (journalUnsaved >= JOURNAL_FLUSH_EVERY) saveJournal() else publish(status)
    }

    /** The system says this notification was removed: record opens and dismissals; "Clear all" says nothing. If it was already learned, add it to the topic it was assigned to. */
    fun removed(key: String, reason: Int) {
        val outcome = outcomeOf(reason)
        val late = buffer.outcome(key, outcome)
        if (late.isEmpty()) return
        val p = loadedPool() ?: return
        if (p.addOutcome(late, outcome, allowSensitive = sensitive())) save(p)
    }

    /**
     * These apps are no longer learned from (the user unchecked them, set them to "Low", or blocked them in "App access"): remove their stored notification text, their segment digest lines,
     * and the lines in every digest level that were based on them; topics and contacts stay (to delete those, use "Clear what came from it"). Done even while the master switch is off.
     * Delete by name, not "delete everything that doesn't qualify now": when the list of apps to read can't be read, no app qualifies, and that would wipe everything gathered.
     * If the digests can't be read right now, record it and redo it once they can. Call on the serial coroutine.
     */
    fun forgetApps(packages: Set<String>) {
        if (packages.isNotEmpty()) {
            if (on() && digest()) journalRemove(packages)
            // The daily (weekly, monthly) digest being made may contain lines from the app just removed: cancel it, then redo it from what remains
            digestRemove(packages, stopRequests = true)
        }
        poke()
    }

    /** The switch, approval, budget or apps not to learn from changed: drop events of apps no longer accepted, stop in-flight requests that should stop, and look again. Call on the serial coroutine. */
    fun poke() {
        val sending = buffer.sending().firstOrNull()?.packageName
        if (sending != null && (!on() || !eligible(sending))) stopRequest()
        notesApp?.let { if (!on() || !digest() || !eligible(it)) stopRequest() }
        if ((dayInFlight != null || spanInFlight != null) && (!on() || !digest())) stopRequest()
        buffer.purge(eligible)
        // Notification text: delete it all once the master switch or "Daily digest" is off. Lines already learned and the digests at each level are not deleted with the switches;
        // when an app is no longer learned from, forgetApps removes what it stored by name; here we don't delete by whether things qualify
        if (!on() || !digest()) dropJournal()
        if (host != null) evaluate() else publish(if (on()) LearnStatus.Paused else LearnStatus.Off)
    }

    fun budgetChanged() {
        budgetOutDay = null
        poke()
    }

    /**
     * Turning Proactive off: cancel requests, clear unprocessed events, notification text and counters. What was already learned (topics, contacts, lines, digests at each level) is left alone
     * for the user to delete.
     */
    fun clear() {
        stopRequest()
        buffer.clear()
        dropJournal()
        todayWanted = false
        weekWanted = false
        monthWanted = false
        feed.clear()
        lastDistilledAtMs = null
        failures = 0
        holdUntilMs = 0L
        publish(if (on()) LearnStatus.Paused else LearnStatus.Off)
    }

    // ---- Actions on the page (call on the serial coroutine) ----

    /**
     * When the page opens: read the topic pool and contacts and tidy them up (drop the faded ones, remove links to topics that are gone); save if anything changed.
     * Also stop holding after a failure (the user is looking at this page, most likely having just changed a setting to see the result): retry anything due once, and if it fails again keep lengthening the hold as usual.
     */
    fun open() {
        holdUntilMs = 0L
        val p = loadedPool()
        if (p != null) {
            val dropped = p.maintain(clock())
            if (dropped.isNotEmpty()) {
                buffer.forgetTopics(dropped)
                save(p)
            } else {
                topicsFlow.value = p.all()
        topicsBlockedFlow.value = p.blockedCount
            }
        }
        loadedContacts()?.let { c -> if (c.maintain(clock(), p?.all()?.map { it.id }?.toSet())) saveContacts(c) }
        // Expired digests are deleted whether or not the switch is on (while off, things are kept and the retention period still runs)
        freshDigest()
        // Also read the notification text: "Clear what came from it" on the page has to list apps that only have text and nothing learned yet (when not watching, it hasn't been read yet)
        if (on() && digest()) loadedJournal()
        if (p == null) publish(LearnStatus.StoreUnavailable) else if (host != null) evaluate()
    }

    companion object {
        /** The entry in the remembered deletions that means "sensitive"; everything not starting with a colon is a package name (package names never contain colons). */
        const val PURGE_SENSITIVE = ":sensitive"
        /** A remembered single deletion: followed by an ID (topic, contact, one segment digest line) or an epoch day (the first day of the day's, week's or month's digest). */
        /** A remembered "clear all": the whole thing wasn't deleted (couldn't be saved, and the file couldn't be deleted either); once it can be read, everything in it is cleared. */
        internal const val MARK_ALL = ":all"
        internal const val MARK_TOPIC = ":topic:"
        internal const val MARK_CONTACT = ":contact:"
        /** In the notification text: the segments of a notification key during a stretch. Followed by the key's hash, [KEY_SINCE], and since when (milliseconds). */
        internal const val MARK_KEY = ":key:"
        internal const val KEY_SINCE = "@"
        /** How long a stretch is: the window looked back over when recognising a status display. */
        internal const val LIVE_WINDOW_MS = com.wangzan101.mika.core.proactive.LiveUpdates.WINDOW_MS
        /** A merge: followed by the merged-away topic id, [MERGE_INTO], and the topic id merged into. May be recorded for both topics and contacts. */
        internal const val MARK_MERGE = ":merge:"
        internal const val MERGE_INTO = ">"
        internal const val MARK_NOTE = ":note:"
        internal const val MARK_DAY = ":day:"
        internal const val MARK_WEEK = ":week:"
        internal const val MARK_MONTH = ":month:"

        /** Used when contacts aren't recorded (tests, or no store given): always reads as empty, and nothing saved is kept. */
        internal object NoContacts : ContactPoolStore {
            override fun load() = ContactPoolData()
            override fun save(data: ContactPoolData) {}
            override fun dropBroken() {}
            override fun wipe() {}
        }

        /** The most topics and contacts in the section carried into tasks (taken by strength; the whole section also has a token limit). */
        /** The most "nothing to sum up" weekly (monthly) digests recorded directly in a row at one time (a guard against a bug that keeps it spinning). */
        internal const val AUTO_SPANS_MAX = 64
        const val OBSERVED_TOPICS = 40
        const val OBSERVED_PEOPLE = 20

        /** Save the notification journal once this many unsaved segments have gathered. */
        const val JOURNAL_FLUSH_EVERY = 20

        /** Used when the daily digest isn't stored (tests, or no store given). */
        internal object NoDigest : DigestStore {
            override fun load() = DigestData()
            override fun save(data: DigestData) {}
            override fun wipe() {}
        }

        /** Used when the notification journal isn't stored (tests, or no store given). */
        internal object NoJournal : NoticeJournalStore {
            override fun load(): NoticeJournalData? = null
            override fun save(data: NoticeJournalData) {}
            override fun wipe() {}
        }

        /** Kept only in memory (for tests; production uses [ProactivePrefs]). */
        internal class MemoryPurges : LearnPurges {
            override var topicPurges: Set<String> = emptySet()
            override var contactPurges: Set<String> = emptySet()
            override var digestPurges: Set<String> = emptySet()
            override var journalPurges: Set<String> = emptySet()
        }

        /** System removal reason -> what the user did. Only opening and dismissing it individually count; "Clear all" and anything else say nothing. */
        fun outcomeOf(reason: Int): LearnOutcome = when (reason) {
            NotificationListenerService.REASON_CLICK -> LearnOutcome.Opened
            NotificationListenerService.REASON_CANCEL -> LearnOutcome.Dismissed
            else -> LearnOutcome.None
        }
    }
}
