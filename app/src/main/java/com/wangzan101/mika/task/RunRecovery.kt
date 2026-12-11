// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.core.model.takeWhole
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.core.agent.StopSummary
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.run.record.RunRecords
import com.wangzan101.mika.core.run.Channel
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.Delivery
import com.wangzan101.mika.core.run.DeliveryState
import com.wangzan101.mika.core.run.Outbox
import com.wangzan101.mika.core.run.RunId
import com.wangzan101.mika.core.run.RunPhase
import com.wangzan101.mika.core.run.RunStore
import com.wangzan101.mika.core.run.StoredRun
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/** What recovery has to tell scheduled triggers; in the product this goes to [TriggerRuntime]. */
interface TriggerOutcomes {
    fun interrupted(key: String, reason: String)
    fun delivered(key: String)
    fun actionFailed(key: String, reason: String)
}

/**
 * Aftercare for "interrupted runs": deliver replies that already exist, do not resend those in an uncertain state, otherwise report "run interrupted" and write it into the conversation.
 * Two entry points: [recover] after a process restart (called both at app start and at task service start, done only once per process, later calls do nothing;
 * the app comes up before any service in the process, so on the first call no run newly opened by this process can be misjudged),
 * and [settleInterrupted] when the task service is destroyed while the process is still alive. **Never resumes from the middle**: the screen state can't be brought back.
 * On its first call [recover] also clears the notifications the previous process left in the notification shade that nobody will answer any more ([clearStaleNotices], see `TaskService.clearStaleAttention`):
 * whether the app starts, the task service starts, or Mika is reopened after a full quit, run aftercare in the process always goes through here, so entry points added later will not miss it either.
 *
 * "Already reported" has no field of its own; it is read from the delivery ledger: a run without a reply records a notice `interrupted:<run>`, an uncertain or failed delivery records the matching notice;
 * if there is an entry, it is not handled again. A run whose reply was delivered goes straight to Ended. So both entry points, called any number of times, report only once.
 */
