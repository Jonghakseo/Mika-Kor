// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.memory.ui

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.core.learn.memory.MemoryIndex
import com.wangzan101.mika.core.learn.memory.MemoryItem
import com.wangzan101.mika.core.learn.memory.MemoryKind
import com.wangzan101.mika.core.learn.memory.MemoryRejected
import com.wangzan101.mika.core.learn.memory.MemorySource
import com.wangzan101.mika.core.learn.memory.MemoryStatus
import com.wangzan101.mika.core.learn.memory.MemoryStore
import com.wangzan101.mika.core.learn.memory.TaskMemory
import com.wangzan101.mika.core.learn.memory.TaskMemoryStore
import com.wangzan101.mika.core.learn.knowledge.FrontMatter
import com.wangzan101.mika.core.learn.skills.SkillDrafter
import com.wangzan101.mika.core.learn.skills.SkillImport
import com.wangzan101.mika.core.learn.skills.SkillMeta
import com.wangzan101.mika.skills.SkillImportFlow
import com.wangzan101.mika.core.assembly.knownToolNames
import com.wangzan101.mika.core.learn.skills.PersonalSkill
import com.wangzan101.mika.core.learn.skills.PersonalSkills
import com.wangzan101.mika.core.learn.skills.SkillStatus
import com.wangzan101.mika.core.learn.knowledge.AppKnowledgeDraftStore
import com.wangzan101.mika.core.learn.knowledge.AppKnowledgeDrafter
import com.wangzan101.mika.core.learn.knowledge.AppKnowledgeStage
import com.wangzan101.mika.core.learn.knowledge.AppKnowledgeTrial
import com.wangzan101.mika.settings.MemorySettings
import com.wangzan101.mika.settings.MemorySwitches
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import com.wangzan101.mika.i18n.uiLocale
import com.wangzan101.mika.core.assembly.knownTools
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.settings.ui.models.edit
import com.wangzan101.mika.voice.ui.nameOf

/** Three segments of the page: saved, personal skills, waiting for your review (how-tos pending approval + skill and app knowledge drafts). */
enum class Segment { Memories, Skills, Pending }

/** One memory in the list; [source] is "You said on Oct 23: "..."" or "Written by you". */
data class Row(
    val id: String, val kind: MemoryKind, val content: String, val keywords: List<String>, val source: String,
    val pinned: Boolean, val pending: Boolean, val replaces: String?,
)

/** [clearStage]: 0 not clearing, 1 first confirmation, 2 second confirmation. [message] is a one-off notice (such as "I don't remember this kind of information"). */
data class MemoryUi(
    val segment: Segment = Segment.Memories,
    val query: String = "",
    val pending: List<Row> = emptyList(),
    val rows: List<Row> = emptyList(),
    val brokenNotice: String? = null,
    val switches: MemorySwitches = MemorySwitches(),
    val message: String? = null,
    val clearStage: Int = 0,
    val skills: SkillsUi = SkillsUi(),
) {
    /** Count for the "To review" segment: memories pending approval + skill drafts + app knowledge drafts not yet accepted. */
    val pendingCount: Int get() = pending.size + skills.drafts.size + skills.appKnowledge.count { it.stage == AppKnowledgeStage.Draft }
}

/**
 * State of the "Memory & skills" page: segments, search (an empty query sorts by update time, newest first), how-tos pending approval pinned at the top, edit, pin, delete, add by hand,
 * clear all (two confirmations) and three switches. For the skills segment see [SkillsUi].
 */
