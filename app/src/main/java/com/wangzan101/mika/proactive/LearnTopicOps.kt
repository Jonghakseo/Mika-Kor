// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.proactive

import com.wangzan101.mika.core.proactive.ContactPool
import com.wangzan101.mika.core.proactive.ContactRelation
import com.wangzan101.mika.core.proactive.DigestPool
import com.wangzan101.mika.core.proactive.SpanKind
import com.wangzan101.mika.core.proactive.TopicPool
import kotlinx.coroutines.CancellationException
import com.wangzan101.mika.proactive.LearnRunner.Companion.PURGE_SENSITIVE
import com.wangzan101.mika.proactive.LearnRunner.Companion.MARK_ALL
import com.wangzan101.mika.proactive.LearnRunner.Companion.MARK_TOPIC
import com.wangzan101.mika.proactive.LearnRunner.Companion.MARK_CONTACT
import com.wangzan101.mika.proactive.LearnRunner.Companion.MARK_MERGE
import com.wangzan101.mika.proactive.LearnRunner.Companion.MERGE_INTO
import com.wangzan101.mika.proactive.LearnRunner.Companion.MARK_NOTE
import com.wangzan101.mika.proactive.LearnRunner.Companion.MARK_DAY
import com.wangzan101.mika.proactive.LearnRunner.Companion.MARK_WEEK
import com.wangzan101.mika.proactive.LearnRunner.Companion.MARK_MONTH

// Learning: deleting, editing and merging topics and contacts, clearing, and deletion records
internal fun LearnRunner.deleteTopic(id: String) {
    val p = loadedPool() ?: return
    if (p.delete(id)) {
        // Record first, then save: if it wasn't saved and the process died, redo it at the next read (see [LearnPurges])
        val mark = MARK_TOPIC + id
        purges.topicPurges = purges.topicPurges - mark + mark
        topicPurgesApplied = topicPurgesApplied + mark
        topicsGone(setOf(id))
        save(p)
        dropBroken()
    }
}

/**
 * Merge topic [fromId] into [intoId] (done by the user on the topics page; rules in [TopicPool.merge]): events and contacts pointing to [fromId] now point to [intoId].
 * It doesn't go through deletion: the merged-away name isn't added to "not recorded again", and no links are lost.
 *
 * Like deletion, record first and then save (see [LearnPurges]), crossing it off only once saved; if it wasn't saved and the process died, redo it at the next read in the recorded order:
 * - Topics: without the redo, both topics are still in the file. If the user merges and then deletes the merged result (the deletion is recorded and will be redone),
 *   the redo finds no merge in the file, so the merged-away topic comes back with its evidence, and its name isn't in "not recorded again" either.
 * - Contacts: if they can't be read right now, or were changed but not saved, links in the file still point to the merged-away id; once the topics are saved,
 *   the next tidy-up would remove those links as pointing to nothing.
 * This entry goes into both at once ([LearnPurges.addToTopicsAndContacts]): if only the topic half were recorded, the contact links would be lost on redo.
 *
 * The mark holds only the two ids, so both topics must be in the file when redoing. If one isn't in the file yet (just learned, not saved), save once first; if that still fails, don't merge:
 * the merge couldn't be remembered anyway. Once the process dies, the target isn't in the file, the merge can't be redone, and the merged-away topic comes back. A merge can't be undone, so when it can't be saved we'd rather not do it.
 *
 * Save contacts first, then topics: if the process dies midway, contacts link to the topic that still exists.
 */
internal fun LearnRunner.mergeTopic(fromId: String, intoId: String) {
    val p = loadedPool() ?: return
    if (p[fromId] == null || p[intoId] == null || fromId == intoId) return
    if ((fromId !in savedTopics || intoId !in savedTopics) && !save(p)) {
        log("learn merge not done: topic not saved")
        return
    }
    if (!p.merge(fromId, intoId)) return
    val mark = MARK_MERGE + fromId + MERGE_INTO + intoId
    purges.addToTopicsAndContacts(mark)
    topicPurgesApplied = topicPurgesApplied + mark
    buffer.remapTopic(fromId, intoId)
    val c = contactPool
    if (c == null) {
        // Contacts not read yet: the moment they are read, the remembered entries (this one included) are applied; if they can't be read, wait until they can
        loadedContacts()
    } else {
        c.remapTopic(fromId, intoId)
        contactPurgesApplied = contactPurgesApplied + mark
        saveContacts(c)
    }
    save(p)
}

