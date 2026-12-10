// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One item listed when the system asks "which one to open". [clone]: whether it is the one in another user (clone, work profile); null when it can't be told. */
data class ChoiceOption(val label: String, val clone: Boolean?)

/** The "which one to open" the system shows after opening an app: [packageName] is the package of the window asking, [options] are the options that mention this app. */
data class LaunchChoice(val packageName: String, val options: List<ChoiceOption>) {
    fun toJson(): JsonObject = buildJsonObject {
        put("package", packageName)
        put("options", buildJsonArray {
            for (o in options) add(buildJsonObject { put("label", o.label); o.clone?.let { put("clone", it) } })
        })
    }
}

/**
 * Recognizes "which one to open": after opening an app, the top window became one from another system package, and the options in that window mention this app's name.
 * When the same app is installed in two users (clone, work profile), some systems first ask which one to use; if this isn't recognized it is taken as not opened, and the model reopens it again and again and gets asked again and again.
 */
object LaunchChooser {
    /**
     * Tappable options among the window elements that mention the app name [appLabel]; null if there are none (it isn't asking which one to open). Only tappable ones count:
     * explanatory text in things like permission dialogs also mentions the app name, but their buttons don't.
     * [profiles] are the names of the other users on this phone: an option containing one of them is the other copy, one whose name is exactly the app name is the original copy.
     */
    fun options(appLabel: String, elements: List<UiElement>, profiles: List<String>): List<ChoiceOption>? {
        val label = key(appLabel)
        val picked = optionIndices(appLabel, elements)?.map { elements[it] } ?: return null
        val others = profiles.map(::key).filter { it.isNotEmpty() }
        val counts = picked.groupingBy { key(it.name) }.eachCount()
        return picked.map { e ->
            val name = key(e.name)
            val clone = when {
                others.any { name.contains(it) } -> true
                // Two items with exactly the same name (told apart only by a badge): the text alone can't tell which is the original copy
                counts.getValue(name) > 1 -> null
                name == label -> false
                else -> null
            }
            ChoiceOption(e.name.replace('\n', ' ').trim(), clone)
        }
    }

    /** Indices in [elements] of the options recognized by [options] (order preserved); null when it isn't asking which one to open. Used when tapping an option. */
    fun optionIndices(appLabel: String, elements: List<UiElement>): List<Int>? {
        val label = key(appLabel)
        if (label.isEmpty()) return null
        return elements.indices.filter { elements[it].let { e -> e.clickable && e.name.isNotBlank() && key(e.name).contains(label) } }.ifEmpty { null }
    }

    private fun key(s: String) = s.filterNot(Char::isWhitespace).lowercase()
}

/** A user on this phone (a line of `pm list users`): [id] user number, [name] name (such as clone or work profile), [running] is running. */
data class UserProfile(val id: Int, val name: String, val running: Boolean)

/** Reads the output of `pm list users` and `pm list packages`. */
object AppProfiles {
    private val USER = Regex("""UserInfo\{(\d+):(.*):[0-9a-fA-F]+\}(\s+running)?""")
    private val PACKAGE = Regex("""^package:([A-Za-z0-9_.]+)\s*$""")

    fun parseUsers(output: String): List<UserProfile> = output.lineSequence().mapNotNull { line ->
        val m = USER.find(line) ?: return@mapNotNull null
        UserProfile(m.groupValues[1].toInt(), m.groupValues[2].trim(), m.groupValues[3].isNotEmpty())
    }.toList()

    fun parsePackages(output: String): Set<String> =
        output.lineSequence().mapNotNull { PACKAGE.find(it.trim())?.groupValues?.get(1) }.toSet()

    /** Which other users each package is also installed in: [others] is user → packages installed in that user. */
    fun alsoIn(others: Map<UserProfile, Set<String>>): Map<String, List<String>> {
        val out = linkedMapOf<String, MutableList<String>>()
        for ((user, packages) in others) for (p in packages) out.getOrPut(p) { mutableListOf() } += user.name.ifEmpty { "user ${user.id}" }
        return out
    }
}
