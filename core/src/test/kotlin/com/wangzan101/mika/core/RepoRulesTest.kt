// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The parts of the repository rules that can be checked mechanically (text that used to live in CLAUDE.md and CONTRIBUTING). Failure messages state the rule itself and how to fix it.
 * Existing exceptions are frozen in each rule's baseline: only new violations are blocked; old ones need not all be fixed at once.
 * The working directory is core/; the repository root is one level up.
 */
class RepoRulesTest {
    private val root = File("..").canonicalFile
    private val app = File(root, "app/src/main/java/com/wangzan101/mika")
    private val core = File(root, "core/src/main/kotlin/com/wangzan101/mika/core")

    private fun rel(f: File) = f.relativeTo(root).invariantSeparatorsPath
    private fun kt(dir: File) = dir.walkTopDown().filter { it.isFile && it.extension == "kt" }
    private fun resource(name: String) = File(root, "core/src/test/resources/repo-rules/$name").readLines().filter { it.isNotBlank() }.toSet()

    /** Whole-line comments do not count as code. */
    private fun codeLines(f: File) = f.readLines().withIndex().filterNot { (_, l) ->
        val t = l.trim(); t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")
    }

    @Test fun sourcesAreFound() {
        assertTrue("找不到源码目录（工作目录应为 core/）", app.isDirectory && core.isDirectory)
    }

    // ── Directories ──

    /** Repository root: companion programs shipped to users go in companions/, dev scripts in tools/, design drafts in docs/design/. Think first about where a new top-level directory or file belongs. */
    @Test fun repoRootHoldsOnlyKnownEntries() {
        val allowed = setOf(
            ".gitattributes", ".github", ".gitignore", "LICENSE", "NOTICE", "README.en.md", "README.md",
            // the fork's GitGuardian config: ggshield reads it from the repository root only
            ".gitguardian.yaml",
            "app", "build.gradle.kts", "companions", "core", "docs", "eval", "gradle", "gradle.properties",
            "gradlew", "gradlew.bat", "licenses", "openspec", "plugins", "settings.gradle.kts", "tools",
        )
        val tracked = gitFiles() ?: return
        val bad = tracked.map { it.substringBefore('/') }.toSet() - allowed
        assertTrue("仓库根出现了新条目 $bad：配套程序放 companions/，开发脚本放 tools/，设计稿、计划、原型放 docs/design/", bad.isEmpty())
    }

