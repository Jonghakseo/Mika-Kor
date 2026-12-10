// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.knowledge

import com.wangzan101.mika.core.agent.FailKind
import com.wangzan101.mika.core.agent.LearnGate
import com.wangzan101.mika.core.agent.RunOutcome
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.learn.memory.SensitiveFilter
import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.learn.skills.ActionDigest
import com.wangzan101.mika.core.learn.skills.ActionLine
import com.wangzan101.mika.core.learn.skills.Eligibility
import com.wangzan101.mika.core.learn.skills.SkillDrafter
import com.wangzan101.mika.core.tool.ToolIndex
import com.wangzan101.mika.core.tool.Verb
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable

@Serializable
enum class AppKnowledgeStage { Draft, Trial, Verified, Archived }

/**
 * One version of the self-learned knowledge supplement for an app (a short list of facts only, appended after this app's description).
 * [lesson]: learned from a run that didn't get done or was bumpy; [revises]: the supplement in use for this app when drafting, which this one revises (null for the first supplement).
 */
@Serializable
data class AppKnowledgeDraft(val id: String, val appName: String, val packageName: String,
    val markdown: String, val sourceRun: String, val stage: AppKnowledgeStage, val createdAt: Long,
    val trialOutcomes: List<Boolean> = emptyList(), val lesson: Boolean = false, val revises: String? = null,
    /** App name shown to the user (such as "Settings"); old records don't have it, and the UI falls back to [appName]. */
    val display: String = "")

/** Self-learned supplement appended after the app description when injected; when [trial] is true it is still on trial and has not been used by a task that got done. */
data class LearnedNote(val text: String, val trial: Boolean)


/**
 * Self-learned app knowledge. Each app has at most one to review ([AppKnowledgeStage.Draft]) and only one is injected ([inUse]).
 * While an accepted revision is on trial it temporarily replaces the one it revises (that one is neither injected nor deleted); only when the revision moves to regular use is the old one archived, and if the revision is archived the old one comes back.
 */
interface AppKnowledgeDraftStore {
    fun all(): List<AppKnowledgeDraft>
    /** If the same app already has one to review, or [AppKnowledgeDraft.revises] is not the one injected now (an outdated revision), it is not accepted and false is returned. */
    fun putPending(draft: AppKnowledgeDraft): Boolean
    /**
     * A revision of something other than the one injected now (outdated) is not accepted, is archived right away, and false is returned. After accepting, archiving or a trial changes the one in use,
     * outdated revisions to review for the same app are archived too, so they don't block later drafts.
     */
    fun approve(id: String): Boolean
    fun reject(id: String): Boolean
    /** A run that used the one on trial has ended: [good] means this run counts as done ([LearnGate]); per [AppKnowledgeTrial.next] it moves to regular use, stays, or is archived. */
    fun recordTrial(appName: String, good: Boolean): AppKnowledgeDraft?
    fun notes(): Map<String, LearnedNote>

    /** The supplement currently injected for this app. */
    fun inUse(appName: String): AppKnowledgeDraft? = AppKnowledgeTrial.inUse(all(), appName)
}

/** How trial results change the stage; same as personal skills: one that got done smoothly moves to regular use, one learned from a lesson is archived only after two bad runs in a row, others are archived after one bad run. */
object AppKnowledgeTrial {
    const val LESSON_BAD_STREAK = 2

    fun next(d: AppKnowledgeDraft, good: Boolean): AppKnowledgeDraft {
        val outcomes = d.trialOutcomes + good
        val stage = when {
            good -> AppKnowledgeStage.Verified
            !d.lesson -> AppKnowledgeStage.Archived
            outcomes.size >= LESSON_BAD_STREAK && outcomes.takeLast(LESSON_BAD_STREAK).none { it } -> AppKnowledgeStage.Archived
            else -> AppKnowledgeStage.Trial
        }
        return d.copy(stage = stage, trialOutcomes = outcomes)
    }

