// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat

import com.wangzan101.mika.cap.sandbox.ProcRunner
import com.wangzan101.mika.core.workspace.AtomicFiles
import com.wangzan101.mika.settings.KeyCipher
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/**
 * Project-level environment variables: added to the commands that each conversation in the project, the tasks it dispatches and their subtasks run in the sandbox (one-off commands, background commands, MCP processes, terminals).
 * The values are mostly secrets, so the whole set is stored encrypted in `files/projects/env/<project>.bin`; they reach the sandbox only through the process environment, never on the command line or in logs.
 * Names are validated by [ProcRunner.isAllowedEnvName]; the ones Mika fills in itself (PATH, HOME, proxy ...) cannot be changed.
 */
class ProjectEnvStore(private val dir: File, private val cipher: KeyCipher) {
    private val cache = HashMap<String, Map<String, String>>()

    @Synchronized
    fun get(projectId: String): Map<String, String> {
        if (!ProjectStore.isValidId(projectId)) return emptyMap()
        cache[projectId]?.let { return it }
        val read = runCatching {
            val f = file(projectId).takeIf { it.isFile } ?: return@runCatching emptyMap()
            val o = Json.parseToJsonElement(String(cipher.decrypt(f.readBytes()), Charsets.UTF_8)) as JsonObject
            o.mapNotNull { (k, v) -> v.jsonPrimitive.contentOrNull?.let { k to it } }.toMap()
        }.getOrDefault(emptyMap())
        cache[projectId] = read
        return read
    }

    /** Replaces the whole set with [vars]; an empty map deletes the file. When a name or value is invalid nothing is stored and a failure is returned (the message is the first invalid name). */
    @Synchronized
    fun set(projectId: String, vars: Map<String, String>): Result<Unit> = runCatching {
        require(ProjectStore.isValidId(projectId)) { "invalid project id" }
        vars.forEach { (k, v) ->
            require(ProcRunner.isAllowedEnvName(k)) { k }
            require('\u0000' !in v) { k }
        }
        val f = file(projectId)
        if (vars.isEmpty()) {
            f.delete()
        } else {
            dir.mkdirs()
            val plain = JsonObject(vars.mapValues { JsonPrimitive(it.value) }).toString().toByteArray(Charsets.UTF_8)
            AtomicFiles.write(f, cipher.encrypt(plain), durable = true)
        }
        cache[projectId] = vars.toMap()
    }

    @Synchronized
    fun delete(projectId: String) {
        if (!ProjectStore.isValidId(projectId)) return
        cache.remove(projectId)
        file(projectId).delete()
    }

    private fun file(projectId: String) = File(dir, "$projectId.bin")

    companion object {
        internal const val DIRECTORY = "projects/env"
        internal const val KEY_ALIAS = "mika-project-env"

        internal fun isEnvironmentFile(relativePath: String): Boolean =
            relativePath.startsWith("$DIRECTORY/") && relativePath.endsWith(".bin") &&
                ProjectStore.isValidId(relativePath.removePrefix("$DIRECTORY/").removeSuffix(".bin"))

        /**
         * Parses the text in the edit box into variables: one `name=value` per line, blank lines and lines starting with `#` are skipped, whitespace around the name is trimmed and the value is kept as is.
         * If any line is invalid, returns a failure whose message is that line's number (from 1).
         */
        fun parse(text: String): Result<Map<String, String>> = runCatching {
            val out = LinkedHashMap<String, String>()
            text.lines().forEachIndexed { i, line ->
                if (line.isBlank() || line.trimStart().startsWith("#")) return@forEachIndexed
                val eq = line.indexOf('=')
                val name = if (eq > 0) line.substring(0, eq).trim() else ""
                require(ProcRunner.isAllowedEnvName(name)) { (i + 1).toString() }
                out[name] = line.substring(eq + 1)
            }
            out
        }

        fun format(vars: Map<String, String>): String = vars.entries.joinToString("\n") { "${it.key}=${it.value}" }
    }
}
