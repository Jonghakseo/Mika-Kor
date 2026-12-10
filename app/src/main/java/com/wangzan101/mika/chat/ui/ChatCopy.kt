// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui

import com.wangzan101.mika.core.agent.QuoteMessage
import com.wangzan101.mika.core.agent.AttachedPage
import com.wangzan101.mika.R
import com.wangzan101.mika.core.miniapp.PageValues
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.i18n.uiLocale
import com.wangzan101.mika.i18n.trPlural

/** Text on the chat screen computed from state; doesn't touch the UI, unit-tested directly. */
object ChatCopy {
    /** Greeting for an empty conversation, by time of day. */
    fun greeting(hour: Int): String = when (hour) {
        in 5..10 -> tr(R.string.chat_greeting_morning)
        in 11..12 -> tr(R.string.chat_greeting_noon)
        in 13..17 -> tr(R.string.chat_greeting_afternoon)
        in 18..22 -> tr(R.string.chat_greeting_evening)
        else -> tr(R.string.chat_greeting_night)
    }

    val EMPTY_PROMPT get() = tr(R.string.chat_empty_prompt)
    /** The one-line value proposition in an empty conversation: says what Mika can do. */
    val EMPTY_VALUE get() = tr(R.string.chat_empty_value)

    /** Kind of a built-in example, deciding which app's icon the card uses. */
    enum class ExampleKind { Web, Follow, GroupChat, Share, Alarm, Schedule }
    data class Example(val kind: ExampleKind, val title: String, val prompt: String, val blurb: String? = null)

    /** Whether the UI is Chinese. With a Chinese UI the promo cards use domestic apps (Xiaohongshu, WeChat); other languages use overseas ones. */
    private fun chineseUi(): Boolean = uiLocale().language == "zh"

    /**
     * Promo cards at the top of an empty conversation, hard-coded here, taken in the current UI language each time; what a tap fills in is also in the current language.
     * Chinese: GitHub star, follow on Xiaohongshu, summarize a WeChat group; other languages: GitHub star, follow on X, share Mika with friends.
     * Tasks the user added are not here; they're in the composer's plus panel.
     */
    val promos get() = listOf(
        Example(ExampleKind.Web, tr(R.string.chat_example_github_star_title), tr(R.string.chat_example_github_star), tr(R.string.chat_example_github_star_blurb)),
        Example(ExampleKind.Follow, tr(R.string.chat_example_follow_title), tr(R.string.chat_example_follow), tr(R.string.chat_example_follow_blurb)),
        if (chineseUi()) Example(ExampleKind.GroupChat, tr(R.string.chat_example_group_summary_title), tr(R.string.chat_example_group_summary), tr(R.string.chat_example_group_summary_blurb))
        else Example(ExampleKind.Share, tr(R.string.chat_example_share_title), tr(R.string.chat_example_share), tr(R.string.chat_example_share_blurb)),
    )

    /**
     * Content for the first initialization of recommended tasks (the ones in the plus panel). Used only once, when nothing has been saved on this phone yet;
     * after that it is the user's own list, and nothing is added back because of a language change or an upgrade.
     */
    val examples get() = listOf(
        Example(ExampleKind.Alarm, tr(R.string.chat_example_alarms_title), tr(R.string.chat_example_alarms)),
        Example(ExampleKind.Schedule, tr(R.string.chat_example_schedule_title), tr(R.string.chat_example_schedule)),
    )

    fun recommendationSeeds(): List<Pair<String, String>> = examples.map { it.title to it.prompt }

    /**
     * Examples that were once in the recommended tasks but no longer are: PDF summary, plus the three that moved to the hard-coded promo cards at the top.
     * On upgrade, the ones the user hasn't touched are removed from the recommended list; edited ones are kept, since they are the user's own tasks by then.
     * They were stored in the UI language of that time, so the original text in every language is compared.
     */
    fun retiredRecommendationSeeds(context: android.content.Context): List<Pair<String, String>> {
        val ids = listOf(
            R.string.chat_example_pdf_title to R.string.chat_example_pdf,
            R.string.chat_example_github_star_title to R.string.chat_example_github_star,
            R.string.chat_example_follow_title to R.string.chat_example_follow,
            R.string.chat_example_group_summary_title to R.string.chat_example_group_summary,
        )
        return com.wangzan101.mika.i18n.AppLanguage.entries.mapNotNull { it.tag }.flatMap { tag ->
            val config = android.content.res.Configuration(context.resources.configuration)
            config.setLocale(java.util.Locale.forLanguageTag(tag))
            val res = context.createConfigurationContext(config).resources
            ids.mapNotNull { (t, p) -> runCatching { res.getString(t) to res.getString(p) }.getOrNull() }
        }.distinct()
    }

    /** Title in the chat screen's top bar: always the app name; the subtitle says what is happening at this moment. */
    const val APP_TITLE = "Mika"

    /** The conversation's name: the first message (first line only, attachment lines don't count; when only a screen was sent it's "Your screen right now"); empty for an empty conversation. The sidebar uses it to refer to the conversation. */
    fun title(exchanges: List<Exchange>): String =
        exchanges.firstOrNull { it.goal.isNotBlank() }?.goal?.let(::plainTitle).orEmpty()

    /**
     * How a user message is written as a title: remove the web page description ([AttachedPage]), the quote ([QuoteMessage]), the attachment lines (when only attachments were sent it's "Photo", "contract.pdf" and the like) and the screen line (when only a screen was sent it's "Your screen right now"),
     * and take only the first line.
     */
    fun plainTitle(text: String): String =
        ScreenCopy.plain(AttachmentMessage.plain(QuoteMessage.words(AttachedPage.words(PageValues.plain(text))))).lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()

