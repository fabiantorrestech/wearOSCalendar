package dev.fblz.wearcalendar.data.ics

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.zone.ZoneOffsetTransitionRule
import kotlin.math.abs

/**
 * Writing iCalendar text for CalDAV (ADR 7, ADR 8): time zone definitions for repeating events,
 * and removing one occurrence from a stored event. The rest of the format is in [IcsParser].
 */
object IcsWriter {
    private val UTC: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
    private val LOCAL: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")
    private val DAY: DateTimeFormatter = DateTimeFormatter.BASIC_ISO_DATE

    fun utc(millis: Long): String = UTC.format(Instant.ofEpochMilli(millis).atOffset(ZoneOffset.UTC))

    fun local(dateTime: LocalDateTime): String = LOCAL.format(dateTime)

    fun day(date: LocalDate): String = DAY.format(date)

    /** "\\", ";", "," and line breaks escaped (RFC 5545 §3.3.11). */
    fun escape(text: String): String =
        text.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace("\r\n", "\\n").replace("\n", "\\n")

    /** Lines joined with CRLF, each folded at 75 characters (continuations start with a space). */
    fun join(lines: List<String>): String = buildString {
        lines.forEach { line ->
            var rest = line
            var first = true
            while (rest.length > FOLD_AT) {
                var take = if (first) FOLD_AT else FOLD_AT - 1
                // Never split an emoji (a surrogate pair) across two lines.
                if (Character.isHighSurrogate(rest[take - 1])) take--
                append(rest, 0, take).append("\r\n ")
                rest = rest.substring(take)
                first = false
            }
            append(rest).append("\r\n")
        }
    }

    /**
     * A VTIMEZONE for [zone], so a repeating event keeps its local time across daylight saving.
     * Built from Java's current rules for the zone: a STANDARD and a DAYLIGHT part with yearly
     * rules, or a single fixed offset for zones without daylight saving.
     */
    fun vtimezone(zone: ZoneId): List<String> {
        val rules = zone.rules
        val lines = mutableListOf("BEGIN:VTIMEZONE", "TZID:${zone.id}")
        val transitions = rules.transitionRules
        if (transitions.size == 2) {
            transitions.forEach { lines += part(it) }
        } else {
            val offset = rules.getOffset(Instant.now())
            lines += listOf(
                "BEGIN:STANDARD",
                "DTSTART:19700101T000000",
                "TZOFFSETFROM:${offset(offset)}",
                "TZOFFSETTO:${offset(offset)}",
                "END:STANDARD",
            )
        }
        lines += "END:VTIMEZONE"
        return lines
    }

    private fun part(rule: ZoneOffsetTransitionRule): List<String> {
        val daylight = rule.offsetAfter != rule.standardOffset
        val name = if (daylight) "DAYLIGHT" else "STANDARD"
        val start = rule.createTransition(1970).dateTimeBefore
        // "Sunday on or after the 8th" = BYDAY=SU with BYMONTHDAY 8..14; "last Sunday" = -7..-1.
        val indicator = rule.dayOfMonthIndicator
        val byRule = when {
            rule.dayOfWeek == null -> "BYMONTHDAY=$indicator"
            indicator > 0 -> "BYDAY=${rule.dayOfWeek.name.take(2)};BYMONTHDAY=${(indicator until indicator + 7).joinToString(",")}"
            else -> "BYDAY=${rule.dayOfWeek.name.take(2)};BYMONTHDAY=${(indicator - 6..indicator).joinToString(",")}"
        }
        return listOf(
            "BEGIN:$name",
            "DTSTART:${local(start)}",
            "RRULE:FREQ=YEARLY;BYMONTH=${rule.month.value};$byRule",
            "TZOFFSETFROM:${offset(rule.offsetBefore)}",
            "TZOFFSETTO:${offset(rule.offsetAfter)}",
            "END:$name",
        )
    }

    /** "-0600", "+0530". */
    private fun offset(offset: ZoneOffset): String {
        val seconds = offset.totalSeconds
        val sign = if (seconds < 0) "-" else "+"
        val minutes = abs(seconds) / 60
        return "%s%02d%02d".format(sign, minutes / 60, minutes % 60)
    }

    /**
     * Removes one occurrence of a repeating event from a stored .ics: drops the changed copy of
     * that occurrence (RECURRENCE-ID) if there is one, and adds an EXDATE to the series. Returns
     * null when no event would be left (the caller deletes the whole resource instead).
     *
     * @param occurrenceKey the occurrence's original start, as [IcsTime.occurrenceKey] gives it.
     */
    fun withoutOccurrence(ics: String, occurrenceKey: String, defaultZone: ZoneId): String? {
        val lines = IcsParser.unfold(ics)
        val output = mutableListOf<String>()
        var block: MutableList<String>? = null
        var depth = 0
        var eventsLeft = 0
        for (line in lines) {
            val content = IcsParser.ContentLine.parse(line)
            val current = block
            when {
                current == null && content?.name == "BEGIN" && content.value == "VEVENT" -> {
                    block = mutableListOf(line)
                    depth = 0
                }
                current == null -> output += line
                content?.name == "BEGIN" -> { depth++; current += line }
                content?.name == "END" && content.value == "VEVENT" && depth == 0 -> {
                    current += line
                    val edited = editEvent(current, occurrenceKey, defaultZone)
                    if (edited != null) {
                        output += edited
                        eventsLeft++
                    }
                    block = null
                }
                content?.name == "END" -> { depth = (depth - 1).coerceAtLeast(0); current += line }
                else -> current += line
            }
        }
        return if (eventsLeft == 0) null else join(output)
    }

    /** One VEVENT's lines: null = drop it (the changed copy of the removed occurrence). */
    private fun editEvent(lines: List<String>, occurrenceKey: String, defaultZone: ZoneId): List<String>? {
        // Top-level properties only (not inside VALARM).
        var depth = 0
        var recurrenceId: IcsParser.ContentLine? = null
        var start: IcsParser.ContentLine? = null
        var startIndex = -1
        lines.forEachIndexed { index, line ->
            if (index == 0 || index == lines.lastIndex) return@forEachIndexed
            val content = IcsParser.ContentLine.parse(line) ?: return@forEachIndexed
            when {
                content.name == "BEGIN" -> depth++
                content.name == "END" -> depth--
                depth == 0 && content.name == "RECURRENCE-ID" -> recurrenceId = content
                depth == 0 && content.name == "DTSTART" -> {
                    start = content
                    startIndex = index
                }
            }
        }
        val id = recurrenceId
        if (id != null) {
            val key = IcsParser.parseValue(id.value, id, defaultZone)?.occurrenceKey()
            return if (key == occurrenceKey) null else lines
        }
        // The series: skip this occurrence. All-day series list dates, timed ones UTC times.
        val startLine = start ?: return lines
        val allDay = IcsParser.parseValue(startLine.value, startLine, defaultZone)?.allDay ?: return lines
        val exdate = if (allDay) {
            "EXDATE;VALUE=DATE:${day(LocalDate.parse(occurrenceKey))}"
        } else {
            "EXDATE:${utc(occurrenceKey.toLong())}"
        }
        // Right after DTSTART: an event's own properties must come before its VALARMs.
        return lines.take(startIndex + 1) + exdate + lines.drop(startIndex + 1)
    }

    private const val FOLD_AT = 75
}
