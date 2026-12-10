// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.core.trigger.ConditionNotify
import com.wangzan101.mika.core.trigger.ExecutionWindow
import com.wangzan101.mika.core.trigger.MemoryTriggerStore
import com.wangzan101.mika.core.trigger.normalizedCallNumber
import com.wangzan101.mika.core.trigger.TriggerDefinition
import com.wangzan101.mika.core.trigger.TriggerSnapshot
import com.wangzan101.mika.core.trigger.TriggerSource
import com.wangzan101.mika.core.trigger.TriggerStore
import com.wangzan101.mika.core.trigger.TriggerWindow
import com.wangzan101.mika.core.trigger.TriggerWindowState
import com.wangzan101.mika.core.trigger.normalizedCalendarTimes
import com.wangzan101.mika.core.trigger.isRetiredOffPeakWindow
import com.wangzan101.mika.core.trigger.isValidExecutionWindow
import com.wangzan101.mika.core.workspace.AtomicFiles
import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

/** Extended plan state is persisted separately; old versions can still read the main file, with multiple times of day downgraded to the first one. */
@Serializable
private data class ConditionPlanState(
    val notifyWhen: ConditionNotify = ConditionNotify.BecomesMet,
    val cooldownMs: Long? = null,
    val lastValue: String? = null,
    val baselineValue: String? = null,
    val baselineAtMs: Long? = null,
    val lastFiredAtMs: Long? = null,
    val calendarTimes: List<String> = emptyList(),
    val source: TriggerSource = TriggerSource.Model,
    val executionWindowZone: String? = null,
    val executionWindows: List<ExecutionWindow> = emptyList(),
    val preauthorizedCallNumber: String? = null,
    /** A plan scheduled by a mini app data source (design doc §9.1): the owning mini app and data source; old versions don't recognize these two keys, so they can only go here. */
    val miniappId: String? = null,
    val miniappFeed: String? = null,
    /** The channel that created the plan; old versions don't recognize it, so it can only go here. */
    val channelPeer: com.wangzan101.mika.core.run.ChannelPeer? = null,
)

@Serializable
private data class ConditionPlanSnapshot(
    val states: Map<String, ConditionPlanState> = emptyMap(),
    val primaryHash: String? = null,
    val previous: ConditionPlanVersion? = null,
) {
    fun forPrimary(hash: String): Map<String, ConditionPlanState> = when {
        primaryHash == null || primaryHash == hash -> states
        previous?.primaryHash == hash -> previous.states
        else -> emptyMap()
    }
}

@Serializable
private data class ConditionPlanVersion(val primaryHash: String, val states: Map<String, ConditionPlanState>)

private val CONDITION_JSON = Json { ignoreUnknownKeys = true }

private fun ByteArray.sha256(): String =
    MessageDigest.getInstance("SHA-256").digest(this).joinToString("") { "%02x".format(it) }

private fun TriggerDefinition.conditionState() = ConditionPlanState(
    notifyWhen, cooldownMs, lastValue, baselineValue, baselineAtMs, lastFiredAtMs, calendarTimes, source,
    executionWindowZone, executionWindows, preauthorizedCallNumber, miniappId, miniappFeed, channelPeer,
)

private fun TriggerSnapshot.conditionStates(): Map<String, ConditionPlanState> =
    triggers.associate { it.id to it.conditionState() }

/** The main file keeps the old schema; new fields can only go into the sidecar. */
private fun TriggerDefinition.legacy() = copy(
    notifyWhen = ConditionNotify.BecomesMet,
    cooldownMs = null,
    lastValue = null,
    baselineValue = null,
    baselineAtMs = null,
    lastFiredAtMs = null,
    calendarTimes = emptyList(),
    source = TriggerSource.Model,
    executionWindowZone = null,
    executionWindows = emptyList(),
    preauthorizedCallNumber = null,
    miniappId = null,
    miniappFeed = null,
    channelPeer = null,
)

private fun TriggerDefinition.withConditionState(state: ConditionPlanState?): TriggerDefinition {
    if (state == null) return this
    // When an old version changed the first time of day, or the extended list is corrupt, use the main file, so the sidecar can't break the whole plan.
    val times = state.calendarTimes.takeIf { it.firstOrNull() == calendarTime &&
        runCatching { normalizedCalendarTimes(it) == it }.getOrDefault(false) }.orEmpty()
    // 한국향 포크: 원본의 「할인 시간대」 선택으로 저장된 창은 그 선택이 없어졌으므로 읽지 않는다. 그 예약은 시간대 제한 없이 돈다
    val executionZone = state.executionWindowZone.takeIf { zone ->
        state.executionWindows.isNotEmpty() && state.executionWindows.all(::isValidExecutionWindow) &&
            runCatching { java.time.ZoneId.of(zone) }.isSuccess &&
            !isRetiredOffPeakWindow(zone, state.executionWindows)
    }
    val plan = copy(
        source = state.source,
        calendarTimes = times,
        executionWindowZone = executionZone,
        executionWindows = if (executionZone == null) emptyList() else state.executionWindows,
        // Only the canonical form is accepted; anything else read (hand-edited, corrupt) counts as not authorized, and confirmation is asked as usual when it is due
        preauthorizedCallNumber = state.preauthorizedCallNumber?.let(::normalizedCallNumber),
        // Only counts with both together: if only half is left (hand-edited, corrupt), treat it as a regular plan, so it isn't half-restricted to some mini app
        miniappId = state.miniappId?.takeIf { state.miniappFeed != null },
        miniappFeed = state.miniappFeed?.takeIf { state.miniappId != null },
        channelPeer = state.channelPeer,
    )
    if (conditionGoal == null) return plan
    return plan.copy(
        notifyWhen = state.notifyWhen,
        cooldownMs = state.cooldownMs?.takeIf { it > 0 },
        lastValue = state.lastValue,
        baselineValue = state.baselineValue,
        baselineAtMs = state.baselineAtMs,
        lastFiredAtMs = state.lastFiredAtMs,
    )
}