    /** The one injected for [appName] in [rows]: on trial or verified, and not temporarily replaced by a revision on trial. */
    fun inUse(rows: List<AppKnowledgeDraft>, appName: String): AppKnowledgeDraft? {
        val app = rows.filter { it.appName == appName }
        val shadowed = app.filter { it.stage == AppKnowledgeStage.Trial }.mapNotNull { it.revises }.toSet()
        return app.firstOrNull { (it.stage == AppKnowledgeStage.Trial || it.stage == AppKnowledgeStage.Verified) && it.id !in shadowed }
    }
}

/** A run to look at when drafting: [end] and [outcome] are its end state and the outcome judged after the answer was handed in. */
data class AppRunInput(
    val runId: String, val goal: String, val end: TaskState, val outcome: RunOutcome, val events: List<RunEvent>, val tools: ToolIndex,
)

/**
 * Which kind a run's course in a given app is: [Done] got done smoothly; [Bumpy] got done but had errors, unchanged screens or going back and forth on the way;
 * [NotDone] didn't get done or got done only in part. The last two are lessons for "taking fewer detours next time". [wire] is the outcome written to the model in the request.
 */
enum class AppRunKind(val wire: String) { Done("done"), Bumpy("bumpy"), NotDone("not_done") }

/**
 * Turn a run's course in a given app into a revision of this app's knowledge supplement: one model request (no tools), given this app's built-in description,
 * the supplement in use, the outcome and a condensed action list (with error codes and whether the screen changed), asking back for the full text of the supplement after the change; when nothing is worth adding (the most common case) nothing is produced.
 *
 * The supplement handed back is accepted as is; one that contains things like passwords or verification codes is rejected as a whole.
 */
class AppKnowledgeDrafter(private val model: ChatModel) {
    suspend fun draft(run: AppRunInput, app: KnowledgeEntry, builtIn: String?, current: AppKnowledgeDraft?, id: String, atMs: Long): AppKnowledgeDraft? {
        if (app.surface != Surface.Android || app.packages.isEmpty()) return null
        if (Eligibility.interrupted(run.events) != null || run.events.any { it is RunEvent.Replay && it.matched }) return null
        val lines = ActionDigest.of(run.events, run.tools).filter { it.where in app.packages }
        val kind = kind(run.end, run.outcome, lines, run.tools) ?: return null
        // For a supplement already verified, one smooth success mostly says nothing new (the model would just reply NONE): don't send the request
        if (kind == AppRunKind.Done && current?.stage == AppKnowledgeStage.Verified) return null
        val said = when (val end = run.end) {
            is TaskState.Succeeded -> end.answer
            is TaskState.Failed -> end.reason
            else -> return null
        }
        val existing = current?.let { facts(it.markdown) }
        val request = Prompts.fill(INPUT, mapOf(
            "app" to app.display + " (" + app.packages.joinToString(", ") + ")",
            "outcome" to kind.wire,
            "goal" to run.goal,
            "said" to said,
            "built_in" to builtIn.orEmpty(),
            "current" to existing.orEmpty(),
            "actions" to ActionDigest.render(lines),
        ))
        val reply = try {
            model.complete(PROMPT, listOf(Message(Role.User, listOf(Part.Text(request)), Author.Mika)), emptyList())
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { return null }
        val raw = SkillDrafter.stripFence(reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text })
        if (raw.isEmpty() || raw.equals(NOTHING, ignoreCase = true)) return null
        if (!valid(raw, run.tools)) return null
        val facts = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
        if (facts == existing) return null
        return AppKnowledgeDraft(id, app.name, app.packages.first(), facts, run.runId, AppKnowledgeStage.Draft, atMs,
            lesson = kind != AppRunKind.Done, revises = current?.id, display = app.display)
    }

