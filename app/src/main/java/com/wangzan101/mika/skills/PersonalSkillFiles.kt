// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.skills

import com.wangzan101.mika.core.learn.knowledge.ScriptManifest
import com.wangzan101.mika.core.learn.skills.ImportedSkillNote
import com.wangzan101.mika.core.learn.skills.PersonalSkill
import com.wangzan101.mika.core.learn.skills.PersonalSkills
import com.wangzan101.mika.core.learn.skills.SkillDeps
import com.wangzan101.mika.core.learn.skills.SkillOrigin
import com.wangzan101.mika.core.learn.skills.SkillTree
import com.wangzan101.mika.core.learn.skills.SkillStatus
import com.wangzan101.mika.core.learn.skills.SkillRevision
import com.wangzan101.mika.core.workspace.AtomicFiles
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Personal skills `skills/personal/<name>/` and drafts waiting to be accepted `skills/pending/<id>/`, each holding `SKILL.md` + `meta.json`, in plain text
 * (personal info was already removed when they were distilled, so they are easy to view and debug). When SKILL.md can't be read or is missing, the skill is still listed and the skill directory reports it as "broken" instead of it silently disappearing.
 * Standard skills from elsewhere that were imported are stored in the same place as a whole directory, unchanged (with attachments such as scripts/ and references/ besides SKILL.md); the source is written in `origin` of meta.json;
 * the files of those skills in use or on trial are synced through [importedFiles] into the sandbox's `/opt/mika/skills/imported/<name>/`.
 */
class PersonalSkillFiles(dir: File) : PersonalSkills {
    private val root = File(dir, "skills")
    private val personalDir = File(root, "personal")
    private val pendingDir = File(root, "pending")
    private val archiveDir = File(root, "archive")
    private val journal = File(root, "changes.jsonl")

    private val restoreDir = File(root, "restore-staging")

    init {
        restoreDir.listFiles().orEmpty()
            .filter { it.isDirectory && PersonalSkills.NAME.matches(it.name) }
            .forEach { finishRestore(it) }
    }

    @Synchronized override fun list(): List<PersonalSkill> = readAll(personalDir)

    @Synchronized override fun get(name: String): PersonalSkill? =
        if (PersonalSkills.NAME.matches(name)) read(File(personalDir, name), name) else null

    @Synchronized override fun put(s: PersonalSkill) {
        require(PersonalSkills.NAME.matches(s.name)) { "invalid skill name: ${s.name}" }
        archive(s.name, "put")
        write(File(personalDir, s.name), s)
        changed()
    }

    @Synchronized override fun update(name: String, transform: (PersonalSkill) -> PersonalSkill?): PersonalSkill? {
        val current = get(name) ?: return null
        val next = transform(current) ?: return null
        require(next.name == name) { "update must keep the name" }
        // Every finished task comes to record an outcome (trial moved to regular use, disabled); a change of only outcomes/status does not count as changing the skill content,
        // so the whole skill directory is not copied and no change log is written. Otherwise every use would archive the whole imported skill (up to 10MB/1000 files) once more,
        // and changes.jsonl would grow without bound as well.
        val sameContent = next.copy(outcomes = current.outcomes, status = current.status) == current
        if (!sameContent) archive(name, "update")
        write(File(personalDir, name), next)
        changed()
        return next
    }

    @Synchronized override fun remove(name: String) {
        if (PersonalSkills.NAME.matches(name)) {
            archive(name, "remove")
            File(personalDir, name).deleteRecursively()
            changed()
        }
    }

    @Synchronized override fun pending(): List<PersonalSkill> = drafts().values.toList()

    @Synchronized override fun drafts(): Map<String, PersonalSkill> =
        pendingDir.listFiles { f -> f.isDirectory && ID.matches(f.name) }.orEmpty().sortedBy { it.name }
            .mapNotNull { d -> read(d, null)?.let { d.name to it.copy(status = SkillStatus.pending) } }.toMap()

