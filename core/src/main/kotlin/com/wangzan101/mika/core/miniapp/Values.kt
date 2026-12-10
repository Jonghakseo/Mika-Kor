// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeParseException

/**
 * Column value conversion: action parameters (JSON) -> values stored in the database, database values -> JSON for the UI and the model (design doc §6.3).
 * Storage: money as integer cents, time as milliseconds, date as yyyy-MM-dd, bool as 0/1, json as compact text, file as a relative path under data/files/.
 * JSON null is always stored as NULL; required is checked by actions, not here.
 */
object Values {
    /**
     * Converts [v] into the value to store in column [col]. On failure the message is one English sentence starting with the column name [name], such as `amount: expected a number`.
     * ISO local times for time are interpreted in [zone], "now" takes [nowMs]; "today" for date is the day of [nowMs] in [zone].
     */
    fun toDb(name: String, col: ColumnDecl, v: JsonElement, nowMs: Long, zone: ZoneId): Result<Any?> {
        if (v is JsonNull) return Result.success(null)
        if (col.type == ColType.json) return Result.success(Json.encodeToString(JsonElement.serializer(), v))
        val p = v as? JsonPrimitive
        val text = p?.content?.trim()
        val value: Any? = when (col.type) {
            ColType.text -> p?.content
            ColType.number -> text?.let(::decimal)?.toDouble()?.takeIf { it.isFinite() }
            // Converts to cents from the decimal text, avoiding binary errors such as with 1.005; scaleByPowerOfTen only changes the scale,
            // while movePointRight would turn a negative scale into a whole number (hundreds of millions of digits for 1e100000000)
            ColType.money -> text?.let(::decimal)?.let { roundToLong(it.scaleByPowerOfTen(2)) }
            ColType.bool -> when (text) {
                "true", "1" -> 1L
                "false", "0" -> 0L
                else -> null
            }
            ColType.time -> text?.let { time(it, nowMs, zone) }
            ColType.date -> text?.let { date(it, nowMs, zone) }
            ColType.enum -> text?.takeIf { p.isString && it in col.values }
            ColType.ref -> text?.let(::decimal)?.let { runCatching { it.longValueExact() }.getOrNull() }
            ColType.file -> text?.takeIf { p.isString && isRelativePath(it) }
            ColType.json -> error("handled above")
        }
        return if (value != null) Result.success(value) else Result.failure(IllegalArgumentException("$name: ${expected(col)}"))
    }

    /** Converts a database value back to JSON; money is output in yuan, bool as true/false, json parsed back into its structure. When the type doesn't match (old data), the raw value is given. */
    fun fromDb(col: ColumnDecl, v: Any?): JsonElement = when {
        v == null -> JsonNull
        col.type == ColType.money && v is Number -> JsonPrimitive(v.toLong() / 100.0)
        col.type == ColType.bool && v is Number -> JsonPrimitive(v.toLong() != 0L)
        (col.type == ColType.time || col.type == ColType.ref) && v is Number -> JsonPrimitive(v.toLong())
        col.type == ColType.number && v is Number -> JsonPrimitive(v.toDouble())
        col.type == ColType.json && v is String ->
            runCatching { Json.parseToJsonElement(v) }.getOrElse { JsonPrimitive(v) }
        v is Number -> JsonPrimitive(v)
        v is ByteArray -> JsonPrimitive("<${v.size} bytes>")
        else -> JsonPrimitive(v.toString())
    }

