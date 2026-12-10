// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.proactive

import com.wangzan101.mika.core.proactive.ContactDrop
import com.wangzan101.mika.core.proactive.ExistingTopic
import com.wangzan101.mika.core.proactive.LearnDrop
import com.wangzan101.mika.core.proactive.LearnResult
import com.wangzan101.mika.core.proactive.LearnTuning
import com.wangzan101.mika.core.proactive.ProactiveCall
import com.wangzan101.mika.core.proactive.NoticeLearn
import com.wangzan101.mika.core.proactive.TopicPool
import com.wangzan101.mika.core.proactive.TriageGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

// Learning: the distillation call for a batch of notifications and applying its result
internal fun LearnRunner.evaluate() {
    try {
        evaluateOrThrow()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // An error from outside (model config, usage ledger) must not bring down the watch (it shares one job with the lock screen and triage)
        log("learn evaluate failed: ${e.javaClass.simpleName}")
        // A batch was opened but the request never went out: the error is from outside, not this batch, so keep it and send again after a pause
        if (inFlight == null && buffer.sending().isNotEmpty()) keepBatch(clock())
        // Leave a request already in flight alone: an error reading the config doesn't mean it should stop (stopping it after it has already been charged means sending it again later). Just don't send a new one this time.
        // But keep it only when the screen is surely unlocked: if the lock state can't be read, or it is locked, stop as before; not sending while locked is a hard rule
        if (inFlight != null && unlockedForSure()) publish(LearnStatus.Sending) else stopAndPublish(LearnStatus.Idle)
    }
}

/** The lock state can be read and it is unlocked. Not being able to read it does not count. */
internal fun LearnRunner.unlockedForSure(): Boolean =
    try { !readLocked() } catch (e: CancellationException) { throw e } catch (e: Exception) { false }

internal fun LearnRunner.evaluateOrThrow() {
    val scope = host ?: return
    if (!on()) return stopAndPublish(LearnStatus.Off)
    if (suspended()) return stopAndPublish(LearnStatus.Suspended)
    if (readLocked()) return stopAndPublish(LearnStatus.Locked)
    when (TriageGate.of(true, consent(), hooks.target())) {
        TriageGate.NoModel -> return stopAndPublish(LearnStatus.NoModel)
        TriageGate.NeedsConsent -> return stopAndPublish(LearnStatus.NeedsConsent)
        else -> {}
    }
    if (inFlight != null) return publish(LearnStatus.Sending)
    // A digest that failed to save last time: save it again whenever something happens (don't wait until there is another digest to make)
    if (digestUnsaved) digestPool?.let(::saveDigest)
    // While "Daily digest" is on, notifications in the journal without a segment digest, and a day due for its daily digest, are also pending work
    val notesPending = digest() && (loadedJournal()?.pendingCount ?: 0) > 0
    val now = clock()
    val dayDue = dayToDigest(now)
    // Weekly and monthly digests come after daily digests: if some day is due, do that day first
    val spanDue = if (dayDue == null) spanToDigest(now) else null
    if (buffer.pendingCount == 0 && !notesPending && dayDue == null && spanDue == null) return publish(LearnStatus.Idle)
    if (hooks.busy.value) return publish(LearnStatus.Busy)
    if (!budgetLeft(now)) return publish(LearnStatus.BudgetUsedUp)
    if (held(now)) return publish(LearnStatus.Waiting)
    // Triage is sending: wait for it to finish (when it does it tells this side to look again). Proactive background requests go out one at a time
    if (slot.heldByOther(this)) return publish(LearnStatus.Waiting)
    // Send the topic-learning batch first; if none is due, see whether a segment digest is due. Only one request at a time
    buffer.due(now, eligible)?.let { return send(scope, it) }
    // The digest still isn't saved (we just tried saving it again above): don't send segment, daily, weekly or monthly requests (see digestUnsaved)
    if (digestUnsaved && (notesPending || dayDue != null || spanDue != null)) return publish(LearnStatus.StoreUnavailable)
    if (notesPending) {
        journal?.due(now, eligible, LearnTuning.NOTES_DUE_COUNT, LearnTuning.NOTES_DUE_AGE_MS)?.let { return sendNotes(scope, it) }
    }
    dayDue?.let { (day, partial) -> return sendDay(scope, day, partial) }
    spanDue?.let { (kind, start, partial) -> return sendSpan(scope, kind, start, partial) }
    publish(LearnStatus.Waiting)
}