    @Synchronized override fun putPending(id: String, s: PersonalSkill) {
        require(ID.matches(id)) { "invalid draft id: $id" }
        require(PersonalSkills.NAME.matches(s.name)) { "invalid skill name: ${s.name}" }
        write(File(pendingDir, id), s.copy(status = SkillStatus.pending))
    }

    @Synchronized override fun approve(id: String, editedMarkdown: String?): PersonalSkill? {
        if (!ID.matches(id)) return null
        val draftDir = File(pendingDir, id)
        val draft = read(draftDir, null) ?: return null
        // When an update draft is accepted, it overwrites the existing skill it points to
        val name = draft.replacesDraftOf?.takeIf { PersonalSkills.NAME.matches(it) } ?: draft.name
        if (draft.replacesDraftOf != null && draft.baseHash != null &&
            get(name)?.markdown?.let { PersonalSkills.fingerprint(it) } != draft.baseHash) return null
        // The name in the header follows the stored name: update drafts and full text edited by the user may not match; standard-format skills from elsewhere are saved as is, header untouched
        val text = editedMarkdown ?: draft.markdown
        val markdown = if (draft.standardImport) text else PersonalSkills.withName(text, name)
        val skill = draft.copy(name = name, markdown = markdown, status = SkillStatus.trial, replacesDraftOf = null, baseHash = null,
            origin = draft.origin?.let { o -> if (editedMarkdown != null && editedMarkdown != draft.markdown) o.copy(edited = true) else o })
        val attachments = filesOf(draftDir)
        archive(name, "approve")
        val target = File(personalDir, name)
        if (attachments.isNotEmpty() || draft.standardImport) target.deleteRecursively()
        write(target, skill)
        writeFiles(target, attachments)
        draftDir.deleteRecursively()
        changed()
        return skill
    }

    @Synchronized override fun reject(id: String) {
        if (ID.matches(id)) {
            val d = File(pendingDir, id)
            if (d.exists()) {
                val revision = UUID.randomUUID().toString()
                d.copyRecursively(File(archiveDir, revision), overwrite = true)
                log(revision, "reject", id, false)
                d.deleteRecursively()
            }
        }
    }

