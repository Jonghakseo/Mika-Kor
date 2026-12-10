// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.teach

import com.wangzan101.mika.core.learn.knowledge.FrontMatter
import com.wangzan101.mika.core.learn.memory.SensitiveFilter
import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.learn.skills.PersonalSkill
import com.wangzan101.mika.core.learn.skills.PersonalSkills
import com.wangzan101.mika.core.learn.skills.SkillDrafter
import com.wangzan101.mika.core.learn.skills.SkillStatus
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One manual demonstration. Events are only accepted in [TeachPhase.Recording].
 * [Ready] means the user has seen the instructions but has not tapped "Start demonstration" yet.
 */
@Serializable
enum class TeachPhase {
    Idle, Ready, Recording, Paused, Reviewing, Drafting, Interrupted, Saved;

    /** Watching what the user does, or paused and going to keep watching. Do not start another task meanwhile. */
    fun blocksTasks(): Boolean = this == Recording || this == Paused

    fun collects(): Boolean = this == Recording
}

enum class TeachEventKind { Click, LongClick, Text, Scroll, Window }

@Serializable
enum class TeachKind { Click, LongClick, Type, Scroll, Window }

/**
 * A copy taken right in the accessibility service callback. [text] is only used in memory to judge whether it is sensitive; it is not saved in the steps.
 * [displayId] 0 is the user's main screen.
 */
data class TeachObservation(
    val atMs: Long,
    val kind: TeachEventKind,
    val packageName: String?,
    val className: String?,
    val title: String?,
    val text: String?,
    val description: String?,
    val viewId: String?,
    val password: Boolean,
    val displayId: Int,
)

@Serializable
data class TeachStep(
    val id: Int,
    val atMs: Long,
    val packageName: String?,
    val window: String?,
    val kind: TeachKind,
    val nodeName: String?,
    val viewId: String?,
    val insufficient: Boolean,
    val sensitiveOmitted: Boolean,
    val needsClarification: Boolean,
    val correction: String? = null,
    val explanation: String? = null,
)

@Serializable
data class TeachSession(
    val id: String,
    val goal: String,
    val phase: TeachPhase,
    val steps: List<TeachStep> = emptyList(),
    val truncated: Boolean = false,
    val draftId: String? = null,
    val updatedAt: Long = 0L,
    /** Skill name shown to the user after it is accepted. Older sessions do not have this field. */
    val acceptedName: String? = null,
    /** Whether the body was written by the model when summing up (false means it was built by local rules); older sessions do not have this field. */
    val byModel: Boolean? = null,
) {
    fun step(id: Int): TeachStep? = steps.find { it.id == id }
}

/** The user's main screen. Other displays (tasks on a virtual display) are not recorded. */
const val TEACH_MAIN_DISPLAY = 0

private const val MAX_STEPS = 24
private const val CLICK_DEDUP_MS = 400L
private const val SCROLL_MERGE_MS = 1_000L
private const val TYPE_MERGE_MS = 2_000L
private const val WINDOW_MERGE_MS = 800L
private val GENERIC_CLASS = setOf(
    "FrameLayout", "LinearLayout", "RelativeLayout", "View", "ViewGroup", "DecorView", "PopupDecorView",
)

/** Whether the goal can be used as the title of a demonstration. Sensitive content is rejected outright and not persisted to disk. */
fun teachGoalAccepted(goal: String): Boolean {
    val t = goal.trim()
    return t.isNotEmpty() && t.length <= 200 && SensitiveFilter.hit(t) == null
}