/** A remembered merge: the merged-away topic id and the id merged into; null if it isn't a merge mark or is malformed. */
internal fun LearnRunner.mergeIn(mark: String): Pair<String, String>? {
    if (!mark.startsWith(MARK_MERGE)) return null
    val ids = mark.removePrefix(MARK_MERGE).split(MERGE_INTO)
    return if (ids.size == 2 && ids[0].isNotEmpty() && ids[1].isNotEmpty()) ids[0] to ids[1] else null
}

/**
 * Clear everything: topics and contacts (contacts aren't added to "not recorded again"; this is a fresh start). Whichever can't be read has its whole file deleted:
 * clearing must not do nothing just because something can't be read (deleting contacts this way also loses the "not recorded again" list: it can't be read, so it can't be kept).
 * Those that can be read are cleared and saved as usual, and the old files renamed aside are deleted too.
 */
internal fun LearnRunner.clearAll() {
    // Cancel the batch in flight and clear what's unsent in the buffer too: otherwise the reply would add back what was just cleared, and the remaining notification text would still be sent to the model later
    stopRequest()
    buffer.clear()
    val p = loadedPool()
    val topicsCleared: Boolean
    if (p != null) {
        topicsGone(p.all().map { it.id }.toSet())
        p.clear()
        // Cleared but not saved: the file still holds the old data and would be read back at the next start. So delete the file
        topicsCleared = save(p) || wipe("topics") { store.wipe() }
    } else {
        topicsCleared = wipe("topics") { store.wipe() }
        pool = TopicPool()
        topicsFlow.value = emptyList()
        topicsBlockedFlow.value = 0
    }
    val c = loadedContacts()
    val contactsCleared: Boolean
    if (c != null) {
        // Save even if memory was empty already: maybe an earlier deletion wasn't saved and the file still holds the old data. If we skipped saving here,
        // the remembered pending deletions would be crossed off below and the old contacts would come back at the next start
        c.clear()
        contactsCleared = saveContacts(c) || wipe("contacts") { contactStore.wipe() }
    } else {
        contactsCleared = wipe("contacts") { contactStore.wipe() }
        contactPool = ContactPool()
        contactsFlow.value = ContactsView()
    }
    dropBroken()
    // Cleared and persisted to disk: no deletions left to redo. Neither saved nor deleted (the file still holds the old data): remember a "clear all";
    // memory is already empty, so it is crossed off at the next save; if the process dies before then, clear by it at the next read (see purgeTopics, purgeContacts)
    purges.topicPurges = if (topicsCleared) emptySet() else setOf(MARK_ALL)
    topicPurgesApplied = purges.topicPurges
    purges.contactPurges = if (contactsCleared) emptySet() else setOf(MARK_ALL)
    contactPurgesApplied = purges.contactPurges
    // Also clear the notification text and the daily digest (if they can't be deleted, each remembers it, see dropJournal, dropDigest)
    dropJournal()
    dropDigest()
    if (host != null) evaluate()
}

/** "Sensitive inferences" turned off with delete chosen: delete topics marked sensitive and remove "Partner" votes from contacts. Whichever can't be read right now is recorded and redone once it can be read. */
internal fun LearnRunner.deleteSensitive() = purge(PURGE_SENSITIVE)

/** Clear what came from an app: its evidence on topics and its contacts (also not added to "not recorded again"). Whichever can't be read right now is recorded and redone once it can be read. */
internal fun LearnRunner.clearApp(packageName: String) = purge(packageName)