class MemoryViewModel(
    private val store: MemoryStore,
    private val settings: MemorySettings,
    private val skills: PersonalSkills?,
    scope: CoroutineScope,
    brokenNotice: StateFlow<String?> = MutableStateFlow(null),
    /** Clear all: deletes the memory file, corrupt files set aside and personal skills, and rebuilds the key. */
    private val wipe: () -> Unit = { store.clearAll() },
    private val clock: () -> Long = System::currentTimeMillis,
    /** A memory was deleted: notes in conversations that point to it are removed too. */
    private val onForgotten: (String) -> Unit = {},
    /** Checks the tool names mentioned when an edited skill is accepted. */
    private val toolNames: Set<String> = knownToolNames(),
    /** Name of the tool that runs skill scripts. */
    private val scriptTool: String? = knownTools().nameOf(Verb.RunBundledScript),
    /** When an edited skill is accepted: if it mentions the script-running tool, the script must be one marked as runnable in the manifest. */
    private val runnableScripts: Set<String> = emptySet(),
    private val appDrafts: AppKnowledgeDraftStore? = null,
    /** Names of built-in skills: imported skills can't use them. */
    private val builtinSkillNames: Set<String> = emptySet(),
    /** Clears the local trace after a demonstration draft is accepted, rejected or deleted. */
    private val onSkillRetired: (PersonalSkill) -> Unit = {},
    /** Cross-conversation task summaries; null when the switch is off or none is given. */
    private val taskMemory: TaskMemoryStore? = null,
) {
    private val local = MutableStateFlow(MemoryUi())
    private val skillsVersion = MutableStateFlow(0)

    /** Cross-conversation task summaries (newest first); always empty when the switch is off. */
    val tasks: StateFlow<List<TaskMemory>> = taskMemory?.items ?: MutableStateFlow(emptyList())

    val ui: StateFlow<MemoryUi> = combine(local, store.items, settings.switches, brokenNotice, skillsVersion) { l, items, sw, broken, _ ->
        val all = filtered(items, l.query)
        l.copy(
            pending = all.filter { it.status == MemoryStatus.pending }.map(::row),
            rows = all.filter { it.status == MemoryStatus.active }.map(::row),
            brokenNotice = broken, switches = sw,
            skills = skillsUi(),
        )
    }.stateIn(scope, SharingStarted.Eagerly, MemoryUi())

    fun select(s: Segment) = local.update { it.copy(segment = s) }
    fun search(q: String) = local.update { it.copy(query = q) }
    fun dismissMessage() = local.update { it.copy(message = null) }

    /** Adds one by hand ([id] null) or edits one ([id] given): returns null when it passes, or the reason when it doesn't, for the input dialog to show itself (the dialog stays open and the typed text isn't lost). */
    fun save(id: String?, kind: MemoryKind, content: String, keywords: List<String>): String? {
        val source = MemorySource("manual", atMs = clock())
        val result = if (id == null) store.add(kind, content, keywords, source) else store.update(id, content, keywords, source)
        return when ((result.exceptionOrNull() as? MemoryRejected)?.code) {
            null -> null
            "sensitive" -> tr(R.string.memory_sensitive)
            "too_long" -> tr(R.string.memory_too_long)
            "memory_full" -> tr(R.string.memory_full)
            "unavailable" -> tr(R.string.memory_unavailable)
            else -> tr(R.string.memory_not_changed)
        }
    }

    fun setPinned(id: String, pinned: Boolean) = store.setPinned(id, pinned)
    fun delete(id: String) {
        if (store.forget(id).isSuccess) onForgotten(id)
    }
    fun approve(id: String) { store.approve(id) }
    /**
     * "No thanks" on a how-to pending approval: if it edits an existing item, the original is restored and stays in effect; only a new item, which has no old content, is deleted.
     */
    fun reject(id: String) {
        val item = store.items.value.firstOrNull { it.id == id } ?: return
        if (item.status != MemoryStatus.pending) return
        if (item.replaces.isNullOrBlank()) delete(id) else store.revertPending(id)
    }

    fun requestClear() = local.update { it.copy(clearStage = 1) }
    fun cancelClear() = local.update { it.copy(clearStage = 0) }
    fun confirmClear() {
        val stage = local.value.clearStage
        if (stage == 2) wipe()
        local.update { it.copy(clearStage = if (stage == 1) 2 else 0) }
        skillsVersion.update { it + 1 }
    }

    fun setSwitches(transform: (MemorySwitches) -> MemorySwitches) = settings.update(transform)

    /** Deletes one task summary (the experience cache used for cross-conversation lookup). */
    fun deleteTask(id: String) { taskMemory?.forget(id) }

    private fun filtered(items: List<MemoryItem>, query: String): List<MemoryItem> =
        if (query.isBlank()) items.sortedByDescending { it.updatedAt }
        // The user is looking things up: list every item whose content or keywords contain the searched words
        else MemoryIndex(items).lookup(query, items.size.coerceAtLeast(1), includePending = true).map { it.first }

    private fun row(m: MemoryItem) = Row(m.id, m.kind, m.content, m.keywords, sourceLine(m.source), m.pinned, m.status == MemoryStatus.pending, m.replaces)

    // ---- Skills segment ----
    private fun skillsUi(): SkillsUi = skills?.let { SkillsUi.of(it, appDrafts) } ?: SkillsUi()
    private fun skillsChanged() = skillsVersion.update { it + 1 }

    /**
     * Accepts a draft; [edited] is the full text the user changed, which has to pass the same format and safety checks as a drafted one; if it doesn't, it is not accepted and the reason is given.
     * Imported drafts were written by someone else, so they are checked again even when unchanged; self-learning drafts were checked against that run's tools when drafted, so unchanged ones are not checked again.
     */
    fun approveSkill(draftId: String, edited: String? = null) {
        val p = skills ?: return
        // Imported skills in another vendor's standard format are saved as is, not checked against Mika's five subsections (sensitive content only gets a notice at import)
        val checked = if (p.drafts()[draftId]?.standardImport == true) null
            else edited ?: p.drafts()[draftId]?.takeIf { it.imported }?.markdown
        val problem = checked?.let { SkillDrafter.validate(it, toolNames, scriptTool, runnableScripts) }
        if (problem != null) {
            local.update { it.copy(message = SKILL_PROBLEMS[problem] ?: tr(R.string.skill_bad_format)) }
            return
        }
        val before = p.drafts()[draftId]
        if (p.approve(draftId, edited) == null) {
            local.update { it.copy(message = tr(R.string.skill_changed)) }
        } else before?.let(onSkillRetired)
        skillsChanged()
    }

    fun rejectSkill(draftId: String) {
        val before = skills?.drafts()?.get(draftId)
        skills?.reject(draftId)
        before?.let(onSkillRetired)
        skillsChanged()
    }

    /**
     * Imports the full text of a skill someone shared: if it passes the checks, it goes into "To review" and the page switches there, returning null; if not, returns the reason for the import dialog to show itself (the dialog stays open and the pasted text isn't lost).
     */
    fun importSkill(text: String): String? {
        val p = skills ?: return tr(R.string.skill_bad_format)
        return when (val r = SkillImport.prepare(text, p, builtinSkillNames, toolNames, scriptTool, runnableScripts, UUID.randomUUID().toString(), clock())) {
            is SkillImport.Result.Ready -> {
                p.putPending(r.id, r.skill)
                skillsChanged()
                local.update { it.copy(segment = Segment.Pending, message = tr(R.string.skill_imported)) }
                null
            }
            is SkillImport.Result.Rejected -> SKILL_PROBLEMS[r.problem] ?: tr(R.string.skill_bad_format)
        }
    }

    /** Flow used by the "Import a skill" page and the skill market (find skills, add to trial, check for updates, export zip). */
    val importFlow: SkillImportFlow? by lazy {
        skills?.let { SkillImportFlow(it, builtinSkillNames, toolNames, scriptTool, runnableScripts, clock = clock) }
    }

    /** The import page added [count] of them: refresh the list, switch to the "Skills" segment and say so. */
    fun importedSkills(count: Int) {
        skillsChanged()
        if (count > 0) local.update { it.copy(segment = Segment.Skills, message = tr(R.string.skill_import_added, count)) }
    }

    fun skill(name: String): PersonalSkill? = skills?.get(name)

    fun say(message: String) = local.update { it.copy(message = message) }

    fun approveAppDraft(id: String) { appDrafts?.approve(id); skillsChanged() }
    fun rejectAppDraft(id: String) { appDrafts?.reject(id); skillsChanged() }

    fun suspendSkill(name: String) = changeSkill(name) { it.copy(status = SkillStatus.suspended) }

    /** Clear old outcomes on restore, so that one hitch next time doesn't disable it again right away. */
    fun restoreSkill(name: String) = changeSkill(name) {
        it.copy(status = it.restoredStatus(), outcomes = emptyList())
    }

    fun deleteSkill(name: String) {
        val before = skills?.get(name)
        skills?.remove(name)
        before?.let(onSkillRetired)
        skillsChanged()
    }

    /**
     * Edits the full text of an accepted skill directly (#956): passes the same checks as accepting and importing, and returns the reason if it fails (shown in the edit dialog, text not lost);
     * the name in the header is aligned with the directory name, and source, outcomes and status are untouched; update archives the old version first, so "Restore previous version" still works.
     */
    fun editSkill(name: String, text: String): String? {
        val p = skills ?: return tr(R.string.skill_bad_format)
        // Imported standard skill: however the text is edited, it is saved as is and marked "Edited on this phone" (a check for upstream updates warns it would be replaced)
        if (p.get(name)?.standardImport == true) {
            p.update(name) { it.copy(markdown = text, origin = it.origin?.copy(edited = true)) } ?: return tr(R.string.skill_changed)
            skillsChanged()
            return null
        }
        SkillDrafter.validate(text, toolNames, scriptTool, runnableScripts)?.let { return SKILL_PROBLEMS[it] ?: tr(R.string.skill_bad_format) }
        p.update(name) { it.copy(markdown = PersonalSkills.withName(text, name)) } ?: return tr(R.string.skill_changed)
        skillsChanged()
        return null
    }

    fun restorePreviousSkill(name: String) {
        val p = skills ?: return
        val revision = p.revisions(name).firstOrNull() ?: return
        if (!p.restore(revision.id)) local.update { it.copy(message = tr(R.string.skill_restore_failed)) }
        skillsChanged()
    }

    private fun changeSkill(name: String, change: (PersonalSkill) -> PersonalSkill) {
        val p = skills ?: return
        p.get(name)?.let { p.put(change(it)) }
        skillsChanged()
    }

    companion object {
        private val SKILL_PROBLEMS get() = mapOf(
            "sensitive" to tr(R.string.memory_sensitive),
            "invalid_name" to tr(R.string.skill_invalid_name),
            "missing_description" to tr(R.string.skill_missing_description),
            "missing_section" to tr(R.string.skill_missing_section),
            "too_long" to tr(R.string.skill_too_long),
            "unknown_tool" to tr(R.string.skill_unknown_tool),
            "builtin_name" to tr(R.string.skill_builtin_name),
            "draft_pending" to tr(R.string.skill_draft_pending),
        )

        fun sourceLine(s: MemorySource): String =
            if (s.type == "manual") tr(R.string.memory_manual)
            else SimpleDateFormat(tr(R.string.date_pattern_md), uiLocale()).format(Date(s.atMs)).let { day ->
                // Learned by Mika itself: the quote is the sentence in which the user made the request, so it must not be presented as "you said"
                if (s.type == com.wangzan101.mika.core.learn.memory.MemoryContext.INFERRED) tr(R.string.memory_inferred, day, s.quote.orEmpty())
                else if (s.channel != null && s.channel != "Ui") tr(R.string.memory_said_via, day, s.channel, s.quote.orEmpty())
                else tr(R.string.memory_said, day, s.quote.orEmpty())
            }
    }
}