/**
 * Triggers and the slot ledger are atomically replaced in the same file; a claimed slot is returned to the dispatcher only after it is persisted to disk.
 * Extended state is stored in a sidecar, and the state from the same commit is chosen by the main file's content; the main file keeps the old format.
 */
class FileTriggerStore(
    private val file: File,
    private val conditionFile: File = File(file.parentFile, file.name + ".conditions"),
) : TriggerStore {
    private data class Committed(val primaryHash: String?, val snapshot: TriggerSnapshot)

    private var committed = load()
    private var memory = MemoryTriggerStore(committed.snapshot)

    @Synchronized override fun upsert(trigger: TriggerDefinition) { memory.upsert(trigger); save() }
    @Synchronized fun edit(trigger: TriggerDefinition): Boolean = memory.edit(trigger).also { if (it) save() }
    @Synchronized override fun remove(id: String) { memory.remove(id); save() }
    @Synchronized override fun get(id: String) = memory.get(id)
    @Synchronized override fun all() = memory.all()
    @Synchronized override fun windows() = memory.windows()
    @Synchronized override fun claimDue(nowMs: Long, eligible: (TriggerDefinition) -> Boolean): List<TriggerWindow> =
        memory.claimDue(nowMs, eligible).also { if (it.isNotEmpty()) save() }
    @Synchronized override fun claimNow(id: String, nowMs: Long): TriggerWindow? =
        memory.claimNow(id, nowMs)?.also { save() }
    @Synchronized override fun mark(key: String, state: TriggerWindowState, reason: String?): Boolean =
        memory.mark(key, state, reason).also { if (it) save() }
    @Synchronized override fun retireDeliveredOneShots() { memory.retireDeliveredOneShots(); save() }

    private fun load(): Committed {
        val empty = Committed(null, TriggerSnapshot(emptyList(), emptyList()))
        if (!file.isFile) return empty
        val bytes: ByteArray
        val snapshot: TriggerSnapshot
        try {
            bytes = file.readBytes()
            snapshot = Json.decodeFromString<TriggerSnapshot>(bytes.toString(Charsets.UTF_8))
        } catch (_: Exception) {
            AtomicFiles.quarantine(file, AtomicFiles.Quarantine.CopyCorrupt)
            return empty
        }
        val hash = bytes.sha256()
        val states = readConditionSnapshot().forPrimary(hash)
        return Committed(hash, snapshot.copy(
            triggers = snapshot.triggers.map { it.withConditionState(states[it.id]) },
        ))
    }

    private fun readConditionSnapshot(): ConditionPlanSnapshot {
        if (!conditionFile.isFile) return ConditionPlanSnapshot()
        return runCatching {
            CONDITION_JSON.decodeFromString<ConditionPlanSnapshot>(conditionFile.readText())
        }.getOrElse {
            AtomicFiles.quarantine(conditionFile, AtomicFiles.Quarantine.CopyCorrupt)
            ConditionPlanSnapshot()
        }
    }

    private fun save() {
        val snapshot = memory.snapshot()
        try {
            val bytes = Json.encodeToString(snapshot.copy(triggers = snapshot.triggers.map { it.legacy() }))
                .toByteArray(Charsets.UTF_8)
            val hash = bytes.sha256()
            val previous = committed.primaryHash?.takeIf { it != hash }
                ?.let { ConditionPlanVersion(it, committed.snapshot.conditionStates()) }
            val state = ConditionPlanSnapshot(snapshot.conditionStates(), hash, previous)
            // Publish both versions before switching the primary. For identical primary contents,
            // the sidecar replacement itself commits edits to the extension fields.
            writeAtomic(conditionFile, CONDITION_JSON.encodeToString(state).toByteArray(Charsets.UTF_8))
            if (committed.primaryHash != hash) writeAtomic(file, bytes)
            committed = Committed(hash, snapshot)
        } catch (e: Exception) {
            memory = MemoryTriggerStore(committed.snapshot)
            throw e
        }
    }

    private fun writeAtomic(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        AtomicFiles.write(target, bytes, durable = true, move = AtomicFiles.Move.Atomic)
    }
}