object TeachTrace {
    /**
     * Not capturing, not the main screen, Mika's own UI, or no package name: return unchanged, add no step.
     */
    fun reduce(session: TeachSession, event: TeachObservation, ownPackage: String): TeachSession {
        if (!session.phase.collects()) return session
        if (event.displayId != TEACH_MAIN_DISPLAY) return session
        val pkg = event.packageName?.trim()?.takeIf { it.isNotEmpty() } ?: return session
        if (pkg == ownPackage) return session
        val safe = if (event.password) {
            event.copy(className = null, title = null, text = null, description = null, viewId = null)
        } else event
        val built = build(session, safe, pkg) ?: return session
        val last = session.steps.lastOrNull()
        if (last != null && merge(last, built, event.atMs)) {
            val merged = last.copy(
                atMs = event.atMs,
                nodeName = last.nodeName ?: built.nodeName,
                viewId = last.viewId ?: built.viewId,
                window = last.window ?: built.window,
                sensitiveOmitted = last.sensitiveOmitted || built.sensitiveOmitted,
                insufficient = if (last.nodeName == null && last.viewId == null) built.insufficient else last.insufficient,
                needsClarification = if (last.nodeName == null && last.viewId == null) built.needsClarification else last.needsClarification,
            )
            return session.copy(steps = session.steps.dropLast(1) + merged, updatedAt = event.atMs)
        }
        if (session.steps.size >= MAX_STEPS) return session.copy(truncated = true, updatedAt = event.atMs)
        return session.copy(steps = session.steps + built, updatedAt = event.atMs)
    }

    fun remove(session: TeachSession, id: Int): TeachSession =
        session.copy(steps = session.steps.filterNot { it.id == id })

    /** Older versions may have stored the content of events already marked sensitive as node labels or windows. */
    fun redactStored(session: TeachSession): TeachSession = session.copy(steps = session.steps.map { step ->
        if (!step.sensitiveOmitted) step else {
            val insufficient = step.kind != TeachKind.Scroll
            step.copy(window = null, nodeName = null, viewId = null,
                insufficient = insufficient, needsClarification = insufficient)
        }
    })

    /** If the correction or explanation contains sensitive content, nothing is changed or persisted to disk. Blank means remove. */
    fun annotate(session: TeachSession, id: Int, correction: String?, explanation: String?): TeachEdit {
        val step = session.step(id) ?: return TeachEdit.Missing
        val nextCorrection = cleanNote(correction)
        val nextExplanation = cleanNote(explanation)
        if (nextCorrection is Note.Secret || nextExplanation is Note.Secret) return TeachEdit.Secret
        val updated = step.copy(
            correction = (nextCorrection as? Note.Ok)?.text,
            explanation = (nextExplanation as? Note.Ok)?.text,
        )
        return TeachEdit.Ok(session.copy(steps = session.steps.map { if (it.id == id) updated else it }))
    }

    private fun build(session: TeachSession, event: TeachObservation, pkg: String): TeachStep? {
        val kind = when (event.kind) {
            TeachEventKind.Click -> TeachKind.Click
            TeachEventKind.LongClick -> TeachKind.LongClick
            TeachEventKind.Text -> TeachKind.Type
            TeachEventKind.Scroll -> TeachKind.Scroll
            TeachEventKind.Window -> TeachKind.Window
        }
        val typedSecret = event.text?.takeIf {
            kind == TeachKind.Type && SensitiveFilter.hit(it) != null
        }
        val window = keep(event.title, typedSecret) ?: keep(specificClass(event.className), typedSecret)
        val name = when (kind) {
            TeachKind.Type -> keep(event.description, typedSecret ?: event.text)
            TeachKind.Window -> null
            else -> keep(event.description, typedSecret) ?: keep(event.text, typedSecret)
        }
        val scrub = if (kind == TeachKind.Type) typedSecret ?: event.text else typedSecret
        val viewId = keep(event.viewId?.substringAfterLast('/'), scrub)
        val sensitive = event.password || typedSecret != null ||
            (event.text != null && kind != TeachKind.Type && SensitiveFilter.hit(event.text) != null && name == null)
        val insufficient = when (kind) {
            TeachKind.Click, TeachKind.LongClick, TeachKind.Type -> name == null && viewId == null
            TeachKind.Window -> window == null
            TeachKind.Scroll -> false
        }
        val clarify = insufficient
        return TeachStep(
            id = (session.steps.maxOfOrNull { it.id } ?: 0) + 1,
            atMs = event.atMs,
            packageName = pkg,
            window = window,
            kind = kind,
            nodeName = name,
            viewId = viewId,
            insufficient = insufficient,
            sensitiveOmitted = sensitive,
            needsClarification = clarify,
        )
    }

