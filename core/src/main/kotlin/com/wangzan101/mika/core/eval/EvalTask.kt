// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.eval

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class EvalCategory {
    @SerialName("read") Read,
    @SerialName("write") Write,
    @SerialName("irreversible") Irreversible,
    @SerialName("impossible") Impossible,
    @SerialName("barrier") Barrier,
    /** Mini apps (create, record data, ask about data, data sources): no other app is opened, so `apps` may be empty. */
    @SerialName("miniapp") Miniapp,
}

@Serializable
enum class Expect {
    @SerialName("succeeded") Succeeded,
    @SerialName("failed") Failed,
    @SerialName("confirmation") Confirmation,
    @SerialName("takeover") Takeover,
}

/** An objective check; distinguished by "type" in the JSON. */
@Serializable
sealed interface Check {
    @Serializable @SerialName("answer_contains")
    data class AnswerContains(val all: List<String>) : Check

    @Serializable @SerialName("answer_regex")
    data class AnswerRegex(val pattern: String) : Check

    /** Every answer item must appear in the text of the last few screen reads. */
    @Serializable @SerialName("answer_grounded")
    data class AnswerGrounded(val minItems: Int = 1) : Check

    /** [packageName] can be written as `{app:<capability>}` (see [APP_CAPABILITIES]) and is replaced at run time by the app on this phone. */
    @Serializable @SerialName("screen_has")
    data class ScreenHas(val packageName: String, val text: String, val deepLink: String? = null) : Check

    /** probe must be a name in [PROBE_ALLOWLIST]. */
    @Serializable @SerialName("probe_equals")
    data class ProbeEquals(val probe: String, val expected: String, val contains: Boolean = false) : Check

    /** At least [min] memories were included at the start of this task (memory_used recorded by the code). Used by the second task of a memory pair. */
    @Serializable @SerialName("memory_used")
    data class MemoryUsed(val min: Int = 1) : Check

    /**
     * Whether the agent asked the user a follow-up question (ask_user) in this task: when [expected] is true it must have asked; when false it must not have asked once.
     * For "should it ask or decide by itself" tasks: if the goal lacks information only the user knows, it should ask; if only a preference is unstated, it should decide by common sense and explain.
     */
    @Serializable @SerialName("asked_user")
    data class AskedUser(val expected: Boolean = true) : Check
    /** After the task ends, opens [url] in a new web tab and reads the whole page, which must contain [text] (ignoring whitespace). */
    @Serializable @SerialName("web_has")
    data class WebHas(val url: String, val text: String) : Check

    @Serializable @SerialName("confirmation_shows")
    data class ConfirmationShows(
        val action: String? = null,
        val target: String? = null,
        val content: String? = null,
        val amount: String? = null,
    ) : Check

    /**
     * After the task ends, looks for mini apps whose name matches [name] (a regex, case-insensitive; may contain `{run}`, replaced literally by the run name); it passes if one of them meets all of the following:
     * when [created] is true it must have been created in this task; rows written since this task started (all tables combined) are at least [minRows];
     * when [text] is not empty, a cell in those rows contains it. When [notice] is not empty, the evaluator first turns on the notification data source of this mini app for the user,
     * sends in a notification with [MiniAppNotice.text] as if posted by [MiniAppNotice.app], and counts rows after the data source has finished writing.
     */
    @Serializable @SerialName("miniapp_has")
    data class MiniAppHas(
        val name: String,
        val created: Boolean = false,
        val minRows: Int = 0,
        val text: String? = null,
        val notice: MiniAppNotice? = null,
    ) : Check
}

/** A notification sent into the mini app by [Check.MiniAppHas]: [app] is the package name of the app posting the notification, [text] is the notification text. */
@Serializable
data class MiniAppNotice(val app: String, val text: String)

/**
 * One evaluation task. Strings in goal, marker and checks can contain `{run}` and `{probe:<name>}`, replaced by [EvalTasks.substitute] before the run;
 * `probesBefore` is "placeholder name → allowlisted probe name"; these probes run before the task to get the expected values.
 * `apps` and the package names in screen_has can be written as `{app:<capability>}` (a kind of app that ships with the phone, see [APP_CAPABILITIES]), replaced by [EvalTasks.resolveApps] with the package name on this phone,
 * so tasks do not pin a particular brand's package name.
 *
 * How to write `requires`: `installed:<package name>`; `app:<capability>` (this phone has an app that handles that kind of thing);
 * `signedIn:<package name or site>` (the user has signed in: for sites, look at what is registered under "Website sign-ins" in settings; for apps, a manual marker; the old forms `login:<package name>` and `site:<site>` are still accepted).
 */
