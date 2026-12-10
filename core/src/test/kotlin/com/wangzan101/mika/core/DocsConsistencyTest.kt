// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core

import com.wangzan101.mika.core.assembly.knownToolNames
import com.wangzan101.mika.core.frontdesk.DeskToolSet
import com.wangzan101.mika.core.frontdesk.DeskTools
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Docs stay in sync with code: file paths, Kotlin class names and tool names in backticks in the docs must really exist in the repository.
 * Scope: README.md, all .md under docs/ (including the READMEs in each language under docs/readme/), eval/README.md, tools/sandbox/README.md.
 * In addition, these same docs must not hard-code counts that change (how many built-in knowledge entries, tools, providers, eval tasks), see [docsDoNotHardCodeCounts].
 *
 * Only checks spans where "the whole backticked content is one identifier"; the following are never checked (rules, not an allowlist):
 *  - fenced code blocks (```) are skipped entirely; an inline backtick span containing whitespace is a command or code snippet;
 *  - spans containing < > * … { } ( ) = : " ' $ , ; | # are placeholders, wildcards, calls, key-values or example values;
 *  - spans starting with / ~ are device or system paths, those containing :// are URLs;
 *  - paths: with a /, checked only when the first segment is a directory or file that really exists at the repository root (`files/sandbox/rootfs`, `read/system` and the like are runtime artifacts or category names);
 *    without a /, checked only with a code-type extension (kt, py, xml, etc.); json, md, txt and the like are often runtime artifacts;
 *    when checked: exists directly under the root, or is a "module/package path/file" shorthand (`app/task/X.kt`), or elides the middle with ... (`core/.../X.kt`), or is a short file name anywhere in the repository;
 *  - class names: UpperCamelCase with at least two capital letters (a single word like `Mika` is not taken as a class name); has a class/object/interface/typealias
 *    declaration or a file of the same name in the core and app sources (including tests); names imported in the sources from packages outside this repository (Android, JDK, library classes) are not this repository's concern;
 *  - tool names: only snake_case whose first segment is the first segment of an existing tool name (parameter names like `max_seconds` are not checked), compared against [knownToolNames],
 *    which is the list from the tool registry, not a golden snapshot.
 */
class DocsConsistencyTest {
    private val root = File("..").canonicalFile
    private val skipDirs = setOf("build", ".gradle", ".git", ".kotlin", ".idea", "reference", "dist", ".claude", ".omc", "node_modules")

    private val repoFiles: List<String> by lazy {
        root.walkTopDown().onEnter { it.name !in skipDirs }.filter { it.isFile }
            .map { it.relativeTo(root).invariantSeparatorsPath }.toList()
    }
    private val repoFileNames: Set<String> by lazy { repoFiles.map { it.substringAfterLast('/') }.toSet() }
    private val repoDirs: List<String> by lazy {
        root.walkTopDown().onEnter { it.name !in skipDirs }.filter { it.isDirectory && it != root }
            .map { it.relativeTo(root).invariantSeparatorsPath }.toList()
    }

    private val sourceFiles: List<File> by lazy {
        listOf("core/src", "app/src").map { File(root, it) }.filter { it.isDirectory }
            .flatMap { d -> d.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList() }
    }
    private val sourceText: String by lazy { sourceFiles.joinToString("\n") { it.readText() } }
    private val sourceNames: Set<String> by lazy { sourceFiles.map { it.nameWithoutExtension }.toSet() }

    /** Names declared with class/object/interface/typealias in the sources. Scanned once into a set, instead of rescanning all the sources for each class name. */
    private val declaredNames: Set<String> by lazy {
        Regex("""\b(?:class|object|interface|typealias)\s+(\w+)\b""").findAll(sourceText).map { it.groupValues[1] }.toSet()
    }

    /** Names whose imports come from packages outside this repository: every segment after the first in `import a.b.C.D` (C, D). */
    private val outsideImportNames: Set<String> by lazy {
        Regex("""(?m)^import\s+(?!com\.wangzan101\.mika\.)([\w.]+)""").findAll(sourceText)
            .flatMap { it.groupValues[1].split('.').drop(1) }.filter { it.isNotEmpty() }.toSet()
    }

    private fun docs(): List<File> {
        val list = mutableListOf(File(root, "README.md"), File(root, "eval/README.md"), File(root, "tools/sandbox/README.md"))
        File(root, "docs").takeIf { it.isDirectory }?.walkTopDown()?.filter { it.isFile && it.extension == "md" }?.let { list += it }
        return list.filter { it.isFile }
    }

    /** After removing fenced code blocks, takes the content of all inline backtick spans. */
    private fun spans(text: String): List<String> {
        var fenced = false
        val prose = text.lines().filter { line ->
            if (line.trimStart().startsWith("```")) { fenced = !fenced; false } else !fenced
        }.joinToString("\n")
        return Regex("`([^`\n]+)`").findAll(prose).map { it.groupValues[1].trim() }.toList()
    }

    private val notIdentifier = Regex("""[\s<>*…{}()=:"'$,;|#]""")
    private val pathExtensions = setOf("kt", "kts", "java", "md", "json", "xml", "txt", "yml", "yaml", "gradle", "toml", "properties", "py", "sh", "js", "html", "pro", "aidl", "cpp", "h")
    private val tool = Regex("""[a-z][a-z0-9]*(_[a-z0-9]+)+""")
    // Status codes are not model tool names, even when their prefix matches a tool; the same goes for field names in WeChat messages and the check item types of eval tasks (eval/README.md) (they are not tools sent to the model).
    private val nonToolNames = setOf("copy_not_found", "copy_not_opened", "task_progress", "image_item", "miniapp_has")

    /**
     * Tools the front desk (chat, calls) registers for the model: defined in [DeskTools], not in the Agent's tool table; when the docs mention them they pass as "really exists".
     * Also `mika_request` from the earlier call design doc: replaced by these tools once the front desk went live; the design doc records the plan at the time and is not changed.
     */
    private val sessionToolNames: Set<String> =
        DeskToolSet.entries.flatMap(DeskTools::specs).map { it["name"]!!.jsonPrimitive.content }.toSet() + "mika_request"
    private val classLike = Regex("""[A-Z][A-Za-z0-9]*""")

    private val toolNames: Set<String> by lazy { knownToolNames() }
    private val toolPrefixes: Set<String> by lazy { toolNames.map { it.substringBefore('_') }.toSet() }

    /**
     * Names of the computer/remote API, not tool names sent to the model. `mika_` is now the prefix of Mika's own tools, so these
     * remote call names in the docs can no longer pass automatically by "unrecognized prefix"; they are listed one by one.
     */
    /** Tool names the computer calls via MCP: taken from the `"mika_…"` literals in the core/mcp sources, so new tools don't need to be registered here again. */
    private val mcpToolNames: Set<String> by lazy {
        File(root, "core/src/main/kotlin/com/wangzan101/mika/core/mcp").walkTopDown().filter { it.extension == "kt" }
            .flatMap { Regex("\"(mika_[a-z_]+)\"").findAll(it.readText()).map { m -> m.groupValues[1] } }.toSet()
    }

    private val remoteApiNames: Set<String> by lazy {
        mcpToolNames + setOf(
            // Names of the computer-side control API (not tools sent to the model); since `task_` became a tool prefix because of task_memory_*, these must also be listed one by one.
            "task_steer", "task_id", "task_recovery", "task_files", "task_interrupted", "task_result_v2",
            "miniapp_import", "run_export_chunks",
        )
    }

    private fun isPath(s: String): Boolean =
        !s.startsWith("/") && !s.startsWith("~") && "://" !in s &&
            ('/' in s || s.substringAfterLast('.', "").let { it in pathExtensions && s.length > it.length + 1 })

    /** Things in the docs that only exist while the app runs (directories and files on the device) and are not in the repository; each one states why. */
    private val runtimeOnly = mapOf(
        "eval/logged-in.txt" to "评测的人工登录标记,放在设备上 App 的外部文件目录,不进仓库",
        "usb-start.sh" to "手机助手启动脚本由 App 写到设备外部文件目录,不进仓库",
        "connect-computer.sh" to "电脑连接脚本由 App 写到设备外部文件目录,不进仓库",
    )

    /** Only paths starting with a top-level directory or file that really exists at the repository root, and short file names of code types, refer to things in the repository; the rest are runtime artifacts or relative references. */
    private val topLevel: Set<String> by lazy { File(root, ".").list().orEmpty().filter { it !in skipDirs }.toSet() }
    private val codeExtensions = setOf("kt", "kts", "java", "py", "sh", "gradle", "xml", "aidl", "cpp", "h")

    private fun pathExists(rel: String): Boolean {
        val clean = rel.removePrefix("./").trimEnd('/')
        if (clean.isEmpty() || clean in runtimeOnly) return true
        // Paths going through directories like build/ and dist/ are build artifacts, not in the repository, and are not checked;
        // this can't be decided by whether they exist on disk, otherwise it would pass after a local build and fail on CI's clean checkout
        if (clean.split('/').any { it in skipDirs }) return true
        val dir = rel.endsWith("/")
        // A form eliding the middle with ...: the start is a real directory prefix, the end is the end of some file path (the extension may be omitted)
        if ("..." in clean) {
            val head = clean.substringBefore("...").trimEnd('/')
            val tail = clean.substringAfterLast("...").trimStart('/')
            return repoFiles.any { f -> f.startsWith(head) && (f.endsWith("/$tail") || f.substringBeforeLast('.').endsWith("/$tail")) }
        }
        if ('/' !in clean) {
            return if (clean.substringAfterLast('.', "") in codeExtensions) clean in repoFileNames else true
        }
        val first = clean.substringBefore('/')
        if (first !in topLevel) return true
        if (File(root, clean).exists()) return true
        // A "module/package path/file" shorthand (e.g. app/task/X.kt means app/src/main/java/.../task/X.kt): any path under the module ending with the part after the module will do
        val rest = clean.substringAfter('/')
        return if (dir) repoDirs.any { it.startsWith("$first/") && (it.endsWith("/$rest")) }
        else repoFiles.any { it.startsWith("$first/") && it.endsWith("/$rest") }
    }

    private fun classExists(name: String): Boolean =
        name in sourceNames || name in declaredNames

    private fun importedFromOutside(name: String): Boolean = name in outsideImportNames

    private fun problems(doc: File): List<String> {
        val rel = doc.relativeTo(root).invariantSeparatorsPath
        return spans(doc.readText()).distinct().mapNotNull { s ->
            if (notIdentifier.containsMatchIn(s)) return@mapNotNull null
            when {
                isPath(s) -> if (pathExists(s)) null else "$rel: 路径 `$s` 在仓库里找不到"
                tool.matches(s) -> if (s in remoteApiNames || s in nonToolNames || s in sessionToolNames || s.substringBefore('_') !in toolPrefixes || s in toolNames) null else "$rel: 工具名 `$s` 不在现有工具里"
                classLike.matches(s) && s.count { it.isUpperCase() } >= 2 && s.any { it.isLowerCase() } ->
                    if (classExists(s) || importedFromOutside(s)) null else "$rel: 类名 `$s` 在 core/app 的源码里找不到"
                else -> null
            }
        }
    }

    /**
     * Don't hard-code counts of things that change: phrasings like "18 份 App" (18 apps), "60 多个工具" (60-plus tools), "128 道评测题" (128 eval tasks) (in English "18 apps", "60+ tools") go stale as soon as content is added.
     * To give a list, use the generated sections in the README (`./gradlew updateReadme`); a line that really needs a count ends with [countOk] and explains why.
     */
    private val hardCount = Regex(
        """\d+\s*多?\s*(份|个|道|家)\s*(内置)?\s*(App|app|网站|站点|技能|工具|服务商|预设|(真机)?评测题)""" +
            """|\b\d+\+?\s+(built-in\s+)?(apps?|websites?|sites?|skills?|tools?|providers?|presets?|(on-device\s+)?eval\s+tasks?)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val countOk = "<!-- count-ok -->"

    @Test fun docsDoNotHardCodeCounts() {
        val bad = docs().flatMap { doc ->
            val rel = doc.relativeTo(root).invariantSeparatorsPath
            doc.readLines().withIndex().filter { (_, line) -> countOk !in line && hardCount.containsMatchIn(line) }
                .map { (i, line) -> "$rel:${i + 1}: 「${hardCount.find(line)!!.value}」" }
        }
        assertTrue("文档里写死了会变的个数,改成不带个数的说法(清单用 README 的生成段落):\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun countPatternCatchesTypicalWording() {
        listOf("18 份 App", "12 份网站", "4 份技能", "60 多个工具", "128 道真机评测题", "7 家服务商",
            "18 apps", "12 websites", "4 skills", "60 tools", "60+ tools", "7 providers", "18 built-in apps", "128 eval tasks").forEach {
            assertTrue(it, hardCount.containsMatchIn(it))
        }
        listOf("最多 3 条知识", "一次最多 9 个", "每个任务最多 3 份,关联的技能",
            "Android 13 and later", "python3 tools/x.py", "up to 3 notes", "arm64 devices").forEach {
            assertTrue(it, !hardCount.containsMatchIn(it))
        }
    }

    @Test fun inputsAreFound() {
        assertTrue("找不到仓库根目录(工作目录应为 core/)", File(root, "settings.gradle.kts").isFile)
        assertTrue("没找到文档", docs().size >= 5)
        assertTrue(toolNames.contains("knowledge_read"))
        assertTrue(classExists("ToolDef"))
        // Front desk tools (registered for both chat and calls) count as existing when the docs mention them
        assertTrue(sessionToolNames.containsAll(listOf("dispatch_task", "add_to_task", "answer_task", "cancel_task", "ask_owner")))
        assertTrue(spans(docs().joinToString("\n") { it.readText() }).size > 50)
    }

    @Test fun buildOutputsAreNotCheckedAgainstTheDisk() {
        // A local build and a clean CI checkout must give the same result: build artifact paths are never checked, real source paths are checked as usual
        listOf("app/build/outputs/apk/release/", "core/build/reports/tests/repoTest/index.html", "app/build/nope.apk").forEach {
            assertTrue(it, pathExists(it))
        }
        assertTrue(pathExists("app/build.gradle.kts"))
        assertTrue(!pathExists("app/src/main/java/NoSuchFile.kt"))
    }

    @Test fun docsMentionOnlyThingsThatExist() {
        // Implementation plans intentionally name files and classes that later tasks will create.
        val bad = docs().filterNot {
            it.relativeTo(root).invariantSeparatorsPath.startsWith("docs/design/plans/")
        }.flatMap(::problems)
        assertTrue("文档里提到了仓库里没有的东西:\n" + bad.joinToString("\n"), bad.isEmpty())
    }
}
