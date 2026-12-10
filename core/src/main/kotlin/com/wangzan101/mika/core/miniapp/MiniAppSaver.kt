// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.time.ZoneId

/** Probe-runs the new UI version (design doc §11.3 step 4): returns the raw text of script errors, failed bridge calls, etc.; an empty list means no problem. */
fun interface UiProbe {
    suspend fun probe(manifest: MiniAppManifest, files: Map<String, ByteArray>): List<String>
}

/**
 * One miniapp_save. [id] null means create: needs the full [manifest], and [files] are all content;
 * changing an existing one needs [baseVersion] equal to the current version, with the full manifest, a [manifestPatch], or neither (UI change only).
 * app.json can only be changed through the manifest and may not appear in [files]. [conversationId] is recorded as the bound conversation only on create.
 */
data class SaveRequest(
    val id: String?,
    val baseVersion: Int?,
    val manifest: JsonObject?,
    val manifestPatch: JsonArray?,
    val files: List<FileChange>,
    val note: String,
    val confirmDestructive: Boolean,
    val conversationId: String?,
    val origin: AppOrigin = AppOrigin.Own,
)

sealed interface SaveOutcome {
    /** Created, or saved as a new version; [steps] are the migrations done, one English sentence each, empty without migration. */
    data class Saved(val entry: MiniAppEntry, val created: Boolean, val steps: List<String>) : SaveOutcome

    /** The request itself or the manifest has errors, given as original English messages one by one (patch and manifest check messages passed through as is). */
    data class Invalid(val issues: List<String>) : SaveOutcome

    /** Would lose data: first ask the user with ask_user, then save again with confirmDestructive. */
    data class NeedsConfirm(val destructive: List<Destructive>) : SaveOutcome

    /** baseVersion does not match: changed elsewhere in the meantime, so the model should open it again. */
    data class Conflict(val current: Int) : SaveOutcome

    /** The probe run failed; no new version was created. */
    data class ProbeFailed(val errors: List<String>) : SaveOutcome
}

/**
 * Save flow (design doc §11.1, §11.3): build the new manifest and new files -> [ManifestCheck] -> [SchemaDiff.plan] ->
 * stop if data would be lost without confirmation -> probe run -> [MiniAppStore.create] or [MiniAppStore.commit] (snapshot, migration and version write all happen in the store).
 * Local times in migration defaults are interpreted in [zone].
 * After an existing mini app's current version changes (new version saved, rollback succeeded), [onVersionChanged] is called (the app side uses it to reschedule data sources by the new manifest);
 * if it throws, that only counts against itself: the version has already changed, and the result is returned as usual.
 */
