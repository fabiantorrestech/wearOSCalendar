package dev.fblz.wearcalendar.data.ics

import android.util.Log
import java.time.DateTimeException
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/** A DATE (all-day, [time] null) or DATE-TIME value from an iCalendar file. */
data class IcsTime(val date: LocalDate, val time: LocalTime?, val zone: ZoneId) {
    val allDay: Boolean get() = time == null

    fun toZoned(): ZonedDateTime = date.atTime(time ?: LocalTime.MIDNIGHT).atZone(zone)

    /** Identifies one occurrence: the date for all-day values, else the instant. */
    fun occurrenceKey(): String = if (allDay) date.toString() else toZoned().toInstant().toEpochMilli().toString()
}

/** One VEVENT. A repeating event has [rrule]; a changed occurrence of one has [recurrenceId]. */
data class IcsEvent(
    val uid: String,
    val summary: String,
    val location: String?,
    val description: String?,
    val start: IcsTime,
    val end: IcsTime?,
    val duration: Duration?,
    val rrule: String?,
    val rdates: List<IcsTime>,
    val exdates: List<IcsTime>,
    val recurrenceId: IcsTime?,
    val cancelled: Boolean,
)

data class IcsCalendar(val name: String?, val events: List<IcsEvent>)

/**
 * A small iCalendar (RFC 5545) reader: enough for calendar feeds and CalDAV (ADR 7). Reads
 * VEVENTs only; alarms, to-dos and time zone definitions are skipped (zones come from TZID names).
 */
object IcsParser {
    private const val TAG = "WearCalendar"
    private val DATE: DateTimeFormatter = DateTimeFormatter.BASIC_ISO_DATE
    private val DATE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")

    /** Floating times (no zone in the file) are read in [defaultZone]. */
    fun parse(text: String, defaultZone: ZoneId): IcsCalendar {
        var calendarName: String? = null
        val events = mutableListOf<IcsEvent>()
        var current: MutableList<ContentLine>? = null
        var nestedDepth = 0 // VALARM etc. inside a VEVENT
        for (line in unfold(text)) {
            val content = ContentLine.parse(line) ?: continue
            when {
                content.name == "BEGIN" && content.value == "VEVENT" && current == null -> current = mutableListOf()
                content.name == "END" && content.value == "VEVENT" && nestedDepth == 0 -> {
                    current?.let { lines -> toEvent(lines, defaultZone)?.let { events += it } }
                    current = null
                }
                current != null && content.name == "BEGIN" -> nestedDepth++
                current != null && content.name == "END" -> nestedDepth = (nestedDepth - 1).coerceAtLeast(0)
                current != null && nestedDepth == 0 -> current += content
                current == null && content.name == "X-WR-CALNAME" -> calendarName = unescape(content.value)
            }
        }
        return IcsCalendar(calendarName?.takeIf { it.isNotBlank() }, events)
    }

    /** Lines starting with a space or tab continue the previous line (RFC 5545 §3.1). */
    internal fun unfold(text: String): List<String> {
        val lines = mutableListOf<String>()
        text.split("\r\n", "\n").forEach { raw ->
            if ((raw.startsWith(" ") || raw.startsWith("\t")) && lines.isNotEmpty()) {
                lines[lines.lastIndex] = lines.last() + raw.substring(1)
            } else if (raw.isNotEmpty()) {
                lines += raw
            }
        }
        return lines
    }

    private fun toEvent(lines: List<ContentLine>, defaultZone: ZoneId): IcsEvent? {
        fun first(name: String) = lines.firstOrNull { it.name == name }
        val startLine = first("DTSTART") ?: return null
        val start = parseTime(startLine, defaultZone) ?: return null
        return IcsEvent(
            uid = first("UID")?.value ?: "${start.occurrenceKey()}-${first("SUMMARY")?.value.hashCode()}",
            summary = first("SUMMARY")?.value?.let(::unescape)?.takeIf { it.isNotBlank() } ?: "(No title)",
            location = first("LOCATION")?.value?.let(::unescape)?.takeIf { it.isNotBlank() },
            description = first("DESCRIPTION")?.value?.let(::unescape)?.takeIf { it.isNotBlank() }?.take(MAX_DESCRIPTION),
            start = start,
            end = first("DTEND")?.let { parseTime(it, defaultZone) },
            duration = first("DURATION")?.value?.let(::parseDuration),
            rrule = first("RRULE")?.value,
            rdates = lines.filter { it.name == "RDATE" }.flatMap { parseTimes(it, defaultZone) },
            exdates = lines.filter { it.name == "EXDATE" }.flatMap { parseTimes(it, defaultZone) },
            recurrenceId = first("RECURRENCE-ID")?.let { parseTime(it, defaultZone) },
            cancelled = first("STATUS")?.value.equals("CANCELLED", ignoreCase = true),
        )
    }

    private fun parseTimes(line: ContentLine, defaultZone: ZoneId): List<IcsTime> =
        line.value.split(',').mapNotNull { parseValue(it.trim(), line, defaultZone) }

