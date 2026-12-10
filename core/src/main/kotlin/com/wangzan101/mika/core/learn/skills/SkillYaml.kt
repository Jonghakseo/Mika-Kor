// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.skills

import com.wangzan101.mika.core.learn.knowledge.FrontMatter
import org.snakeyaml.engine.v2.api.Dump
import org.snakeyaml.engine.v2.api.DumpSettings
import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.common.FlowStyle

/**
 * Header of another vendor's skill SKILL.md: first parse it as real YAML (block text `>` `|`, nested metadata, multi-line lists);
 * if that fails, fall back to the line-by-line parse of [FrontMatter] (which, oddly, handles the common "colon in the description" case), and if that also fails treat it as having no header (Claude Code does the same).
 * Values are normalised to String / List / Map, so later code can read them by field.
 */
object SkillYaml {
    data class Parsed(val fields: Map<String, Any?>, val body: String, val hadHeader: Boolean, val lenient: Boolean)

    fun parse(markdown: String): Parsed {
        val text = markdown.removePrefix("﻿").replace("\r\n", "\n").replace('\r', '\n')
        if (!text.startsWith("---\n") && text.trimEnd() != "---") return Parsed(emptyMap(), text.trim(), false, false)
        val lines = text.split("\n")
        val end = (1 until lines.size).firstOrNull { lines[it].trimEnd() == "---" || lines[it].trimEnd() == "..." }
            ?: return Parsed(emptyMap(), text.trim(), false, false)
        val header = lines.subList(1, end).joinToString("\n").replace("\t", "  ")
        val body = lines.drop(end + 1).joinToString("\n").trim()
        val strict = runCatching {
            Load(LoadSettings.builder().setAllowDuplicateKeys(true).setMaxAliasesForCollections(20).build()).loadFromString(header)
        }.getOrNull()
        if (strict is Map<*, *>) return Parsed(strict.entries.associate { (k, v) -> k.toString() to normalize(v) }, body, true, false)
        if (header.isBlank()) return Parsed(emptyMap(), body, true, false)
        val loose = FrontMatter.parse("---\n$header\n---\n").first
        return if (loose.isNotEmpty()) Parsed(loose, body, true, true) else Parsed(emptyMap(), text.trim(), false, true)
    }

    /** Writes the fields back as a header (block style, order kept) + body. */
    fun render(fields: Map<String, Any?>, body: String): String {
        val yaml = Dump(DumpSettings.builder().setDefaultFlowStyle(FlowStyle.BLOCK).setWidth(4096).build()).dumpToString(fields).trimEnd()
        return "---\n$yaml\n---\n\n$body\n"
    }

    private fun normalize(v: Any?): Any? = when (v) {
        null -> null
        is Map<*, *> -> v.entries.associate { (k, x) -> k.toString() to normalize(x) }
        is Iterable<*> -> v.map(::normalize)
        is String -> v
        else -> v.toString()
    }

    /** Reads a field as one piece of text: lists are joined with commas, a Map does not count. */
    fun text(fields: Map<String, Any?>, vararg keys: String): String? = keys.firstNotNullOfOrNull { k ->
        when (val v = fields[k]) {
            is String -> v.trim().takeIf { it.isNotEmpty() }
            is List<*> -> v.filterNotNull().joinToString(", ").takeIf { it.isNotBlank() }
            else -> null
        }
    }

    /** Reads a field as a list: lists are taken as is, a piece of text separated by commas or spaces is split. */
    fun list(fields: Map<String, Any?>, vararg keys: String): List<String> = keys.flatMap { k ->
        when (val v = fields[k]) {
            is List<*> -> v.filterNotNull().map { it.toString().trim() }
            is String -> v.split(Regex(if (',' in v) "\\s*,\\s*" else "\\s+")).map { it.trim() }
            else -> emptyList()
        }
    }.filter { it.isNotEmpty() }.distinct()

    fun flag(fields: Map<String, Any?>, key: String): Boolean? = when (val v = fields[key]) {
        is String -> v.trim().lowercase().let { if (it == "true" || it == "yes") true else if (it == "false" || it == "no") false else null }
        else -> null
    }

    @Suppress("UNCHECKED_CAST")
    fun map(fields: Map<String, Any?>, key: String): Map<String, Any?> = fields[key] as? Map<String, Any?> ?: emptyMap()
}