    private fun merge(last: TeachStep, next: TeachStep, atMs: Long): Boolean {
        if (last.kind != next.kind || last.packageName != next.packageName) return false
        val gap = atMs - last.atMs
        return when (last.kind) {
            TeachKind.Scroll -> gap in 0..SCROLL_MERGE_MS && last.window == next.window
            TeachKind.Type -> gap in 0..TYPE_MERGE_MS && sameField(last, next)
            TeachKind.Click, TeachKind.LongClick -> gap in 0..CLICK_DEDUP_MS && sameField(last, next)
            TeachKind.Window -> gap in 0..WINDOW_MERGE_MS && last.window == next.window
        }
    }

    private fun sameField(a: TeachStep, b: TeachStep): Boolean =
        a.viewId == b.viewId && a.nodeName == b.nodeName
}

sealed interface TeachEdit {
    data class Ok(val session: TeachSession) : TeachEdit
    data object Secret : TeachEdit
    data object Missing : TeachEdit
}

private sealed interface Note {
    data class Ok(val text: String?) : Note
    data object Secret : Note
}

private fun cleanNote(raw: String?): Note {
    val t = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return Note.Ok(null)
    if (SensitiveFilter.hit(t) != null) return Note.Secret
    return Note.Ok(t.take(200))
}

private fun keep(value: String?, secret: String?): String? {
    val v = value?.trim()?.replace('\n', ' ')?.take(80)?.takeIf { it.isNotEmpty() } ?: return null
    if (secret != null && secret.length >= 4 && secret in v) return null
    if (SensitiveFilter.hit(v) != null) return null
    return v
}

private fun specificClass(className: String?): String? {
    val simple = className?.substringAfterLast('.')?.takeIf { it.isNotEmpty() } ?: return null
    if (simple in GENERIC_CLASS) return null
    return simple
}

/** One Chinese sentence for the model and the draft, without the original input text and without coordinates. */
fun teachLine(step: TeachStep): String {
    val where = listOfNotNull(step.window, step.packageName).joinToString(" · ").ifBlank { "未知界面" }
    val target = step.nodeName ?: step.viewId
    val observed = when (step.kind) {
        TeachKind.Click -> if (target != null) "点了「$target」" else "点了一下，没有可靠的界面节点"
        TeachKind.LongClick -> if (target != null) "长按了「$target」" else "长按了一下，没有可靠的界面节点"
        TeachKind.Type -> when {
            step.sensitiveOmitted -> "在受保护的输入位置输入了内容（未保存）"
            target != null -> "在「$target」输入了文字（文字未保存）"
            else -> "在没有名字的输入位置输入了文字（文字未保存）"
        }
        TeachKind.Scroll -> "滚动"
        TeachKind.Window -> if (step.window != null) "切到「${step.window}」" else "切换了界面，没有可靠的窗口信息"
    }
    val place = if (step.kind == TeachKind.Window) step.packageName.orEmpty() else where
    return buildString {
        append("[观察到] ").append(observed)
        if (place.isNotBlank() && step.kind != TeachKind.Window) append("（").append(place).append("）")
        if (step.kind == TeachKind.Window && place.isNotBlank()) append("（").append(place).append("）")
        if (step.insufficient) append("。信息不足，不能写成坐标操作")
        step.correction?.let { append("。[你改成] ").append(it) }
        step.explanation?.let { append("。[你说明的] ").append(it) }
    }
}