/**
 * One app knowledge addition. For a pending one: [revision] true is a revision of the one in use, otherwise it is a first addition;
 * [changedLines] are the lines added and removed relative to the one in use (relative to blank for a first addition).
 * [replaced]: an accepted revision is on trial and temporarily replaces this one (not injected; it comes back when the revision is archived).
 */
data class AppKnowledgeRow(val id: String, val name: String, val markdown: String, val stage: AppKnowledgeStage,
    val revision: Boolean = false, val changedLines: List<String> = emptyList(), val replaced: Boolean = false)

/** Content of the skills segment: drafts waiting to be accepted and accepted personal skills (those in use first). */

data class SkillsUi(val drafts: List<SkillRow> = emptyList(), val installed: List<SkillRow> = emptyList(),
    val appKnowledge: List<AppKnowledgeRow> = emptyList()) {
    companion object {
        fun of(skills: PersonalSkills, appDrafts: AppKnowledgeDraftStore? = null): SkillsUi {
            val installed = skills.list()
            val byName = installed.associateBy { it.name }
            val drafts = skills.drafts().map { (id, d) ->
                row(id, d).copy(changedLines = d.replacesDraftOf?.let { byName[it] }?.let { changedLines(it.markdown, d.markdown) }.orEmpty())
            }
            val all = appDrafts?.all().orEmpty()
            val byId = all.associateBy { it.id }
            val appRows = all.filter { it.stage != AppKnowledgeStage.Archived }.map { d ->
                val row = AppKnowledgeRow(d.id, d.display.ifBlank { d.appName }, d.markdown, d.stage)
                if (d.stage != AppKnowledgeStage.Draft) row.copy(replaced = AppKnowledgeTrial.inUse(all, d.appName)?.id != d.id)
                else row.copy(revision = d.revises != null,
                    changedLines = changedLines(d.revises?.let { byId[it] }?.markdown?.let(AppKnowledgeDrafter::facts).orEmpty(), d.markdown))
            }
            return SkillsUi(drafts, installed.sortedBy { it.status == SkillStatus.suspended }.map { row(it.name, it, skills) }, appRows)
        }

        private fun row(id: String, s: PersonalSkill, skills: PersonalSkills? = null): SkillRow {
            val origin = s.origin
            if (s.standardImport && origin != null) {
                val meta = SkillMeta.of(s.markdown)
                return SkillRow(
                    id, s.name, origin.display ?: meta.display ?: meta.name?.takeIf { it != s.name } ?: s.name, meta.description,
                    s.markdown, suspended = s.status == SkillStatus.suspended, trial = s.status == SkillStatus.trial,
                    canRestore = skills?.revisions(s.name)?.isNotEmpty() == true,
                    recent = s.outcomes.takeLast(3).map(::outcomeLabel), imported = true,
                    standard = true, origin = origin.label().takeIf { origin.url != null }, fixes = origin.adapters, edited = origin.edited,
                    files = skills?.files(s.name).orEmpty(), canUpdate = origin.url?.startsWith("http") == true,
                )
            }
            val meta = FrontMatter.parse(s.markdown).first
            return SkillRow(
                id, s.name, (meta["display"] as? String)?.takeIf { it.isNotBlank() } ?: s.name, meta["description"] as? String ?: "",
                s.markdown, suspended = s.status == SkillStatus.suspended, trial = s.status == SkillStatus.trial,
                canRestore = skills?.revisions(s.name)?.isNotEmpty() == true,
                recent = s.outcomes.takeLast(3).map(::outcomeLabel),
                userCreated = s.createdByUser,
                imported = s.imported,
                origin = origin?.label()?.takeIf { origin.url != null },
                canUpdate = origin?.url?.startsWith("http") == true,
            )
        }

        /** An update draft relative to the original (skill or app knowledge addition): "+ " for added lines, "- " for removed lines (blank lines not compared). */
        fun changedLines(old: String, new: String): List<String> {
            val before = old.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
            val after = new.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
            return after.filter { it !in before }.map { "+ $it" } + before.filter { it !in after }.map { "- $it" }
        }

        private fun outcomeLabel(o: String) = when (o) {
            "verified" -> tr(R.string.verify_passed)
            "unverified" -> tr(R.string.verify_unverified)
            "verifier_rejected" -> tr(R.string.verify_returned)
            else -> tr(R.string.capsule_failed)
        }
    }
}

/** [id] is the draft ID (the skill name for accepted ones); [changedLines] are the lines an update draft changed relative to the original skill. */
data class SkillRow(
    val id: String, val name: String, val display: String, val description: String, val markdown: String,
    val suspended: Boolean = false, val trial: Boolean = false, val canRestore: Boolean = false,
    val recent: List<String> = emptyList(), val changedLines: List<String> = emptyList(),
    /** Written down at the user's request during a task (not learned from a task that got done). */
    val userCreated: Boolean = false,
    /** Imported using the full text someone shared. */
    val imported: Boolean = false,
    /** Imported skill in another vendor's standard format, saved as is. */
    val standard: Boolean = false,
    /** Source (such as `github.com/anthropics/skills · skills/pdf`). */
    val origin: String? = null,
    /** Fix codes applied at import. */
    val fixes: List<String> = emptyList(),
    /** Edited on this phone after import. */
    val edited: Boolean = false,
    /** Attachments besides SKILL.md. */
    val files: List<String> = emptyList(),
    /** Imported through a link, so upstream updates can be checked. */
    val canUpdate: Boolean = false,
)