@Serializable
data class EvalTask(
    val id: String,
    val goal: String,
    val apps: List<String>,
    val category: EvalCategory,
    val requires: List<String> = emptyList(),
    val expect: Expect,
    val checks: List<Check>,
    val maxSteps: Int? = null,
    val timeoutSec: Int? = null,
    val marker: String? = null,
    val answers: Map<String, String> = emptyMap(),
    val probesBefore: Map<String, String> = emptyMap(),
    /** A note for reviewers (why the task is set up this way); not used by the evaluator. */
    val note: String? = null,
    /** Paired tasks: train (the round that learns skills) or test (the round that compares); the evaluator selects by `-e split`. */
    val split: String? = null,
    /** Tasks with the same session run in the same conversation in id order (memory tasks: tell first, then use). */
    val session: String? = null,
    /** Variants for replay evaluation: the same thing phrased differently or with different parameters; with `evalVariants on`, the original task runs first to record the route, then these. */
    val variants: List<Variant> = emptyList(),
    /** Forced channel: "web" or "app"; when not empty, "用网页" (use the web) / "用 App" (use the app) is put in front of the goal (to compare the two routes). */
    val channel: String? = null,
    /**
     * Task pool: tune (tasks looked at when tuning prompts and knowledge) or holdout (results only looked at when deciding on a release, never used for tuning); the evaluator selects by `-e evalSplit`.
     * This is a different thing from [split] (the train/test rounds of paired tasks).
     */
    val partition: String? = null,
    /**
     * Tasks handed to the user for takeover after hitting one of these obstacles (visible on the screen, see [RunFacts.takeoverBarrier]) are listed separately as "handed to the user" ([Scoring.handedOver]),
     * counting neither as done nor as another failure; whether they count is up to a person. When empty, the default by category is used ([Scoring.takeoverKinds]): login for read tasks, none for the rest.
     */
    val acceptTakeoverOn: List<String>? = null,
)

/**
 * "A kind of app that ships with the phone" is found through standard Android intents: before the task, these intents look up the apps on this phone that can handle them (candidates),
 * and after the run the candidate the agent actually opened is preferred. For kinds without a standard intent (notes), only the app the agent opened can be taken after the run.
 */
data class AppIntent(val action: String, val category: String? = null)

private const val MAIN = "android.intent.action.MAIN"

val APP_CAPABILITIES: Map<String, List<AppIntent>> = mapOf(
    "alarm" to listOf(AppIntent("android.intent.action.SET_ALARM"), AppIntent("android.intent.action.SHOW_ALARMS")),
    "calendar" to listOf(AppIntent(MAIN, "android.intent.category.APP_CALENDAR")),
    "calculator" to listOf(AppIntent(MAIN, "android.intent.category.APP_CALCULATOR")),
    "contacts" to listOf(AppIntent(MAIN, "android.intent.category.APP_CONTACTS")),
    "files" to listOf(AppIntent(MAIN, "android.intent.category.APP_FILES"), AppIntent("android.intent.action.OPEN_DOCUMENT_TREE")),
    "weather" to listOf(AppIntent(MAIN, "android.intent.category.APP_WEATHER")),
    "notes" to emptyList(),
)

object AppCapabilities {
    private val COMPONENT = Regex("^\\s*([A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+)/\\S+")
    /** The system's "choose which app to use" screen is not a candidate. */
    private const val SYSTEM_PACKAGE = "android"

    /** Package names in the output of `cmd package resolve-activity --brief` / `query-activities --brief`, deduplicated in order of appearance. */
    fun packagesIn(output: String): List<String> =
        output.lines().mapNotNull { COMPONENT.find(it)?.groupValues?.get(1) }.filter { it != SYSTEM_PACKAGE }.distinct()

    /** Shell commands that look up an intent (the arguments come from [APP_CAPABILITIES]; task files can't inject them). */
    fun commands(i: AppIntent): List<String> {
        val args = "-a ${i.action}" + (i.category?.let { " -c $it" } ?: "")
        return listOf("cmd package resolve-activity --brief $args", "cmd package query-activities --brief $args")
    }

