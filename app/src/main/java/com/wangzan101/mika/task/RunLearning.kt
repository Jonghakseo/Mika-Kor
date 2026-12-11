// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.core.general.NOTICES_READ
import com.wangzan101.mika.core.proactive.ObservedContext
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.core.agent.LearnGate
import com.wangzan101.mika.core.agent.RunOutcome
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.learn.knowledge.FrontMatter
import com.wangzan101.mika.core.learn.knowledge.GuideCatalog
import com.wangzan101.mika.core.learn.knowledge.KnowledgeStore
import com.wangzan101.mika.core.learn.knowledge.AppKnowledgeDrafter
import com.wangzan101.mika.core.learn.knowledge.AppKnowledgeDraftStore
import com.wangzan101.mika.core.learn.knowledge.AppKnowledgeStage
import com.wangzan101.mika.core.learn.knowledge.AppRunInput
import com.wangzan101.mika.core.learn.replay.ROUTE_DISABLED_STATE
import com.wangzan101.mika.core.learn.replay.RouteImport
import com.wangzan101.mika.core.learn.replay.RouteStore
import com.wangzan101.mika.core.learn.memory.Change
import com.wangzan101.mika.core.learn.memory.MemoryExtractor
import com.wangzan101.mika.core.learn.memory.MemorySource
import com.wangzan101.mika.core.learn.memory.MemoryStore
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.screen.observation.PlaceKind
import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.core.learn.skills.DraftInput
import com.wangzan101.mika.core.learn.skills.DraftResult
import com.wangzan101.mika.core.learn.skills.Eligibility
import com.wangzan101.mika.core.learn.skills.PersonalSkills
import com.wangzan101.mika.core.learn.skills.SkillDrafter
import com.wangzan101.mika.core.learn.skills.SkillFollow
import com.wangzan101.mika.core.learn.skills.SkillNote
import com.wangzan101.mika.core.learn.skills.SkillOutcomes
import com.wangzan101.mika.core.learn.skills.SkillResult
import com.wangzan101.mika.core.learn.skills.SkillStatus
import com.wangzan101.mika.core.screen.map.ScreenMapBuilder
import com.wangzan101.mika.core.screen.map.ScreenMapGrower
import com.wangzan101.mika.core.screen.map.ScreenMapStore
import com.wangzan101.mika.memory.RunNotes
import com.wangzan101.mika.settings.MemorySwitches
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.wangzan101.mika.core.tool.ToolIndex

/** Everything learning needs after a run ends; handed over by [TaskRun] when the task finishes. */
data class RunAftermath(
    val conversationId: String,
    val runId: String?,
    val goal: String,
    val end: TaskState,
    /** What the user said this time; empty when memory is off. */
    val utterances: List<String>,
    /** Changes written by memory_save / memory_edit during the task. */
    val saved: List<Change>,
    val usedMemory: List<String>,
    val toolNames: Set<String>,
    /** Looks up by name the action a tool performs. */
    val tools: ToolIndex,
    /** Events of this run (read from the run record); empty when they can't be read. */
    val events: suspend () -> List<RunEvent>,
    val origin: RunOrigin = RunOrigin.Ui,
    val knowledge: KnowledgeStore? = null,
    /** The outcome judged after the answer was handed over; learning only uses runs that got done ([LearnGate]). [RunOutcome.Unknown] when the judgment failed or never ran. */
    val outcome: RunOutcome = RunOutcome.Unknown,
    /**
     * This conversation has notification notices ([com.wangzan101.mika.core.agent.NoticeTurn]), or this task started with the part taken from notifications
     * ([com.wangzan101.mika.core.proactive.ObservedContext]): what the user says here is most likely a response to a notification someone else wrote
     * ("好,就按他说的" (OK, do what he said)), so, as with tasks that read web pages, memories are not extracted from it automatically. What the user explicitly asks to remember (memory_save) is not affected.
     */
    val noticeTainted: Boolean = false,
)

/**
 * After a task ends: record the results of personal skills used and of app knowledge on trial (which may be automatically disabled, moved to regular use or archived), extract memories from the user's words,
 * and draft skills from tasks that got done; for apps it worked in, draft revisions of knowledge supplements from runs that got done, didn't get done or stumbled (see [AppKnowledgeDrafter]).
 * Getting done is judged by the outcome judged after the answer was handed over ([RunAftermath.outcome]), not by "an answer was handed over", and does not require a final check to have run ([LearnGate]).
 * All of it happens in a background coroutine after the result notification is sent ([launchAfter]); an error in any step does not affect the task outcome.
 *
 * One more case where nothing is drafted: this run took a replayed route ([RunEvent.Replay] has matched steps); the route is already remembered,
 * and drafting would only copy the same route again. Runs that only did a few batch steps (do_steps) draft as usual; those were planned by the model itself.
 */
