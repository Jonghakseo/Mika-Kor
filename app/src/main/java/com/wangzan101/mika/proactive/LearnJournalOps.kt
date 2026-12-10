// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.proactive

import com.wangzan101.mika.core.proactive.ContactPool
import com.wangzan101.mika.core.proactive.ContactType
import com.wangzan101.mika.core.proactive.DigestNote
import com.wangzan101.mika.core.proactive.DigestPool
import com.wangzan101.mika.core.proactive.LearnTuning
import com.wangzan101.mika.core.proactive.NoticeJournal
import com.wangzan101.mika.core.proactive.LearnLevel
import com.wangzan101.mika.core.proactive.ObservedContext
import com.wangzan101.mika.core.proactive.SourceTier
import com.wangzan101.mika.core.proactive.NoticeView
import com.wangzan101.mika.core.proactive.SpanKind
import java.time.Instant
import kotlinx.coroutines.CancellationException
import com.wangzan101.mika.proactive.LearnRunner.Companion.MARK_ALL
import com.wangzan101.mika.proactive.LearnRunner.Companion.LIVE_WINDOW_MS
import com.wangzan101.mika.proactive.LearnRunner.Companion.OBSERVED_TOPICS
import com.wangzan101.mika.proactive.LearnRunner.Companion.OBSERVED_PEOPLE