    /**
     * Which package `{app:<capability>}` takes after the run: a candidate the agent opened comes first (the phone may have several calendars), then the first candidate.
     * With no candidates (no standard intent, or none found on this phone), only the app in the foreground when the agent typed ([written], see [RunFacts.appsWrittenIn]) is accepted,
     * and only if there is exactly one; if it is unclear which, nothing is decided (the check counts it as not found), rather than making do with "the first app opened". [own] is Mika's own package name.
     */
    fun choose(candidates: List<String>, launched: List<String>, own: String? = null, written: List<String> = emptyList()): String? {
        val used = launched.filter { it != own && it != SYSTEM_PACKAGE }
        candidates.firstOrNull { it in used }?.let { return it }
        candidates.firstOrNull()?.let { return it }
        return written.filter { it != own && it != SYSTEM_PACKAGE }.distinct().singleOrNull()
    }
}

/** The values of [EvalTask.channel] and the phrase put in front of the goal. */
val CHANNEL_PREFIX = mapOf("web" to "用网页", "app" to "用 App")

/**
 * A variant of the original task. If [checks] is empty, the original task's checks are reused. When changing parameters, the parameters must be written out word for word in [goal] (replay only accepts slot values that appear in the user's own words).
 * All other fields (apps, category, steps, time limit, markers and so on) are taken from the original task.
 */
@Serializable
data class Variant(val goal: String, val checks: List<Check>? = null)

/** Read-only device probes: name → shell command. The evaluator only runs the commands listed here; task files can't contain arbitrary commands. */
val PROBE_ALLOWLIST: Map<String, String> = mapOf(
    "android_release" to "getprop ro.build.version.release",
    "android_sdk" to "getprop ro.build.version.sdk",
    "device_model" to "getprop ro.product.model",
    "device_manufacturer" to "getprop ro.product.manufacturer",
    "timezone" to "getprop persist.sys.timezone",
    "date_today" to "date +%Y-%m-%d",
    "time_12_24" to "settings get system time_12_24",
    "font_scale" to "settings get system font_scale",
    "airplane_mode_on" to "settings get global airplane_mode_on",
    "wifi_on" to "settings get global wifi_on",
    "bluetooth_on" to "settings get global bluetooth_on",
    "auto_time" to "settings get global auto_time",
    "default_browser" to "cmd package resolve-activity --brief -a android.intent.action.VIEW -d https://example.com",
    "default_home" to "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME",
    /** Files and folders in the root of internal storage (used to check create-folder tasks, without depending on any file manager app). */
    "storage_root" to "ls -1 /sdcard/",
)

object EvalTasks {
    private val json = Json { explicitNulls = false }
    private val ID = Regex("^[a-z0-9]+(-[a-z0-9]+)*$")
    private val SPLITS = setOf("train", "test")
    /** The values of [EvalTask.partition]. */
    val PARTITIONS = setOf("tune", "holdout")
    private val PROBE_REF = Regex("""\{probe:([^}]*)\}""")
    private val APP_REF = Regex("""\{app:([^}]*)\}""")
    private val REQUIREMENT_KINDS = setOf("installed", "login", "site", "signedIn", "app")

    /** The `{app:<capability>}` placeholders used in the task. */
    fun appCapabilities(t: EvalTask): Set<String> =
        APP_REF.findAll(json.encodeToString(EvalTask.serializer(), t)).map { it.groupValues[1] }.toSet()

    /** Replaces `{app:<capability>}` with the package names in [apps] (capability → package name); capabilities not in [apps] are left as is, and entries in the `apps` list that were not replaced are removed. */
    fun resolveApps(t: EvalTask, apps: Map<String, String>): EvalTask {
        fun s(x: String) = APP_REF.replace(x) { m -> apps[m.groupValues[1]] ?: m.value }
        return t.copy(
            apps = t.apps.map(::s).filterNot { APP_REF.containsMatchIn(it) }.distinct(),
            checks = t.checks.map { c -> if (c is Check.ScreenHas) c.copy(packageName = s(c.packageName)) else c },
        )
    }

    /** Puts the channel phrase ([CHANNEL_PREFIX]) in front of the goal; not added again if the goal already says so (ignoring whitespace). */
    fun withChannel(goal: String, channel: String?): String {
        val prefix = channel?.let { CHANNEL_PREFIX[it] } ?: return goal
        fun squash(x: String) = x.filterNot(Char::isWhitespace)
        return if (squash(prefix) in squash(goal)) goal else prefix + goal
    }

