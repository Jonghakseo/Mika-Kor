// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

import com.wangzan101.mika.core.workspace.AtomicFiles
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/** Where a mini app came from: made by the user, imported, or installed from the directory. */
@Serializable
enum class AppOrigin { Own, Imported, Directory }

/** On/off state of one data source of a mini app; [apps] are the apps bound for notification sources, [triggerId] is the scheduled trigger. */
@Serializable
data class FeedState(val enabled: Boolean = false, val apps: List<String> = emptyList(), val triggerId: String? = null)

/** An improvement suggestion drafted by Mika (design doc §11.5): [text] is for people to read, [goal] can be used directly as the iteration goal, [signal] is what prompted it. */
@Serializable
data class Suggestion(val id: String, val text: String, val goal: String, val signal: String, val atMs: Long)

/**
 * One record in index.json; [version] is the current version, [feeds] is keyed by data source id.
 * [suggestions] are improvement suggestions not yet handled; [drafted] is when a suggestion was last drafted for each kind of signal (still kept after the suggestion is deleted, so it isn't repeated within 7 days).
 */
@Serializable
data class MiniAppEntry(
    val id: String,
    val name: String,
    val version: Int,
    val createdMs: Long,
    val updatedMs: Long,
    val usedMs: Long,
    val origin: AppOrigin,
    val conversationId: String? = null,
    val feeds: Map<String, FeedState> = emptyMap(),
    val suggestions: List<Suggestion> = emptyList(),
    val shortcut: Boolean = false,
    val drafted: Map<String, Long> = emptyMap(),
)

/** One item in the version list, stored in `versions/<n>/note.json`. */
data class VersionInfo(val version: Int, val atMs: Long, val note: String)

/** Result of a rollback (design doc §11.4). */
sealed interface RollbackResult {
    data object Done : RollbackResult

    /** That version's table structure is not a subset of the current one: the snapshot from [atMs] has to be restored, the [newerRows] rows recorded since will be lost; call again with useSnapshot once the user agrees. */
    data class NeedsSnapshot(val atMs: Long, val newerRows: Int) : RollbackResult

    /** Not a subset, and there is no usable snapshot either. */
    data object NoSnapshot : RollbackResult
}

/**
 * File layout of mini apps (design doc §6.1):
 * ```
 * <root>/index.json                 all records
 * <root>/<id>/versions/<n>/         version n: app.json, note.json, UI and script files
 * <root>/<id>/current               current version number
 * <root>/<id>/data/app.db           database (does not follow versions)
 * <root>/<id>/data/files/           files stored by file columns
 * <root>/<id>/data/snapshots/<n>.db snapshot taken before migrating away from version n
 * ```
 * Reads and writes of records, files and versions all happen under one lock; action writes go through [engine], not this lock.
 */