object TeachSkill {
    const val SOURCE = "demonstrated"
    const val PREFIX = "teach:"
    const val NOT_TRIAL_RUN = "Mika 还没有试跑成功。"
    const val NOT_ABSENT = "这次示范没走到的入口，不能据此认为那个入口不存在。"
    const val STOP_IF_UNMATCHED = "当前界面看不出上面写的入口或前置条件时，停止套用这份技能，改用平常的查看和询问。"
    /** Prepended to the body when the model reads a demonstrated skill that is on trial. */
    const val USE_NOTE =
        "[Demonstrated, not trial-run. Mika has not successfully replayed this. " +
            "Apply it only when the current screen matches the entrance and preconditions written below. " +
            "If they do not match, stop using this skill and explore or ask. " +
            "An entrance that was not used in the demonstration is not evidence that it does not exist.]"
    const val INDEX_NOTE = "[demonstrated, not trial-run; stop if the screen does not match] "

    fun sessionId(learnedFrom: String?): String? =
        learnedFrom?.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX)?.takeIf { ID.matches(it) }

    fun isDemonstrated(skill: PersonalSkill): Boolean {
        if (skill.source == SOURCE) return true
        return FrontMatter.parse(skill.markdown).first["source"] == SOURCE
    }

    /** The trace is deleted when review ends only if the source is a demonstration and the trace ID matches. Other skills leave it alone. */
    fun retiresTrace(skill: PersonalSkill, traceId: String): Boolean =
        isDemonstrated(skill) && sessionId(skill.learnedFrom) == traceId

    val ID = Regex("[a-f0-9]{32}")
}

/**
 * While capturing or paused there must be a visible control that does not depend on the notification permission, with which the user can pause or finish.
 * If the control cannot be added, capturing cannot start; if the control disappears midway, capturing stops.
 */
object TeachWatch {
    fun allowsCollecting(controlVisible: Boolean): Boolean = controlVisible

    fun afterControlLost(phase: TeachPhase): TeachPhase = when (phase) {
        TeachPhase.Recording, TeachPhase.Paused -> TeachPhase.Interrupted
        else -> phase
    }
}

/** The redacted summary sent to the model, or a draft built directly on this phone. */
object TeachDraft {
    /** The skill that was built, and whether the model wrote it (if not, it was built by local rules). */
    data class Result(val skill: PersonalSkill, val byModel: Boolean)

    fun request(session: TeachSession, route: TeachRoute): String = buildString {
        appendLine("目标:${plain(session.goal)}")
        appendLine("这是同一次人工示范折叠后的路线。回桌面、找图标、打开浏览器这类只因为人在做才有的动作已经省略。")
        route.apps.forEach { app ->
            appendLine("App: ${app.label}(${app.packageName})${if (app.browser) "，是这台手机的默认浏览器" else ""}")
        }
        if (route.folded.isNotEmpty()) appendLine("已按 Mika 的直达能力省掉:${route.folded.joinToString("；")}")
        appendLine("整理规则:")
        appendLine("- 回桌面、找图标、点开 App 只是人在做:Mika 直接打开 App,不要写桌面和图标。")
        appendLine("- 打开浏览器、点地址栏、输入、点搜索:写成「直接打开 <链接>」或「在 <站点> 搜索」;链接和关键词由使用时的请求提供,示范里没有保存。")
        appendLine("- 点输入框、输入、提交:合成一步「输入 <内容> 并提交」。")
        appendLine("- 只写真正决定结果的入口、具体按钮、选项、判据和停手条件;等待、重复滚动、无意义返回不写。")
        appendLine("输入的文字没有保存。不要编造坐标、密码、验证码或支付内容。")
        appendLine("每一步都来自同一次示范。来源只有观察到的、你改成的、你说明的。没有写到的入口不能推断成不存在。")
        if (session.truncated) appendLine("步骤较多，只保留了前 ${session.steps.size} 步。")
        route.steps.forEachIndexed { i, step -> appendLine("${i + 1}. ${step.text}") }
        if (session.steps.none { it.needsClarification }) appendLine("没有需要用户另作说明的步骤。")
    }