internal fun LearnRunner.send(scope: CoroutineScope, packageName: String) {
    val p = loadedPool() ?: return publish(LearnStatus.StoreUnavailable)
    val consented = consent() ?: return publish(LearnStatus.NeedsConsent)
    val events = buffer.begin(packageName)
    if (events.isEmpty()) return publish(LearnStatus.Idle)
    val built = try {
        hooks.model(ProactiveCall.Learn)
    } catch (e: Exception) {
        // Building the model (which decrypts the key) failed: not this batch's fault, so keep it; hold for a while before retrying, so the same error doesn't happen for every new notification
        log("learn model unavailable: ${e.javaClass.simpleName}")
        keepBatch(clock())
        return publish(LearnStatus.Waiting)
    }
    if (built == null) {
        buffer.abort()
        return publish(LearnStatus.NoModel)
    }
    // The config may have changed after the check at the door: if the model built isn't the approved one, don't send (the events stay)
    if (!consented.covers(built.target)) {
        buffer.abort()
        log("learn not sent: target is not the consented one")
        return publish(LearnStatus.NeedsConsent)
    }
    val model = built.model
    val now = clock()
    // The topics shown to the model, matching t1… in its reply one to one; ones deleted while the request was in flight are dropped when used
    val allowSensitive = sensitive()
    // Topics this app itself confirmed come first: it probably still pushes those subjects, and the model can only reference them if it sees them
    val shown = p.strongest(now, includeSensitive = allowSensitive, packageName = packageName).map { ExistingTopic(it.id, it.kind, it.label) }
    // When contacts can't be read, don't ask the model for them (they couldn't be saved anyway)
    val contactsOn = loadedContacts() != null
    val lang = language()
    bump(packageName) { it.copy(batches = it.batches + 1) }
    publish(LearnStatus.Sending)
    // Record the job before it starts running: the request body compares it with inFlight
    val job = scope.launch(start = CoroutineStart.LAZY) {
        // Throwing here would bring down the whole watch (lock screen and triage live in it): an unexpected error while reading the reply only fails this batch
        val result = try {
            NoticeLearn(model, lang, allowSensitive, contactsOn).learn(packageName, events, shown)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("learn request failed: ${e.javaClass.simpleName}")
            LearnResult.Failed()
        }
        // No longer the one being sent (it was cancelled but the model still answered; a new batch may already be in flight): change nothing
        if (inFlight !== coroutineContext.job) return@launch
        inFlight = null
        slot.release(this@send)
        // Same when applying the result: an unexpected error means this batch failed
        try {
            val stillOk = runCatching { on() && eligible(packageName) && consent() == consented && consented.covers(hooks.target()) }
                .getOrDefault(false)
            if (!stillOk) {
                buffer.abort()
                log("learn result dropped: switch, app or consent changed")
            } else when (result) {
                is LearnResult.Learned -> {
                    applyResult(p, packageName, result)
                    failures = 0
                    holdUntilMs = 0L
                }
                is LearnResult.Failed -> if (result.unreachable) keepBatch(clock()) else dropBatch(clock())
                LearnResult.BudgetExhausted -> {
                    buffer.abort()
                    budgetOutDay = dayOf(clock())
                }
            }
            val drops = (result as? LearnResult.Learned)?.dropped.orEmpty().entries.joinToString(",") { "${it.key}=${it.value}" }
            val why = (result as? LearnResult.Failed)?.let { if (it.unreachable) " unreachable" else if (it.unreadable) " unreadable" else "" }.orEmpty()
            log("learn batch: ${result.javaClass.simpleName}$why, ${events.size} events" + if (drops.isEmpty()) "" else ", dropped $drops")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("learn apply failed: ${e.javaClass.simpleName}")
            if (buffer.sending().isNotEmpty()) dropBatch(clock())
        }
        // Wake the waiting triage first (triage goes first), then see whether we still have something to send
        slot.wakeOthers(this@send)
        evaluate()
    }
    slot.take(this)
    inFlight = job
    job.start()
}

