// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.knowledge

import com.wangzan101.mika.core.learn.skills.ImportedSkillNote
import com.wangzan101.mika.core.learn.skills.PLUGIN_KIND
import com.wangzan101.mika.core.learn.skills.SkillMeta
import com.wangzan101.mika.core.learn.skills.PersonalSkills
import com.wangzan101.mika.core.learn.skills.PluginSkills
import com.wangzan101.mika.core.learn.skills.SkillStatus
import com.wangzan101.mika.core.learn.teach.TeachSkill
import com.wangzan101.mika.core.model.takeWhole

/** Built-in app knowledge (kind `app`), site knowledge (`site`), skills (`skill`), the user's personal skills (`personal`), or plugin skills (`plugin`); [files] are the readable files (main file first, the rest are attachments). */
data class GuideInfo(
    val kind: String,
    val name: String,
    val display: String,
    val description: String,
    val aliases: List<String>,
    val terms: List<String>,
    val files: List<String>,
    /** Related app / site names. */
    val apps: List<String> = emptyList(),
    val sites: List<String> = emptyList(),
    /** Whether it goes into the opening index: imported skills whose original text marks them as manual-only are left out (they can still be found with skill_search and read by name). */
    val indexed: Boolean = true,
    /** An import from elsewhere (placed last when the opening index exceeds its budget). */
    val imported: Boolean = false,
)

/** The apps (package names) and websites (domains) a skill states it uses; both empty means none stated. */
data class SkillPlaces(val packages: Set<String> = emptySet(), val domains: Set<String> = emptySet()) {
    val declared: Boolean get() = packages.isNotEmpty() || domains.isNotEmpty()
}

sealed interface GuideView {
    data class Found(
        val info: GuideInfo, val file: String, val content: String, val truncated: Boolean, val totalChars: Int,
    ) : GuideView

    data class Failed(val error: String, val message: String) : GuideView
}

private const val SKILL_FILE = "SKILL.md"
/** Documents may mention tools this phone doesn't have; remind at the boundary of injection and knowledge_read / skill_read. */
const val UNAVAILABLE_TOOLS_NOTE = "(Note: scripts mentioned in the text and tools this phone does not have are not available; use only the tools in your tool list.)"
/** Note when the device supports the sandbox: skill scripts can run according to the manifest. */
const val SANDBOX_TOOLS_NOTE = "(Note: scripts marked runnable can be run with run_bundled_script; other scripts and tools this phone does not have are not available.)"

/** Note for injected references and knowledge_read / skill_read, depending on whether sandbox tools are offered. */
fun toolsNote(sandboxAvailable: Boolean): String = if (sandboxAvailable) SANDBOX_TOOLS_NOTE else UNAVAILABLE_TOOLS_NOTE
const val VIEW_LIMIT = 12_000
const val FIND_LIMIT = 10
/** Score threshold for the app/site knowledge index given by task text at the start of a task: name/display name/alias must at least partly match. */
const val RECOMMEND_MIN_SCORE = 60
const val PERSONAL_KIND = "personal"
/** App and website knowledge (what knowledge_search / knowledge_read cover); skills are another group (built-in skills and personal skills). */
val KNOWLEDGE_KINDS = setOf(KnowledgeIndex.APP, KnowledgeIndex.SITE)
val SKILL_KINDS = setOf(KnowledgeIndex.SKILL, PERSONAL_KIND, PLUGIN_KIND)

/**
 * Read-only directory: look up by name/alias/description, read text. The built-in part comes from [KnowledgeIndex.RESOURCE] generated at build time and the respective directories,
 * merged with the user's personal skills (kind = `personal`, only those in use count; one with the same name fully overrides the built-in one).
 */