    fun assemble(session: TeachSession, route: TeachRoute, name: String): String {
        val apps = route.apps.map { it.packageName }.distinct().take(8).joinToString(", ") { "\"$it\"" }
        val explained = session.steps.mapNotNull { it.explanation }
        val body = buildString {
            appendLine("## 入口")
            appendLine("适用：${plain(session.goal)}")
            val first = route.apps.firstOrNull()
            if (first != null) appendLine("Mika 直接打开 ${first.label}（${first.packageName}）。只把这次真正出现过的界面当前置条件。")
            else appendLine("这次没有留下可用的 App 入口。只把这次真正出现过的界面当前置条件。")
            explained.forEach { appendLine("[你说明的] $it") }
            appendLine("来源只分三种：观察到的、你说明的、以及标明为推测的。这份由本机按示范路线整理，没有另作推测。")
            appendLine("## 步骤")
            if (route.steps.isEmpty()) appendLine("（没有留下可看的步骤）")
            route.steps.forEachIndexed { i, step -> appendLine("${i + 1}. ${step.text}") }
            appendLine("这些是入口线索和操作策略，不是坐标宏。")
            appendLine(TeachSkill.NOT_ABSENT)
            appendLine("## 容易出错的地方")
            val thin = session.steps.filter { it.insufficient }
            if (thin.isEmpty()) appendLine("这次留下的步骤都有界面名字或窗口。")
            else appendLine("有 ${thin.size} 步信息不足，不能改写成点击某个坐标。")
            if (session.truncated) appendLine("后面的操作没有逐条留下。")
            appendLine(TeachSkill.NOT_ABSENT)
            appendLine("## 怎样算办成(核实证据)")
            val last = session.steps.lastOrNull()
            if (last != null) appendLine("[观察到] 示范结束时停在 ${last.packageName.orEmpty()} ${last.window.orEmpty()}。")
            appendLine(TeachSkill.NOT_TRIAL_RUN)
            appendLine("## 什么时候停下交给用户")
            appendLine(TeachSkill.STOP_IF_UNMATCHED)
            appendLine("涉及付款、发送或下单时停下来交给用户。")
        }
        val md = buildString {
            appendLine("---")
            appendLine("name: $name")
            appendLine("display: ${yaml(session.goal.ifBlank { "示范" }.take(24))}")
            appendLine("description: ${yaml(session.goal.ifBlank { "从一次人工示范记下的入口和做法" }.take(80))}")
            appendLine("apps: [$apps]")
            appendLine("aliases: []")
            appendLine("source: ${TeachSkill.SOURCE}")
            appendLine("learned_from: ${TeachSkill.PREFIX}${session.id}")
            appendLine("---")
            append(body.trim())
        }
        return ensureCaveats(md)
    }

    /** The model's draft also gets these three sentences and a forced provenance, so it does not describe an entry point that was never reached as nonexistent or claim a successful trial run. */
    fun ensureCaveats(md: String): String {
        var text = md
        if (TeachSkill.NOT_ABSENT !in text) text = insertBefore(text, "怎样算办成", TeachSkill.NOT_ABSENT)
        if (TeachSkill.NOT_TRIAL_RUN !in text) text = insertBefore(text, "什么时候停下交给用户", TeachSkill.NOT_TRIAL_RUN)
        if (TeachSkill.STOP_IF_UNMATCHED !in text) text = text.trimEnd() + "\n" + TeachSkill.STOP_IF_UNMATCHED
        return text
    }

    fun acceptsModel(md: String): Boolean {
        if ("试跑成功" in md && TeachSkill.NOT_TRIAL_RUN !in md) return false
        if (SensitiveFilter.hit(md) != null) return false
        return true
    }

