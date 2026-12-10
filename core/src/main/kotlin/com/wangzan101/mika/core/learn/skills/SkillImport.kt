// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.skills

import com.wangzan101.mika.core.learn.knowledge.FrontMatter

/**
 * Turns a SKILL.md shared by someone else into a draft waiting to be accepted (#165). No model involved, and it does not go straight to trial: the user must look at it in "To review" and accept it before it is used.
 * The code writes the source as imported ([PersonalSkill.SOURCE_IMPORTED]) and removes the lines used by self-learning; format, size and sensitive content go through the same validation as self-learned drafts
 * ([SkillDrafter.validate]). Built-in skill names can't be used; if a personal skill with the same name exists, it becomes an update draft for it, and the changed lines can be seen before accepting.
 */
object SkillImport {
    sealed interface Result {
        /** The ID and draft used when putting it in the waiting list. */
        data class Ready(val id: String, val skill: PersonalSkill) : Result
        /** Not accepted: [problem] is a code from [SkillDrafter.validate], or `builtin_name`, `draft_pending`. */
        data class Rejected(val problem: String) : Result
    }

    /** Lines that only mean something on this phone (source, which run it was learned from, update target); removed when sharing, rewritten by the code on import. */
    private val LOCAL_FIELDS = listOf("updates", "learned_from", "source")

    /** Full text for sharing: [LOCAL_FIELDS] removed, the rest as is. */
    fun shareable(markdown: String): String =
        LOCAL_FIELDS.fold(markdown.replace("\r\n", "\n")) { m, k -> PersonalSkills.withoutField(m, k) }

    /** Fields recognized in a standard SKILL.md header; Mika's extra ones (display, aliases...) are moved into `metadata` on export. */
    private val STANDARD_FIELDS = setOf("name", "description", "license", "compatibility", "allowed-tools", "metadata")

    /** Full text exported for other vendors: Mika's own header fields are moved into `metadata`, the body as is. */
    fun standardMarkdown(markdown: String): String {
        val p = SkillYaml.parse(markdown)
        if (!p.hadHeader) return markdown
        val extra = p.fields.filterKeys { it !in STANDARD_FIELDS }
        if (extra.isEmpty()) return markdown
        val metadata = LinkedHashMap(SkillYaml.map(p.fields, "metadata")).apply { putAll(extra) }
        val fields = LinkedHashMap(p.fields.filterKeys { it in STANDARD_FIELDS }).apply { put("metadata", metadata) }
        return SkillYaml.render(fields, p.body)
    }

    fun prepare(
        raw: String, store: PersonalSkills, builtinNames: Set<String>,
        toolNames: Set<String>, scriptTool: String?, runnableScripts: Set<String> = emptySet(),
        id: String, now: Long,
    ): Result {
        if (raw.length > SkillDrafter.MAX_CHARS * 2) return Result.Rejected("too_long")
        val md = PersonalSkills.withField(shareable(SkillDrafter.stripFence(raw)), "source", PersonalSkill.SOURCE_IMPORTED)
        SkillDrafter.validate(md, toolNames, scriptTool, runnableScripts)?.let { return Result.Rejected(it) }
        val name = FrontMatter.parse(md).first["name"] as String
        if (name in builtinNames) return Result.Rejected("builtin_name")
        if (store.pending().any { it.name == name || it.replacesDraftOf == name }) return Result.Rejected("draft_pending")
        val existing = store.get(name)
        return Result.Ready(id, PersonalSkill(
            name = name, markdown = md, status = SkillStatus.pending,
            learnedFrom = null, replacesDraftOf = existing?.name,
            createdAt = now, outcomes = emptyList(),
            baseHash = existing?.let { PersonalSkills.fingerprint(it.markdown) },
            source = PersonalSkill.SOURCE_IMPORTED,
        ))
    }
}

/**
 * Turns skills found on import ([SkillDiscovery]) into personal skills to save: those in another vendor's standard format keep the whole directory as is (SKILL.md not changed by a single character),
 * with the source and import-time fixes written into [SkillOrigin]; those already in Mika's format (passing [SkillDrafter.validate], no attachments) are saved as Mika skills as before.
 */
object SkillImporter {
    /** The name used when adding, and its relation to existing skills. */
    data class Placement(val name: String, val replaces: Boolean, val renamed: Boolean)

    /**
     * Name: one clashing with a built-in skill gets `-imported` appended; one clashing with an existing personal skill counts as an update if it is the same source and same path (replaced as a whole, old version archived),
     * otherwise it gets a sequence number. [reserved] are the names already taken in the same batch.
     */
    fun place(c: ImportCandidate, origin: SkillOrigin, store: PersonalSkills, builtinNames: Set<String>, reserved: Set<String> = emptySet()): Placement {
        var base = c.name
        var renamed = false
        if (base in builtinNames) { base = "${base.take(55)}-imported"; renamed = true }
        val existing = store.get(base)
        if (existing != null && base !in reserved && existing.origin?.url != null &&
            existing.origin.url == origin.url && existing.origin.path == c.path) return Placement(base, replaces = true, renamed = renamed)
        if (existing == null && base !in reserved && store.pending().none { it.name == base }) return Placement(base, replaces = false, renamed = renamed)
        var i = 2
        while (true) {
            val n = "${base.take(60)}-$i"
            if (store.get(n) == null && n !in reserved && n !in builtinNames && store.pending().none { it.name == n }) return Placement(n, replaces = false, renamed = true)
            i++
        }
    }

    /** Already in Mika's format: no attachments, and passes Mika's own validation. */
    fun isMikaFormat(c: ImportCandidate, toolNames: Set<String>, scriptTool: String?, runnableScripts: Set<String>): Boolean =
        c.files.isEmpty() && SkillDrafter.validate(c.markdown, toolNames, scriptTool, runnableScripts) == null

    /** The skill and attachments to save. [status] is usually trial (Add tapped on the preview page); those imported in a conversation go to review. */
    fun build(c: ImportCandidate, origin: SkillOrigin, name: String, status: SkillStatus, now: Long, mikaFormat: Boolean): Pair<PersonalSkill, Map<String, ByteArray>> {
        val o = origin.copy(
            path = c.path, treeHash = c.treeHash, license = c.meta.license, adapters = c.fixes,
            format = if (mikaFormat) SkillOrigin.FORMAT_MIKA else SkillOrigin.FORMAT_STANDARD,
            display = c.codexDisplay, manualOnly = c.manualOnly, mcp = c.mcp, importedAt = now,
        )
        val md = if (mikaFormat) PersonalSkills.withName(PersonalSkills.withField(SkillImport.shareable(c.markdown), "source", PersonalSkill.SOURCE_IMPORTED), name)
            else c.markdown
        return PersonalSkill(
            name = name, markdown = md, status = status, learnedFrom = null, replacesDraftOf = null,
            createdAt = now, outcomes = emptyList(), source = PersonalSkill.SOURCE_IMPORTED, origin = o,
        ) to (if (mikaFormat) emptyMap() else c.files)
    }
}