    companion object {
        /** When it got done smoothly, at least this many effective actions in this app are needed for it to be worth writing (the same threshold as drafting personal skills). */
        const val MIN_DONE_ACTIONS = Eligibility.MIN_ACTIONS
        /** A lesson needs at least this many steps acted in this app: one that stops after a step or two was most likely stuck at the start (not signed in, won't open) and says nothing about the UI. */
        const val MIN_LESSON_ACTIONS = 3
        /** This many actions that errored or left the screen unchanged count as bumpy: missing a tap once is common, twice means the entry point or UI differs from what was expected. */
        const val BUMPY_MISSES = 2
        /** This many going-backs count as a detour: going back once after viewing details is normal, twice is most likely taking a wrong entry point and backing out. */
        const val BUMPY_BACKS = 2
        /** The supplement has at most this many items and characters: it is appended after the description when injected and should not be longer than the description itself. */
        const val MAX_FACTS = 12
        const val MAX_CHARS = 1500
        /** When the model means "nothing worth adding", it replies with only this word. */
        const val NOTHING = "NONE"

        val PROMPT: String by lazy { Prompts.role("app_knowledge") }
        private val INPUT: String by lazy { Prompts.role("app_knowledge_input") }

        private val TOOL_MENTION = Regex("`([a-z][a-z0-9_]*)`")
        /**
         * The fact lines of a supplement: remove the header, headings and blank lines, and prefix "- " to lines that don't start with it. Older versions drafted the whole APP.md;
         * this way those can still be revised and compared for which lines changed.
         */
        fun facts(markdown: String): String = FrontMatter.parse(markdown).second.lines().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .joinToString("\n") { if (it.startsWith("- ")) it else "- " + it.removePrefix("-").removePrefix("*").trim() }

        /** Which kind this run's course in [app] is; null when not worth learning (cancelled, couldn't be judged, failed the check, too few actions). */
        fun kind(end: TaskState, outcome: RunOutcome, lines: List<ActionLine>, tools: ToolIndex): AppRunKind? {
            val misses = lines.count { it.error != null || it.changed == false }
            val backs = lines.count { tools.verb(it.tool) == Verb.Back }
            val bumpy = lines.size >= MIN_LESSON_ACTIONS && (misses >= BUMPY_MISSES || backs >= BUMPY_BACKS)
            val notDone = (end is TaskState.Succeeded && (outcome == RunOutcome.Partial || outcome == RunOutcome.NotPossible)) ||
                (end is TaskState.Failed && (end.kind == FailKind.GaveUp || end.kind == FailKind.StepLimit || end.kind == FailKind.TokenLimit))
            return when {
                LearnGate.done(end, outcome) -> when {
                    bumpy -> AppRunKind.Bumpy
                    lines.count { it.error == null } >= MIN_DONE_ACTIONS -> AppRunKind.Done
                    else -> null
                }
                notDone && lines.size >= MIN_LESSON_ACTIONS -> AppRunKind.NotDone
                else -> null
            }
        }

        /** Among the apps acted in on the phone this time, the ones that have a knowledge entry (in order, each once). Apps without an entry have nowhere to attach a supplement, so nothing is learned. */
        fun touched(events: List<RunEvent>, tools: ToolIndex, knowledge: KnowledgeStore): List<KnowledgeEntry> =
            ActionDigest.of(events, tools).mapNotNull { it.where }.distinct()
                .mapNotNull { knowledge.byPackage(it)?.takeIf { e -> e.surface == Surface.Android } }.distinctBy { it.name }

        /** Only fact lines starting with "- ", count and characters within the limits, no unregistered tool names mentioned, and no hit from the sensitive filter. */
        private fun valid(facts: String, tools: ToolIndex): Boolean {
            val lines = facts.lines().filter { it.isNotBlank() }
            return lines.isNotEmpty() && lines.size <= MAX_FACTS && facts.length <= MAX_CHARS &&
                lines.all { it.startsWith("- ") && it.length > 4 } &&
                TOOL_MENTION.findAll(facts).all { it.groupValues[1] in tools.names } &&
                SensitiveFilter.hit(facts) == null
        }
    }
}