// Learning: reading and writing the notification journal and the raw data observed
/** Read once if not read yet (with no file, start recording from now); null if it can't be read (keystore briefly unavailable, IO), try again next time, and meanwhile nothing is recorded or saved. */
internal fun LearnRunner.loadedJournal(): NoticeJournal? {
    journal?.let { return it }
    return try {
        NoticeJournal(journalStore.load(), clock = clock).also {
            journal = it
            // Remembered per-app deletions not yet persisted to disk (couldn't read at the time, or deleted but not saved): do them now, crossed off only once saved (see saveJournal)
            val pending = purges.journalPurges
            if (pending.isNotEmpty()) {
                it.removePackages { p -> MARK_ALL !in pending && p !in pending }
                // Remembered status displays (see dropLive): remove only that stretch; later normal notifications on the same key are left alone
                for (w in pending) keyIn(w)?.let { (keyId, since) -> it.removeKey(keyId, since, since + LIVE_WINDOW_MS) }
                journalPurgesApplied = journalPurgesApplied + pending
            }
            // Some had expired when read in: they are gone from memory but still in the file, so save right away (saving also refreshes the counts on the page)
            if (it.expiredOnLoad || pending.isNotEmpty()) saveJournal() else publish(status)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log("learn journal unavailable: ${e.javaClass.simpleName}")
        null
    }
}

/** Delete what has expired, and save if anything changed or is unsaved. Does nothing while "Daily digest" is off or the journal hasn't been used yet. */
internal fun LearnRunner.tendJournal() {
    if (!on() || !digest()) return
    val j = loadedJournal() ?: return
    if (j.expire() || journalUnsaved > 0) saveJournal()
}

internal fun LearnRunner.saveJournal() {
    val j = journal ?: return
    j.expire()
    try {
        journalStore.save(j.data())
        journalUnsaved = 0
        // The per-app deletions we did are saved: stop remembering them, so that if this app is allowed again later, what was recorded after that isn't deleted too
        if (journalPurgesApplied.isNotEmpty()) {
            purges.journalPurges = purges.journalPurges - journalPurgesApplied
            journalPurgesApplied = emptySet()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log("learn journal save failed: ${e.javaClass.simpleName}")
        // Remember that something is unsaved: save it on the next tidy-up (otherwise the expired deletions would never get another change to carry them to disk)
        if (journalUnsaved == 0) journalUnsaved = 1
    }
    publish(status)
}

/** Delete everything: what is in memory and the file (also when it can't be read). The segment-digest batch in flight is cancelled. */
internal fun LearnRunner.dropJournal() {
    if (notesApp != null) stopRequest()
    val had = journal?.size ?: 0
    journal = null
    journalUnsaved = 0
    // Deleted everything, nothing left to redo. If it can't be deleted (the file still holds the old data, the in-memory copy is gone, and the next read brings it back):
    // remember a "clear all" and clear by it once it can be read
    journalPurgesApplied = emptySet()
    if (wipe("journal") { journalStore.wipe() }) {
        if (purges.journalPurges.isNotEmpty()) purges.journalPurges = emptySet()
    } else if (purges.journalPurges != setOf(MARK_ALL)) {
        purges.journalPurges = setOf(MARK_ALL)
    }
    if (had > 0) publish(status)
}

/**
 * Remove these apps from the notification text. Same approach as [digestRemove]: once deleted, record it in [purges] first and then save, crossing it off only once saved ([saveJournal]);
 * if it can't be read now, record it and redo it once it can be read ([loadedJournal]). Without the record, a deletion while unreadable would be as if it never happened, and one that was deleted but not saved before the process died
 * would leave the old data in the file; if this app is later allowed again, the old text from the last two days could be read and learned again.
 * Don't delete everything because it can't be read: [forgetApps] brings the whole list of ineligible apps on every list change, and a briefly unavailable keystore would wipe all the gathered text.
 */
internal fun LearnRunner.journalRemove(packages: Set<String>) {
    if (packages.isEmpty()) return
    val j = loadedJournal()
    if (j == null) {
        if (!purges.journalPurges.containsAll(packages)) purges.journalPurges = purges.journalPurges + packages
        return
    }
    if (j.removePackages { it !in packages }) {
        if (!purges.journalPurges.containsAll(packages)) purges.journalPurges = purges.journalPurges + packages
        journalPurgesApplied = journalPurgesApplied + packages
        saveJournal()
    } else if (packages.any { it in purges.journalPurges }) {
        saveJournal()
    }
}

/**
 * The "learned from notifications" section this task carries (see [ObservedContext]): pick what qualifies by the "How far Mika goes" setting [level] and each app's source level [tier],
 * lay it out as one section and cap its length. Null when learning is off, at the most cautious level, or when nothing qualifies. Does not call the model; call on the serial coroutine.
 *
 * What qualifies, from apps whose source level is in [LearnLevel.intoTasks] and that are still being learned from:
 * - lines of today's (so far) and yesterday's daily digests: carried only if all the apps a line is based on qualify;
 * - topics: counting only days confirmed by qualifying apps, at least [LearnLevel.topicDays] days;
 * - contacts: established ones.
 * Sensitive topics and contacts are carried only when "Sensitive inferences" is on.
 */
internal fun LearnRunner.observed(level: LearnLevel, tier: (String) -> SourceTier): String? {
    if (!on() || suspended() || level.intoTasks.isEmpty()) return null
    val ok: (String) -> Boolean = { eligible(it) && tier(it) in level.intoTasks }
    val now = clock()
    val today = dayOf(now)
    val digests = if (digest()) freshDigest() else null
    fun linesOf(day: Long): List<String> =
        digests?.day(day)?.lines.orEmpty().filter { it.apps.isNotEmpty() && it.apps.all(ok) }.map { it.text }
    val allowSensitive = sensitive()
    // Ones due to be forgotten (retention below FORGET_BELOW) are not carried: they only really leave the pool at the next tidy-up, and tidy-ups only happen when a new learn result is accepted
    // or the content page is opened; with no new learning for a long time and the page never opened, topics and contacts that should long be forgotten are still in the pool.
    // Here we only leave them out; we don't change the pool or save on the task path. Contacts whose relationship the user set themselves are not forgotten (same as ContactPool.maintain)
    val topics = loadedPool()?.all().orEmpty()
        .filter { (allowSensitive || !it.sensitive) && it.retention(now) >= LearnTuning.FORGET_BELOW && ObservedContext.qualifiedTopic(it, level, ok) }
        .sortedByDescending { it.score(now) }.take(OBSERVED_TOPICS)
    val people = loadedContacts()?.all().orEmpty()
        .filter { ok(it.packageName) && it.established && (allowSensitive || !it.sensitive) }
        .filter { it.userSet || it.retention(now) >= LearnTuning.FORGET_BELOW }
        .sortedByDescending { it.score(now) }.take(OBSERVED_PEOPLE)
        .map { ObservedContext.Person(it.name, it.type == ContactType.Group, it.relation, it.userSet) }
    val asOf = digests?.day(today)?.let { java.time.Instant.ofEpochMilli(it.madeAtMs).atZone(zone()).toLocalTime() }
        ?.let { "%02d:%02d".format(java.util.Locale.ENGLISH, it.hour, it.minute) }
    // The week and the month just over: only carry the complete one (a "so far" one is not taken as last week or last month)
    fun earlier(kind: SpanKind, key: Long, days: LongRange): ObservedContext.Earlier? =
        digests?.span(kind, key)?.takeIf { !it.partial }?.lines.orEmpty()
            .filter { it.apps.isNotEmpty() && it.apps.all(ok) }.map { it.text }
            .takeIf { it.isNotEmpty() }?.let { ObservedContext.Earlier(days.first, days.last, it, digests?.span(kind, key)?.leftOut ?: 0) }
    val lastWeek = DigestPool.weekOf(today) - 7
    val lastMonth = DigestPool.monthOf(DigestPool.monthOf(today) - 1)
    return ObservedContext.render(
        linesOf(today), linesOf(today - 1), topics, people, asOf,
        lastWeek = earlier(SpanKind.Week, lastWeek, lastWeek..lastWeek + 6),
        // A monthly digest covers the weeks that end in that month: the heading gives the days it actually covers
        lastMonth = earlier(SpanKind.Month, lastMonth, DigestPool.monthCover(lastMonth)),
        // Whether the daily digests of those two days had lines that didn't fit when they were made: if so, say it in the heading
        todayLeftOut = digests?.day(today)?.leftOut ?: 0,
        yesterdayLeftOut = digests?.day(today - 1)?.leftOut ?: 0,
    )
}

/**
 * For tasks reading notifications ([NoticeSource]): the notification text and segment digests between [fromMs] and [toMs] from apps with a high enough source level.
 * Null when learning or "Daily digest" is off, at the most cautious level, or when the journal can't be read. Call on the serial coroutine.
 */
internal fun LearnRunner.notices(fromMs: Long, toMs: Long, level: LearnLevel, tier: (String) -> SourceTier): NoticeView? {
    if (!on() || suspended() || !digest() || level.intoTasks.isEmpty()) return null
    val ok: (String) -> Boolean = { eligible(it) && tier(it) in level.intoTasks }
    val j = loadedJournal() ?: return null
    // Delete expired ones first: a reader shouldn't see anything past the retention period
    if (j.expire()) saveJournal()
    // When the digests can't be read, don't hand them out as "no lines": still give the text, and say separately that the lines can't be read right now
    val pool = freshDigest()
    val notes = pool?.all().orEmpty()
        .filter { ok(it.packageName) && it.toMs in fromMs until toMs }.sortedBy { it.fromMs }
    val (given, rest) = j.between(fromMs, toMs).partition { ok(it.packageName) }
    // How many apps were left out because their level is too low (only the count): the reader can then say "there are a few apps I haven't looked at" rather than "nothing else today"
    val withheld = rest.filter { eligible(it.packageName) }.mapTo(HashSet()) { it.packageName }.size
    return NoticeView(j.completeSinceMs, given, notes, withheld, notesUnavailable = pool == null)
}

/**
 * For the page: which notifications the segment digest line [note] was written from (see [NoticeJournal.around]; shown to the user themselves, so source levels don't apply).
 * Expired ones are deleted before handing them out. Call on the serial coroutine.
 */
internal fun LearnRunner.rawFor(note: DigestNote): RawNotices {
    if (!on() || !digest()) return RawNotices.Off
    if (suspended()) return RawNotices.Unavailable
    val j = loadedJournal() ?: return RawNotices.Unavailable
    if (j.expire()) saveJournal()
    return RawNotices.Found(j.around(note.packageName, note.title, note.fromMs, note.toMs))
}
