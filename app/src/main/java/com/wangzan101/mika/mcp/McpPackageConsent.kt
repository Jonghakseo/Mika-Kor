// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.mcp

import com.wangzan101.mika.core.cap.mcp.McpPackageSpec
import com.wangzan101.mika.core.workspace.AtomicFiles
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Confirmation for stdio package downloads: approval is bound to "package name + exact version + source" (data class equality, including ecosystem); if any of them changes, it must be confirmed again.
 * Confirmation is a persistent user decision: when [file] is passed it is written to disk and stays valid after the app is reinstalled; otherwise it is kept in the process only (for tests).
 */
class McpPackageConsent(private val file: File? = null) {
    private val accepted = mutableSetOf<McpPackageSpec>()
    private val json = Json { ignoreUnknownKeys = true }

    init {
        file?.let { load(it) }
    }

    fun accepted(spec: McpPackageSpec): Boolean = spec in accepted

    fun accept(spec: McpPackageSpec) {
        accepted += spec
        file?.let { save(it) }
    }

    fun clear() {
        accepted.clear()
        file?.let { save(it) }
    }

    private fun load(f: File) {
        if (!f.isFile) return
        runCatching { json.decodeFromString<List<McpPackageSpec>>(f.readText()) }.getOrNull()
            ?.let { accepted += it }
    }

    private fun save(f: File) {
        f.parentFile?.mkdirs()
        AtomicFiles.write(f, json.encodeToString(accepted.toList()), durable = false)
    }
}