    @Test fun designDocsUseKnownFolders() {
        val allowed = setOf("specs", "plans", "prototypes", "acceptance")
        val tracked = gitFiles() ?: return
        val bad = tracked.filter { it.startsWith("docs/design/") }.map { it.removePrefix("docs/design/") }
            .filter { '/' !in it || it.substringBefore('/') !in allowed }
        assertTrue("docs/design/ 下只用 specs、plans、prototypes、acceptance 四个目录：\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    /** Pages (@Composable XxxScreen) go in the ui/ subpackage of the feature package they belong to, not in the feature package root, and not flat in the global ui/ root. */
    @Test fun pagesLiveInFeatureUiPackages() {
        val baseline = setOf(
            "capsule/CapsuleCardParts.kt",
            "proactive/ProactiveLearnScreen.kt",
            "proactive/ProactiveScreen.kt",
        )
        val page = Regex("""fun\s+[A-Z]\w*Screen\s*\(""")
        val bad = kt(app).filter { f ->
            val r = f.relativeTo(app).invariantSeparatorsPath
            r !in baseline && "@Composable" in f.readText() && codeLines(f).any { page.containsMatchIn(it.value) } &&
                !(r.contains("/ui/") || r.startsWith("ui/") && r.count { it == '/' } >= 2)
        }.map { it.relativeTo(app).invariantSeparatorsPath }.toList()
        assertTrue("页面要放进所属功能包的 ui/ 子包（如 settings/ui/、chat/ui/）；全局 ui/ 根目录只放共用的东西：\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    /** New core code goes into an existing group first; do not casually open a new top-level package with only one or two files. */
    @Test fun coreHasNoTinyTopLevelPackages() {
        val baseline = setOf("capability", "personal")
        val bad = core.listFiles()!!.filter { it.isDirectory && it.name !in baseline }
            .map { it.name to kt(it).count() }.filter { it.second < 3 }
        assertTrue("core 新开的顶层包文件太少 $bad：先放进已有的组（agent、run、tool、cap、screen、safety、learn、model、device……）", bad.isEmpty())
    }

    // ── Manifest components ──

    /** The system stores the full names of manifest components (accessibility service, tiles, notification listener ...); renaming them or moving packages invalidates permissions the user has already granted. */
    @Test fun manifestComponentsKeepTheirNames() {
        val golden = resource("manifest-components.txt")
        val now = manifestComponents()
        val gone = golden - now
        val added = now - golden
        assertTrue("清单组件不改包名、不改类名（系统里存着全名）。不见了：\n" + gone.joinToString("\n"), gone.isEmpty())
        assertTrue("新登记的清单组件，把这几行加进 core/src/test/resources/repo-rules/manifest-components.txt，以后就受保护：\n" +
            added.joinToString("\n"), added.isEmpty())
    }

    private fun manifestComponents(): Set<String> {
        val ns = Regex("""namespace\s*=\s*"([^"]+)"""").find(File(root, "app/build.gradle.kts").readText())!!.groupValues[1]
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File(root, "app/src/main/AndroidManifest.xml"))
        val android = "http://schemas.android.com/apk/res/android"
        return listOf("activity", "activity-alias", "service", "receiver", "provider").flatMap { tag ->
            val nodes = doc.getElementsByTagName(tag)
            (0 until nodes.length).map { i ->
                val name = (nodes.item(i) as org.w3c.dom.Element).getAttributeNS(android, "name")
                "$tag\t" + if (name.startsWith(".")) ns + name else name
            }
        }.toSet()
    }

    // ── Brand adaptation ──

    /** Brand-specific adaptation always goes through core/device/DeviceProfile to identify the vendor family; unrecognized ones take the generic approach. Nowhere else keeps its own brand list. */
    @Test fun vendorNamesOnlyInDeviceProfile() {
        val brand = Regex(""""(?i)(xiaomi|redmi|poco|oppo|oneplus|realme|vivo|iqoo|honor|huawei|samsung|nubia|redmagic|meizu|zte|motorola|lenovo|asus|tecno|infinix|transsion|hyperos|miui|coloros|oxygenos|magicos|originos|funtouch|harmonyos|emui|one ?ui|flyme)"""")
        val home = File(core, "device/DeviceProfile.kt").canonicalFile
        val bad = (kt(app) + kt(core)).filter { it.canonicalFile != home }.flatMap { f ->
            codeLines(f).filter { brand.containsMatchIn(it.value) }.map { "${rel(f)}:${it.index + 1}: ${it.value.trim()}" }
        }.toList()
        assertTrue("品牌名单只写在 core/device/DeviceProfile.kt（VendorFamily / SystemSkin），各处按 DeviceProfile 查，并留通用做法：\n" +
            bad.joinToString("\n"), bad.isEmpty())
    }

    // ── Model providers ──

    /** New providers are reviewed first: mainstream and trustworthy, a real user need, not using the project's exposure to draw traffic; niche providers and third-party relays or aggregator platforms are not accepted. */
    @Test fun providerPresetsAreReviewed() {
        val golden = resource("providers.txt")
        val src = File(app, "settings/ProviderPresets.kt").readText()
        val now = Regex("""ProviderPreset\(\s*"([^"]+)"\s*,\s*ProviderConfig\.Kind\.\w+\s*,\s*"([^"]+)"""")
            .findAll(src).map { "${it.groupValues[1]}\t${it.groupValues[2]}" }.toSet()
        assertTrue("找不到服务商预设，ProviderPresets.kt 的写法变了，同步改这条测试", now.size > 5)
        val added = now - golden
        val gone = golden - now
        assertTrue("新增服务商 $added：先按审查要求过一遍（主流可信、用户真有需求、不是引流），通过后把这几行加进 " +
            "core/src/test/resources/repo-rules/providers.txt", added.isEmpty())
        assertTrue("服务商预设去掉了 $gone：确认后从 providers.txt 里删掉对应行", gone.isEmpty())
    }

    // ── Third-party attribution ──

    /** Source files whose header states they come from an external project must be registered in licenses/THIRD_PARTY_NOTICES.md (with the full path or the containing directory). */
    @Test fun adaptedFilesAreListedInNotices() {
        val notices = File(root, "licenses/THIRD_PARTY_NOTICES.md").readText()
        val listed = Regex("`([^`\\s]+)`").findAll(notices).map { it.groupValues[1] }.filter { '/' in it }.toList()
        val origin = Regex("""(?i)(copyright(?!.*mika authors)|(adapted|ported|derived|copied) from|\bportions\b|仿照|移植自|源自)""")
        val comment = Regex("""^\s*(\*|//|#|/\*)""")
        val exts = setOf("kt", "java", "py", "go", "c", "h", "cpp", "js", "ts", "sh", "rs")
        val bad = listOf("app/src", "core/src/main", "companions", "tools", "plugins").map { File(root, it) }.filter { it.isDirectory }
            .flatMap { dir -> dir.walkTopDown().onEnter { it.name != "build" && it.name != "node_modules" }.filter { it.isFile && it.extension in exts }.toList() }
            .filter { f -> f.useLines { ls -> ls.take(25).any { comment.containsMatchIn(it) && origin.containsMatchIn(it) } } }
            .map { rel(it) }
            .filter { path -> listed.none { l -> path == l || (l.endsWith("/") && path.startsWith(l)) } }
        assertTrue("这些文件的文件头写了外部出处，但 licenses/THIRD_PARTY_NOTICES.md 没登记（写完整路径）：\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun noticesPointAtRealFiles() {
        val notices = File(root, "licenses/THIRD_PARTY_NOTICES.md").readText()
        val roots = listOf("app/", "core/", "companions/", "tools/", "plugins/", "licenses/", "docs/")
        val bad = Regex("`([^`\\s]+)`").findAll(notices).map { it.groupValues[1] }
            .filter { p -> roots.any { p.startsWith(it) } }.filterNot { File(root, it).exists() }.toList()
        assertTrue("THIRD_PARTY_NOTICES.md 里的路径不存在（文件挪过？）：\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    /** Files tracked by git; without git (for example a source tarball) the directory checks are skipped. */
    private fun gitFiles(): List<String>? = runCatching {
        val p = ProcessBuilder("git", "ls-files").directory(root).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readLines()
        if (p.waitFor() == 0) out else null
    }.getOrNull()
}
