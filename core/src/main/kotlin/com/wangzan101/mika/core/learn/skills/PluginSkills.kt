// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.skills

import com.wangzan101.mika.core.learn.knowledge.GuideInfo

/** The kind of plugin skills; the name is `<plugin-id>/<skill-name>`, read-only, appearing or disappearing as the plugin is enabled/disabled. */
const val PLUGIN_KIND = "plugin"

/** Read-only skills provided by enabled plugins; implemented by the app layer, read fresh from the current registry each time. */
interface PluginSkills {
    /** Returns only skills of enabled plugins; kind = [PLUGIN_KIND], name = `<pluginId>/<skillName>`. */
    fun entries(): List<GuideInfo>

    /** Reads the body of a file (SKILL.md or an attachment, with the header removed); returns null if it can't be read. */
    fun read(info: GuideInfo, file: String): String?
}
