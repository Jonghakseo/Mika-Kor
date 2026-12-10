// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId

/**
 * The triage result of one notification (by key) at a given post time. It no longer counts once the key's post time changes (the notification was updated); a judged key that gets updated first cools down
 * for a while (see [TriagePlanner.cooldownMs]) and then waits for triage again; during the cooldown the UI still shows this old result.
 */
sealed interface TriageMark {
    val postedAtMs: Long

    data class Done(override val postedAtMs: Long, val verdict: TriageVerdict) : TriageMark
    /** That batch's request failed; no automatic retry, it waits for the user to tap "Retry the failed ones once". */
    data class Failed(override val postedAtMs: Long) : TriageMark
}

/** Whether a batch should be sent now. */
sealed interface TriagePlan {
    data class Send(val packageName: String) : TriagePlan
    /** Notifications waiting for triage are waiting for this app to gather a few more, or judged notifications are cooling down and already have new content; check again at [atMs] (the earliest of them). */
    data class WaitUntil(val atMs: Long) : TriagePlan
    data class Idle(val why: Why) : TriagePlan

    enum class Why { Locked, Nothing, BudgetUsedUp, Busy, InFlight }
}

/** One app's pending triage: when it was first seen to have pending notifications, and how many. */
data class PendingApp(val firstAtMs: Long, val count: Int)

/** The counts in the UI: waiting for triage (excluding those being sent), judged, failed, being sent, and cooling down (new content after being judged, not yet time to judge again). */
data class TriageCounts(val pending: Int = 0, val judged: Int = 0, val failed: Int = 0, val sending: Int = 0, val cooling: Int = 0)

/**
 * Triage state: which notifications wait for triage, batching by app, the daily per-app cap on conversations "worth a look", each one's result, and "Retry the failed ones once". Pure logic,
 * touches nothing other than time; the caller (the serial coroutine in the app) first [sync]s the inbox on every change, then asks [plan].
 * Results live only in memory and follow the inbox: when a key is gone from the inbox, its result is dropped too. Notification text is handed out only through [begin] and not stored separately here.
 *
 * Only one batch is being sent at a time; on screen lock or when turned off, the caller cancels the request and calls [abort], and the batch still waits for triage; it does not count as a failure.
 *
 * Cooldown: chat apps repost the same notification (same key) with every new message. After a key is judged, its updates do not wait for triage right away but first wait for the cooldown to end
 * (counted from this judgment; the duration depends only on our own judgments and their count, see [cooldownMs]; one judged worth a look and updated during the request counts as ignore or remember,
 * see [finish]); when the time comes and there is new content it waits for triage and is batched as usual, so one request carries the text gathered in the meantime. The cooldown has no timer: when it is due, [plan] returns
 * [TriagePlan.WaitUntil], and the caller only keeps time while unlocked.
 * When the user handles this notification (the key is gone from the inbox: opened, swiped away, the app unchecked, cleared), its cooldown and count are forgotten, and the same key starts over later.
 *
 * Failures also pause for a while: failed requests count toward the daily request count too, and a broken model plus a chat that keeps talking would send a request every 20 seconds without a pause.
 * After a batch fails, each key in it pauses for 2, 5, 15 or 30 minutes depending on how many times in a row it failed ([BACKOFF_MS]); updates during the pause do not wait for triage (the UI still shows "Triage failed",
 * and it counts as failed); when the time comes and there is new content it is batched and judged again as usual; without new content it stays failed and is not retried automatically. One successful judgment resets the failure count to zero.
 * "Retry the failed ones once" sends once right away whether or not the pause is over; if it fails again, the pause continues from the count plus one.
 * Brand-new keys (while other keys of this app are paused) are batched and sent as usual: while the model is broken, each new conversation still sends one request, which is acceptable; the daily request cap is the last resort.
 */