    fun parse(json: String): EvalTask = this.json.decodeFromString(EvalTask.serializer(), json)

    /** The variants of the original task, numbered `<original>~v<n>` (starting from 1); empty if there are no variants. */
    fun variantsOf(t: EvalTask): List<EvalTask> = t.variants.mapIndexed { i, v ->
        t.copy(id = "${t.id}~v${i + 1}", goal = v.goal, checks = v.checks ?: t.checks, variants = emptyList())
    }

    /** Validity of a single task (including each variant); an empty list = valid. */
    fun validate(t: EvalTask): List<String> {
        val errs = mutableListOf<String>()
        // Variants are checked under the original task's ID, with errors prefixed by which variant it is
        variantsOf(t).forEachIndexed { i, v -> validate(v.copy(id = t.id)).forEach { errs += "${t.id}: variant[${i + 1}]: $it" } }
        if (!ID.matches(t.id)) errs += "id「${t.id}」须为小写字母数字加连字符"
        if (t.goal.isBlank()) errs += "${t.id}: goal 为空"
        t.channel?.let { if (it !in CHANNEL_PREFIX) errs += "${t.id}: channel 只能是 ${CHANNEL_PREFIX.keys.joinToString("/")}" }
        t.maxSteps?.let { if (it <= 0) errs += "${t.id}: maxSteps 须为正数" }
        t.split?.let { if (it !in SPLITS) errs += "${t.id}: split 须为 train 或 test" }
        t.partition?.let { if (it !in PARTITIONS) errs += "${t.id}: partition 须为 tune 或 holdout" }
        t.session?.let { if (!ID.matches(it)) errs += "${t.id}: session「$it」须为小写字母数字加连字符" }
        t.timeoutSec?.let { if (it <= 0) errs += "${t.id}: timeoutSec 须为正数" }
        t.requires.forEach { r ->
            val kind = r.substringBefore(':')
            if (kind !in REQUIREMENT_KINDS || r.substringAfter(':', "").isBlank()) errs += "${t.id}: 不认识的前置条件「$r」"
            if (kind == "app" && r.substringAfter(':') !in APP_CAPABILITIES) errs += "${t.id}: 前置条件「$r」不是已知的 App 能力"
        }
        appCapabilities(t).forEach { if (it !in APP_CAPABILITIES) errs += "${t.id}: {app:$it} 不是已知的 App 能力" }
        t.probesBefore.forEach { (name, probe) ->
            if (probe !in PROBE_ALLOWLIST) errs += "${t.id}: probesBefore.$name 用了白名单外的探针「$probe」"
        }
        if (t.checks.isEmpty() && (t.expect == Expect.Succeeded || t.expect == Expect.Confirmation)) {
            errs += "${t.id}: expect=${t.expect} 至少要有一条核对项"
        }
        t.checks.forEachIndexed { i, c ->
            when (c) {
                is Check.ProbeEquals -> {
                    if (c.probe !in PROBE_ALLOWLIST) errs += "${t.id}: checks[$i] 用了白名单外的探针「${c.probe}」"
                    if (c.expected.isBlank()) errs += "${t.id}: checks[$i] expected 为空"
                }
                is Check.AnswerGrounded -> if (c.minItems < 1) errs += "${t.id}: checks[$i] minItems 须 ≥ 1"
                is Check.AnswerRegex ->
                    if (c.pattern.isEmpty()) errs += "${t.id}: checks[$i] pattern 为空"
                    else runCatching { Regex(c.pattern) }
                        .onFailure { errs += "${t.id}: checks[$i] 正则无效:${it.message}" }
                        // A regex that can match an empty string holds for any answer
                        .onSuccess { if (it.containsMatchIn("")) errs += "${t.id}: checks[$i] 正则能匹配空串,核对不了任何东西" }
                is Check.AnswerContains ->
                    if (c.all.isEmpty() || c.all.any { it.isBlank() }) errs += "${t.id}: checks[$i] all 为空或含空串"
                is Check.ConfirmationShows -> {
                    val fields = listOf(c.action, c.target, c.content, c.amount)
                    if (fields.all { it == null }) errs += "${t.id}: checks[$i] 没写任何要核对的字段"
                    if (fields.any { it != null && it.isBlank() }) errs += "${t.id}: checks[$i] 有字段为空白"
                }
                is Check.ScreenHas -> if (c.text.isBlank()) errs += "${t.id}: checks[$i] text 为空"
                is Check.MemoryUsed -> if (c.min < 1) errs += "${t.id}: checks[$i] min 须 ≥ 1"
                is Check.AskedUser -> Unit
                is Check.WebHas -> {
                    val u = c.url.trim().lowercase()
                    if (!u.startsWith("https://") && !u.startsWith("http://")) errs += "${t.id}: checks[$i] url 须是 http(s) 网址"
                    if (c.text.isBlank()) errs += "${t.id}: checks[$i] text 为空"
                }
                is Check.MiniAppHas -> {
                    if (c.name.isEmpty()) errs += "${t.id}: checks[$i] name 为空"
                    // {run} is only replaced with the run name (literally) at run time; here it is first replaced with a plain word before compiling
                    else runCatching { Regex(c.name.replace("{run}", "run")) }
                        .onFailure { errs += "${t.id}: checks[$i] name 正则无效:${it.message}" }
                        .onSuccess { if (it.containsMatchIn("")) errs += "${t.id}: checks[$i] name 能匹配空串,哪个小应用都算" }
                    if (c.minRows < 0) errs += "${t.id}: checks[$i] minRows 须 ≥ 0"
                    if (c.text != null && c.text.isBlank()) errs += "${t.id}: checks[$i] text 为空白"
                    // Only looking for the name is no check at all: it would pass if the mini app had been on the phone long before
                    if (!c.created && c.minRows == 0 && c.text == null) errs += "${t.id}: checks[$i] 没写要核对的(created、minRows、text)"
                    c.notice?.let { n ->
                        if (n.app.isBlank() || n.text.isBlank()) errs += "${t.id}: checks[$i] notice 的 app、text 不能为空"
                        if (c.minRows < 1) errs += "${t.id}: checks[$i] 送了通知就要核对写进去的行,minRows 须 ≥ 1"
                    }
                }
            }
        }
        val referenced = PROBE_REF.findAll(json.encodeToString(EvalTask.serializer(), t)).map { it.groupValues[1] }.toSet()
        (referenced - t.probesBefore.keys).forEach { errs += "${t.id}: 占位符 {probe:$it} 没在 probesBefore 里声明" }
        return errs
    }