    /**
     * Values already stored in someone else's database (imported data.db) go through the same [toDb] used on write: first restored from the storage form into what action parameters would give,
     * then converted to the value to store. Fails on a wrong storage type, an enum value not among the options, a bool that isn't 0/1, a malformed date or JSON, or a file path out of bounds;
     * dates must also already be in canonical form ("today" in the database is not a date). Messages start with the column name [name], as in [toDb].
     */
    fun fromStored(name: String, col: ColumnDecl, v: Any?): Result<Any?> {
        if (v == null) return Result.success(null)
        val input: JsonElement? = when (col.type) {
            ColType.text, ColType.date, ColType.enum, ColType.file -> (v as? String)?.let(::JsonPrimitive)
            ColType.json -> (v as? String)?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() }
            // Stored in cents; restored to the decimal text in yuan, so going through Double doesn't lose precision
            ColType.money -> (v as? Long)?.let { JsonPrimitive(BigDecimal.valueOf(it, 2).toPlainString()) }
            ColType.number -> (v as? Number)?.let(::JsonPrimitive)
            ColType.bool, ColType.time, ColType.ref -> (v as? Long)?.let(::JsonPrimitive)
        }
        val fail = { Result.failure<Any?>(IllegalArgumentException("$name: ${expected(col)}")) }
        if (input == null) return fail()
        // Times and dates are already in storage form, so "now" and the time zone aren't needed; fixed to 0 and UTC so the result doesn't vary by device
        val out = toDb(name, col, input, 0L, ZoneOffset.UTC)
        return if (col.type == ColType.date && out.getOrNull() != v) fail() else out
    }

    /**
     * Converts the column's declared default into the stored value; null when no default is written. When the default itself is invalid (for example the enum's values changed)
     * it throws IllegalArgumentException, and the migration relies on this to roll back as a whole. "today" is computed in [zone].
     */
    fun defaultOf(col: ColumnDecl, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Any? =
        col.default?.let { toDb("default", col, it, nowMs, zone).getOrThrow() }

    /**
     * Whether [col]'s default varies with the write time (time's "now" and "today", date's "today"). Keywords are not listed separately:
     * it converts once at each of two different moments, sharing the source of truth with the forms [time] and [date] accept, so when they accept one more form this follows automatically.
     * Throws like [defaultOf] when the default is invalid.
     */
    fun defaultDependsOnNow(col: ColumnDecl, zone: ZoneId): Boolean =
        col.default != null && defaultOf(col, 0L, zone) != defaultOf(col, TWO_DAYS_MS, zone)

    /** The second moment [defaultDependsOnNow] compares: two days apart, so "today" lands on a different day in any time zone. */
    private const val TWO_DAYS_MS = 2 * 86_400_000L

    private fun expected(col: ColumnDecl): String = when (col.type) {
        ColType.text -> "expected a string"
        ColType.number, ColType.money -> "expected a number"
        ColType.bool -> "expected true, false, 0 or 1"
        ColType.time -> "expected milliseconds, \"now\", a local time like 2026-11-30T12:00, a date like 2026-11-30 or \"today\""
        ColType.date -> "expected a date like 2026-11-30 or \"today\""
        ColType.enum -> "expected one of ${col.values.joinToString(", ")}"
        ColType.ref -> "expected an integer row id"
        ColType.file -> "expected a relative path under data/files/"
        ColType.json -> "expected JSON"
    }

    /** A number or a numeric string; BigDecimal doesn't accept things like NaN and Infinity, which conveniently rejects them. */
    private fun decimal(s: String): BigDecimal? = s.toBigDecimalOrNull()

    /**
     * Rounds half up to a Long; null when it doesn't fit. Blocked by order of magnitude first: calling setScale directly on a short string like 1e100000000
     * would build an integer with hundreds of millions of digits (stalling for tens of seconds and then running out of memory), and 1e-100000000 would need dividing by 10 to the power of hundreds of millions.
     */
    private fun roundToLong(d: BigDecimal): Long? {
        val intDigits = d.precision() - d.scale()
        return when {
            intDigits > 19 -> null
            // Absolute value below 0.1, so rounding always gives 0
            intDigits < 0 -> 0L
            else -> runCatching { d.setScale(0, RoundingMode.HALF_UP).longValueExact() }.getOrNull()
        }
    }

    /**
     * A value that is only a date (2026-12-01, "today"): for a time column it means that whole day. Callers use this to put the upper bound at the end of that day (filters in [ActionEngine]);
     * null when it's not a string or includes a time of day.
     */
    fun dayOnly(v: JsonElement, nowMs: Long, zone: ZoneId): LocalDate? {
        val s = (v as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim() ?: return null
        if (s == "today") return Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        return runCatching { LocalDate.parse(s) }.getOrNull()
    }

    /**
     * A moment: milliseconds, "now", ISO local time (in [zone]) or a time with a zone; a space between date and time is accepted too, and a date alone (or "today") means 0:00 of that day.
     * Both time and date parameters go through here, so the common forms written by the model and the UI are all handled in one place.
     */
    private fun time(s: String, nowMs: Long, zone: ZoneId): Long? {
        if (s == "now") return nowMs
        // Date columns accept "today", and so do time columns: same as giving just the date, it is 0:00 today
        if (s == "today") return Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        decimal(s)?.let { return roundToLong(it) }
        instant(s, zone)?.let { return it }
        return runCatching { LocalDate.parse(s).atStartOfDay(zone).toInstant().toEpochMilli() }.getOrNull()
    }

    /** A moment in ISO form (local in [zone], or with a zone); also accepts a space in the middle as in "2026-11-30 12:00" and a one-digit hour as in "9:00". null if it isn't a moment. */
    private fun instant(s: String, zone: ZoneId): Long? {
        val iso = DATE_TIME.matchEntire(s)?.let { "${it.groupValues[1]}T${it.groupValues[2].padStart(2, '0')}${it.groupValues[3]}" } ?: s
        return try {
            LocalDateTime.parse(iso).atZone(zone).toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
            // Forms with a zone (2026-11-30T04:00:00Z, +08:00) are accepted too
            runCatching { OffsetDateTime.parse(iso).toInstant().toEpochMilli() }.getOrNull()
        }
    }

    /** Date: yyyy-MM-dd, "today", or a moment (taking which day it is in [zone]). */
    private fun date(s: String, nowMs: Long, zone: ZoneId): String? {
        if (s == "today") return Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate().toString()
        runCatching { LocalDate.parse(s).toString() }.getOrNull()?.let { return it }
        return instant(s, zone)?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate().toString() }
    }

    /** Date, separator (T or spaces), hour, rest; a one-digit hour is padded to two digits, since LocalDateTime only accepts two. */
    private val DATE_TIME = Regex("""(\d{4}-\d{2}-\d{2})(?:T| +)(\d{1,2})(:\d{2}.*)""")

    /** Only accepts relative paths under data/files/: must not start with /, and must not have .. segments or empty segments. */
    private fun isRelativePath(s: String): Boolean =
        s.isNotEmpty() && !s.startsWith("/") && '\\' !in s && s.split('/').none { it.isEmpty() || it == "." || it == ".." }
}