class GuideCatalog private constructor(
    private val loader: ClassLoader,
    internal val rows: List<IndexEntry>,
    private val personal: PersonalSkills? = null,
    /** Rewrite applied to personal skill bodies when loaded (tool names from before a rename replaced with current ones); unchanged by default. */
    private val rewrite: (String) -> String = { it },
    /** Read-only skills of enabled plugins; names carry the plugin namespace and never override built-in/personal skills. */
    private val plugins: PluginSkills? = null,
) {
    private val bundledItems: List<GuideInfo> = rows.map(::info)

    /** Personal and plugin skills are read fresh each time: accepting, disabling and toggling plugins can happen at any time. Plugins don't override built-in/personal skills. */
    val items: List<GuideInfo>
        get() {
            val mine = personalEntries().map { it.info }
            val personalNames = mine.map { it.name }.toSet()
            val bundled = bundledItems.filter { it.name !in personalNames }
            val reserved = personalNames + bundled.map { it.name }
            return mine + pluginEntries().filter { it.name !in reserved } + bundled
        }

    private fun pluginEntries(): List<GuideInfo> = plugins?.entries().orEmpty()

    /**
     * [route] `android`: there is app knowledge named [name]; `browser`: there is site knowledge named [name], or the app named [name] has a related site.
     */
    fun hasRoute(name: String, route: String): Boolean = when (route) {
        "android" -> bundledItems.any { it.kind == KnowledgeIndex.APP && it.name == name }
        "browser" -> bundledItems.any { it.name == name && (it.kind == KnowledgeIndex.SITE || (it.kind == KnowledgeIndex.APP && it.sites.isNotEmpty())) }
        else -> false
    }

    /**
     * Scoring: name/display name/alias equal as a whole word > contains (or appears whole in the query) > search term > description; each whitespace-separated word is scored separately,
     * returned only if at least one word hits and the total is not below [minScore]. When [among] is given, only these kinds are searched (see [KNOWLEDGE_KINDS], [SKILL_KINDS]).
     * [sentence]: [query]가 사용자의 과제 문장이다(모델이 고른 검색어가 아니다). 이때는 다른 뜻으로도 흔한 한국 서비스 이름을 가려 건다([KoreanNames]).
     */
    fun find(
        query: String, kind: String? = null, limit: Int = FIND_LIMIT, minScore: Int = 0, among: Set<String>? = null, sentence: Boolean = false,
    ): List<GuideInfo> {
        val lower = query.lowercase()
        val tokens = lower.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        return items.filter { (kind == null || it.kind == kind) && (among == null || it.kind in among) }
            .mapNotNull { s -> score(s, tokens, lower.takeIf { sentence }).takeIf { it > 0 && it >= minScore }?.let { s to it } }
            .sortedByDescending { it.second }
            .take(limit).map { it.first }
    }

    /** [sentence]: 과제 문장 전체(소문자). 모델이 고른 검색어일 때는 null이고, 그때는 원본의 계산 그대로다. */
    private fun score(s: GuideInfo, tokens: List<String>, sentence: String?): Int {
        val names = (listOf(s.name, s.display) + s.aliases).map { it.lowercase() }
        val terms = s.terms.map { it.lowercase() }
        val desc = s.description.lowercase()
        // 과제 문장의 낱말이 이름 안에 든 다른 뜻의 말이면 세지 않는다(「토스트」의 토스, 「그다음에서」의 다음).
        // 이름으로 쓰였는지는 낱말 하나가 아니라 문장 전체에서 본다: 「당근 앱」「당근에 올려 줘」의 뒷말은 다음 낱말에 있다
        fun inside(t: String, name: String) =
            name.length >= 2 && t.contains(name) && (sentence == null || !KoreanNames.special(name) || KoreanNames.named(sentence, name))
        return tokens.map { t ->
            when {
                // 과제 문장에 그 말만 따로 있으면 다른 뜻이기 쉽다(「다음 주」「당근 케이크」): 문장에서 이름으로 쓰였을 때만 센다
                sentence != null && KoreanNames.bareHomonym(t) && names.any { it == t } -> if (KoreanNames.named(sentence, t)) 100 else 0
                names.any { it == t } -> 100
                // A single ASCII character as a substring would hit nearly every English name and description, so only an exact match counts
                t.length == 1 && t[0].code < 128 -> 0
                // 과제 문장에서는 한글 한 음절도 같다: 「이번 달」의 달이 「배달의민족」에, 「앱」이 「설정 앱」에 걸린다
                sentence != null && t.length == 1 && KoreanNames.hangul(t[0]) -> 0
                // Chinese goals usually have no spaces, so the whole sentence is one word: a name appearing in the sentence also counts as a partial match
                names.any { it.contains(t) || inside(t, it) } -> 60
                terms.any { it == t } -> 50
                terms.any { it.contains(t) } -> 40
                desc.contains(t) -> 20
                else -> 0
            }
        }.sum()
    }

    /** [name] can be `app:meituan` / `site:jd.com` / `skill:documents` / `personal:xxx` / `plugin:<plugin id>/<skill>`, or just the name (reports ambiguity when names collide). */
    /** [note] is the note placed before the body (see [toolsNote]). When [among] is given, only these kinds are read; when the name belongs to the other group, say which tool to read it with. */
    fun view(name: String, file: String? = null, note: String = UNAVAILABLE_TOOLS_NOTE, among: Set<String>? = null): GuideView {
        val n = name.trim()
        val prefixed = n.substringBefore(':', "").takeIf { it in KnowledgeIndex.KINDS || it == PERSONAL_KIND || it == PLUGIN_KIND }
        val id = if (prefixed != null) n.substringAfter(':') else n
        val named = items.filter { it.name == id && (prefixed == null || it.kind == prefixed) }
        val hits = named.filter { among == null || it.kind in among }
        val knowledge = among == KNOWLEDGE_KINDS
        val info = when (hits.size) {
            0 -> return GuideView.Failed(if (knowledge) "knowledge_not_found" else "skill_not_found", when {
                named.isNotEmpty() && knowledge -> "'$n' is a skill, not App or website knowledge; read it with skill_read."
                named.isNotEmpty() -> "'$n' is App or website knowledge, not a skill; read it with knowledge_read."
                knowledge -> "No App or website knowledge named '$n'. Use knowledge_search to find it."
                else -> "No skill named '$n'. Use skill_search to find it."
            })
            1 -> hits.single()
            else -> return GuideView.Failed(if (knowledge) "ambiguous_name" else "ambiguous_skill",
                "'$n' exists as ${hits.joinToString { it.kind }}; use ${hits.joinToString(" or ") { "${it.kind}:${it.name}" }}.")
        }
        val main = info.files.first()
        val path = (file?.trim()?.takeIf { it.isNotEmpty() } ?: main).removePrefix("./")
        if (info.kind == PERSONAL_KIND) return viewPersonal(info, path, note)
        if (info.kind == PLUGIN_KIND) return viewPlugin(info, path, note)
        if (path !in info.files)
            return GuideView.Failed("file_not_found", "No file '$path' in ${info.kind}:${info.name}. Available: ${info.files.joinToString()}.")
        val text = (if (path == main) fullText(info) else read(info, path))
            ?: return GuideView.Failed("file_not_found", "File '$path' could not be read.")
        val cut = text.length > VIEW_LIMIT
        return GuideView.Found(info, path, note + "\n" + (if (cut) text.takeWhole(VIEW_LIMIT) + "\n…(truncated; use file_path to view the other files)" else text), cut, text.length)
    }

    // A broken personal skill reports an explicit error and does not fall back to the built-in skill of the same name
    private fun viewPersonal(info: GuideInfo, path: String, note: String): GuideView {
        if (path !in info.files) return GuideView.Failed("file_not_found",
            if (info.files.size == 1) "Personal skill ${info.name} has only $SKILL_FILE." else "No file '$path' in personal:${info.name}. Available: ${info.files.joinToString()}.")
        if (path != SKILL_FILE) {
            val bytes = personal?.readFile(info.name, path) ?: return GuideView.Failed("file_not_found", "File '$path' could not be read.")
            val text = bytes.takeIf { b -> b.none { it == 0.toByte() } }?.let { runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(it)).toString() }.getOrNull() }
                ?: return GuideView.Found(info, path, "(Binary file, ${bytes.size} bytes, at ${ImportedSkillNote.sandboxDir(info.name)}/$path; open it with a script or run_command.)", false, 0)
            val cut = text.length > VIEW_LIMIT
            return GuideView.Found(info, path, if (cut) text.takeWhole(VIEW_LIMIT) + "\n…(truncated; read the rest with read_file at ${ImportedSkillNote.sandboxDir(info.name)}/$path)" else text, cut, text.length)
        }
        val body = personalEntries().find { it.info.name == info.name }?.body
            ?: return GuideView.Failed("personal_skill_invalid",
                "The user's personal skill '${info.name}' is damaged and cannot be read; do not rely on it. The user can fix or delete it in Memory & skills.")
        val text = if (info.imported && personal?.get(info.name)?.standardImport == true) {
            val s = personal.get(info.name)!!
            val meta = SkillMeta.of(s.markdown)
            ImportedSkillNote.note(info.name, meta, s.origin, sandbox = note == SANDBOX_TOOLS_NOTE) + "\n" +
                ImportedSkillNote.resolvePaths(body, info.name, meta.name)
        } else body
        val cut = text.length > VIEW_LIMIT
        return GuideView.Found(info, SKILL_FILE, if (cut) text.takeWhole(VIEW_LIMIT) + "\n…(truncated)" else text, cut, text.length)
    }

    // Plugin skills are third-party content: state the source, and treat the body as untrusted content
    private fun viewPlugin(info: GuideInfo, path: String, note: String): GuideView {
        if (path !in info.files) {
            return GuideView.Failed("file_not_found", "No file '$path' in plugin skill ${info.name}. Available: ${info.files.joinToString()}.")
        }
        val body = plugins?.read(info, path)
            ?: return GuideView.Failed("file_not_found", "Plugin skill ${info.name} could not be read; the plugin may have been disabled or removed.")
        val pluginId = info.name.substringBefore('/')
        val text = "(third-party plugin skill: $pluginId)\n$note\n$body"
        val cut = text.length > VIEW_LIMIT
        return GuideView.Found(info, path, if (cut) text.takeWhole(VIEW_LIMIT) + "\n…(truncated)" else text, cut, text.length)
    }

    /** Body of the main file (APP.md / SITE.md / SKILL.md), header removed. null for a broken personal skill. */
    fun fullText(info: GuideInfo): String? {
        if (info.kind == PERSONAL_KIND) return personalEntries().find { it.info.name == info.name }?.body
        if (info.kind == PLUGIN_KIND) return plugins?.read(info, info.files.first())
        return read(info, KnowledgeIndex.fileOf(info.kind))
    }

    private fun read(info: GuideInfo, file: String): String? =
        resource("${KnowledgeIndex.dirOf(info.kind)}/${info.name}/$file")?.let { FrontMatter.parse(it.toString(Charsets.UTF_8)).second }

    /** The directory in the sandbox (under `/opt/mika/skills`), which is also the source parameter of run_bundled_script, such as `skills/documents`, `skills/research`. Plugin skills don't use this entry point. */
    fun scriptSource(info: GuideInfo): String = when {
        info.kind == PLUGIN_KIND -> ""
        info.kind == PERSONAL_KIND -> if (info.imported && personal?.get(info.name)?.standardImport == true) ImportedSkillNote.scriptSource(info.name) else ""
        else -> "${KnowledgeIndex.dirOf(info.kind).substringAfterLast('/')}/${info.name}"
    }

    /**
     * Scripts to sync into the sandbox: for every entry with `scripts/manifest.json`, the manifest itself plus the files it lists.
     * Keys are relative paths under `/opt/mika/skills`.
     */
    fun scriptFiles(): Map<String, ByteArray> {
        val out = sortedMapOf<String, ByteArray>()
        for (info in bundledItems) {
            val src = "${KnowledgeIndex.dirOf(info.kind)}/${info.name}"
            val manifest = resource("$src/scripts/manifest.json") ?: continue
            val dir = scriptSource(info)
            out["$dir/scripts/manifest.json"] = manifest
            for (e in ScriptManifest.parse(manifest.toString(Charsets.UTF_8))) resource("$src/${e.file}")?.let { out["$dir/${e.file}"] = it }
        }
        return out
    }

    /** Scripts the manifest marks as runnable (and of a runnable script type), as `directory/file`, such as `skills/documents/scripts/extract_pdf.py`. */
    fun runnableScripts(): Set<String> {
        val out = sortedSetOf<String>()
        for (info in bundledItems) {
            val manifest = resource("${KnowledgeIndex.dirOf(info.kind)}/${info.name}/scripts/manifest.json") ?: continue
            for (e in ScriptManifest.parse(manifest.toString(Charsets.UTF_8))) {
                if (e.runnable && ScriptManifest.interpreterFor(e.file) != null) out += "${scriptSource(info)}/${e.file}"
            }
        }
        return out
    }

    /** Whether built-in site knowledge declares any site commands (if not, the tool for running site commands is not offered). */
    fun hasSiteCommands(): Boolean = rows.any { it.kind == KnowledgeIndex.SITE && it.commands.isNotEmpty() }

    /**
     * Site commands declared by the site that host [host] belongs to, with script bodies; empty when none. The site is recognized by the same rule as when injecting site knowledge ([SiteMatch], most specific domain first);
     * if the recognized site has no commands there are none, it does not fall back to another site.
     */
    fun siteCommands(host: String): List<SiteCommand> {
        val site = SiteMatch.best(host, rows.filter { it.kind == KnowledgeIndex.SITE }) { it.domains }.firstOrNull()
            ?: return emptyList()
        val dir = "${KnowledgeIndex.dirOf(KnowledgeIndex.SITE)}/${site.name}"
        return site.commands.mapNotNull { d ->
            resource("$dir/${d.file}")?.toString(Charsets.UTF_8)?.let { SiteCommand(site.name, d, SiteCommandFile.parse(d.file, it).body) }
        }
    }

    /** The pace written in the site knowledge that host [host] belongs to (site recognition same as [siteCommands]); null when none. */
    fun sitePace(host: String): String? =
        SiteMatch.best(host, rows.filter { it.kind == KnowledgeIndex.SITE }) { it.domains }.firstOrNull()?.pace

    /**
     * The apps and websites stated in the header of personal skill [name], turned into package names and domains. Each item is recognized by the name or alias of app / website knowledge (case-insensitive);
     * recognized ones become the package names and domains registered in that knowledge, also counting along the relations app and website knowledge register with each other (writing a website but actually doing it in its app also counts);
     * unrecognized ones that look like a package name or domain (with dots, no spaces) are kept as is (self-learned skills write package names); others (display names, typos) count as not written,
     * so that one item failing to match doesn't make this skill never recognized as being followed. null when there is no such personal skill (or it is not in use or on trial).
     */
    fun skillPlaces(name: String): SkillPlaces? {
        val skill = personal?.get(name)?.takeIf { it.status == SkillStatus.active || it.status == SkillStatus.trial } ?: return null
        val meta = FrontMatter.parse(skill.markdown).first
        fun many(k: String) = (meta[k] as? List<*>)?.filterIsInstance<String>() ?: listOfNotNull((meta[k] as? String)?.takeIf { it.isNotEmpty() })
        fun known(kind: String, entry: String) = rows.filter { r ->
            r.kind == kind && (r.name.equals(entry, true) || r.aliases.any { it.equals(entry, true) } ||
                entry in r.packages || r.domains.any { it.equals(entry, true) })
        }
        fun raw(entry: String) = entry.takeIf { '.' in it && entry.none(Char::isWhitespace) }
        val entries = many("apps") + many("sites") + many("domains")
        val apps = entries.flatMap { known(KnowledgeIndex.APP, it) }.toMutableSet()
        val sites = entries.flatMap { known(KnowledgeIndex.SITE, it) }.toMutableSet()
        // Registered by app and website knowledge with each other: the Bilibili app writes sites: [bilibili.com], the site writes apps: [bilibili]
        apps += sites.flatMap { s -> s.apps.flatMap { known(KnowledgeIndex.APP, it) } }
        sites += apps.flatMap { a -> a.sites.flatMap { known(KnowledgeIndex.SITE, it) } }
        val unresolved = entries.filter { e -> known(KnowledgeIndex.APP, e).isEmpty() && known(KnowledgeIndex.SITE, e).isEmpty() }.mapNotNull(::raw)
        return SkillPlaces(
            packages = apps.flatMap { it.packages }.toSet() + unresolved,
            domains = sites.flatMap { it.domains }.toSet() + unresolved,
        )
    }

    /** The pace written in the app knowledge that package name [packageName] belongs to (the package name is in its packages); null when none. */
    fun appPace(packageName: String): String? =
        rows.firstOrNull { it.kind == KnowledgeIndex.APP && packageName in it.packages }?.pace

    /** Package names of apps marked in built-in app knowledge as limiting browsing speed (pace: careful) (the initial content of the per-app operating pace list in settings). */
    fun carefulApps(): List<String> =
        rows.filter { it.kind == KnowledgeIndex.APP && it.pace == "careful" }.flatMap { it.packages }.sorted()

    private fun resource(rel: String): ByteArray? = loader.getResourceAsStream(rel)?.use { it.readBytes() }

    /** [body] is null: the SKILL.md header is missing, the name doesn't match, or the body is empty. */
    private class PersonalEntry(val info: GuideInfo, val body: String?)

    private fun personalEntries(): List<PersonalEntry> =
        personal?.list().orEmpty().filter { it.status == SkillStatus.active || it.status == SkillStatus.trial }.map { s ->
            val trialNote = if (s.status == SkillStatus.trial) "[Unverified personal skill draft: use it only as a trial; the result must be checked.]\n" else ""
            val trialTag = if (s.status == SkillStatus.trial) "[unverified: check the result when trying it] " else ""
            if (s.standardImport) {
                // Standard format from elsewhere: the original text is not changed, the stored name is authoritative, and a missing description is filled in by the same rules (see SkillMeta)
                val meta = SkillMeta.of(s.markdown)
                val text = rewrite(meta.body)
                return@map PersonalEntry(
                    GuideInfo(
                        kind = PERSONAL_KIND, name = s.name,
                        display = s.origin?.display ?: meta.display ?: meta.name?.takeIf { it != s.name } ?: s.name,
                        description = trialTag + meta.summary, aliases = meta.aliases, terms = emptyList(),
                        files = listOf(SKILL_FILE) + personal?.files(s.name).orEmpty(),
                        indexed = s.origin?.manualOnly != true && !meta.manualOnly, imported = true,
                    ),
                    text.takeIf { it.isNotBlank() || meta.description.isNotBlank() }?.let { trialNote + it },
                )
            }
            // Tool names written before a rename are replaced with the current ones, so every name the model reads is usable
            val (meta, body) = FrontMatter.parse(s.markdown).let { (m, b) -> m to rewrite(b) }
            fun one(k: String) = meta[k] as? String
            fun many(k: String) = (meta[k] as? List<*>)?.filterIsInstance<String>() ?: listOfNotNull(one(k)?.takeIf { it.isNotEmpty() })
            val valid = one("name") == s.name && body.isNotBlank()
            val demonstrated = TeachSkill.isDemonstrated(s)
            val demoNote = if (demonstrated) TeachSkill.USE_NOTE + "\n" else ""
            PersonalEntry(
                GuideInfo(
                    kind = PERSONAL_KIND, name = s.name, display = one("display")?.takeIf { it.isNotEmpty() } ?: s.name,
                    description = trialTag + (if (demonstrated) TeachSkill.INDEX_NOTE else "") + (one("description") ?: ""),
                    aliases = many("aliases"),
                    terms = many("apps") + many("domains"), files = listOf(SKILL_FILE),
                    apps = many("apps"), sites = many("sites") + many("domains"),
                    imported = s.imported,
                ),
                body.takeIf { valid }?.let { demoNote + trialNote + it },
            )
        }

    companion object {
        fun loadBundled(loader: ClassLoader = GuideCatalog::class.java.classLoader): GuideCatalog {
            val rows = loader.getResourceAsStream(KnowledgeIndex.RESOURCE)?.use { KnowledgeIndex.decode(it.readBytes().toString(Charsets.UTF_8)) }
            return GuideCatalog(loader, rows.orEmpty())
        }

        /** Built-in directory + personal skills + plugin skills; [rewrite] is the rewrite applied to personal skill bodies when loaded (tool names from before a rename replaced with current ones). */
        fun withPersonal(
            bundled: GuideCatalog,
            personal: PersonalSkills,
            rewrite: (String) -> String = { it },
            plugins: PluginSkills? = null,
        ): GuideCatalog =
            GuideCatalog(bundled.loader, bundled.rows, personal, rewrite, plugins)

        /** Only built-in directory + plugin skills (for tests or cases without personal skills). */
        fun withPlugins(bundled: GuideCatalog, plugins: PluginSkills): GuideCatalog =
            GuideCatalog(bundled.loader, bundled.rows, null, { it }, plugins)

        private fun info(e: IndexEntry) = GuideInfo(
            kind = e.kind, name = e.name, display = e.display, description = e.description,
            aliases = e.aliases, terms = e.terms, files = listOf(KnowledgeIndex.fileOf(e.kind)) + e.files,
            apps = e.apps, sites = e.sites,
        )
    }
}
