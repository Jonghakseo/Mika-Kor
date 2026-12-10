// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** Json used to read and write app.json: unknown keys are an error right away (typos in the manifest should be caught early), defaults are not written out. */
val MiniAppJson = Json { ignoreUnknownKeys = false; encodeDefaults = false }

/** Extra capabilities that can be declared in uses: ai calls the light model, net lets the page go online, task dispatches Mika to do something, script for script actions. */
val KNOWN_USES = setOf("ai", "net", "task", "script")

/** The mini app manifest app.json (design doc §6.2). Validity is judged by [ManifestCheck]; parsing only cares about the shape. */
@Serializable
data class MiniAppManifest(
    val schema: Int = 1,
    val name: String,
    val description: String = "",
    /** "When and how to use it" for Mika to read; goes into the opening index. */
    val forMika: String = "",
    val tables: Map<String, TableDecl> = emptyMap(),
    val actions: Map<String, ActionDecl> = emptyMap(),
    val feeds: List<FeedDecl> = emptyList(),
    val uses: Set<String> = emptySet(),
    /** UI entry point, relative to the version directory. */
    val ui: String = "ui/index.html",
    /** The component library version referenced. */
    val lib: Int = 1,
)

@Serializable
data class TableDecl(val columns: Map<String, ColumnDecl>)

@Serializable
data class ColumnDecl(
    val type: ColType,
    val required: Boolean = false,
    /** Default value; a time column may say "now" or "today", a date column "today" (changes with the time of the write, see [Values.defaultDependsOnNow]). */
    val default: JsonElement? = null,
    /** Allowed values of an enum column. */
    val values: List<String> = emptyList(),
    /** The table of this app that a ref column points to. */
    val ref: String? = null,
)

/** Column types (design doc §6.3): money is stored as integer fen, time as milliseconds, date as yyyy-MM-dd, file as a relative path under data/files/. */
@Serializable
enum class ColType { text, number, money, bool, time, date, `enum`, ref, json, file }

/** Action kinds (design doc §7.1); the first three are write actions. */
@Serializable
enum class ActionKind { insert, update, delete, query, aggregate, ask_mika, ai, script }

@Serializable
data class ActionDecl(
    val title: String,
    val kind: ActionKind,
    val table: String? = null,
    /** Which columns are accepted as parameters; if not set, insert accepts all columns of the table. */
    val params: List<String>? = null,
    /** Parameter name -> "<column> <operator>", such as "from": "at >=". */
    val filters: Map<String, String> = emptyMap(),
    /** "<column>" or "<column> asc|desc". */
    val orderBy: String? = null,
    val limit: Int? = null,
    val groupBy: List<String> = emptyList(),
    val count: Boolean = false,
    val sum: List<String> = emptyList(),
    val avg: List<String> = emptyList(),
    val min: List<String> = emptyList(),
    val max: List<String> = emptyList(),
    /** Goal template that ask_mika dispatches to Mika. */
    val goal: String? = null,
    /** Prompt template of an ai action. */
    val prompt: String? = null,
    /** Which write action receives the output of an ai action. */
    val then: String? = null,
    /** Script of a script action, relative to the version directory. */
    val file: String? = null,
    /** Read-only queries run before a script action runs: name -> SQL. */
    val inputs: Map<String, String> = emptyMap(),
    /** Which write actions a script action may write through. */
    val writes: List<String> = emptyList(),
)

/** Data source (design doc §9): when (on) + how to fetch (goal or notification regex) + which write action writes it (then). */
@Serializable
data class FeedDecl(
    val id: String,
    val title: String,
    val on: FeedOn,
    val then: String,
    /** The goal an unattended Run carries out for the two kinds scheduled and web condition. */
    val goal: String? = null,
    /** Parameters always filled into the write action. */
    val fill: Map<String, JsonElement> = emptyMap(),
    /** When the notification regex does not capture all parameters, extract once more with the light model. */
    val ai: Boolean = false,
)

/** Exactly one of the three triggers is set. */
@Serializable
data class FeedOn(val schedule: ScheduleOn? = null, val webCheck: WebCheckOn? = null, val notification: NotificationOn? = null)

/** weekdays 1..7 map to Monday through Sunday. */
@Serializable
data class ScheduleOn(val everyMinutes: Int? = null, val dailyAt: List<String> = emptyList(), val weekdays: List<Int> = emptyList())

@Serializable
data class WebCheckOn(val condition: String, val everyMinutes: Int)

/** apps is a binding (cleared on export); the named groups of match become the write action's parameters directly. */
@Serializable
data class NotificationOn(val apps: List<String> = emptyList(), val match: String)

/** `{{param name}}` in the goal of ask_mika or the prompt of ai (spaces allowed on both sides inside the braces). */
private val PLACEHOLDER = Regex("\\{\\{\\s*([^{}\\s]+)\\s*\\}\\}")

/** Parameter names referenced in the template, in order of appearance, deduplicated. */
fun templateParams(template: String): List<String> = PLACEHOLDER.findAll(template).map { it.groupValues[1] }.distinct().toList()

/**
 * Fills the template from [values]: each `{{param name}}` is replaced with its value once (a `{{…}}` appearing inside a value is not replaced again);
 * parameter names not in [values] are left as is; the caller checks with [templateParams] first that all are present.
 */
fun fillTemplate(template: String, values: Map<String, String>): String =
    PLACEHOLDER.replace(template) { m -> values[m.groupValues[1]] ?: m.value }

/** Parses app.json; only checks the JSON shape, whether the content is valid is checked separately with [ManifestCheck.issues]. */
fun parseManifest(text: String): Result<MiniAppManifest> = runCatching { MiniAppJson.decodeFromString(MiniAppManifest.serializer(), text) }