class MiniAppSaver(
    private val store: MiniAppStore,
    private val probe: UiProbe,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val onVersionChanged: (id: String) -> Unit = {},
) {
    // One save at a time: if two saves both compute their migration from the same baseVersion and commit one after the other, the second migration would act on a database that has already changed.
    // Rollback takes this lock too: otherwise a rollback landing between the version check after the probe run and the commit would make the migration act on the rolled-back database
    private val mutex = Mutex()

    suspend fun save(req: SaveRequest): SaveOutcome = mutex.withLock {
        requestIssue(req)?.let { return SaveOutcome.Invalid(listOf(it)) }
        if (req.id == null) create(req) else edit(req.id, req)
    }

    /**
     * Installs an imported package (design doc §12.2 step 3): takes the same path as creating one - path check, [ManifestCheck] (including whether the files exist), probe run,
     * [MiniAppStore.create]; not bound to a conversation. Files are taken as bytes ([FileChange] only holds text, so binary files such as icons would break going through it).
     * The caller clears the manifest's binding entries first.
     */
    suspend fun install(m: MiniAppManifest, files: Map<String, ByteArray>, origin: AppOrigin, note: String): SaveOutcome = mutex.withLock {
        files.keys.firstNotNullOfOrNull { p -> MiniAppStore.pathIssue(p)?.let { "files: bad path \"$p\": $it" } }
            ?.let { return invalid(it) }
        createChecked(m, files, origin, conversationId = null, note = note)
    }

    /** Goes back to version [version] ([MiniAppStore.rollback]), queued behind saves: a save in progress finishes before the rollback. */
    suspend fun rollback(id: String, version: Int, useSnapshot: Boolean): RollbackResult = mutex.withLock {
        store.rollback(id, version, useSnapshot).also { if (it == RollbackResult.Done) versionChanged(id) }
    }

    /** Called inside the lock: the next save or rollback waits until the data sources have caught up with this version. */
    private fun versionChanged(id: String) {
        try {
            onVersionChanged(id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The callback logs this itself; the version has already changed, so it must not be reported as unchanged
        }
    }

    private suspend fun create(req: SaveRequest): SaveOutcome {
        val json = req.manifest
            ?: return invalid("manifest: required when creating a mini app (manifestPatch only changes an existing one)")
        req.files.firstOrNull { it.content == null || it.edits.isNotEmpty() || it.delete }
            ?.let { return invalid("files.${it.path}: only content is allowed when creating a mini app") }
        val m = decode(json).getOrElse { return invalid(it) }
        val files = PackagePatch.files(emptyMap(), req.files).getOrElse { return invalid(it) }
        return createChecked(m, files, req.origin, req.conversationId, req.note)
    }

    /** Shared by create and import: manifest check -> probe run -> create. */
    private suspend fun createChecked(
        m: MiniAppManifest,
        files: Map<String, ByteArray>,
        origin: AppOrigin,
        conversationId: String?,
        note: String,
    ): SaveOutcome {
        ManifestCheck.issues(m, files.keys).ifNotEmpty { return SaveOutcome.Invalid(it) }
        probe.probe(m, files).ifNotEmpty { return SaveOutcome.ProbeFailed(it) }
        val entry = store.create(m, files, origin, conversationId, note)
        return SaveOutcome.Saved(entry, created = true, steps = emptyList())
    }

    private suspend fun edit(id: String, req: SaveRequest): SaveOutcome {
        val entryAtStart = store.entry(id) ?: return invalid("id: no mini app \"$id\"")
        val current = entryAtStart.version
        if (req.baseVersion != current) return SaveOutcome.Conflict(current)
        val old = store.manifest(id, current).copy(name = entryAtStart.name)
        val (json, renames) = when {
            req.manifest != null -> req.manifest to emptyList()
            req.manifestPatch != null -> {
                val base = MiniAppJson.encodeToJsonElement(MiniAppManifest.serializer(), old).jsonObject
                PackagePatch.manifest(base, req.manifestPatch).getOrElse { return invalid(it) }
            }
            // Neither given: only the UI changes, the manifest stays as before
            else -> null to emptyList()
        }
        val m = if (json == null) old else decode(json).getOrElse { return invalid(it) }
        val base = store.files(id, current).keys.associateWith { path ->
            store.read(id, path, current) ?: error("file $path of $id v$current vanished")
        }
        val files = PackagePatch.files(base, req.files).getOrElse { return invalid(it) }
        ManifestCheck.issues(m, files.keys).ifNotEmpty { return SaveOutcome.Invalid(it) }
        val plan = try {
            SchemaDiff.plan(old, m, renames, store.db(id))
        } catch (e: IllegalArgumentException) {
            return invalid(e)
        }
        if (plan.destructive.isNotEmpty() && !req.confirmDestructive) return SaveOutcome.NeedsConfirm(plan.destructive)
        probe.probe(m, files).ifNotEmpty { return SaveOutcome.ProbeFailed(it) }
        // During the few seconds of the probe run the user may have rolled back in the version list: the migration was computed from the old version, so it can't be used once the version has changed
        val now = store.entry(id)?.version ?: return invalid("id: no mini app \"$id\"")
        if (now != current) return SaveOutcome.Conflict(now)
        val entry = store.commit(id, m, files, plan, req.note, zone)
        versionChanged(id)
        return SaveOutcome.Saved(entry, created = false, steps = plan.steps.map(::describe))
    }

    /** Problems with the shape of the request that concern both create and modify; null means no problem. */
    private fun requestIssue(req: SaveRequest): String? {
        if (req.manifest != null && req.manifestPatch != null) return "give either manifest or manifestPatch, not both"
        if (req.files.any { it.path == APP_JSON }) return "files: app.json must be changed through manifest or manifestPatch"
        // Paths have to be checked before the probe run: the probe run writes the files into a temporary directory
        return req.files.firstNotNullOfOrNull { c -> MiniAppStore.pathIssue(c.path)?.let { "files: bad path \"${c.path}\": $it" } }
    }

    /** Turns the manifest JSON into a [MiniAppManifest]; a failure message keeps only its first line (the hints kotlinx appends, such as "change the Json configuration", are no use to the model). */
    private fun decode(json: JsonObject): Result<MiniAppManifest> = try {
        Result.success(MiniAppJson.decodeFromJsonElement(MiniAppManifest.serializer(), json))
    } catch (e: SerializationException) {
        Result.failure(IllegalArgumentException("manifest: " + (e.message?.lineSequence()?.first() ?: "cannot be read")))
    }

    private fun invalid(message: String) = SaveOutcome.Invalid(listOf(message))

    private fun invalid(e: Throwable) = invalid(e.message ?: e.toString())

    private inline fun List<String>.ifNotEmpty(block: (List<String>) -> Nothing) {
        if (isNotEmpty()) block(this)
    }

    private companion object {
        const val APP_JSON = "app.json"

        /** English description of one migration step. */
        fun describe(step: SchemaStep): String = when (step) {
            is SchemaStep.AddTable -> "add table ${step.name}"
            is SchemaStep.AddColumn -> "add column ${step.table}.${step.column}"
            is SchemaStep.DropTable -> "drop table ${step.name}"
            is SchemaStep.Rebuild -> {
                val details = step.renames.map { (from, to) -> "rename $from→$to" } + step.dropped.map { "drop $it" }
                "rebuild table ${step.table}" + if (details.isEmpty()) "" else details.joinToString("; ", " (", ")")
            }
        }
    }
}