    private fun parseTime(line: ContentLine, defaultZone: ZoneId): IcsTime? = parseValue(line.value, line, defaultZone)

    /** "20261203" (DATE), "20261203T150000Z" (UTC), or "20261203T090000" with TZID or floating. */
    fun parseValue(value: String, line: ContentLine?, defaultZone: ZoneId): IcsTime? = try {
        when {
            line?.params?.get("VALUE") == "DATE" || value.length == 8 -> IcsTime(LocalDate.parse(value.take(8), DATE), null, defaultZone)
            value.endsWith("Z") -> {
                val local = java.time.LocalDateTime.parse(value.dropLast(1), DATE_TIME)
                IcsTime(local.toLocalDate(), local.toLocalTime(), ZoneOffset.UTC)
            }
            else -> {
                val local = java.time.LocalDateTime.parse(value.take(15), DATE_TIME)
                val zone = line?.params?.get("TZID")?.let(::resolveZone) ?: defaultZone
                IcsTime(local.toLocalDate(), local.toLocalTime(), zone)
            }
        }
    } catch (e: DateTimeParseException) {
        Log.w(TAG, "Unreadable iCalendar time: $value")
        null
    }

    /** IANA names, Mozilla-style prefixed names, and the common Windows names Outlook writes. */
    fun resolveZone(tzid: String): ZoneId? {
        val name = tzid.trim('"')
        runCatching { return ZoneId.of(name) }
        Regex("[A-Za-z]+/[A-Za-z_]+(/[A-Za-z_]+)?$").find(name)?.value?.let { tail ->
            runCatching { return ZoneId.of(tail) }
        }
        return WINDOWS_ZONES[name]?.let { runCatching { ZoneId.of(it) }.getOrNull() }
    }

    /** The Windows zone name for an IANA [zoneId] ("America/Chicago" → "Central Standard Time"), if known. */
    fun windowsZoneName(zoneId: String): String? = WINDOWS_ZONES.entries.firstOrNull { it.value == zoneId }?.key

    /** "PT1H30M", "P1D", "P2W", "-PT15M". Weeks aren't understood by java.time.Duration. */
    private fun parseDuration(value: String): Duration? = try {
        val negative = value.startsWith("-")
        val body = value.trimStart('+', '-')
        val duration = Regex("^P(\\d+)W$").find(body)?.let { Duration.ofDays(it.groupValues[1].toLong() * 7) }
            ?: Duration.parse(body)
        if (negative) duration.negated() else duration
    } catch (e: DateTimeException) {
        null
    } catch (e: DateTimeParseException) {
        null
    }

    /** One left-to-right pass, so an escaped backslash before "n" stays a backslash and an "n". */
    private fun unescape(text: String): String {
        if ('\\' !in text) return text
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length) {
                when (val next = text[i + 1]) {
                    'n', 'N' -> out.append('\n')
                    else -> out.append(next) // \\ \, \; and anything else: the character itself
                }
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    /** "NAME;PARAM=VALUE;P2=\"quoted:value\":the value". */
    class ContentLine(val name: String, val params: Map<String, String>, val value: String) {
        companion object {
            fun parse(line: String): ContentLine? {
                var inQuotes = false
                var colon = -1
                for (i in line.indices) {
                    when (line[i]) {
                        '"' -> inQuotes = !inQuotes
                        ':' -> if (!inQuotes) { colon = i; break }
                    }
                }
                if (colon <= 0) return null
                val head = line.substring(0, colon).split(';')
                val params = head.drop(1).mapNotNull { param ->
                    val eq = param.indexOf('=')
                    if (eq <= 0) null else param.substring(0, eq).uppercase() to param.substring(eq + 1).trim('"')
                }.toMap()
                return ContentLine(head[0].uppercase(), params, line.substring(colon + 1))
            }
        }
    }

    private const val MAX_DESCRIPTION = 2000

    private val WINDOWS_ZONES = mapOf(
        "UTC" to "UTC",
        "Eastern Standard Time" to "America/New_York",
        "Central Standard Time" to "America/Chicago",
        "Mountain Standard Time" to "America/Denver",
        "US Mountain Standard Time" to "America/Phoenix",
        "Pacific Standard Time" to "America/Los_Angeles",
        "Alaskan Standard Time" to "America/Anchorage",
        "Hawaiian Standard Time" to "Pacific/Honolulu",
        "Atlantic Standard Time" to "America/Halifax",
        "GMT Standard Time" to "Europe/London",
        "W. Europe Standard Time" to "Europe/Berlin",
        "Romance Standard Time" to "Europe/Paris",
        "Central Europe Standard Time" to "Europe/Budapest",
        "E. Europe Standard Time" to "Europe/Bucharest",
        "India Standard Time" to "Asia/Kolkata",
        "China Standard Time" to "Asia/Shanghai",
        "Tokyo Standard Time" to "Asia/Tokyo",
        "AUS Eastern Standard Time" to "Australia/Sydney",
    )
}
