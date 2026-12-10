// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.skills

/** pending: a draft; trial: accepted, no task done with it yet; active: a task got done with it (see LearnGate); suspended: not working lately. */
@Suppress("EnumEntryName")
enum class SkillStatus { active, pending, suspended, trial }

/**
 * The user's own skills: distilled from tasks that got done and accepted by the user (or drafts waiting to be accepted).
 * [markdown] is the whole SKILL.md (including the header); [replacesDraftOf] is the name of the existing skill an "update" draft points to;
 * [outcomes] are the results of the last few uses (for the suspension rules).
 */
data class PersonalSkill(
    val name: String,
    val markdown: String,
    val status: SkillStatus,
    val learnedFrom: String?,
    val replacesDraftOf: String?,
    val createdAt: Long,
    val outcomes: List<String>,
    /** Fingerprint of the original text read when the update draft was drafted; the original must be read again and checked before accepting. */
    val baseHash: String? = null,
    /**
     * Where it came from: [SOURCE_USER] means the user asked for it to be written down in a task (`skill_save`); [SOURCE_IMPORTED] means it is an import of a SKILL.md shared by someone else
     * (see [SkillImport]); null means it was distilled from a task that got done.
     */
    val source: String? = null,
    /** Where an imported skill came from (see [SkillOrigin]); one in another vendor's standard format ([SkillOrigin.standard]) keeps the whole directory as is, with a note added on read. */
    val origin: SkillOrigin? = null,
) {
    /** An imported skill in another vendor's standard format, saved as is: not checked against Mika's five sections, and self-learning does not draft updates to it. */
    val standardImport: Boolean get() = origin?.standard == true

    val createdByUser: Boolean get() = source == SOURCE_USER
    val imported: Boolean get() = source == SOURCE_IMPORTED

    /** Which level to go back to when restored after suspension: those that never got a task done (distilled, or written down at the user's request) go back to trial, those that did go back to regular use. */
    fun restoredStatus(): SkillStatus =
        if ((learnedFrom != null || createdByUser || imported) && SkillResult.verified.name !in outcomes) SkillStatus.trial else SkillStatus.active

    companion object {
        const val SOURCE_USER = "user"
        const val SOURCE_IMPORTED = "imported"
    }
}

data class SkillRevision(val id: String, val operation: String, val atMs: Long)

/** Storage of personal skills and drafts waiting to be accepted; persisting to disk is implemented in the app layer. */
interface PersonalSkills {
    /** Accepted ones (in use and suspended), excluding drafts. */
    fun list(): List<PersonalSkill>
    fun get(name: String): PersonalSkill?
    fun put(s: PersonalSkill)
    fun remove(name: String)
    /** Read-modify-write of one skill, mutually exclusive with other writes (nothing is lost when parallel tasks record results at the same time); [transform] returning null means no change. Returns the changed skill. */
    fun update(name: String, transform: (PersonalSkill) -> PersonalSkill?): PersonalSkill?

    fun pending(): List<PersonalSkill>
    /** Drafts waiting to be accepted, by draft ID (used when the UI accepts or declines them). */
    fun drafts(): Map<String, PersonalSkill>
    fun putPending(id: String, s: PersonalSkill)
    /** Accepts a draft: it becomes a personal skill in use (an update draft overwrites [PersonalSkill.replacesDraftOf]); [editedMarkdown] is the full text as edited by the user. Draft does not exist -> null. */
    fun approve(id: String, editedMarkdown: String? = null): PersonalSkill?
    fun reject(id: String)
    fun revisions(name: String): List<SkillRevision> = emptyList()
    fun restore(revision: String): Boolean = false

    /** Files in the skill directory other than SKILL.md and meta.json (relative paths, sorted); only imported standard skills have them. */
    fun files(name: String): List<String> = emptyList()
    fun readFile(name: String, rel: String): ByteArray? = null
    /** Attachments carried by the pending draft [id] (for preview and accepting). */
    fun draftFiles(id: String): Map<String, ByteArray> = emptyMap()

    /**
     * Import: saves the whole skill (SKILL.md as is + [files]). When [pendingId] is null it directly becomes a skill in use (one with the same name is archived first and replaced as a whole),
     * otherwise it goes to the to-review list.
     */
    fun putImported(s: PersonalSkill, files: Map<String, ByteArray>, pendingId: String? = null) {
        if (pendingId == null) put(s) else putPending(pendingId, s)
    }

    companion object {
        /** Version shown to the model: the first 12 characters of the original's fingerprint (read, then edit, passing it along when editing; a mismatch means it was changed in the meantime). */
        fun version(markdown: String): String = fingerprint(markdown).take(12)
        fun fingerprint(markdown: String): String = java.security.MessageDigest.getInstance("SHA-256")
            .digest(markdown.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        /** Skill name: lowercase letters, digits and hyphens; it is also the directory name. */
        val NAME = Regex("[a-z0-9]+(?:-[a-z0-9]+)*")

        /** Changes the header's `name:` line to [name] (when accepting an update draft or after the full text was edited, the header name must match the stored name); returns the text unchanged if there is no header. */
        fun withName(markdown: String, name: String): String = withField(markdown, "name", name)

        /** Replaces the header's [key] line with [value] (adds it if absent); duplicate fields are reduced to one; returns the text unchanged if there is no header. */
        fun withField(markdown: String, key: String, value: String): String {
            val lines = markdown.replace("\r\n", "\n").split("\n").toMutableList()
            if (lines.firstOrNull()?.trimEnd() != "---") return markdown
            val end = (1 until lines.size).firstOrNull { lines[it].trimEnd() == "---" } ?: return markdown
            val matches = (1 until end).filter { isField(lines[it], key) }
            if (matches.isEmpty()) lines.add(end, "$key: $value") else {
                lines[matches.first()] = "$key: $value"
                matches.drop(1).asReversed().forEach(lines::removeAt)
            }
            return lines.joinToString("\n")
        }

        /** Removes all [key] lines from the header; returns the text unchanged if there is no header or no such line. */
        fun withoutField(markdown: String, key: String): String {
            val lines = markdown.replace("\r\n", "\n").split("\n").toMutableList()
            if (lines.firstOrNull()?.trimEnd() != "---") return markdown
            val end = (1 until lines.size).firstOrNull { lines[it].trimEnd() == "---" } ?: return markdown
            val matches = (1 until end).filter { isField(lines[it], key) }
            if (matches.isEmpty()) return markdown
            matches.asReversed().forEach(lines::removeAt)
            return lines.joinToString("\n")
        }

        /** Like FrontMatter, accepts whitespace on both sides of the key name. */
        private fun isField(line: String, key: String): Boolean {
            val colon = line.indexOf(':')
            return colon > 0 && line.substring(0, colon).trim() == key
        }
    }
}