/** Apply the result of a batch, using the batch as it is now (opens and dismissals may have arrived after it was sent). No suspension points in between. */
internal fun LearnRunner.applyResult(p: TopicPool, packageName: String, result: LearnResult.Learned) {
    val events = buffer.sending()
    val now = clock()
    // Sensitive topics follow the switch at the moment of applying: if it was turned off while the request was in flight, topics marked sensitive aren't taken this time
    val applied = p.apply(packageName, events, result.signals, now, zone(), allowSensitive = sensitive())
    // Save topics first, then contacts: when the topics linked from contacts are persisted, they must already be in the topic pool (so a process death midway leaves no links pointing to nothing)
    save(p)
    // Contacts: identities use the title, so compute them before finish clears the titles
    val contactDropped = HashMap(result.contactDropped)
    var contactsAccepted = 0
    val c = loadedContacts()
    if (c == null) {
        if (result.contacts.isNotEmpty()) contactDropped[ContactDrop.Off] = (contactDropped[ContactDrop.Off] ?: 0) + result.contacts.size
    } else {
        val r = c.apply(events, result.contacts, applied.byEvent, now, zone(), allowSensitive = sensitive())
        r.dropped.forEach { (k, v) -> contactDropped[k] = (contactDropped[k] ?: 0) + v }
        contactsAccepted = r.accepted
        if (c.maintain(now, p.all().map { it.id }.toSet()) || r.changed) saveContacts(c)
    }
    buffer.finish(applied.byEvent.mapKeys { (i, _) -> events[i].seq })
    lastDistilledAtMs = now
    bump(packageName) { f ->
        val dropped = HashMap(f.dropped)
        result.dropped.forEach { (k, v) -> dropped[k] = (dropped[k] ?: 0) + v }
        // Ones that passed validation but the pool didn't take (topic deleted while the request was in flight, sensitive turned off in the meantime) also count as dropped
        if (applied.missing > 0) dropped[LearnDrop.NotApplied] = (dropped[LearnDrop.NotApplied] ?: 0) + applied.missing
        if (applied.blocked > 0) dropped[LearnDrop.Blocked] = (dropped[LearnDrop.Blocked] ?: 0) + applied.blocked
        val cd = HashMap(f.contactDropped)
        contactDropped.forEach { (k, v) -> cd[k] = (cd[k] ?: 0) + v }
        f.copy(
            distilled = f.distilled + events.size, accepted = f.accepted + applied.applied, dropped = dropped,
            contactsAccepted = f.contactsAccepted + contactsAccepted, contactDropped = cd,
        )
    }
}

/** This batch couldn't be learned, so drop it; record one failure and hold for a while before sending the next batch. */
internal fun LearnRunner.dropBatch(now: Long) {
    val pkg = buffer.sending().firstOrNull()?.packageName
    // Hold first, then touch the buffer: any change to the buffer triggers another look, and by then we must already be holding
    failed(now)
    buffer.fail()
    if (pkg != null) bump(pkg) { it.copy(failed = it.failed + 1) }
}

/** This batch wasn't sent, but not through its own fault (couldn't reach the model, building the model failed): keep it waiting to be learned; likewise record one failure and hold before sending again. */
internal fun LearnRunner.keepBatch(now: Long) {
    val pkg = buffer.sending().firstOrNull()?.packageName
    failed(now)
    buffer.abort()
    if (pkg != null) bump(pkg) { it.copy(failed = it.failed + 1) }
}

internal fun LearnRunner.failed(now: Long) {
    failures++
    holdUntilMs = now + LearnTuning.failureHoldMs(failures)
}

/** The last batch couldn't be learned and we are still holding. Does not count if the clock was set back (what remains is longer than the longest step). */
internal fun LearnRunner.held(now: Long): Boolean =
    failures > 0 && now < holdUntilMs && holdUntilMs - now <= LearnTuning.FAILURE_HOLD_MS.last()
