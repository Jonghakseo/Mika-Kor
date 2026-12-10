// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

/**
 * All tunable numbers of "learning from notifications" are gathered here. All are provisional: first see on a real device whether what builds up looks right, then adjust.
 */
object LearnTuning {
    // ---- Collecting and sending ----
    /** At most how many events are kept in memory (when full, the oldest digested one is dropped first). */
    const val BUFFER_CAP = 200
    /** At most how many per batch (one app only, oldest sent first). */
    const val BATCH_MAX = 12
    /** Once an app has built up this many undigested events, it is due to be sent. */
    const val DUE_COUNT = 12
    /** Or once its oldest undigested event is this old (checked only when something happens, not on a timer). */
    const val DUE_AGE_MS = 30 * 60_000L
    /** At most how long to wait for one request. */
    const val TIMEOUT_MS = 30_000L
    /**
     * After a batch fails to be digested, how long to hold before sending the next one: grows step by step with the number of consecutive failures, then stays at the last step (the same durations as triage).
     * Not on a timer: even after the time is up, it waits for the next thing to happen before checking.
     */
    val FAILURE_HOLD_MS: List<Long> = listOf(2 * 60_000L, 5 * 60_000L, 15 * 60_000L, 30 * 60_000L)

    /** How long to hold after the [failures]-th consecutive failure (counting from 1). */
    fun failureHoldMs(failures: Int): Long = FAILURE_HOLD_MS[(failures - 1).coerceIn(0, FAILURE_HOLD_MS.lastIndex)]

    /** How long the notification title and text sent to the model are each cut to. */
    const val TITLE_MAX = 120
    const val TEXT_MAX = 200
    /**
     * The same text on the same notification (same key) counts as a new occurrence when it appears again after being quiet this long. Chat apps repost the same notification verbatim for every new message;
     * that is not new. But the same sentence sent again the next day (a daily greeting, a fixed service reminder) is a new occurrence, and topics and contacts rely on it to build up "on how many days it appeared".
     * Half a day: much longer than the interval at which a notification gets reposted, and shorter than "once a day". The digest buffer counts from the most recent appearance (one reposted continuously does not count);
     * the notification text counts from when it was last recorded (there is nowhere to record "most recent appearance").
     */
    const val REPEAT_WINDOW_MS = 12 * 3_600_000L
    /** At most how many of the messages seen for the first time in a notification's message list are taken for digesting (newest first). */
    const val NEW_LINES_MAX = 5

    // ---- Reply validation ----
    /** At most how many existing topics are shown to the model in one request (by strength × retention, highest first). */
    const val EXISTING_MAX = 30
    /** At most how many items are accepted from one reply. */
    const val SIGNALS_MAX = 8
    /** Maximum length of a topic name (UTF-16 units). */
    const val LABEL_MAX = 24
    /** A topic name must not contain a run of digits this long (order numbers, phone numbers, verification codes and the like). */
    const val DIGIT_RUN_MAX = 5

    // ---- Topic pool ----
    /** At most how many different days are recorded per app (only the most recent are kept). */
    const val DAYS_PER_APP = 60
    /** At most how many apps' evidence a topic records (beyond that, the app not seen for the longest is dropped). */
    const val APPS_PER_TOPIC = 20
    /** How much strength is added each time the user opens one. */
    const val OPENED_BONUS = 0.5
    /** How much strength is subtracted each time the user dismisses one (strength does not go below 0). */
    const val DISMISSED_PENALTY = 0.25
    /** Time scale of forgetting: S = this many days × (1 + strength); the more often something is confirmed, the slower it is forgotten (the idea from Ebbinghaus / MemoryBank). */
    const val STABILITY_DAYS = 7.0
    /** Those whose retention exp(-Δt / S) is below this are dropped at the next cleanup. */
    const val FORGET_BELOW = 0.1
    /** At most how many topics the pool keeps; beyond that, those with the lowest strength × retention are dropped first. */
    const val POOL_CAP = 300
    /** On at least how many different days it must have appeared to count as "established". */
    const val ESTABLISHED_DAYS = 2