    /**
     * A branch's title: the source title (or the first message) followed by a localized suffix, total length at most [max] characters.
     * The source title is what gets cut, the suffix stays; cut by code point, so an emoji is never cut in half.
     */
    fun branchTitle(base: String, suffix: String, max: Int = 24): String {
        val room = (max - suffix.length).coerceAtLeast(0)
        var end = 0
        var taken = 0
        while (end < base.length && taken < room) {
            end += Character.charCount(base.codePointAt(end))
            taken++
        }
        return base.substring(0, end).trimEnd() + suffix
    }

    enum class Tone { Accent, Warn, Ok }

    /** Top bar subtitle: this conversation keeps a page running in the background (when no task is running). */
    val KEPT_PAGE: String get() = tr(R.string.kept_chat_sub)

    /** Top bar subtitle: what is being done (accent color) or waiting for you (orange); null when no task is running. [place] is the app or website being operated. */
    fun subtitle(ex: Exchange?, place: String?): Pair<String, Tone>? = when (ex?.status) {
        null -> null
        ExchangeStatus.Working -> (if (place.isNullOrBlank()) tr(R.string.chat_working) else tr(R.string.chat_working_on, place)) to Tone.Accent
        ExchangeStatus.WaitingUnlock -> tr(R.string.chat_wait_unlock) to Tone.Warn
        is ExchangeStatus.Queued -> tr(R.string.chat_queued) to Tone.Accent
        is ExchangeStatus.NeedsTakeover, is ExchangeStatus.NeedsInput,
        is ExchangeStatus.NeedsConfirmation, is ExchangeStatus.Paused -> tr(R.string.chat_waiting_for_you) to Tone.Warn
        else -> null
    }

    /** The progress line: while running it's the current progress; when stopped waiting for you it's "Paused". */
    fun progressLine(ex: Exchange): String =
        if (paused(ex.status)) tr(R.string.chat_paused) else liveLine(ex) ?: tr(R.string.chat_working)

    /** The task stopped and is waiting for you (needs you, an answer, approval, unlocking, tapping continue). */
    fun paused(status: ExchangeStatus): Boolean =
        status is ExchangeStatus.NeedsTakeover || status is ExchangeStatus.NeedsInput ||
            status is ExchangeStatus.NeedsConfirmation || status is ExchangeStatus.Paused || status == ExchangeStatus.WaitingUnlock

    /** Elapsed time on the right of the progress line: "0:24", "12:05", "1:02:03". */
    fun clock(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        val h = s / 3600
        val m = s % 3600 / 60
        val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }

    /** While running, only the most recent steps are listed; earlier ones collapse into one line "n earlier steps", tap to see all. */
    const val VISIBLE_STEPS = 5

    fun earlierSteps(n: Int) = trPlural(R.plurals.chat_earlier_steps, n)

    /** The line of small text under the steps while operating the phone in the background. */
    val BACKGROUND_NOTE get() = tr(R.string.chat_background_note)

    /**
     * The result of an action (effect code in the record -> a sentence for people). Error codes only mean something to developers,
     * so people are always told "Failed", except for the few declined by the rules ([declinedLabel]). The run timeline page uses the same wording.
     */
    fun effectLabel(effect: String?): String = when (effect) {
        "changed", "done", "place_changed" -> tr(R.string.result_effective)
        "small_change" -> tr(R.string.effect_small_change)
        "unchanged", "no_effect" -> tr(R.string.result_unchanged)
        "completed" -> tr(R.string.result_completed)
        null, "" -> ""
        else -> declinedLabel(effect) ?: tr(R.string.step_failed)
    }

    /**
     * Declined by the rules when writing memory, saving skills or editing the profile (not said by the user personally, sensitive, no explicit request to change or delete): this is not a malfunction,
     * and writing "Failed" would make people think something broke. Say clearly that it was declined and why; returns null for other error codes.
     */
    fun declinedLabel(code: String?): String? = when (code) {
        "quote_not_from_user", "content_not_from_user" -> tr(R.string.step_declined_not_said)
        "inference_not_requested" -> tr(R.string.step_declined_not_requested)
        "sensitive" -> tr(R.string.step_declined_sensitive)
        "edit_not_requested" -> tr(R.string.step_declined_not_asked)
        else -> null
    }

    /** After expanding a step, one line per action: what was done · on what · result (not written when the result is empty). */
    fun actionLine(a: StepAction): String =
        listOfNotNull(a.label, a.target?.takeIf(String::isNotBlank), effectLabel(a.effect).takeIf(String::isNotBlank)).joinToString(" · ")

    fun placeholder(mode: ComposerMode, hasHistory: Boolean): String = when (mode) {
        ComposerMode.Busy -> tr(R.string.chat_placeholder_busy)
        ComposerMode.Answer -> tr(R.string.chat_placeholder_answer)
        ComposerMode.Idle -> if (hasHistory) tr(R.string.chat_placeholder_more) else EMPTY_PROMPT
    }

    /** Centered gray text when hold to talk is available: tells people they can hold to talk or tap to type; while a task runs, what is said is a follow-up message. */
    fun voicePlaceholder(mode: ComposerMode): String = when (mode) {
        ComposerMode.Busy -> tr(R.string.voice_placeholder_busy)
        ComposerMode.Answer -> tr(R.string.voice_placeholder_answer)
        ComposerMode.Idle -> tr(R.string.voice_placeholder_idle)
    }
}