    /**
     * Undo a deletion or overwrite: only accepts old versions in the local change log, never reads from an external path.
     * Only lists rows that [restore] can restore (archive directory still there); the current copy saved during a restore is also recorded as a row, so restoring once more returns to the copy from before the restore.
     */
    @Synchronized override fun revisions(name: String): List<SkillRevision> {
        if (!PersonalSkills.NAME.matches(name)) return emptyList()
        return journal.takeIf { it.exists() }?.useLines { lines -> lines.mapNotNull { line ->
            val row = runCatching { Json.parseToJsonElement(line) as? JsonObject }.getOrNull() ?: return@mapNotNull null
            if ((row["name"] as? JsonPrimitive)?.contentOrNull != name || row["hadPrevious"] != JsonPrimitive(true)) return@mapNotNull null
            SkillRevision((row["revision"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null,
                (row["operation"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                (row["at"] as? JsonPrimitive)?.longOrNull ?: 0L)
        }.filter { ID.matches(it.id) && File(archiveDir, it.id).isDirectory }.toList() }?.asReversed() ?: emptyList()
    }

    @Synchronized override fun restore(revision: String): Boolean = try {
        restoreRevision(revision)
    } catch (_: IOException) {
        false
    }

    private fun restoreRevision(revision: String): Boolean {
        if (!ID.matches(revision)) return false
        val row = journal.takeIf { it.exists() }?.useLines { lines -> lines.mapNotNull {
            runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull()
        }.firstOrNull { (it["revision"] as? JsonPrimitive)?.contentOrNull == revision } } ?: return false
        if (row["hadPrevious"] != JsonPrimitive(true)) return false
        val name = (row["name"] as? JsonPrimitive)?.contentOrNull?.takeIf(PersonalSkills.NAME::matches) ?: return false
        val before = File(archiveDir, revision)
        if (!before.isDirectory || read(before, name) == null) return false
        val target = File(personalDir, name)
        val stage = File(restoreDir, name)
        if (!finishRestore(stage)) return false
        try {
            val next = File(stage, "next")
            if (!before.copyRecursively(next)) return false
            val existed = target.exists()
            val undo = UUID.randomUUID().toString()
            if (existed && !target.copyRecursively(File(archiveDir, undo))) return false
            log(undo, "restore", name, existed, protect = revision)

            personalDir.mkdirs()
            if (existed && !target.renameTo(File(stage, "previous"))) return false
            if (!next.renameTo(target)) return false
            changed()
            return true
        } finally {
            finishRestore(stage)
        }
    }

    /** If the replacement didn't finish (including the process exiting midway), put the moved-aside version back. */
    private fun finishRestore(stage: File): Boolean {
        val previous = File(stage, "previous")
        val target = File(personalDir, stage.name)
        if (previous.exists() && !target.exists() && !previous.renameTo(target)) return false
        return stage.deleteRecursively()
    }

    /**
     * "Clear all": deletes the whole skill directory (skills, drafts, archive, change log, and the staging left halfway by "Restore previous version").
     * The cached imported skill files ([importedFiles]) are invalidated too, so the copy under `/opt/mika/skills/imported/` in the sandbox goes away at the next sync.
     */
    @Synchronized fun clearAll() {
        root.deleteRecursively()
        changed()
    }

    @Synchronized override fun files(name: String): List<String> =
        if (PersonalSkills.NAME.matches(name)) filesOf(File(personalDir, name)).keys.sorted() else emptyList()

    @Synchronized override fun readFile(name: String, rel: String): ByteArray? {
        if (!PersonalSkills.NAME.matches(name) || !SkillTree.safe(rel) || rel == SKILL_FILE || rel == META) return null
        return File(File(personalDir, name), rel).takeIf { it.isFile }?.readBytes()
    }

    @Synchronized override fun draftFiles(id: String): Map<String, ByteArray> =
        if (ID.matches(id)) filesOf(File(pendingDir, id)) else emptyMap()

    @Synchronized override fun putImported(s: PersonalSkill, files: Map<String, ByteArray>, pendingId: String?) {
        require(PersonalSkills.NAME.matches(s.name)) { "invalid skill name: ${s.name}" }
        val d = if (pendingId == null) {
            archive(s.name, "import")
            File(personalDir, s.name)
        } else {
            require(ID.matches(pendingId)) { "invalid draft id: $pendingId" }
            File(pendingDir, pendingId)
        }
        // Replace it whole: extra attachments from the previous version are not kept
        d.deleteRecursively()
        write(d, if (pendingId == null) s else s.copy(status = SkillStatus.pending))
        writeFiles(d, files)
        changed()
    }

    @Volatile private var generation = 0L
    @Volatile private var cached: Pair<Long, Map<String, ByteArray>>? = null

    private fun changed() { generation++ }

    /**
     * Files of imported standard skills in use or on trial that go into the sandbox: `imported/<name>/<relative path>`, plus a
     * `imported/<name>/scripts/manifest.json` generated from the scripts and dependencies (the manifest run_bundled_script accepts). Cached by change generation.
     */
    fun importedFiles(): Map<String, ByteArray> {
        val g = generation
        cached?.takeIf { it.first == g }?.let { return it.second }
        val out = synchronized(this) {
            val map = LinkedHashMap<String, ByteArray>()
            for (s in list()) {
                if (!s.standardImport || s.status == SkillStatus.suspended || s.status == SkillStatus.pending) continue
                val files = filesOf(File(personalDir, s.name))
                val base = "${ImportedSkillNote.DIR}/${s.name}"
                map["$base/$SKILL_FILE"] = s.markdown.toByteArray(Charsets.UTF_8)
                for ((rel, bytes) in files) map["$base/$rel"] = bytes
                val entries = SkillDeps.manifest(s.markdown, files)
                if (entries.isNotEmpty()) map["$base/scripts/manifest.json"] = ScriptManifest.encode(entries).toByteArray(Charsets.UTF_8)
            }
            map
        }
        cached = g to out
        return out
    }

    /** Regular files in the directory other than SKILL.md and meta.json (relative path -> content). */
    private fun filesOf(d: File): Map<String, ByteArray> {
        if (!d.isDirectory) return emptyMap()
        val base = d.toPath()
        return d.walkTopDown().filter { it.isFile && !java.nio.file.Files.isSymbolicLink(it.toPath()) }
            .map { base.relativize(it.toPath()).joinToString("/") to it }
            .filter { (rel, _) -> rel != SKILL_FILE && rel != META }
            .associate { (rel, f) -> rel to f.readBytes() }
    }

    private fun writeFiles(d: File, files: Map<String, ByteArray>) {
        for ((rel, bytes) in files) {
            if (!SkillTree.safe(rel) || rel == SKILL_FILE || rel == META) continue
            val f = File(d, rel)
            f.parentFile?.mkdirs()
            f.writeBytes(bytes)
        }
    }

    private fun archive(name: String, operation: String) {
        val previous = File(personalDir, name)
        val revision = UUID.randomUUID().toString()
        val existed = previous.isDirectory
        if (existed) previous.copyRecursively(File(archiveDir, revision), overwrite = true)
        log(revision, operation, name, existed)
    }

    private fun log(revision: String, operation: String, name: String, existed: Boolean, protect: String? = null) {
        journal.parentFile.mkdirs()
        journal.appendText(buildJsonObject {
            put("revision", revision); put("at", System.currentTimeMillis()); put("operation", operation)
            put("name", name); put("hadPrevious", existed)
        }.toString() + "\n")
        prune(protect)
    }

    /**
     * Retention limits for archives. An imported standard skill can reach 10MB/1000 files as a whole; without pruning, every change would leave a copy that is never deleted:
     * - each skill keeps its latest [KEEP_PER_SKILL] restorable old versions;
     * - rejected drafts have no restore entry point, so only the latest [KEEP_REJECTED] are kept;
     * - the total number of archive directories stays within [MAX_ARCHIVES]; beyond that the oldest are deleted first, but the newest old version of each skill is always kept ("Restore previous version" depends on it);
     * - archive directories not mentioned in the change log (copied halfway, or their row was never written) have no restore entry point and are cleared as well;
     * - the change log keeps only rows that still point to an archive; rows pointing to deleted archives are not listed by [revisions] anyway, and [restore] can't read them either.
     *
     * Everything is best effort: if the log can't be read, nothing is touched; the log is swapped atomically before archive directories are deleted, so a failure at any step does not affect the write just made,
     * and leftover directories are cleared next time. [protect] is the archive being read (during a restore); that one is left alone.
     */
    private fun prune(protect: String? = null) {
        runCatching {
            var total = 0
            val rows = journal.takeIf { it.exists() }?.useLines { lines -> lines.mapIndexedNotNull { i, line ->
                total = i + 1
                val row = runCatching { Json.parseToJsonElement(line) as? JsonObject }.getOrNull() ?: return@mapIndexedNotNull null
                val revision = (row["revision"] as? JsonPrimitive)?.contentOrNull?.takeIf { ID.matches(it) } ?: return@mapIndexedNotNull null
                if (!File(archiveDir, revision).isDirectory) return@mapIndexedNotNull null
                ArchiveRow(i, line, revision, (row["name"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                    row["hadPrevious"] == JsonPrimitive(true))
            }.toList() } ?: return
            // Not a single row is recognized (log broken, or all rows point to deleted archives): can't tell which archives are still referenced, so touch nothing
            if (rows.isEmpty()) return
            val restorable = rows.filter { it.restorable }
            val keep = LinkedHashSet<String>()
            restorable.groupBy { it.name }.forEach { (_, list) -> keep += list.last().revision }
            protect?.let { keep += it }
            val candidates = (restorable.groupBy { it.name }.flatMap { (_, list) -> list.takeLast(KEEP_PER_SKILL) } +
                rows.filterNot { it.restorable }.takeLast(KEEP_REJECTED)).sortedByDescending { it.at }
            for (r in candidates) if (r.revision in keep || keep.size < MAX_ARCHIVES) keep += r.revision
            val doomed = archiveDir.listFiles().orEmpty().filter { it.isDirectory && it.name !in keep }
            val live = rows.filter { it.revision in keep }
            if (doomed.isEmpty() && live.size == total) return
            if (!AtomicFiles.write(journal, live.joinToString("\n", postfix = if (live.isEmpty()) "" else "\n") { it.raw }, durable = false)) return
            doomed.forEach { runCatching { it.deleteRecursively() } }
        }
    }

    /** A row in the change log that still points to an archive directory. [at] is its position in the log (the original order is kept when the log is rewritten). */
    private class ArchiveRow(val at: Int, val raw: String, val revision: String, val name: String, val restorable: Boolean)

    private fun readAll(root: File): List<PersonalSkill> =
        root.listFiles { f -> f.isDirectory }.orEmpty().sortedBy { it.name }.mapNotNull { read(it, null) }

    /** When [expectedName] is null, the name is taken from meta.json (a draft directory is named by its ID); if missing, the directory name is used. */
    private fun read(d: File, expectedName: String?): PersonalSkill? {
        if (!d.isDirectory) return null
        val meta = try {
            File(d, META).takeIf { it.exists() }?.readText()?.let { Json.parseToJsonElement(it) as? JsonObject }
        } catch (e: SerializationException) {
            null
        }
        fun str(k: String) = (meta?.get(k) as? JsonPrimitive)?.contentOrNull
        val md = File(d, SKILL_FILE).takeIf { it.exists() }?.readText() ?: ""
        return PersonalSkill(
            name = expectedName ?: str("name") ?: d.name,
            markdown = md,
            status = str("status")?.let { s -> SkillStatus.entries.find { it.name == s } } ?: SkillStatus.active,
            learnedFrom = str("learnedFrom"),
            replacesDraftOf = str("replacesDraftOf"),
            createdAt = (meta?.get("createdAt") as? JsonPrimitive)?.longOrNull ?: 0L,
            outcomes = (meta?.get("outcomes") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
            baseHash = str("baseHash"),
            source = str("source"),
            origin = meta?.get("origin")?.toString()?.let(SkillOrigin::decode),
        )
    }

    private fun write(d: File, s: PersonalSkill) {
        d.mkdirs()
        val meta = buildJsonObject {
            put("name", s.name)
            put("status", s.status.name)
            s.learnedFrom?.let { put("learnedFrom", it) }
            s.replacesDraftOf?.let { put("replacesDraftOf", it) }
            put("createdAt", s.createdAt)
            put("outcomes", JsonArray(s.outcomes.map(::JsonPrimitive)))
            s.baseHash?.let { put("baseHash", it) }
            s.source?.let { put("source", it) }
            s.origin?.let { put("origin", Json.parseToJsonElement(it.encode())) }
        }
        atomicWrite(File(d, SKILL_FILE), s.markdown)
        atomicWrite(File(d, META), meta.toString())
    }

    private fun atomicWrite(f: File, text: String) {
        AtomicFiles.write(f, text, durable = false)
    }

    private companion object {
        const val SKILL_FILE = "SKILL.md"
        const val META = "meta.json"
        val ID = Regex("[A-Za-z0-9_-]+")
        /** How many restorable old versions to keep per skill (the UI only offers "Restore previous version"; keeping a few more allows restoring several times in a row and undoing a restore). */
        const val KEEP_PER_SKILL = 5
        /** Rejected drafts stay whole in the archive with no restore entry point, kept only as a record: at most this many. */
        const val KEEP_REJECTED = 3
        /** Upper limit on the total number of archive directories: a last-resort cap when there are many skills, each changed many times (the newest old version of each skill is always kept). */
        const val MAX_ARCHIVES = 50
    }
}
