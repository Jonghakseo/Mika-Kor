// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** meta.json in the package: [format] is the package format version, [lib] the component library version, [note] the change note, [withData] means data.db is included. */
@Serializable
data class PackageMeta(val format: Int = 1, val mikaVersion: String, val lib: Int, val note: String, val withData: Boolean)

/** The full content of a package; [files] are the files under ui/ and scripts/ and icon.png (relative path -> bytes), [data] is data.db. */
data class PackageContent(val manifest: MiniAppManifest, val files: Map<String, ByteArray>, val meta: PackageMeta, val data: ByteArray?)

/**
 * Result of installing a package (the import page and import by the computer over MCP take the same path): [outcome] is the saver's result; when it succeeded and the package carried data, [dataRows] is the number of rows copied in,
 * and [dataError] is why the data could not be used (the mini app is still installed, just empty; English details only go to the log).
 */
data class InstallResult(val outcome: SaveOutcome, val dataRows: Int? = null, val dataError: DataProblem? = null)

/** Why a package cannot be accepted: the UI gives a localized wording from it. */
enum class PackageProblem {
    /** Not a valid package (broken zip, wrong entries, unreadable manifest or meta, etc.). */
    Invalid,

    /** The package itself, or its unpacked content, is over 5 MB. */
    TooLarge,

    /** The package format is newer than this version of Mika understands. */
    NewerFormat,

    /** This address may not be opened from here (used by the app layer). */
    NotAllowed,

    /** No package was received (used by the app layer). */
    Empty,
}

/** Reading the package failed; [problem] is for the UI, the message is an English detail that only goes to the log. */
class PackageException(message: String, val problem: PackageProblem = PackageProblem.Invalid) : Exception(message)

/**
 * The .mikaapp package used for sharing (design doc §12): a zip containing app.json, meta.json, ui/…, scripts/…, icon.png, and data.db when it carries data.
 * Reading a package means facing a file someone else gave: every path is checked, limits are set on the actual number of unpacked bytes and files, and anything wrong fails the whole thing, with no partial content.
 */
object MiniAppPackage {
    const val MAX_BYTES = 5L * 1024 * 1024
    const val MAX_FILES = 200
    const val FORMAT = 1

    private const val APP_JSON = "app.json"
    private const val META_JSON = "meta.json"
    private const val ICON = "icon.png"
    private const val DATA_DB = "data.db"
    private val DIRS = listOf("ui/", "scripts/")
    private val TOP_FILES = setOf(APP_JSON, META_JSON, ICON, DATA_DB)

    /** meta.json: look at the format version first, then parse by the current format; unknown keys are not an error, the format version guards that. */
    private val META_CODEC = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /**
     * Builds the package. Entry order is fixed (app.json, meta.json, icon.png, ui/ and scripts/ sorted by path, data.db last),
     * and all times are written as the same value, so the same content produces the same bytes. Bindings must be cleared with [stripBindings] first; here they are written out as is.
     */
    fun export(content: PackageContent): ByteArray {
        content.files.keys.forEach { p -> fileIssue(p)?.let { throw IllegalArgumentException("bad file path \"$p\": $it") } }
        require(content.meta.withData == (content.data != null)) { "meta.withData must match whether data is given" }
        val entries = buildList {
            add(APP_JSON to MiniAppJson.encodeToString(MiniAppManifest.serializer(), content.manifest).toByteArray())
            add(META_JSON to META_CODEC.encodeToString(PackageMeta.serializer(), content.meta).toByteArray())
            content.files[ICON]?.let { add(ICON to it) }
            content.files.filterKeys { it != ICON }.toSortedMap().forEach { (p, b) -> add(p to b) }
            content.data?.let { add(DATA_DB to it) }
        }
        // A fixed moment converted by the local time zone, which as DOS time reads 2000-01-01 00:00 in any time zone, with no extended timestamp
        val fixedTime = LocalDateTime.of(2000, 1, 1, 0, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name).apply { time = fixedTime })
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /** Reads a package someone else gave. Any failed check returns failure (the message says what is wrong), never half-read content. */
    fun read(bytes: ByteArray): Result<PackageContent> = try {
        Result.success(readChecked(bytes))
    } catch (e: PackageException) {
        Result.failure(e)
    } catch (e: Exception) {
        // Broken zip structure (ZipException, EOF, name not valid UTF-8, etc.)
        Result.failure(PackageException("not a valid package: ${e.message ?: e.javaClass.simpleName}"))
    }

    /** Clears bindings tied to this phone: the apps of each notification data source. Nothing else is touched. */
    fun stripBindings(m: MiniAppManifest): MiniAppManifest = m.copy(
        feeds = m.feeds.map { f ->
            val n = f.on.notification ?: return@map f
            f.copy(on = f.on.copy(notification = n.copy(apps = emptyList())))
        },
    )