/** Delete a contact: the same conversation is not recorded again either. */
internal fun LearnRunner.deleteContact(id: String) {
    loadedContacts()?.let {
        if (it.delete(id)) {
            val mark = MARK_CONTACT + id
            purges.contactPurges = purges.contactPurges + mark
            contactPurgesApplied = contactPurgesApplied + mark
            saveContacts(it)
            dropBroken()
        }
    }
}

/** The user sets the relationship; null hands it back to Mika to judge. */
internal fun LearnRunner.setContactRelation(id: String, relation: ContactRelation?) {
    loadedContacts()?.let { if (it.setRelation(id, relation)) saveContacts(it) }
}

/** Allow deleted topics again (all at once). */
internal fun LearnRunner.allowDeletedTopics() {
    loadedPool()?.let { if (it.allowAgain()) save(it) }
}

/** Allow deleted contacts again (all at once). */
internal fun LearnRunner.allowDeletedContacts() {
    loadedContacts()?.let { if (it.allowAgain()) saveContacts(it) }
}

/**
 * [what] is [PURGE_SENSITIVE] or a package name: delete from both. Record it in [purges] first and then do it, crossing it off only once the deleted copy is saved:
 * so if it couldn't be read at the time, or was deleted but the process died before saving, the next read ([loadedPool], [loadedContacts]) redoes it.
 * Once saved it is no longer remembered, so it isn't done again later and doesn't also delete what was gathered after it.
 */
internal fun LearnRunner.purge(what: String) {
    if (what != PURGE_SENSITIVE) {
        // Cancel this app's batch in flight (topic learning or segment digest), and remove its unsent entries from the buffer too:
        // otherwise the reply would add back the topics and contacts just cleared, and the remaining notification text would still be sent to the model later
        if (notesApp == what || buffer.sending().firstOrNull()?.packageName == what) stopRequest()
        buffer.purge { it != what }
        // "Clear what came from this app" also clears its segments from the notification text; if the journal can't be read right now, delete it all (the text isn't kept around for a later deletion).
        // With the switch off, the journal was already deleted
        if (on() && digest()) {
            if (loadedJournal() == null) {
                // Delete it all; if that fails, dropJournal remembers it and redoes it once it can be read
                dropJournal()
            } else {
                journalRemove(setOf(what))
            }
        }
        // Lines and the digests at each level: they stay even with the switch off, so clear them as usual. If they can't be read right now (keystore briefly unavailable), don't delete everything:
        // it holds monthly digests kept for two years; record it and redo it once it can be read (see loadedDigest)
        digestRemove(setOf(what), stopRequests = true)
    }
    purges.addToTopicsAndContacts(what)
    // Read only this time: at the moment of reading, the remembered entries (this one included) were already applied
    val hadTopics = pool != null
    val p = loadedPool()
    if (p != null && hadTopics) purgeTopics(p, setOf(what))
    val hadContacts = contactPool != null
    val c = loadedContacts()
    if (c != null && hadContacts) purgeContacts(c, setOf(what))
    dropBroken()
}

internal fun LearnRunner.purgeTopics(p: TopicPool, what: Set<String>) {
    if (what.isEmpty()) return
    val gone = HashSet<String>()
    // Apply in the recorded order (see [LearnPurges]): if a merge came before a delete, the delete hits the merged result, and the names merged into it go into "not recorded again" with it;
    // if a name was deleted first and later another topic of the same name was merged into something else, the name counts as merged away. Redoing what is already saved changes nothing:
    // the merged-away or deleted id is gone, and ids are never reused for other topics
    for (w in what) when {
        w == MARK_ALL -> { gone += p.all().map { it.id }; p.clear() }
        w == PURGE_SENSITIVE -> gone += p.deleteSensitive()
        w.startsWith(MARK_MERGE) -> mergeIn(w)?.let { (from, into) -> p.merge(from, into) }
        w.startsWith(MARK_TOPIC) -> w.removePrefix(MARK_TOPIC).let { if (p.delete(it)) gone += it }
        // Other marks aren't the topic pool's business (and must not be cleared as package names)
        w.startsWith(":") -> {}
        else -> gone += p.clearApp(w)
    }
    topicPurgesApplied = topicPurgesApplied + what
    topicsGone(gone)
    save(p)
}

