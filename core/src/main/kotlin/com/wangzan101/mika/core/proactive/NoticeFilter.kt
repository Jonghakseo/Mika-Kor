// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

/** Verdict of [NoticeFilter.decide]: keep, or why it is dropped. */
enum class NoticeDecision {
    Keep,
    /** Not among the apps the user checked. */
    NotWhitelisted,
    /** Mika's own notifications (from any of its packages) are not taken in even if checked. */
    SelfPackage,
    /** Apps disabled in "App access". */
    AppBlocked,
    Ongoing,
    GroupSummary,
    ForegroundService,
    NotClearable,
    /** Categories such as progress, playback controls, background services, incoming calls, alarms, navigation and stopwatch. */
    Category,
    /** Both title and text are empty. */
    Blank,
    /** Authentication secrets must never reach the inbox, journal or models. */
    AuthenticationSecret,
}

/**
 * Notification filtering: a pure function that first checks the package name (whitelist → self → disabled in app access), then the notification's traits, and finally whether it has content.
 * The package-name check ([decidePackage]) runs before the notification content is read: notifications not on the whitelist do not even have their content read.
 */
object NoticeFilter {
    const val SELF_PREFIX = "com.wangzan101.mika"
    const val TITLE_MAX = 200
    const val TEXT_MAX = 2_000
    const val MESSAGES_MAX = 20

    /** Categories not taken in (values are the same as android.app.Notification.CATEGORY_*). */
    val DROPPED_CATEGORIES = setOf("progress", "transport", "service", "call", "alarm", "navigation", "stopwatch")

    /** Mika's own packages: the release build, .dev, .dev.test and so on all count. */
    fun isSelf(packageName: String): Boolean = packageName.startsWith(SELF_PREFIX)

    /** The check that looks only at the package name; [blocked] is the package names disabled in "App access". */
    fun decidePackage(packageName: String, whitelist: Set<String>, blocked: Set<String>): NoticeDecision = when {
        packageName !in whitelist -> NoticeDecision.NotWhitelisted
        isSelf(packageName) -> NoticeDecision.SelfPackage
        packageName in blocked -> NoticeDecision.AppBlocked
        else -> NoticeDecision.Keep
    }

    /** Verdict for the whole record. [record] should already have gone through [sanitize]; a title with only control characters also counts as empty. */
    fun decide(record: NoticeRecord, whitelist: Set<String>, blocked: Set<String>): NoticeDecision {
        val byPackage = decidePackage(record.packageName, whitelist, blocked)
        if (byPackage != NoticeDecision.Keep) return byPackage
        return when {
            LearnText.sensitive(listOf(record.title, record.text, record.messages.joinToString(" ") { it.text }).joinToString(" ")) -> NoticeDecision.AuthenticationSecret
            record.ongoing -> NoticeDecision.Ongoing
            record.groupSummary -> NoticeDecision.GroupSummary
            record.foregroundService -> NoticeDecision.ForegroundService
            !record.clearable -> NoticeDecision.NotClearable
            record.category in DROPPED_CATEGORIES -> NoticeDecision.Category
            record.title.isBlank() && record.text.isBlank() -> NoticeDecision.Blank
            else -> NoticeDecision.Keep
        }
    }

    /** Cleaning: removes control characters, bidirectional text controls and invisible format characters, collapses whitespace into one space, truncates by length; keeps only the latest [MESSAGES_MAX] messages. */
    fun sanitize(record: NoticeRecord): NoticeRecord = record.copy(
        title = clean(record.title, TITLE_MAX),
        conversationTitle = record.conversationTitle?.let { clean(it, TITLE_MAX) }?.ifBlank { null },
        text = clean(record.text, TEXT_MAX),
        messages = record.messages
            .map { m -> m.copy(sender = m.sender?.let { clean(it, TITLE_MAX) }?.ifBlank { null }, text = clean(m.text, TEXT_MAX)) }
            .filter { it.text.isNotBlank() }
            .takeLast(MESSAGES_MAX),
    )

    private val BIDI = Regex("[\\u202A-\\u202E\\u2066-\\u2069\\u200E\\u200F\\u061C]")
    // Invisible format characters: soft hyphen, Mongolian vowel separator, word joiner through invisible operators. Inside an end marker they make it not look like a marker;
    // they are removed together with the bidi controls before whitespace is collapsed (U+180E still counts as a space on some platforms). U+200C / U+200D are not removed: emoji and some scripts need them
    private val INVISIBLE = Regex("[\\u00AD\\u180E\\u2060-\\u2064]")
    // No (?U): Android's built-in regex engine (ICU) does not know this flag and throws as soon as it loads; instead the Unicode whitespace characters are listed directly here,
    // giving the same result on the desktop JVM and on Android. \p{Z} is all kinds of spaces and line and paragraph separators, plus zero-width space and BOM.
    private val SPACES = Regex("[\\s\\p{Z}\\u200B\\uFEFF]+")

    internal fun clean(s: String, max: Int): String {
        val noControl = buildString(s.length) { s.forEach { append(if (Character.isISOControl(it)) ' ' else it) } }
        val collapsed = SPACES.replace(INVISIBLE.replace(BIDI.replace(noControl, ""), ""), " ").trim()
        return cap(collapsed, max)
    }

    /**
     * Tidies an app's display name before the model sees it. The name is written by the installed app itself in its package (third-party text), yet we put it outside the untrusted markers
     * and use it as our own label: clean it, cut it to [APP_NAME_MAX] characters, and remove symbols that could build markers or structure (angle brackets, square brackets, braces, quotes, backticks,
     * colons, commas, semicolons). This only keeps it from building the formats of our input; it does not make it trusted: the words in the name are still there.
     */
    fun appName(raw: String): String =
        clean(buildString(raw.length) { for (ch in raw) append(if (ch in APP_NAME_MARKUP) ' ' else ch) }, APP_NAME_MAX)

    /** Same as above; if nothing is left after tidying (the name was all symbols), [packageName] takes its place, so no label is left empty. */
    fun appName(raw: String, packageName: String): String = appName(raw).ifEmpty { packageName }

    const val APP_NAME_MAX = 40
    // Compares character by character, without a regex: this class is loaded for every notification, and Android's built-in regex engine is pickier about syntax than the desktop JVM (see the SPACES comment below);
    // a pattern that works fine on the desktop may throw on the phone as soon as it loads
    private const val APP_NAME_MARKUP = "<>[]{}\"'`:：,，;；"

    /** Cuts to at most [max] UTF-16 units without splitting a surrogate pair. */
    internal fun cap(s: String, max: Int): String {
        if (s.length <= max) return s
        val end = if (Character.isHighSurrogate(s[max - 1])) max - 1 else max
        return s.substring(0, end)
    }
}