    /**
     * Exports [db] to a database [target] that can go into a package ([target] must not exist yet): checkpoint first, then VACUUM INTO,
     * then open the copy with [opener], delete _mika_log, set _source of every user table to import, and remove the log-batch records from _mika_meta,
     * and finally compact it so deleted content does not linger in free pages. The original database is untouched.
     */
    fun exportData(db: SqlDb, target: File, opener: SqlOpener) {
        db.checkpoint()
        db.vacuumInto(target)
        opener.open(target, false).use { copy ->
            copy.tx {
                copy.exec("DROP TABLE IF EXISTS _mika_log")
                userTables(copy).forEach { t ->
                    val hasSource = copy.query("PRAGMA table_info(${SchemaSql.quote(t)})").rows.any { it[1] == "_source" }
                    if (hasSource) copy.exec("UPDATE ${SchemaSql.quote(t)} SET _source = 'import'")
                }
                copy.exec(
                    "DELETE FROM _mika_meta WHERE key LIKE 'undone:%' OR key = 'batch_high' OR key LIKE ?",
                    listOf(BatchNumbers.TABLE_DROP_PREFIX + "%"),
                )
            }
            copy.exec("VACUUM")
            copy.checkpoint()
        }
    }

    /** User tables: all tables except internal tables starting with _mika_ and system tables starting with sqlite_. */
    private fun userTables(db: SqlDb): List<String> = db.query(
        "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE '\\_mika\\_%' ESCAPE '\\' " +
            "AND name NOT LIKE 'sqlite\\_%' ESCAPE '\\' ORDER BY name",
    ).rows.map { it.single() as String }

    private fun readChecked(bytes: ByteArray): PackageContent {
        if (bytes.size > MAX_BYTES) fail("package is larger than 5 MB", PackageProblem.TooLarge)
        val entries = LinkedHashMap<String, ByteArray>()
        val dirs = HashSet<String>()
        var total = 0L
        var count = 0
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                // Directories count as entries too: otherwise tens of thousands of empty directory entries could fit in 5 MB
                if (++count > MAX_FILES) fail("package has more than $MAX_FILES entries")
                if (name in entries || name in dirs) fail("duplicate entry \"$name\"")
                if (entry.isDirectory) {
                    dirIssue(name)?.let { fail("bad entry \"$name\": $it") }
                    // A directory entry should have no content. If it were skipped without reading, the next nextEntry would decompress all its data without counting it (a zip bomb in directory form);
                    // so try to read just one byte, and fail right away if there is one
                    if (zip.read() >= 0) fail("directory entry \"$name\" has data")
                    dirs += name
                    continue
                }
                entryIssue(name)?.let { fail("bad entry \"$name\": $it") }
                val data = readLimited(zip, MAX_BYTES - total)
                total += data.size
                entries[name] = data
            }
        }
        val appJson = entries.remove(APP_JSON) ?: fail("missing app.json")
        val metaJson = entries.remove(META_JSON) ?: fail("missing meta.json")
        val manifest = parseManifest(appJson.toString(Charsets.UTF_8))
            .getOrElse { fail("app.json is not a valid manifest: ${it.message}") }
        val meta = parseMeta(metaJson)
        val data = entries.remove(DATA_DB)
        if (meta.withData && data == null) fail("meta.json says withData but data.db is missing")
        if (!meta.withData && data != null) fail("data.db is present but meta.json says withData is false")
        return PackageContent(manifest, entries, meta, data)
    }

    private fun parseMeta(bytes: ByteArray): PackageMeta {
        val obj = runCatching { META_CODEC.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject }
            .getOrElse { fail("meta.json is not a JSON object") }
        val format = obj["format"]?.let { e -> runCatching { e.jsonPrimitive.int }.getOrElse { fail("meta.json format is not a number") } } ?: FORMAT
        if (format < 1) fail("meta.json format $format is not valid")
        if (format > FORMAT) {
            fail("package format $format is newer than this version of Mika supports ($FORMAT); update Mika to import it", PackageProblem.NewerFormat)
        }
        return runCatching { META_CODEC.decodeFromJsonElement(PackageMeta.serializer(), obj) }
            .getOrElse { fail("meta.json is invalid: ${it.message}") }
    }

    /**
     * Reads all bytes of the current entry, at most [budget]; fails if over. Counts the bytes actually decompressed and does not trust the size in the entry header.
     */
    private fun readLimited(input: InputStream, budget: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var read = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            read += n
            if (read > budget) fail("package unpacks to more than 5 MB", PackageProblem.TooLarge)
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** What is wrong with the path of a file entry in the package; null means it is fine. */
    private fun entryIssue(name: String): String? = when {
        name in TOP_FILES -> null
        else -> fileIssue(name)
    }

    /** Path rules for files under ui/ and scripts/ and icon.png: reuse the version directory rule [MiniAppStore.pathIssue], and also restrict the top-level location. */
    private fun fileIssue(path: String): String? {
        if (path == ICON) return null
        MiniAppStore.pathIssue(path)?.let { return it }
        return if (DIRS.any { path.startsWith(it) }) null else "only app.json, meta.json, icon.png, data.db, ui/ and scripts/ are allowed"
    }

    /** Directory entries may only be ui/, scripts/ or valid subdirectories under them. */
    private fun dirIssue(name: String): String? {
        val path = name.removeSuffix("/")
        if ("$path/" in DIRS) return null
        MiniAppStore.pathIssue(path)?.let { return it }
        return if (DIRS.any { path.startsWith(it) }) null else "only ui/ and scripts/ directories are allowed"
    }

    private fun fail(message: String, problem: PackageProblem = PackageProblem.Invalid): Nothing = throw PackageException(message, problem)
}