class MiniAppStore(
    val root: File,
    private val opener: SqlOpener,
    /** Clock for records, versions and the change log; the port also uses it to refresh "recently used". */
    val clock: () -> Long,
    private val random: Random = Random.Default,
) {
    /** Some mini app's data changed (action write, undo, new version saved, rollback); open UIs refresh on it. */
    var onChange: (String) -> Unit = {}

    private val lock = Any()
    private val dbs = HashMap<String, SqlDb>()
    private val readDbs = HashMap<String, SqlDb>()
    private val dataVersions = ConcurrentHashMap<String, Long>()

    /** Not null during a backup restore ([beginRestore] to [endRestore]): anyone who wants to open a database waits here and opens it only after the files are swapped. */
    @Volatile private var restoreGate: java.util.concurrent.CountDownLatch? = null

    // ---- Records ----

    fun list(): List<MiniAppEntry> = synchronized(lock) { loadIndex() }

    fun entry(id: String): MiniAppEntry? = if (!ID.matches(id)) null else list().firstOrNull { it.id == id }

    /**
     * Changes one record (last-used time, data source switches, suggestions and so on); the id can't be changed.
     * When it gets bound to another conversation, the record moves to the end of the registry: the order of records is the order of creation or binding, and [boundTo] relies on it to pick the most recent.
     */
    fun update(id: String, f: (MiniAppEntry) -> MiniAppEntry): Unit = synchronized(lock) {
        known(id)
        val all = loadIndex()
        val old = all.firstOrNull { it.id == id } ?: throw NoSuchElementException("no mini app $id")
        val new = f(old)
        require(new.id == id) { "update cannot change the id of $id" }
        val rebound = new.conversationId != null && new.conversationId != old.conversationId
        saveIndex(if (rebound) all.filter { it.id != id } + new else all.map { if (it.id == id) new else it })
    }

    /** The mini app bound to this conversation (iteration conversation, design doc §11.2); when several are bound, takes the one most recently created or bound. */
    fun boundTo(conversationId: String): String? = list().lastOrNull { it.conversationId == conversationId }?.id

    /** Joins the Latin letters and digits of the name into a lowercase hyphenated string (app if there are none), then adds 4 random hex digits; never the same as an existing one. */
    fun newId(name: String): String = synchronized(lock) {
        val slug = name.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.joinToString("-")
            .take(MAX_SLUG).trimEnd('-').ifEmpty { "app" }
        val taken = loadIndex().map { it.id }.toSet()
        generateSequence { "$slug-" + "%04x".format(random.nextInt(0x10000)) }
            .first { it !in taken && !root.resolve(it).exists() }
    }

    /**
     * If the name clashes with another mini app ([self] itself doesn't count), appends " (2)", " (3)" ...; returns it unchanged if there's no clash; the comparison ignores surrounding whitespace and case.
     * Create, import, install from the directory and rename all go through here: users and the model identify mini apps by name, and two with the same name can't be told apart, so the wrong one gets queried or written.
     */
    private fun distinctName(m: MiniAppManifest, self: String?): MiniAppManifest {
        fun key(n: String) = n.trim().lowercase()
        val taken = loadIndex().filter { it.id != self }.map { key(it.name) }.toSet()
        if (key(m.name) !in taken) return m
        val base = m.name.trim()
        val name = generateSequence(2) { it + 1 }.map { "$base ($it)" }.first { key(it) !in taken }
        return m.copy(name = name)
    }

    // ---- Version contents ----

    /** With a version given, reads the original manifest; the current manifest uses the registered name (on rollback the old name may already be taken). */
    fun manifest(id: String, version: Int? = null): MiniAppManifest = synchronized(lock) {
        val n = version ?: currentVersion(known(id))
        val m = parseManifest(versionDir(known(id), n).resolve(APP_JSON).readText()).getOrThrow()
        val name = if (version == null) indexedName(id, n) else null
        if (name == null || name == m.name) m else m.copy(name = name)
    }

    private fun indexedName(id: String, version: Int): String? =
        loadIndex().firstOrNull { it.id == id && it.version == version }?.name

    /** UI, script and other files of version [version]: relative path -> byte count (app.json not included). */
    fun files(id: String, version: Int? = null): Map<String, Long> {
        val dir = versionDir(known(id), version ?: currentVersion(id))
        return dir.walkTopDown().filter { it.isFile }
            .map { it.relativeTo(dir).invariantSeparatorsPath to it.length() }
            .filter { (path, _) -> path != APP_JSON && path != NOTE_JSON }
            .toMap(sortedMapOf())
    }

    /** Reads one file in version [version]; null when the path is invalid or the file doesn't exist. */
    fun read(id: String, path: String, version: Int? = null): ByteArray? {
        if (!ID.matches(id) || (pathIssue(path) != null && path != APP_JSON)) return null
        if (path == APP_JSON && version == null) return synchronized(lock) {
            val n = currentVersion(id)
            val raw = read(id, path, n) ?: return@synchronized null
            val name = indexedName(id, n) ?: return@synchronized raw
            val m = parseManifest(raw.decodeToString()).getOrNull() ?: return@synchronized raw
            if (m.name == name) raw
            else MiniAppJson.encodeToString(MiniAppManifest.serializer(), m.copy(name = name)).toByteArray()
        }
        val f = versionDir(id, version ?: currentVersion(id)).resolve(path)
        return if (f.isFile) f.readBytes() else null
    }

    /** Directory of the current version: the UI address `https://app.mika.local/` maps here, and ui in the manifest is relative to it. */
    fun uiDir(id: String): File = versionDir(known(id), currentVersion(id))

    /** Version list, from lowest to highest version number. */
    fun versions(id: String): List<VersionInfo> = synchronized(lock) {
        versionNumbers(known(id)).map { n ->
            val note = JSON.decodeFromString(VersionNote.serializer(), versionDir(id, n).resolve(NOTE_JSON).readText())
            VersionInfo(n, note.atMs, note.note)
        }
    }

    // ---- Create and save new versions ----

    /**
     * Create: writes version 1 ([note] is this version's change note), creates the database, registers it. If any step fails, deletes this mini app's directory and then throws.
     * If the name clashes with an existing mini app it is saved as [requested] plus a name like " (2)"; the returned record is authoritative.
     */
    fun create(
        requested: MiniAppManifest,
        files: Map<String, ByteArray>,
        origin: AppOrigin,
        conversationId: String?,
        note: String = "",
    ): MiniAppEntry {
        checkFiles(files)
        val entry = synchronized(lock) {
            val m = distinctName(requested, null)
            val id = newId(m.name)
            val now = clock()
            val dir = root.resolve(id)
            try {
                writeVersion(versionDir(id, 1), m, files, now, note)
                writeCurrent(id, 1)
                SchemaSql.init(db(id), m)
                MiniAppEntry(id, m.name, 1, now, now, now, origin, conversationId).also { saveIndex(loadIndex() + it) }
            } catch (e: Throwable) {
                closeDbs(id)
                dir.deleteRecursively()
                throw e
            }
        }
        return entry
    }

    /**
     * Saves a new version (design doc §11.3 steps 3 and 5): with a migration, snapshot first -> [SchemaDiff.apply] (has its own transaction and also adds 1 to schema_version)
     * -> write `versions/<highest+1>/` -> update current and the record; keeps the latest 20 versions and 3 snapshots.
     * If any step fails: database, files, current and record all go back to how they were before the call, then it throws.
     * If the changed name clashes with another mini app it is saved as [requested] plus a name like " (2)"; the returned record is authoritative.
     */
    fun commit(
        id: String,
        requested: MiniAppManifest,
        files: Map<String, ByteArray>,
        plan: SchemaPlan,
        note: String,
        zone: ZoneId = ZoneId.systemDefault(),
    ): MiniAppEntry {
        known(id)
        checkFiles(files)
        val entry = synchronized(lock) {
            val m = distinctName(requested, id)
            val index = loadIndex()
            val old = index.firstOrNull { it.id == id } ?: throw NoSuchElementException("no mini app $id")
            val oldVersion = currentVersion(id)
            val newVersion = (versionNumbers(id).maxOrNull() ?: 0) + 1
            val now = clock()
            val staging = versionsDir(id).resolve("$newVersion$TMP")
            val final = versionDir(id, newVersion)
            val snapshot = snapshotFile(id, oldVersion)
            val snapshotTmp = File(snapshot.path + TMP)
            val snapshotBak = File(snapshot.path + BAK)
            val updated = old.copy(name = m.name, version = newVersion, updatedMs = now)
            var migrated = false
            var snapshotMoved = false
            try {
                staging.deleteRecursively()
                writeVersion(staging, m, files, now, note)
                if (plan.steps.isNotEmpty()) takeSnapshot(id, snapshotTmp, now)
                SchemaDiff.apply(db(id), plan, zone)
                migrated = plan.steps.isNotEmpty()
                move(staging, final)
                if (plan.steps.isNotEmpty()) {
                    if (snapshot.exists()) move(snapshot, snapshotBak)
                    move(snapshotTmp, snapshot)
                    snapshotMoved = true
                }
                writeCurrent(id, newVersion)
                saveIndex(index.map { if (it.id == id) updated else it })
            } catch (e: Throwable) {
                runCatching {
                    if (migrated) restoreDb(id, if (snapshotMoved) snapshot else snapshotTmp)
                    if (snapshotMoved) {
                        snapshot.delete()
                        if (snapshotBak.exists()) move(snapshotBak, snapshot)
                    }
                    snapshotTmp.delete()
                    staging.deleteRecursively()
                    final.deleteRecursively()
                    writeCurrent(id, oldVersion)
                    saveIndex(index)
                }.exceptionOrNull()?.let(e::addSuppressed)
                throw e
            }
            snapshotBak.delete()
            pruneVersions(id, newVersion)
            pruneSnapshots(id)
            updated
        }
        bump(id)
        return entry
    }

    // ---- Rollback ----

    /**
     * Goes back to version [version] (design doc §11.4). If that version's table structure is a subset of the database's current structure (only missing columns or tables added later), it goes straight back,
     * and the extra columns and tables stay but aren't shown; if it's not a subset, a snapshot has to be restored: with [useSnapshot] false it only returns [RollbackResult.NeedsSnapshot].
     * A rollback doesn't create a new version, it only points current there.
     */
    fun rollback(id: String, version: Int, useSnapshot: Boolean): RollbackResult {
        val result = synchronized(lock) {
            require(version in versionNumbers(known(id))) { "no version $version of $id" }
            val target = manifest(id, version)
            if (isSubset(id, target)) {
                pointTo(id, version, target)
                return@synchronized RollbackResult.Done
            }
            val (file, atMs) = findSnapshot(id, target) ?: return@synchronized RollbackResult.NoSnapshot
            if (!useSnapshot) return@synchronized RollbackResult.NeedsSnapshot(atMs, newerRows(id, atMs))
            restoreDb(id, file)
            pointTo(id, version, target)
            RollbackResult.Done
        }
        if (result == RollbackResult.Done) bump(id)
        return result
    }

    // ---- Database ----

    /** Read-write connection, one cached per mini app; callers must not close it. */
    fun db(id: String): SqlDb = synchronized(lock) {
        known(id)
        awaitRestore()
        dbs.getOrPut(id) { opener.open(dbFile(id).also { it.parentFile.mkdirs() }, false) }
    }

    /** Read-only connection (for read-only SQL), one cached per mini app; callers must not close it. */
    fun readDb(id: String): SqlDb = synchronized(lock) {
        // Make sure the write connection has been opened first: it creates the database file and the WAL setting
        db(id)
        readDbs.getOrPut(id) { opener.open(dbFile(id), true) }
    }

    /** Engine that runs actions against the current version's manifest; the data version number goes up by one after each write or undo. Get it again after a rollback or saving a new version. */
    fun engine(id: String, zone: ZoneId): ActionEngine = ActionEngine(db(known(id)), manifest(id), clock, zone) { bump(id) }

    /** Notice writes share this lock with switching on/off and version changes, so a source that was checked can't change again before the write. */
    internal fun runIfNoticeFeedCurrent(
        id: String,
        version: Int,
        feed: FeedDecl,
        state: FeedState,
        write: () -> ActionResult,
    ): ActionResult? = synchronized(lock) {
        awaitRestore()
        val current = entry(id)
        if (current?.version != version || !state.enabled || current.feeds[feed.id] != state ||
            feed.on.notification == null || feed !in manifest(id).feeds
        ) return@synchronized null
        write()
    }

    /** Directory `data/files/` holding the files stored by file columns (does not follow versions; the column stores paths relative to it). */
    fun filesDir(id: String): File = dataDir(known(id)).resolve("files")

    /** In-memory data version number: goes up by one after an action write, saving a new version, or a rollback. */
    fun dataVersion(id: String): Long = dataVersions[id] ?: 0L

    /**
     * Imports the data a package brings (design doc §12.2 step 3): copies the rows in [source] into this mini app's database according to the current manifest ([ImportedData.copy]:
     * checks first, copies only the columns the manifest declares, source is always import), then adds one to the data version number. The database file itself isn't replaced, so connections don't need closing;
     * [source] is the caller's temporary copy and is opened here. Returns the number of rows copied in; throws [IllegalArgumentException] when the data is unusable, leaving the database unchanged.
     */
    fun importData(id: String, source: File): Int {
        known(id)
        val n = synchronized(lock) { ImportedData.copy(source, db(id), manifest(id), opener) }
        bump(id)
        return n
    }

    /**
     * Closes all cached connections (before and after a backup restore replaces database files): an open connection would keep reading and writing the old file that has been replaced.
     * The next [db] or [readDb] reopens from the file on disk. With [reopened] true (after the files are replaced) each registered mini app's data version number goes up by one,
     * and open UIs reload and get their connections again.
     */
    fun closeAll(reopened: Boolean = false) {
        val ids = synchronized(lock) {
            (dbs.keys + readDbs.keys).toSet().forEach(::closeDbs)
            if (reopened) loadIndex().map { it.id } else emptyList()
        }
        ids.forEach(::bump)
    }

    /**
     * A backup restore is about to replace database files: closes all connections, and until [endRestore] nobody can open a database ([db] and [readDb] wait).
     * Without this gate, connections opened meanwhile by notice dispatch or data sources hold the old file that is about to be replaced, and closing them after the swap deletes the restored -wal and -shm by path.
     */
    fun beginRestore(): Unit = synchronized(lock) {
        restoreGate = java.util.concurrent.CountDownLatch(1)
        (dbs.keys + readDbs.keys).toSet().forEach(::closeDbs)
    }

    /**
     * The restore has finished replacing files (or failed halfway): releases those waiting to open a database (they get the replaced files on disk), each registered mini app's data version number goes up by one,
     * and open UIs reload. Connections are not closed again: while the gate was shut nobody could open a database, and connections opened after release are on the new files, so closing them would only cut off those using them.
     * Releasing doesn't take [lock]: the waiters are waiting inside [lock].
     */
    fun endRestore() {
        restoreGate?.countDown()
        restoreGate = null
        synchronized(lock) { loadIndex().map { it.id } }.forEach(::bump)
    }

    /** Deletes this mini app: closes connections, deletes the directory, removes the record. */
    fun delete(id: String): Unit = synchronized(lock) {
        if (!ID.matches(id)) return
        closeDbs(id)
        root.resolve(id).deleteRecursively()
        val all = loadIndex()
        if (all.any { it.id == id }) saveIndex(all.filter { it.id != id })
    }

    // ---- Internal ----

    /**
     * The id must look like one [newId] produces; an invalid one is treated as no such mini app (throws NoSuchElementException, the same as not found in the registry),
     * and is never put into a path. Defense in depth: callers (tools, bridge, MCP) all check the registry first; the store doesn't rely on that itself.
     */
    private fun known(id: String): String = id.takeIf { ID.matches(it) } ?: throw NoSuchElementException("no mini app $id")

    private fun bump(id: String) {
        dataVersions.merge(id, 1L, Long::plus)
        onChange(id)
    }

    private fun versionsDir(id: String) = root.resolve(id).resolve("versions")
    private fun versionDir(id: String, n: Int) = versionsDir(id).resolve(n.toString())
    private fun dataDir(id: String) = root.resolve(id).resolve("data")
    private fun dbFile(id: String) = dataDir(id).resolve("app.db")
    private fun snapshotsDir(id: String) = dataDir(id).resolve("snapshots")
    private fun snapshotFile(id: String, n: Int) = snapshotsDir(id).resolve("$n.db")
    private fun indexFile() = root.resolve("index.json")

    private fun currentVersion(id: String): Int =
        root.resolve(id).resolve("current").readText().trim().toIntOrNull() ?: error("bad current version of $id")

    private fun writeCurrent(id: String, n: Int) {
        AtomicFiles.write(root.resolve(id).resolve("current"), n.toString(), durable = true)
    }

    /** Existing version numbers (directories whose names are all digits). */
    private fun versionNumbers(id: String): List<Int> =
        versionsDir(id).list().orEmpty().mapNotNull { it.toIntOrNull() }.sorted()

    private fun writeVersion(dir: File, m: MiniAppManifest, files: Map<String, ByteArray>, atMs: Long, note: String) {
        dir.mkdirs()
        files.forEach { (path, bytes) -> dir.resolve(path).also { it.parentFile.mkdirs() }.writeBytes(bytes) }
        dir.resolve(APP_JSON).writeText(MiniAppJson.encodeToString(MiniAppManifest.serializer(), m))
        dir.resolve(NOTE_JSON).writeText(JSON.encodeToString(VersionNote.serializer(), VersionNote(atMs, note)))
    }

    /** Points current to version [version]; the record uses that version's name, de-duplicated by the same rule as on save. */
    private fun pointTo(id: String, version: Int, target: MiniAppManifest) {
        val name = distinctName(target, id).name
        val all = loadIndex()
        writeCurrent(id, version)
        saveIndex(all.map { if (it.id == id) it.copy(name = name, version = version, updatedMs = clock()) else it })
    }

    /** Keeps only the latest 20 versions; the current version is never deleted. */
    private fun pruneVersions(id: String, current: Int) {
        versionNumbers(id).dropLast(KEEP_VERSIONS).filter { it != current }.forEach { versionDir(id, it).deleteRecursively() }
    }

    /** Keeps only the latest 3 snapshots (by snapshot time). */
    private fun pruneSnapshots(id: String) {
        snapshots(id).sortedByDescending { it.second }.drop(KEEP_SNAPSHOTS).forEach { (f, _) -> (sidecars(f) + f).forEach(File::delete) }
    }

    /** Existing snapshots: file -> snapshot time. */
    private fun snapshots(id: String): List<Pair<File, Long>> =
        snapshotsDir(id).listFiles().orEmpty().filter { it.isFile && SNAPSHOT_NAME.matches(it.name) }.map { it to snapshotAt(it) }

    /** Makes a copy with VACUUM INTO, then records the snapshot time in the copied database (needed for the rollback prompt "restore the data snapshot from X"). */
    private fun takeSnapshot(id: String, target: File, now: Long) {
        target.parentFile.mkdirs()
        target.delete()
        db(id).vacuumInto(target)
        opener.open(target, false).use { snap ->
            snap.exec("INSERT OR REPLACE INTO _mika_meta (key, value) VALUES (?, ?)", listOf(SNAPSHOT_AT, now.toString()))
            // Switch the snapshot back to the normal journal mode: later read-only opens (to read the snapshot time) then leave no -wal or -shm, and a snapshot is always a single file
            snap.exec("PRAGMA journal_mode=DELETE")
        }
        sidecars(target).forEach(File::delete)
    }

    private fun snapshotAt(file: File): Long = runCatching {
        opener.open(file, true).use { db ->
            (db.query("SELECT value FROM _mika_meta WHERE key = ?", listOf(SNAPSHOT_AT)).rows.single().single() as String).toLong()
        }
    }.getOrElse { file.lastModified() }

    /**
     * Replaces the database with [source]: first closes the cached connections, deletes the WAL, copies it over and reopens; deletes the snapshot time entry.
     * Before replacing, notes the highest undo ID issued, and after replacing writes it back to the new database (taking the larger of the two): IDs given to the user after the snapshot are never issued again.
     */
    private fun restoreDb(id: String, source: File) {
        val high = BatchNumbers.high(db(id))
        closeDbs(id)
        val target = dbFile(id)
        (sidecars(target) + target).forEach(File::delete)
        source.copyTo(target)
        val db = db(id)
        db.tx {
            db.exec("DELETE FROM _mika_meta WHERE key = ?", listOf(SNAPSHOT_AT))
            BatchNumbers.record(db, maxOf(high, BatchNumbers.high(db)))
        }
    }

    /**
     * Waits here during a restore (called inside [lock]; [endRestore] releases without taking the lock, so they don't wait on each other).
     * If it waits too long (the restore is stuck) it throws, so whoever is opening the database doesn't hang forever.
     */
    private fun awaitRestore() {
        val gate = restoreGate ?: return
        check(gate.await(RESTORE_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)) { "正在恢复备份，小应用的库暂时打不开" }
    }

    private fun closeDbs(id: String) {
        listOfNotNull(readDbs.remove(id), dbs.remove(id)).forEach { runCatching { it.close() } }
    }

    private fun sidecars(db: File) = listOf(File(db.path + "-wal"), File(db.path + "-shm"), File(db.path + "-journal"))

    /**
     * Whether [target]'s table structure is a subset of the database's current structure: every table and every column exists in the database with the same storage type;
     * for columns the current manifest also declares, the column type must match too (money and time are both stored as integers, so the storage type alone can't tell them apart).
     */
    private fun isSubset(id: String, target: MiniAppManifest): Boolean {
        val current = manifest(id)
        val db = db(id)
        return target.tables.all { (table, decl) ->
            val physical = db.query("PRAGMA table_info(${SchemaSql.quote(table)})").let { r ->
                val name = r.columns.indexOf("name")
                val type = r.columns.indexOf("type")
                r.rows.associate { it[name] as String to it[type] as String }
            }
            physical.isNotEmpty() && decl.columns.all { (col, d) ->
                physical[col].equals(SchemaSql.sqlType(d.type), ignoreCase = true) &&
                    current.tables[table]?.columns?.get(col)?.let { it.type == d.type } ?: true
            }
        }
    }

    /**
     * A snapshot that can take the database back to [target]'s structure: the table declarations of the snapshot's version equal [target]'s (including [target]'s own snapshot),
     * taking the newest one. Snapshots whose version directory has been pruned have an unknown structure and are not used.
     */
    private fun findSnapshot(id: String, target: MiniAppManifest): Pair<File, Long>? =
        snapshots(id).filter { (file, _) ->
            val n = file.name.removeSuffix(".db").toInt()
            n in versionNumbers(id) && manifest(id, n).tables == target.tables
        }.maxByOrNull { it.second }

    /** Number of rows added or changed after the snapshot (which going back to the snapshot would lose). */
    private fun newerRows(id: String, atMs: Long): Int {
        val db = db(id)
        val tables = db.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE '\\_mika\\_%' ESCAPE '\\'")
            .rows.map { it.single() as String }
        return tables.sumOf { t ->
            (db.query("SELECT count(*) FROM ${SchemaSql.quote(t)} WHERE _created > ? OR _updated > ?", listOf(atMs, atMs)).rows.single().single() as Long).toInt()
        }
    }

    private fun loadIndex(): List<MiniAppEntry> {
        val f = indexFile()
        if (!f.isFile) return emptyList()
        return runCatching { JSON.decodeFromString(Index.serializer(), f.readText()).apps }.getOrElse {
            // Leave the broken registry in place rather than keep the whole feature from starting; each mini app's directory is still there
            AtomicFiles.quarantine(f, AtomicFiles.Quarantine.RenameCorrupt, clock())
            emptyList()
        }
    }

    private fun saveIndex(apps: List<MiniAppEntry>) {
        root.mkdirs()
        AtomicFiles.write(indexFile(), JSON.encodeToString(Index.serializer(), Index(apps)), durable = true)
    }

    private fun move(from: File, to: File) {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    @Serializable
    private data class Index(val apps: List<MiniAppEntry> = emptyList())

    @Serializable
    private data class VersionNote(val atMs: Long, val note: String)

    companion object {
        const val KEEP_VERSIONS = 20
        const val KEEP_SNAPSHOTS = 3
        /** The longest that opening a database waits during a restore; swapping files is a few renames and normally takes nowhere near this. */
        private const val RESTORE_WAIT_MS = 30_000L
        private const val APP_JSON = "app.json"
        private const val NOTE_JSON = "note.json"
        private const val TMP = ".tmp"
        private const val BAK = ".bak"
        private const val SNAPSHOT_AT = "snapshot_at"
        private const val MAX_SLUG = 32
        private val SNAPSHOT_NAME = Regex("^[0-9]+\\.db$")

        /** An id produced by [newId]: a lowercase string of letters, digits and hyphens, plus 4 hex digits. */
        val ID = Regex("^[a-z0-9]+(-[a-z0-9]+)*-[0-9a-f]{4}$")
        private val PATH = Regex("^[a-zA-Z0-9_\\-./]+$")
        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = false }

        /** What's invalid about a file path in a version; null means it's fine. app.json is written from the manifest and note.json is the version note, so neither is accepted. */
        fun pathIssue(path: String): String? = when {
            !PATH.matches(path) -> "only letters, digits, _ - . / are allowed"
            path.startsWith("/") -> "must be relative"
            ".." in path -> "must not contain .."
            path.split('/').any { it.isEmpty() || it == "." } -> "empty or . segment"
            path == APP_JSON || path == NOTE_JSON -> "$path is reserved"
            else -> null
        }

        private fun checkFiles(files: Map<String, ByteArray>) {
            files.keys.forEach { p -> pathIssue(p)?.let { throw IllegalArgumentException("bad file path \"$p\": $it") } }
        }
    }
}