    // ---- Contacts and relationships ----
    /**
     * How a contact's identity is computed (see [ContactIdentity]): only the conversation name counts. Checked on a real device: notification keys are not one per conversation; some chat apps' notification ids
     * just count upward, so the same group gets a new key every so often; counting with the key would add another contact for the same group each time the key changes, and none would build up enough days.
     */
    val CONTACT_ID = ContactIdStrategy.Title
    /** At most how many contacts are accepted from one reply. */
    const val CONTACTS_MAX = 6
    /** Maximum length of a display name (UTF-16 units). */
    const val CONTACT_NAME_MAX = 40
    /** At most how many different days are recorded per contact (only the most recent are kept; votes for each type and each relationship are also recorded by day, keeping the same number). */
    const val CONTACT_DAYS = 60
    /** At most how many topics each contact is linked to (beyond that, the earliest linked is dropped). */
    const val CONTACT_TOPICS = 12
    /** On at least how many different days a contact must have appeared to count as "established". */
    const val CONTACT_ESTABLISHED_DAYS = 3
    /** A guessed relationship is shown only when it has votes from at least this many different days. */
    const val RELATION_MIN_DAYS = 2
    /** At most how many contacts are kept; beyond that, those with the lowest strength × retention are dropped first (those whose relationship the user set are not dropped). */
    const val CONTACT_CAP = 300
    /** At most how many topic names that are "not recorded again" after deletion are remembered (beyond that, the earliest are dropped). */
    const val TOPIC_BLOCKED_CAP = 500
    /** At most how many merged topic names are remembered (beyond that, the earliest are dropped; see [TopicPool.merge]). */
    const val TOPIC_MERGED_CAP = 500
    /** At most how many identity ids that are "not recorded again" are remembered (beyond that, the earliest are dropped). */
    const val CONTACT_BLOCKED_CAP = 500

    // ---- Daily digest: level 1, segment digests ----
    /** At most how many notification texts per batch (one app only, oldest sent first). Larger than a topic batch: only a few lines are wanted here. */
    const val NOTES_BATCH_MAX = 20
    /** Once an app has built up this many undigested notification texts, it is due to be sent. */
    const val NOTES_DUE_COUNT = 20
    /** Or once its oldest one is this old (checked only when something happens, not on a timer). */
    const val NOTES_DUE_AGE_MS = 2 * 3_600_000L
    /** At most how many lines are accepted from one reply. */
    const val NOTES_MAX = 10
    /** Maximum length of a line (UTF-16 units). On a real device 120 was too short: a group discussion shrank to "chatting about so-and-so"; it has to keep who said what and what was concluded. */
    const val NOTE_MAX = 240
    /** Runs of more than this many consecutive digits in a line are replaced with "…" (order numbers, card numbers, phone numbers; amounts and dates are short and stay). */
    const val NOTE_DIGIT_RUN_MAX = 6
    /** How many days segment digests are kept (needed until the weekly digest is made). */
    const val NOTES_KEEP_DAYS = 8L

    // ---- Daily digest: level 2, daily digests ----
    /** At most how many segment digest lines go into one request (beyond that, only this many of the newest). */
    const val DAY_NOTES_MAX = 60
    /** At most how many lines a daily digest has, and the maximum length of each. */
    const val DAY_LINES_MAX = 15
    const val DAY_LINE_MAX = 300
    /**
     * Maximum length of the one-line brief of a digest (daily, weekly, monthly): [BRIEF_MAX_CJK] characters for mostly CJK text; in other scripts a word takes several letters,
     * so it is relaxed to [BRIEF_MAX]. Longer ones are cut.
     */
    const val BRIEF_MAX_CJK = 50
    const val BRIEF_MAX = 120
    /** How many days daily digests are kept (needed by weekly and monthly digests). */
    const val DAYS_KEEP = 35L
    /**
     * While today is not over yet, when a "so far" daily digest is made automatically (without the user having to tap): at least
     * [TODAY_AUTO_MIN_NOTES] new lines written since the previous one, and either [TODAY_AUTO_READY_NOTES] lines already, or the earliest of them has waited
     * [TODAY_AUTO_WAIT_MS]; and at least [TODAY_AUTO_INTERVAL_MS] since the previous one (so it is made only three or four times a day, and the budget is not spent on rewriting again and again).
     * Like everything else, it is only checked when something happens; there is no timer.
     */
    const val TODAY_AUTO_MIN_NOTES = 2
    const val TODAY_AUTO_READY_NOTES = 5
    const val TODAY_AUTO_WAIT_MS = 2 * 3_600_000L
    const val TODAY_AUTO_INTERVAL_MS = 4 * 3_600_000L
    /** At most how many tries the daily digest of the same day gets within one process (do not keep trying when the reply can never be read). */
    const val DAY_TRIES_MAX = 3

    // ---- Daily digest: level 3 (week), level 4 (month) ----
    /** At most how many characters the lines of the level below may add up to in one request; beyond that, the pieces take turns, each keeping its first lines. */
    const val SPAN_INPUT_CHARS = 16_000
    /** At most how many lines a weekly or monthly digest has, and the maximum length of each. */
    const val SPAN_LINES_MAX = 20
    const val SPAN_LINE_MAX = 300
    /** How long a weekly or monthly digest request waits: the input is much longer than in other batches, and 30 seconds is not enough for a slower model to read it. */
    const val SPAN_TIMEOUT_MS = 90_000L
    /** How many days weekly digests are kept (26 weeks). */
    const val WEEKS_KEEP_DAYS = 182L
    /** How many days monthly digests are kept (two years). */
    const val MONTHS_KEEP_DAYS = 730L
    /** At most how many tries the digest of the same week (same month) gets within one process. */
    const val SPAN_TRIES_MAX = 3

    const val DAY_MS = 86_400_000L
}