class TriagePlanner(
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val windowMs: Long = WINDOW_MS,
    private val batchMax: Int = NoticeTriage.MAX_BATCH,
    surfaceCap: Int = SURFACE_CAP_PER_APP,
) {
    /** At most how many different conversations per app per day get a hint; follows How far Mika goes ([LearnLevel.surfaceCap]), and is set by the scheduler before results are applied. */
    var surfaceCap: Int = surfaceCap

    private val marks = HashMap<String, TriageMark>()
    /** Cooldowns of keys that were judged or failed (failed ones pause for a while), recorded apart from [marks]; dropped too when the key is gone from the inbox. */
    private val cools = HashMap<String, Cool>()
    /** The time of the latest [sync] / [plan]: whether a cooldown is due is computed from it. */
    private var nowMs = Long.MIN_VALUE
    private val firstAt = HashMap<String, Long>()
    private var records: List<NoticeRecord> = emptyList()
    private var history: Map<String, List<NoticeLine>> = emptyMap()
    /** The batch being sent: (key, post time), and its app. */
    private var inFlight: List<Pair<String, Long>>? = null
    private var inFlightPackage: String? = null
    /**
     * Notification keys of each app judged "worth a look" today (only fingerprints of the keys, only in memory); counted per conversation, so the same key judged worth a look again doesn't take another slot.
     * Recorded apart from [marks]: neither results being cleared nor a key leaving the inbox and coming back resets the cap.
     */
    private val surfaced = HashMap<String, HashSet<Long>>()
    private var surfacedDay = Long.MIN_VALUE
    /** The day on which a request found Proactive's budget for today used up; no more are sent that day. */
    private var budgetOutDay: Long? = null

    /** The inbox as it is now; drops results and cooldowns no longer in the inbox, and records when a cooling key first got new content and when each app first had notifications waiting for triage. */
    fun sync(snapshot: NoticeInbox.Snapshot, nowMs: Long) {
        records = snapshot.records
        history = snapshot.history
        val keys = records.mapTo(HashSet()) { it.key }
        marks.keys.retainAll(keys)
        cools.keys.retainAll(keys)
        // Keys the user dealt with during the request no longer get a result recorded (if the same key comes again later it is a new item and should not carry the cooldown)
        inFlight = inFlight?.filter { it.first in keys }
        for (r in records) {
            val c = cools[r.key] ?: continue
            if (c.newerAtMs == null && mark(r) == null && !sending(r)) cools[r.key] = c.copy(newerAtMs = nowMs)
        }
        refresh(nowMs)
    }

    /** The result for this record (this posted time); null when there is none, or when it belongs to an earlier time. */
    fun mark(record: NoticeRecord): TriageMark? = marks[record.key]?.takeIf { it.postedAtMs == record.postedAtMs }

    /** A copy of the current results, for the UI: one whose [TriageMark.postedAtMs] matches the record is this time's result; one older than the record is the result from before the new content arrived. */
    fun marks(): Map<String, TriageMark> = HashMap(marks)

    /** Pending triage: this posted time has no result yet, is not being sent, and is not cooling down. */
    fun pending(): List<NoticeRecord> = records.filter { unjudged(it) && !cooling(it) }

    /** Cooling down: judged, then new content arrived, and it is not yet time to judge again. */
    fun cooling(): List<NoticeRecord> = records.filter { unjudged(it) && cooling(it) }

    fun pendingApps(): Map<String, PendingApp> = pending().groupBy { it.packageName }
        .mapValues { (pkg, list) -> PendingApp(firstAt[pkg] ?: Long.MAX_VALUE, list.size) }

    fun counts(): TriageCounts {
        var judged = 0
        var failed = 0
        for (r in records) when (mark(r)) {
            is TriageMark.Done -> judged++
            is TriageMark.Failed -> failed++
            null -> {}
        }
        // Items held after a failed triage that then got new content still show as failed in the UI, so they count as failed
        val (heldFailed, cooling) = cooling().partition { marks[it.key] is TriageMark.Failed }
        return TriageCounts(pending().size, judged, failed + heldFailed.size, inFlight?.size ?: 0, cooling.size)
    }

    val inFlightNow: Boolean get() = inFlight != null

    /** Which app the batch being sent belongs to; null when nothing is being sent. */
    val inFlightApp: String? get() = inFlightPackage

    /** What to do now. [budgetLeft] is whether the ledger still has enough; the day a request found the budget used up ([budgetExhausted]) also counts as not enough. */
    fun plan(unlocked: Boolean, busy: Boolean, budgetLeft: Boolean, nowMs: Long): TriagePlan {
        refresh(nowMs)
        if (unlocked && inFlight != null) return TriagePlan.Idle(TriagePlan.Why.InFlight)
        val left = budgetLeft && budgetOutDay != dayOf(nowMs)
        val wake = cooling().mapNotNull { cools[it.key]?.untilMs }.minOrNull()
        return decide(unlocked, busy, left, pendingApps(), nowMs, windowMs, batchMax, wake)
    }

    /** Start sending a batch for [packageName]: its earliest pending items, at most [batchMax], each with the text before and after it. */
    fun begin(packageName: String): List<TriageItem> {
        check(inFlight == null) { "one batch at a time" }
        val batch = pending().filter { it.packageName == packageName }.sortedBy { it.postedAtMs }.take(batchMax)
        if (batch.isEmpty()) return emptyList()
        inFlight = batch.map { it.key to it.postedAtMs }
        inFlightPackage = packageName
        // This time's new content has been handed over; new content that arrives later starts its own clock
        batch.forEach { r -> cools[r.key]?.let { cools[r.key] = it.copy(newerAtMs = null) } }
        return batch.map { TriageItem(it, history[it.key].orEmpty()) }
    }

    /**
     * This batch is judged: record only the items still in the inbox. Once the conversations (distinct keys) of this app judged worth surfacing that day reach the cap, new keys that are judged worth surfacing
     * are recorded as ignored (explained by a built-in note); keys already counted today still surface as usual. The result is recorded on the
     * posted time that was sent; items updated again during the request still start cooling down from now (otherwise a chat that keeps talking would start over in every batch), and the new content is judged when the cooldown is due.
     * Items judged worth surfacing at this point have a result that doesn't match the new posted time, so no reminder comes out ([NoticeHints] only accepts matching ones), and the cooldown uses the stepped durations for ignored or noted,
     * not the "already marked" [SURFACE_COOLDOWN_MS].
     * [sync] once first, so that changes to the inbox during the request count.
     */
    fun finish(verdicts: Map<String, TriageVerdict>, nowMs: Long) {
        val batch = takeBatch() ?: return
        val pkg = inFlightPackage.also { inFlightPackage = null } ?: return
        rollDay(nowMs)
        for ((key, posted) in batch) {
            val record = records.firstOrNull { it.key == key } ?: continue
            var v = verdicts[key] ?: TriageVerdict(TriageDecision.Ignore, note = TriageNote.NoVerdict)
            if (v.decision == TriageDecision.Surface) {
                val seen = surfaced.getOrPut(pkg) { HashSet() }
                val h = fingerprint(key)
                if (h !in seen) {
                    if (seen.size >= surfaceCap) v = TriageVerdict(TriageDecision.Ignore, note = TriageNote.SurfaceCapped)
                    else seen += h
                }
            }
            marks[key] = TriageMark.Done(posted, v)
            val n = (cools[key]?.verdicts ?: 0) + 1
            val updated = record.postedAtMs != posted
            val wait = if (updated && v.decision == TriageDecision.Surface) cooldownMs(TriageDecision.Ignore, n)
                else cooldownMs(v.decision, n)
            // Judged successfully: reset the failure count to zero
            cools[key] = Cool(nowMs + wait, n, newerAtMs = nowMs.takeIf { updated })
        }
    }

    /**
     * The request for this batch failed ([nowMs] is when it failed): items still in the inbox are recorded as failed (on the posted time that was sent) and are no longer sent automatically;
     * each key is held for a while by its number of consecutive failures ([failureHoldMs]), and updates during the hold are not pending triage. The triage count does not change.
     */
    fun fail(nowMs: Long) {
        val batch = takeBatch() ?: return
        inFlightPackage = null
        for ((key, posted) in batch) {
            val record = records.firstOrNull { it.key == key } ?: continue
            marks[key] = TriageMark.Failed(posted)
            val c = cools[key]
            val f = (c?.failures ?: 0) + 1
            cools[key] = Cool(nowMs + failureHoldMs(f), c?.verdicts ?: 0, nowMs.takeIf { record.postedAtMs != posted }, f)
        }
    }

    /** This batch was not sent (cancelled because of screen lock or being turned off, or the budget ran out): still pending triage as before, does not count as a failure. */
    fun abort() {
        inFlight = null
        inFlightPackage = null
    }

    /** A request found the budget used up: this batch is still pending triage as before, and nothing more is sent that day. */
    fun budgetExhausted(nowMs: Long) {
        abort()
        budgetOutDay = dayOf(nowMs)
    }

    /** The user changed the budget: no longer go by "used up today", recompute from the ledger. */
    fun clearBudgetLatch() {
        budgetOutDay = null
    }

    fun budgetLatched(nowMs: Long): Boolean = budgetOutDay == dayOf(nowMs)

    /**
     * "Retry the failed ones once": failed items (including ones held that then got new content) become pending triage again, without waiting to fill a batch and regardless of whether the hold after the failure is over;
     * one tap gives exactly one more try (if it fails again it is failed again, and the hold continues from the failure count plus one). Returns how many.
     */
    fun retryFailed(nowMs: Long): Int {
        val failed = records.filter { marks[it.key] is TriageMark.Failed }
        failed.forEach { r ->
            marks.remove(r.key)
            cools[r.key]?.let { cools[r.key] = it.copy(untilMs = minOf(it.untilMs, nowMs)) }
        }
        failed.map { it.packageName }.toSet().forEach { pkg ->
            firstAt[pkg] = minOf(firstAt[pkg] ?: Long.MAX_VALUE, nowMs - windowMs)
        }
        return failed.size
    }

    /** When the feature or triage is turned off: keep none of the results, cooldowns or timer start points; the daily cap counts stay (turning it off and on again within the same day does not reset them). */
    fun clear() {
        marks.clear()
        cools.clear()
        firstAt.clear()
        records = emptyList()
        history = emptyMap()
        abort()
    }

    /**
     * Update each app's batch start point by [now] (keys whose cooldown is due also become pending triage here, which [plan] needs too). For keys that got new content while cooling down,
     * the start point is the later of the cooldown end and the first time the new content was seen: if it became due while locked, there is no extra wait after unlocking; updates that arrive after the cooldown wait to fill a batch as usual.
     */
    private fun refresh(now: Long) {
        nowMs = now
        val pending = pending()
        // Keep the start point of the app being sent too: if this batch is cancelled (screen locked) it stays pending triage, and there is no need to wait again after unlocking
        val apps = pending.mapTo(HashSet()) { it.packageName } + listOfNotNull(inFlightPackage)
        firstAt.keys.retainAll(apps)
        for (r in pending) {
            val start = cools[r.key]?.let { c -> maxOf(c.untilMs, c.newerAtMs ?: now) } ?: now
            firstAt[r.packageName] = minOf(firstAt[r.packageName] ?: Long.MAX_VALUE, start)
        }
        inFlightPackage?.let { firstAt.putIfAbsent(it, now) }
    }

    /** This posted time has no result yet and is not being sent. */
    private fun unjudged(r: NoticeRecord) = mark(r) == null && !sending(r)

    private fun cooling(r: NoticeRecord) = (cools[r.key]?.untilMs ?: Long.MIN_VALUE) > nowMs

    private fun takeBatch(): List<Pair<String, Long>>? = inFlight.also { inFlight = null }

    private fun sending(r: NoticeRecord) = inFlight?.any { it.first == r.key && it.second == r.postedAtMs } == true

    private fun dayOf(ms: Long): Long = Instant.ofEpochMilli(ms).atZone(zone()).toLocalDate().toEpochDay()

    /** Fingerprint of a notification key (the first 8 bytes of SHA-256): the counts do not keep the key itself. */
    private fun fingerprint(key: String): Long {
        val d = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        var h = 0L
        for (i in 0 until 8) h = (h shl 8) or (d[i].toLong() and 0xFF)
        return h
    }

    private fun rollDay(nowMs: Long) {
        val d = dayOf(nowMs)
        if (d != surfacedDay) { surfacedDay = d; surfaced.clear() }
    }

    /**
     * The cooldown of one key: due at [untilMs] (computed from the latest triage or failure); [verdicts] is how many times it was judged successfully while the user had not dealt with it;
     * [newerAtMs] is when new content was first seen during the cooldown (null when there is none); [failures] is how many consecutive failures since the last successful triage.
     */
    private data class Cool(val untilMs: Long, val verdicts: Int, val newerAtMs: Long? = null, val failures: Int = 0)

    companion object {
        /** How long at most to wait to fill a batch after an app gets its first pending item. */
        const val WINDOW_MS = 20_000L
        /** How many conversations (distinct notification keys) per app per day can at most be judged "worth surfacing". */
        const val SURFACE_CAP_PER_APP = 10

        private const val MINUTE_MS = 60_000L
        /** Cooldown after being judged "worth surfacing": it is already marked, and the user can see the latest text on their own. */
        const val SURFACE_COOLDOWN_MS = 30 * MINUTE_MS
        /** Cooldown after being judged ignore or note: grows step by step with the number of times it was judged while the user had not dealt with it, and stays at the last step after that. */
        val BACKOFF_MS: List<Long> = listOf(2 * MINUTE_MS, 5 * MINUTE_MS, 15 * MINUTE_MS, 30 * MINUTE_MS)

        /** How long a key cools down before being judged again after its [verdicts]-th (from 1) judgment of [decision]. Looks only at our own judgments and counts, not at the notification content. */
        fun cooldownMs(decision: TriageDecision, verdicts: Int): Long =
            if (decision == TriageDecision.Surface) SURFACE_COOLDOWN_MS
            else BACKOFF_MS[(verdicts - 1).coerceIn(0, BACKOFF_MS.lastIndex)]

        /** How long a key is held after its [failures]-th (from 1) consecutive triage failure: the same set of durations as ignore and note. */
        fun failureHoldMs(failures: Int): Long = BACKOFF_MS[(failures - 1).coerceIn(0, BACKOFF_MS.lastIndex)]

        /**
         * Whether to send a batch: a pure function. When locked, do nothing (and do not run the timer); send nothing when there is nothing pending, the budget is used up, or a task is running;
         * otherwise send the earliest app among those that have [batchMax] items or have waited the full [windowMs]; if none is due yet, wait until the earliest one is due.
         * [coolingUntilMs] is the earliest due time among cooldowns with new content (null when there is none; must be later than [nowMs]): when it is the only one, also wait until then and look again,
         * and together with batch filling, wait for whichever comes first.
         */
        fun decide(
            unlocked: Boolean, busy: Boolean, budgetLeft: Boolean, pending: Map<String, PendingApp>, nowMs: Long,
            windowMs: Long = WINDOW_MS, batchMax: Int = NoticeTriage.MAX_BATCH, coolingUntilMs: Long? = null,
        ): TriagePlan {
            if (!unlocked) return TriagePlan.Idle(TriagePlan.Why.Locked)
            if (pending.isEmpty() && coolingUntilMs == null) return TriagePlan.Idle(TriagePlan.Why.Nothing)
            if (!budgetLeft) return TriagePlan.Idle(TriagePlan.Why.BudgetUsedUp)
            if (busy) return TriagePlan.Idle(TriagePlan.Why.Busy)
            val ready = pending.filter { (_, p) -> p.count >= batchMax || nowMs - p.firstAtMs >= windowMs }
            ready.minByOrNull { it.value.firstAtMs }?.let { return TriagePlan.Send(it.key) }
            val windowEnd = pending.values.minOfOrNull { it.firstAtMs + windowMs }
            return TriagePlan.WaitUntil(listOfNotNull(windowEnd, coolingUntilMs).min())
        }
    }
}