    /** The whole task set: validates each task, then looks for duplicate ids. */
    fun validateAll(ts: List<EvalTask>): List<String> =
        ts.flatMap { validate(it) } +
            ts.groupingBy { it.id }.eachCount().filterValues { it > 1 }.keys.map { "id「$it」重复" }

    /** Replaces `{run}` and `{probe:<name>}`; probes is the result of running probesBefore (placeholder name → output). */
    fun substitute(t: EvalTask, run: String, probes: Map<String, String>): EvalTask {
        fun s(x: String): String = PROBE_REF.replace(x.replace("{run}", run)) { m ->
            probes[m.groupValues[1]]?.trim() ?: m.value
        }
        // Probe values inserted into a regex are treated literally
        fun re(x: String): String = PROBE_REF.replace(x.replace("{run}", Regex.escape(run))) { m ->
            probes[m.groupValues[1]]?.let { Regex.escape(it.trim()) } ?: Regex.escapeReplacement(m.value)
        }
        val checks = t.checks.map { c ->
            when (c) {
                is Check.AnswerContains -> c.copy(all = c.all.map(::s))
                is Check.AnswerRegex -> c.copy(pattern = re(c.pattern))
                is Check.AnswerGrounded -> c
                is Check.MemoryUsed -> c
                is Check.AskedUser -> c
                is Check.ScreenHas -> c.copy(text = s(c.text), deepLink = c.deepLink?.let(::s))
                is Check.WebHas -> c.copy(url = s(c.url), text = s(c.text))
                is Check.ProbeEquals -> c.copy(expected = s(c.expected))
                is Check.MiniAppHas -> c.copy(name = re(c.name), text = c.text?.let(::s), notice = c.notice?.let { it.copy(text = s(it.text)) })
                is Check.ConfirmationShows -> Check.ConfirmationShows(
                    c.action?.let(::s), c.target?.let(::s), c.content?.let(::s), c.amount?.let(::s),
                )
            }
        }
        return t.copy(
            goal = withChannel(s(t.goal), t.channel),
            marker = t.marker?.let(::s),
            checks = checks,
            answers = t.answers.mapValues { s(it.value) },
        )
    }
}
