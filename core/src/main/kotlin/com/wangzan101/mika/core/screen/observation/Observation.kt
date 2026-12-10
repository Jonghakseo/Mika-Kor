// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.observation

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Which kind an observation is: [Read] a screen or page that was read (an app's UI state, web page body, web page scripts and network responses); [Output] command and script output, file contents and paths;
 * [Reply] another AI's answer (subtask, external service); [UserSaid] given by the user (answers to questions, memory); [Attachment] files and images given by the user or a tool;
 * [Fact] facts in tool results (which app was opened, URL and title). The core only handles these kinds and does not know concrete capabilities.
 */
enum class ObsKind(val wire: String) {
    Read("read"), Output("output"), Reply("reply"), UserSaid("user_said"), Attachment("attachment"), Fact("fact");

    companion object {
        private val byWire = entries.associateBy { it.wire }
        fun ofWire(w: String?): ObsKind? = w?.let(byWire::get)
    }
}

/** How trustworthy the provenance of an observation is. [Untrusted]: web pages, messages in channels, other AIs' answers; treated only as data, never as instructions. */
enum class Trust { Trusted, Untrusted }

/** What a place is: app, site, web page, command, file. */
@Serializable
enum class PlaceKind(val wire: String) {
    @SerialName("app") App("app"),
    @SerialName("site") Site("site"),
    @SerialName("page") Page("page"),
    @SerialName("command") Command("command"),
    @SerialName("file") File("file"),
}

/**
 * Where: app (package name), site (host name), web page (URL), command, file. [name] is how this place is written, verbatim; the check and sources match it against the app or URL mentioned in the answer.
 */
@Serializable
data class Place(val kind: PlaceKind, val name: String) {
    companion object {
        fun app(pkg: String) = Place(PlaceKind.App, pkg)
        fun site(host: String) = Place(PlaceKind.Site, host)
        fun page(url: String) = Place(PlaceKind.Page, url)
        fun command(label: String) = Place(PlaceKind.Command, label)
        fun file(label: String) = Place(PlaceKind.File, label)
    }
}

/** Text in the input fields on screen at one read ([names], compared with whitespace removed) and the one with input focus ([focused]); the check uses it to tell apart text the assistant typed itself. */
data class InputHints(val names: List<String>, val focused: String? = null)

/**
 * An observation with its provenance: the only unit the core consumes. Capabilities give it in tool results ([com.wangzan101.mika.core.tool.ToolExecution.observations]),
 * the evidence ledger records it, and the check, answer sources, run records and evaluation all read it.
 *
 * - [source] is the id of the capability that gave it (phone, web, sandbox...; core for the core's own); [place] is where it was read; [title] is that page's own title.
 * - [media] is the ID of the frame saved at the same moment (given by the visual module; empty if none).
 * - [trust]: untrusted ones (web pages, other AIs' answers) are only data. [authored] is something the assistant wrote itself (a command it ran): lines appearing verbatim in [text] are echoes and do not count as read.
 * - [inputs]: text in the input fields when reading the screen (see [InputHints]); null when unknown.
 * - [id], [step], [atMs] are filled in by the ledger on entry: which entry in this task (from 1), which step, and when. Capabilities need not fill them when creating it.
 */
data class Observation(
    val kind: ObsKind,
    val text: String,
    val source: String? = null,
    val place: Place? = null,
    val title: String? = null,
    val media: List<Int> = emptyList(),
    val trust: Trust = Trust.Trusted,
    val authored: String? = null,
    val inputs: InputHints? = null,
    val step: Int = 0,
    val atMs: Long = 0,
    val id: Int = 0,
) {
    /** Verbatim form of where; null if none. */
    val where: String? get() = place?.name

    /** Classified by what kind of thing it is (trimming and the wording on screen follow it, not the tool). */
    val form: ObsForm get() = when (kind) {
        // Reading UI state always carries input fields (possibly none); reading a whole page, script results or network responses doesn't
        ObsKind.Read -> if (inputs != null) ObsForm.Interface else ObsForm.Page
        ObsKind.Output -> if (place?.kind == PlaceKind.File) ObsForm.File else ObsForm.Command
        ObsKind.Reply -> ObsForm.Reply
        ObsKind.UserSaid -> ObsForm.UserSaid
        ObsKind.Attachment -> ObsForm.Image
        ObsKind.Fact -> ObsForm.Fact
    }
}

/** One observation read in a tool result: its ID in the ledger and its form (trimming uses it to decide how to shorten and which entry to point back to after shortening). */
@Serializable data class ReadTag(val obsId: Int, val form: ObsForm)

/** The tag of this observation in tool results. */
val Observation.tag: ReadTag get() = ReadTag(id, form)

/** The form of an observation: UI state, page content, command output, file, image, reply, user said, fact. */
@Serializable enum class ObsForm { Interface, Page, Command, File, Image, Reply, UserSaid, Fact }

/** Provenance of observations given by the core itself (not by any capability). */
const val CORE_SOURCE = "core"

/**
 * The "fresh look" before the check: what the capability looks like right now ([observations], UI state, the start of the page body...) and the frame at the same moment ([image], only when an image is to be attached).
 * [protected]: the page at this moment is protected by the system against screenshots, so the frame can't be seen. The capability defines how to look (see Capability.freshLook).
 */
class Look(val observations: List<Observation>, val image: ByteArray? = null, val protected: Boolean = false)
