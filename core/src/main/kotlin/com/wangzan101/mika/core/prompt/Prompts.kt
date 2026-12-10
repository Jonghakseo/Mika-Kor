// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.prompt

import java.util.concurrent.ConcurrentHashMap

/**
 * Prompts shipped with the app all live under the resource directory prompts/; the layers are described in prompts/README.md:
 * system/ identity (L0), capabilities/ one section per capability (L1), tools/ the description of each tool, feedback/ feedback to the model from tools and the main loop,
 * roles/ internal roles (listing criteria, checking, describing, locating ...).
 * {{name}} in the text is filled by the caller; a missing value fails right away instead of sending the placeholder to the model.
 */
object Prompts {
    private val cache = ConcurrentHashMap<String, String>()

    /** Resource text (leading and trailing whitespace removed). */
    fun read(path: String): String = cache.getOrPut(path) {
        checkNotNull(Prompts::class.java.getResourceAsStream("/prompts/$path")) { "missing prompts/$path" }
            .bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
    }

    fun system(name: String): String = read("system/$name.md")

    fun capability(name: String): String = read("capabilities/$name.md")

    fun role(name: String): String = read("roles/$name.md")

    /** Short description of an entry tool while its group is folded (prompts/entries/<tool name>.md). */
    fun entry(tool: String): String = read("entries/$tool.md")

    /** The description of one tool sent to the model (prompts/tools/<file>.md), with placeholders filled. */
    fun tool(file: String, vararg vars: Pair<String, Any?>): String = fill(read("tools/$file.md"), vars.toMap())

    /** Single-pass replacement: even if a filled-in value (text on the screen, the user's words) contains {{…}}, it is kept as is. */
    fun fill(template: String, vars: Map<String, Any?>): String = PLACEHOLDER.replace(template) { m ->
        val k = m.groupValues[1]
        check(k in vars) { "unfilled placeholder {{$k}} in: ${template.take(80)}" }
        vars[k].toString()
    }

    private val PLACEHOLDER = Regex("\\{\\{([a-z0-9_]+)\\}\\}")
}