internal fun LearnRunner.purgeContacts(c: ContactPool, what: Set<String>) {
    if (what.isEmpty()) return
    // Apply in the recorded order. A remembered merge: links to the merged-away topic now link to the topic merged into
    for (w in what) when {
        w == MARK_ALL -> c.clear()
        w == PURGE_SENSITIVE -> c.deleteSensitive()
        w.startsWith(MARK_MERGE) -> mergeIn(w)?.let { (from, into) -> c.remapTopic(from, into) }
        // Add it to "not recorded again" even if it no longer exists (see [ContactPool.forget])
        w.startsWith(MARK_CONTACT) -> c.forget(w.removePrefix(MARK_CONTACT))
        w.startsWith(":") -> {}
        else -> c.clearApp(w)
    }
    contactPurgesApplied = contactPurgesApplied + what
    saveContacts(c)
}

/**
 * Delete from the digests by [marks] (a package name: remove that app's; a mark: the single line, day, week or month deleted).
 * Returns the entries that actually deleted something.
 */
internal fun LearnRunner.applyDigestPurges(d: DigestPool, marks: Set<String>): Set<String> = marks.filterTo(HashSet()) { w ->
    when {
        w == MARK_ALL -> d.clear()
        w.startsWith(MARK_NOTE) -> d.delete(w.removePrefix(MARK_NOTE))
        w.startsWith(MARK_DAY) -> w.removePrefix(MARK_DAY).toLongOrNull()?.let(d::deleteDay) ?: false
        w.startsWith(MARK_WEEK) -> w.removePrefix(MARK_WEEK).toLongOrNull()?.let { d.deleteSpan(SpanKind.Week, it) } ?: false
        w.startsWith(MARK_MONTH) -> w.removePrefix(MARK_MONTH).toLongOrNull()?.let { d.deleteSpan(SpanKind.Month, it) } ?: false
        w.startsWith(":") -> false
        else -> d.removePackages { it != w }
    }
}

/**
 * Delete things from the digests (format of [marks]: see [applyDigestPurges]). If something was deleted, record it in [purges] first and then save, crossing it off only once saved (see [saveDigest]):
 * if it wasn't saved and the process died, the next read redoes it ([loadedDigest]). If they can't be read right now, record all of it and redo it once they can.
 * If nothing was deleted but some of it failed to save last time: save again. [stopRequests]: if something was deleted, cancel the daily (weekly, monthly) digest being made.
 */
internal fun LearnRunner.digestRemove(marks: Set<String>, stopRequests: Boolean = false) {
    if (marks.isEmpty()) return
    val pending = purges.digestPurges
    val d = loadedDigest()
    if (d == null) {
        if (!pending.containsAll(marks)) purges.digestPurges = pending + marks
        return
    }
    val done = applyDigestPurges(d, marks)
    if (done.isNotEmpty()) {
        if (stopRequests && (dayInFlight != null || spanInFlight != null)) stopRequest()
        if (!purges.digestPurges.containsAll(done)) purges.digestPurges = purges.digestPurges + done
        digestPurgesApplied = digestPurgesApplied + done
        saveDigest(d)
    } else if (marks.any { it in purges.digestPurges }) {
        saveDigest(d)
    }
}

/** The user deleted something: delete the old files renamed aside for both (an unreadable copy may still hold what was just deleted). If that fails, just log it. */
internal fun LearnRunner.dropBroken() {
    wipe("topics copies") { store.dropBroken() }
    wipe("contacts copies") { contactStore.dropBroken() }
}

/** Returns true when deleted; if it can't be deleted, just log it and return false. */
internal inline fun LearnRunner.wipe(what: String, block: () -> Unit): Boolean =
    try {
        block()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log("learn could not delete $what: ${e.javaClass.simpleName}")
        false
    }