class RunLearning(
    private val switches: MemorySwitches,
    /** null when the memory master switch is off. */
    private val store: MemoryStore?,
    private val skills: PersonalSkills,
    private val catalog: GuideCatalog,
    private val extractor: MemoryExtractor?,
    private val drafter: SkillDrafter?,
    private val ids: () -> String,
    /** Evaluation hook: accept drafts as soon as they are made (training round). */
    private val autoApprove: Boolean = false,
    private val yieldToForeground: suspend () -> Unit = {},
    private val appDrafter: AppKnowledgeDrafter? = null,
    private val appDrafts: AppKnowledgeDraftStore? = null,
    /** Screen map store for each app; when null, finishing does not grow maps. */
    private val screenMaps: ScreenMapStore? = null,
    /** The remembered operation routes; when null, the result card does not mention disabled routes. */
    private val routes: RouteStore? = null,
) {
    suspend fun learn(a: RunAftermath): RunNotes {
        yieldToForeground()
        val events = guarded(emptyList()) { a.events() }
        growGraphs(a, events)
        val used = events.filterIsInstance<RunEvent.SkillUsed>()
        // Skills that were followed (only reading one does not count): both recording results and deciding whether to draft depend on this
        val followed = SkillFollow.followed(events, used, a.tools, catalog::skillPlaces)
        val skillNotes = recordOutcomes(followed, used, a.end, a.outcome).toMutableList()
        // App knowledge and personal skills on trial are scored by the same result: cancelled and unjudged runs are not recorded
        val trial = SkillOutcomes.resultOf(a.end, a.outcome)?.takeIf { it != SkillResult.unreviewed }
        val trialNames = events.filterIsInstance<RunEvent.State>().filter { it.name == "knowledge_trial_used" }.map { it.detail }.distinct()
        if (trial != null) trialNames.forEach { name -> guarded(null) { appDrafts?.recordTrial(name, trial == SkillResult.verified) } }

        val changes = a.saved.toMutableList()
        val store = store
        val extractor = extractor
        // Without a run ID there is nowhere to attach the notice, and the user can neither see nor undo it: do not extract
        val learnable = a.origin == RunOrigin.Ui && a.end is TaskState.Succeeded
        val readWeb = events.filterIsInstance<RunEvent.Observed>().any { it.place?.kind in setOf(PlaceKind.Site, PlaceKind.Page) }
        // Tasks that read notifications are like those that read web pages: what the user said this time is most likely a response to something someone else wrote, so do not extract automatically
        val readNotices = events.filterIsInstance<RunEvent.Activity>().any { it.label == NOTICES_READ }
            // The same goes for tasks that started with the part taken from notifications (the run record has that entry; when the record can't be read there is still a.noticeTainted)
            || events.filterIsInstance<RunEvent.State>().any { it.name == ObservedContext.RUN_STATE }
        if (learnable && !readWeb && !readNotices && !a.noticeTainted && a.runId != null && store != null && extractor != null && switches.autoRemember && a.utterances.isNotEmpty()) {
            val now = store.clock()
            changes += guarded(emptyList()) {
                yieldToForeground()
                extractor.extract(a.utterances, MemoryExtractor.related(a.utterances, store.items.value), store) { q ->
                    MemorySource("user_said", q, a.conversationId, now, a.origin.name)
                }
            }
        }

        // How-tos are learned only from what got done: when the answer truthfully says it didn't get done or only got partly done, or the judgment failed, nothing is drafted
        val done = learnable && LearnGate.done(a.end, a.outcome)
        if (done) draft(a, events, followed.toList())?.let(skillNotes::add)
        // App knowledge is also learned from runs that didn't get done or stumbled (AppKnowledgeDrafter judges from what happened whether it is worth it)
        if (a.origin == RunOrigin.Ui) skillNotes += draftApps(a, events)
        // A route was disabled during this replay: say so on the result card and offer a way to re-enable it (its current name is looked up by route ID)
        val disabled = events.filterIsInstance<RunEvent.State>().filter { it.name == ROUTE_DISABLED_STATE }
        if (disabled.isNotEmpty()) skillNotes += withContext(Dispatchers.IO) {
            val saved = routes?.all().orEmpty()
            disabled.mapNotNull { e -> saved.firstOrNull { it.id == e.detail }?.let { r ->
                SkillNote(tr(R.string.route_disabled, RouteImport.displayName(r)), route = r.id)
            } }
        }
        return RunNotes(a.conversationId, a.runId.orEmpty(), MemoryExtractor.notes(changes), a.usedMemory, skillNotes)
    }

    /**
     * Each skill is read and rewritten on its own (results are not lost when other tasks record results at the same time); an error in one does not affect the others.
     * Results are recorded only on skills followed this time ([followed], see [SkillFollow]): skills that were only read are not recorded;
     * when more than one was followed, it is unclear which one the result belongs to, so none is recorded, to avoid an unused skill being recorded as didn't get done and disabled (#569).
     */
    private suspend fun recordOutcomes(followed: Set<String>, used: List<RunEvent.SkillUsed>, end: TaskState, outcome: RunOutcome): List<SkillNote> {
        val result = SkillOutcomes.resultOf(end, outcome) ?: return emptyList()
        if (followed.size != 1) return emptyList()
        return used.filter { it.name in followed }.groupBy { it.name }.mapNotNull { (name, uses) ->
            val next = guarded(null) {
                skills.update(name) { s -> if (s.status == SkillStatus.active || s.status == SkillStatus.trial) SkillOutcomes.record(s, result, followed = true) else null }
            } ?: return@mapNotNull null
            when (next.status) {
                SkillStatus.suspended -> SkillNote(tr(R.string.skill_suspended, name), suspended = name)
                SkillStatus.active -> if (uses.isNotEmpty() && result == SkillResult.verified) SkillNote(tr(R.string.skill_verified, name)) else null
                else -> null
            }
        }
    }

    private suspend fun draft(a: RunAftermath, events: List<RunEvent>, used: List<String>): SkillNote? {
        val d = drafter ?: return null
        val runId = a.runId ?: return null
        if (!switches.learnSkills) return null
        if (events.any { it is RunEvent.Replay && it.matched }) return null
        // Done by following a personal skill: record the result only once and don't draft again; skills only read and not followed don't block drafting (this time it got done on its own)
        val followed = used.firstOrNull().takeIf { SkillOutcomes.resultOf(a.end, a.outcome) == SkillResult.verified }
        val done = a.end as? TaskState.Succeeded
        if (Eligibility.check(events, followed, a.tools, done = LearnGate.done(a.end, a.outcome)) != null) return null
        val r = guarded(null) {
            yieldToForeground()
            d.draft(DraftInput(runId, a.goal, done?.answer.orEmpty(), done?.sources.orEmpty(), events, a.toolNames, a.tools), skills, catalog)
        }
        val draft = r as? DraftResult.Draft ?: return null
        // It is an update to a draft still to review: write it back to that draft instead of starting a new one
        val id = draft.replacesPending ?: ids()
        guarded(Unit) { skills.putPending(id, draft.skill) }
        if (autoApprove) {
            guarded(null) { skills.approve(id) }
            return null
        }
        val description = FrontMatter.parse(draft.skill.markdown).first["description"] as? String ?: draft.skill.name
        return SkillNote(tr(R.string.skill_learned, description), draftId = id)
    }

    /** Judge once for each app worked in this time that has knowledge entries; if the same app already has a revision to review, do not draft again. */
    private suspend fun draftApps(a: RunAftermath, events: List<RunEvent>): List<SkillNote> {
        val drafter = appDrafter ?: return emptyList()
        val drafts = appDrafts ?: return emptyList()
        val knowledge = a.knowledge ?: return emptyList()
        val runId = a.runId ?: return emptyList()
        if (!switches.learnSkills) return emptyList()
        val run = AppRunInput(runId, a.goal, a.end, a.outcome, events, a.tools)
        return AppKnowledgeDrafter.touched(events, a.tools, knowledge).mapNotNull { app ->
            if (guarded(true) { drafts.all().any { it.appName == app.name && it.stage == AppKnowledgeStage.Draft } }) return@mapNotNull null
            val current = guarded(null) { drafts.inUse(app.name) }
            val draft = guarded(null) {
                yieldToForeground()
                drafter.draft(run, app, knowledge.builtIn(app.name), current, ids(), events.lastOrNull()?.atMs ?: 0L)
            } ?: return@mapNotNull null
            if (!guarded(false) { drafts.putPending(draft) }) return@mapNotNull null
            SkillNote(tr(if (draft.revises != null) R.string.skill_app_revised else R.string.skill_app_draft, app.display))
        }
    }

    /** An error in any learning step does not affect the other steps; cancellation is thrown on as usual. */
    private suspend fun <T> guarded(fallback: T, block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        fallback
    }

    /** Growing maps when finishing: replay this run's events to get screen/edge fragments and merge them into the stored map by screen id. A failure is only counted and does not affect the task outcome. */
    private suspend fun growGraphs(a: RunAftermath, events: List<RunEvent>) {
        val store = screenMaps ?: return
        if (a.origin != RunOrigin.Ui) return
        val fragments = ScreenMapBuilder().apply(a.runId ?: "", events)
        if (fragments.isEmpty()) return
        guarded(Unit) {
            withContext(Dispatchers.IO) { ScreenMapGrower.grow(store, fragments) }
        }
    }

    companion object {
        /** Send the result notification first, then learn in the background: the user sees the result first, and it doesn't matter if learning is a bit slow. */
        suspend fun launchAfter(scope: CoroutineScope, notify: suspend () -> Unit, learn: suspend () -> Unit): Job {
            notify()
            return scope.launch { learn() }
        }
    }
}
