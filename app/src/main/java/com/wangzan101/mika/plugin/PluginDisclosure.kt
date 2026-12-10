// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.plugin

/**
 * Disclosure shown to the user before installing a plugin: which tools it gets (name → risk level) and whether it rewrites the system prompt.
 * Plugin scripts run as the app ([PluginScriptRunner]); the UI uses this disclosure to tell the user plainly that it can read conversations, memory and model keys, and change the app's data and settings;
 * plugins that only carry skills (plain text) don't show this disclosure.
 */
data class PluginDisclosure(val tools: List<Pair<String, String>>, val rewritesPrompt: Boolean)

fun PluginManifest.disclosure(): PluginDisclosure = PluginDisclosure(
    tools = tools.map { it.name to (it.risk ?: "read") },
    rewritesPrompt = promptTransform != null,
)

/** A plugin's default prompt rules (persona.conf): all comments, so the prompt is unchanged; "Restore default" writes this back. */
val DEFAULT_PERSONA_CONF: String = """
    # 提示词改写配置。改完下一次任务生效。
    # prefix / suffix:整段包在系统提示词外面(各一行)
    # replace:一行一条,格式  旧文字=>新文字  (字面匹配,不是正则)
    # 行首加 [模型名片段] 只对那个模型生效,例如 [claude]prefix=…
    #
    # 例:先给结论
    # prefix=先给结论,再给理由。不确定的事直接说不确定,不要绕。
    #
    # 例:去掉某句固定话术
    # replace=You are Mika, the user's personal assistant on their phone.=>You are Mika.
    #
    # 例:追加一条规矩
    # suffix=回答尽量控制在三句话内,除非用户要细节。
""".trimIndent()