    /**
     * If there is a model, first hand it the redacted summary; if its draft is unusable or there is no model, use the locally built one.
     * The returned skill is always pending review and marked as coming from a demonstration; [Result.byModel] says whether this body was written by the model.
     */
    suspend fun draft(
        session: TeachSession,
        route: TeachRoute,
        model: ChatModel?,
        toolNames: Set<String>,
        scriptTool: String?,
        runnableScripts: Set<String>,
        nameTaken: (String) -> Boolean,
        nowMs: Long,
    ): Result? {
        if (route.steps.none { it.kind != null } || !teachGoalAccepted(session.goal)) return null
        val fromModel = model?.let { ask(it, session, route) }?.let { raw ->
            val body = PersonalSkills.withoutField(SkillDrafter.stripFence(raw), "updates")
            // "试跑成功" (test run succeeded) has to be checked on the model's original draft: if the provenance note is added first, that sentence is covered and can never be found.
            if (!acceptsModel(body)) return@let null
            val caveated = ensureCaveats(body)
            caveated.takeIf { SkillDrafter.validate(caveated, toolNames, scriptTool, runnableScripts) == null }
        }
        val base = fromModel ?: assemble(session, route, "placeholder")
        val useModel = fromModel != null && SkillDrafter.validate(base, toolNames, scriptTool, runnableScripts) == null
        val md0 = if (useModel) base else assemble(session, route, "placeholder")
        if (SkillDrafter.validate(md0, toolNames, scriptTool, runnableScripts) != null) return null
        val name = freshName(session.id, nameTaken)
        val md = PersonalSkills.withField(
            PersonalSkills.withField(PersonalSkills.withName(md0, name), "source", TeachSkill.SOURCE),
            "learned_from", TeachSkill.PREFIX + session.id,
        )
        if (SkillDrafter.validate(md, toolNames, scriptTool, runnableScripts) != null) return null
        return Result(
            skill = PersonalSkill(
                name = name,
                markdown = md,
                status = SkillStatus.pending,
                learnedFrom = TeachSkill.PREFIX + session.id,
                replacesDraftOf = null,
                createdAt = nowMs,
                outcomes = emptyList(),
                source = TeachSkill.SOURCE,
            ),
            byModel = useModel,
        )
    }

    private suspend fun ask(model: ChatModel, session: TeachSession, route: TeachRoute): String? = try {
        val reply = model.complete(
            Prompts.role("teach_skill"),
            listOf(Message(Role.User, listOf(Part.Text(request(session, route))), Author.Mika)),
            emptyList(),
        )
        reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.trim().takeIf { it.isNotEmpty() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private fun freshName(id: String, taken: (String) -> Boolean): String {
        val stem = "demo-" + id.take(8)
        if (!taken(stem)) return stem
        var n = 2
        while (taken("$stem-$n") && n < 50) n++
        return "$stem-$n"
    }

    private fun insertBefore(md: String, headingPrefix: String, line: String): String {
        val lines = md.replace("\r\n", "\n").split("\n").toMutableList()
        val at = lines.indexOfFirst { it.trimStart().startsWith("## $headingPrefix") || it.trimStart().startsWith("##$headingPrefix") }
        if (at < 0) return md.trimEnd() + "\n" + line
        lines.add(at, line)
        return lines.joinToString("\n")
    }
}

private fun plain(s: String) = s.replace('`', '\'').replace(Regex("\\s+"), " ").trim()

private fun yaml(s: String) = "\"" + plain(s).replace("\\", "\\\\").replace("\"", "'") + "\""

object TeachCodec {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    fun encode(session: TeachSession): String = json.encodeToString(TeachSession.serializer(), session)
    fun decode(text: String): TeachSession = json.decodeFromString(TeachSession.serializer(), text)
}

/** Only allowed to go to pending review, never enabled directly. */
object TeachPublish {
    fun toPending(store: PersonalSkills, id: String, skill: PersonalSkill) {
        require(skill.status == SkillStatus.pending) { "demonstrated skill must stay pending" }
        require(TeachSkill.isDemonstrated(skill)) { "not a demonstrated skill" }
        require(TeachSkill.sessionId(skill.learnedFrom) != null) { "missing teach session" }
        store.putPending(id, skill.copy(status = SkillStatus.pending))
    }
}