class RunRecovery(
    private val store: RunStore,
    private val outbox: Outbox,
    private val channels: (String) -> Channel?,
    private val triggers: TriggerOutcomes,
    private val conversations: ConversationStore,
    private val scope: CoroutineScope,
    private val records: RunRecords? = null,
    private val label: (String) -> String = { it },
    private val appLabel: (String) -> String = { it },
    private val languageTag: () -> String? = { null },
    private val scheduledLocalChannel: Channel? = null,
    private val clearStaleNotices: () -> Unit = {},
) {
    private val done = AtomicBoolean(false)
    private val lock = Mutex()

    /** The marking is done synchronously here (runs opened later are not touched); the aftercare is done slowly in [scope]. Returns the runs marked as interrupted this time; empty if this is not the first call. */
    fun recover(live: Set<RunId> = emptySet()): List<StoredRun> {
        if (!done.compareAndSet(false, true)) return emptyList()
        // A scheduled task still in the queue that never started running does not count as interrupted (see RunStore.interruptUnfinished), and no "interrupted" or "result needs checking" notice is written;
        // the scheduler side dispatches its time slot again (see the window recovery in TriggerRuntime).
        val interrupted = store.interruptUnfinished(live)
        runCatching(clearStaleNotices)
        settleInterrupted()
        return interrupted
    }

    /**
     * Does the aftercare once for every run that was interrupted and not yet reported. Called right away when the task service is destroyed (the process is still alive, so the user need not wait until the next start to know);
     * [recover] at startup also scans once, to catch the ones killed before this finished.
     */
    fun settleInterrupted() {
        scope.launch {
            lock.withLock {
                store.all().filter { it.phase == RunPhase.Interrupted && !told(it) }
                    .forEach { run -> runCatching { settle(run) } }
            }
        }
    }

    private fun resultId(run: StoredRun) = run.deliveryId ?: "result:${run.id.value}"
        .takeIf { run.channelPeer != null && outbox.get(it)?.delivery is Delivery.Result }

    private fun noticeIds(run: StoredRun): List<String> {
        val result = resultId(run)
        return if (result != null) listOf(uncertainNotice(result), failedNotice(result)) else listOf(interruptedNotice(run.id.value))
    }

    private fun told(run: StoredRun) = noticeIds(run).any { outbox.get(it) != null }

    private suspend fun settle(run: StoredRun) {
        run.triggerWindowKey?.let { triggers.interrupted(it, "run interrupted before the result was confirmed") }
        val peer = run.channelPeer ?: ChannelPeer(LocalChannel.ID, "phone-owner", run.threadId)
        val scheduledChannel = scheduledLocalChannel.takeIf {
            peer.channelId == LocalChannel.ID && run.triggerWindowKey != null
        }
        val channel = scheduledChannel ?: channels(peer.channelId) ?: return
        val deliveryId = resultId(run)
        val prior = deliveryId?.let(outbox::get)
        val reply = run.reply ?: (prior?.delivery as? Delivery.Result)?.text
        if (reply != null && deliveryId != null) {
            val result = prior?.delivery as? Delivery.Result
                ?: Delivery.Result(deliveryId, run.threadId, reply, restored = true, title = tr(R.string.recovered_result))
            val state = ResultDelivery.send(outbox, channel, peer, result)
            when (state) {
                DeliveryState.Delivered -> finish(run, reply)
                else -> Unit // ResultDelivery has recorded the failure/uncertainty notice for the entire batch.
            }
        } else {
            val said = run.userText ?: run.goal
            val turnId = interruptedNotice(run.id.value)
            if (conversations.turns(run.threadId).none { it.runId == turnId }) {
                val reason = tr(R.string.recover_interrupted_turn)
                val summary = interruptedSummary(run, said)
                // Carry the conversation epoch from when the run was created: if the conversation was deleted (the epoch went up by one), this late write does not bring it back
                conversations.append(run.threadId, Turn(said, listOfNotNull(reason, summary).joinToString("\n"), "failed", runId = turnId),
                    runEpoch = run.epoch)
            }
            outbox.deliver(channel, peer, Delivery.Notice(turnId, run.threadId,
                tr(R.string.recover_interrupted, said.takeWhole(40))))
        }
    }

    /** Only read the events last persisted to disk to add a wrap-up note; when the record was cleaned up or can't be read, the generic interruption reason is still kept. */
    private suspend fun interruptedSummary(run: StoredRun, said: String): String? {
        val id = run.recordId ?: return null
        val events = try {
            records?.events(id).orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        if (!StopSummary.worthSaying(events, null)) return null
        val text = StopSummary.plain(said, events, null, label, appLabel, language = languageTag())
        return text.takeWhole(RECOVERY_SUMMARY_CHARS) + if (text.length > RECOVERY_SUMMARY_CHARS) "…" else ""
    }

    private fun finish(run: StoredRun, reply: String) {
        store.save(run.copy(phase = RunPhase.Ended, roundInProgress = false))
        run.triggerWindowKey?.let { key ->
            if (run.runSucceeded == false) triggers.actionFailed(key, reply) else triggers.delivered(key)
        }
    }

    companion object {
        private const val RECOVERY_SUMMARY_CHARS = 2_400

        internal fun uncertainNotice(resultId: String) = "uncertain:$resultId"
        internal fun failedNotice(resultId: String) = "failed:$resultId"
        internal fun interruptedNotice(runId: String) = "interrupted:$runId"

        /** Delivery records that aftercare for [run] may need to check: the result itself (two kinds of ID) and three kinds of notice. */
        internal fun receiptsOf(run: StoredRun): Set<String> {
            val result = run.deliveryId ?: "result:${run.id.value}"
            return setOf(result, "result:${run.id.value}", uncertainNotice(result), failedNotice(result), interruptedNotice(run.id.value))
        }

        /**
         * The delivery ledger keeps only the recent records with results; records needed by the aftercare of runs not yet settled (not [RunPhase.Ended]) must not be trimmed along with them,
         * otherwise the next aftercare would think nothing was reported yet and send the uncertain result again. Ledger trimming keeps these.
         */
        fun receiptsToKeep(runs: List<StoredRun>): Set<String> =
            runs.filter { it.phase != RunPhase.Ended }.flatMapTo(mutableSetOf()) { receiptsOf(it) }
    }
}
