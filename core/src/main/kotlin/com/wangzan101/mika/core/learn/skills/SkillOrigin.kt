// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.skills

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Where an imported skill came from (stored in `origin` of meta.json): source address, branch or tag, commit, the skill's path in the source,
 * the fingerprint of the whole directory at import time ([SkillTree.hash]), license, and the fixes made on import. Checking for upstream updates and showing the source in the UI both rely on it.
 */
@Serializable
data class SkillOrigin(
    /** [KIND_GITHUB], [KIND_URL], [KIND_FILE], [KIND_FOLDER], [KIND_PASTE], [KIND_SHARE], [KIND_MARKET], [KIND_CHAT]. */
    val kind: String,
    /** Source address: GitHub repository address, download link, file name. */
    val url: String? = null,
    val ref: String? = null,
    val commit: String? = null,
    /** Path of the skill directory in the source (empty for the root directory). */
    val path: String? = null,
    val importedAt: Long = 0,
    val treeHash: String? = null,
    val license: String? = null,
    /** Fixes made on import (fix codes from [SkillDiscovery]). */
    val adapters: List<String> = emptyList(),
    /** [FORMAT_STANDARD]: another vendor's standard skill, saved as is with a note added on read; [FORMAT_MIKA]: already in Mika's format. */
    val format: String = FORMAT_STANDARD,
    /** Edited by the user on this phone after import. */
    val edited: Boolean = false,
    /** Display name written separately in the source (interface.display_name in Codex `agents/openai.yaml`). */
    val display: String? = null,
    /** The original marks it as manual invocation only (Claude `disable-model-invocation`, Codex `allow_implicit_invocation: false`): not included in the opening index. */
    val manualOnly: Boolean = false,
    /** MCP servers it declares it needs. */
    val mcp: List<String> = emptyList(),
) {
    val standard: Boolean get() = format == FORMAT_STANDARD

    /** One line of source for people to read, e.g. `github.com/anthropics/skills · skills/pdf`. */
    fun label(): String {
        val where = url?.removePrefix("https://")?.removePrefix("http://")?.removeSuffix(".git")?.trimEnd('/') ?: kind
        return listOfNotNull(where, path?.takeIf { it.isNotEmpty() }).joinToString(" · ")
    }

    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        const val KIND_GITHUB = "github"
        const val KIND_URL = "url"
        const val KIND_FILE = "file"
        const val KIND_FOLDER = "folder"
        const val KIND_PASTE = "paste"
        const val KIND_SHARE = "share"
        const val KIND_MARKET = "market"
        const val KIND_CHAT = "chat"
        const val FORMAT_STANDARD = "standard"
        const val FORMAT_MIKA = "mika"
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

        fun decode(text: String): SkillOrigin? = runCatching { json.decodeFromString(serializer(), text) }.getOrNull()
    }
}
