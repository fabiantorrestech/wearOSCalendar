package dev.fblz.wearcalendar.data.ics

import android.util.Log
import dev.fblz.wearcalendar.data.accounts.RemoteEvent
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/**
 * Expands iCalendar events into the occurrences inside a window (ADR 7). Handles the rules
 * calendars use in practice: FREQ=DAILY/WEEKLY/MONTHLY/YEARLY with INTERVAL, COUNT, UNTIL,
 * BYDAY (with ordinals like 2MO or -1FR), BYMONTHDAY and BYMONTH, plus RDATE, EXDATE and changed
 * single occurrences (RECURRENCE-ID). Rarer rules (BYSETPOS, BYWEEKNO, hourly…) show the first
 * occurrence only.
 */
object Recurrence {
    private const val TAG = "WearCalendar"
    /** Safety stop for runaway rules: periods walked from DTSTART. */
    private const val MAX_PERIODS = 6000

    /** All occurrences of [events] (one calendar's VEVENTs) overlapping [fromMillis, toMillis). */
    fun expand(events: List<IcsEvent>, calendarId: String, fromMillis: Long, toMillis: Long): List<RemoteEvent> {
        val result = mutableListOf<RemoteEvent>()
        events.groupBy { it.uid }.forEach { (uid, sameUid) ->
            val master = sameUid.firstOrNull { it.recurrenceId == null }
            val overrides = sameUid.filter { it.recurrenceId != null }.associateBy { it.recurrenceId!!.occurrenceKey() }
            // Series id (for deleting one occurrence or all): only for events that repeat.
            val seriesId = uid.takeIf { overrides.isNotEmpty() || master?.rrule != null || master?.rdates?.isNotEmpty() == true }
            fun add(event: IcsEvent, start: IcsTime, originalKey: String) {
                val occurrence = toRemote(event, start, calendarId).copy(seriesId = seriesId, occurrenceKey = originalKey)
                if (occurrence.endMillis > fromMillis && occurrence.beginMillis < toMillis) result += occurrence
            }
            if (master != null) {
                val handled = mutableSetOf<String>()
                for (start in occurrenceStarts(master, fromMillis, toMillis)) {
                    val key = start.occurrenceKey()
                    handled += key
                    val override = overrides[key]
                    if (override?.cancelled == true || (override == null && master.cancelled)) continue
                    if (override != null) add(override, override.start, key) else add(master, start, key)
                }
                // Occurrences moved in from outside the generated set.
                overrides.filterKeys { it !in handled }.forEach { (key, moved) ->
                    if (!moved.cancelled) add(moved, moved.start, key)
                }
            } else {
                // Only changed occurrences of a series we don't have: show them as they are.
                overrides.forEach { (key, moved) -> if (!moved.cancelled) add(moved, moved.start, key) }
            }
        }
        return result
    }

    /** Start of every occurrence up to [toMillis] (earlier ones are filtered by the caller). */
    private fun occurrenceStarts(event: IcsEvent, fromMillis: Long, toMillis: Long): List<IcsTime> {
        val excluded = event.exdates.map { it.occurrenceKey() }.toSet()
        val starts = (generate(event, fromMillis, toMillis) + event.rdates)
            .distinctBy { it.occurrenceKey() }
            .filter { it.occurrenceKey() !in excluded }
        return starts.sortedBy { it.toZoned().toInstant() }
    }

    private fun generate(event: IcsEvent, fromMillis: Long, toMillis: Long): List<IcsTime> {
        val rule = event.rrule?.let(::parseRule) ?: return listOf(event.start)
        if (!rule.supported) {
            Log.i(TAG, "Unsupported repeat rule, showing the first occurrence: ${event.rrule}")
            return listOf(event.start)
        }
        val startDate = event.start.date
        val windowEnd = java.time.Instant.ofEpochMilli(toMillis)
        val result = mutableListOf<IcsTime>()
        var emitted = 0
        val firstPeriod = if (rule.count == null) periodsBefore(rule, startDate, fromMillis) else 0
        for (period in firstPeriod until firstPeriod + MAX_PERIODS) {
            val candidates = candidatesFor(rule, startDate, period) ?: break
            for (date in candidates.sorted()) {
                if (date.isBefore(startDate)) continue
                val occurrence = event.start.copy(date = date)
                val instant = occurrence.toZoned().toInstant()
                if (rule.until != null && isAfterUntil(occurrence, rule.until)) return result
                if (instant.isAfter(windowEnd)) return result
                result += occurrence
                emitted++
                if (rule.count != null && emitted >= rule.count) return result
            }
        }
        return result
    }

    /**
     * Whole periods that end before the window starts, minus one for safety. Only safe without
     * COUNT (COUNT needs every occurrence from DTSTART counted). Keeps old daily series fast.
     */
    private fun periodsBefore(rule: Rule, start: LocalDate, fromMillis: Long): Int {
        val windowStart = java.time.Instant.ofEpochMilli(fromMillis).atZone(ZoneOffset.UTC).toLocalDate()
        if (!windowStart.isAfter(start)) return 0
        val units = when (rule.freq) {
            "DAILY" -> ChronoUnit.DAYS.between(start, windowStart)
            "WEEKLY" -> ChronoUnit.WEEKS.between(start, windowStart)
            "MONTHLY" -> ChronoUnit.MONTHS.between(start, windowStart)
            "YEARLY" -> ChronoUnit.YEARS.between(start, windowStart)
            else -> 0L
        }
        return (units / rule.interval - 1).coerceIn(0L, Int.MAX_VALUE.toLong() - MAX_PERIODS).toInt()
    }

    private fun isAfterUntil(occurrence: IcsTime, until: IcsTime): Boolean =
        if (until.allDay) occurrence.date.isAfter(until.date)
        else occurrence.toZoned().toInstant().isAfter(until.toZoned().toInstant())

    /** Dates of period number [period] (period 0 holds DTSTART); null = stop. */
    private fun candidatesFor(rule: Rule, start: LocalDate, period: Int): List<LocalDate>? {
        val step = period.toLong() * rule.interval
        return when (rule.freq) {
            "DAILY" -> listOf(start.plusDays(step)).filter { rule.matchesFilters(it) }
            "WEEKLY" -> {
                val weekStart = start.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusWeeks(step)
                val days = rule.byDay.map { it.second }.ifEmpty { listOf(start.dayOfWeek) }
                days.map { weekStart.with(TemporalAdjusters.nextOrSame(it)) }.filter { rule.byMonth.isEmpty() || it.monthValue in rule.byMonth }
            }
            "MONTHLY" -> {
                val month = YearMonth.from(start).plusMonths(step)
                if (rule.byMonth.isNotEmpty() && month.monthValue !in rule.byMonth) emptyList() else monthDays(rule, month, start)
            }
            "YEARLY" -> {
                val year = start.year + step.toInt()
                val months = rule.byMonth.ifEmpty { listOf(start.monthValue) }
                months.flatMap { monthDays(rule, YearMonth.of(year, it), start) }
            }
            else -> null
        }
    }

    /** BYMONTHDAY / BYDAY inside one month, else DTSTART's day (months without it are skipped). */
    private fun monthDays(rule: Rule, month: YearMonth, start: LocalDate): List<LocalDate> {
        if (rule.byMonthDay.isNotEmpty()) {
            return rule.byMonthDay.mapNotNull { day ->
                val dayOfMonth = if (day > 0) day else month.lengthOfMonth() + day + 1
                if (dayOfMonth in 1..month.lengthOfMonth()) month.atDay(dayOfMonth) else null
            }.filter { date -> rule.byDay.isEmpty() || rule.byDay.any { it.second == date.dayOfWeek } }
        }
        if (rule.byDay.isNotEmpty()) {
            return rule.byDay.flatMap { (ordinal, dayOfWeek) ->
                val all = generateSequence(month.atDay(1).with(TemporalAdjusters.nextOrSame(dayOfWeek))) { it.plusWeeks(1) }
                    .takeWhile { it.month == month.month }
                    .toList()
                when {
                    ordinal == null -> all
                    ordinal > 0 -> listOfNotNull(all.getOrNull(ordinal - 1))
                    else -> listOfNotNull(all.getOrNull(all.size + ordinal))
                }
            }
        }
        return if (start.dayOfMonth <= month.lengthOfMonth()) listOf(month.atDay(start.dayOfMonth)) else emptyList()
    }

    private fun toRemote(event: IcsEvent, start: IcsTime, calendarId: String): RemoteEvent {
        val length = lengthOf(event)
        val beginMillis: Long
        val endMillis: Long
        if (start.allDay) {
            // App convention: all-day = UTC midnights, end exclusive.
            val days = maxOf(1L, length.toDays())
            beginMillis = start.date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            endMillis = start.date.plusDays(days).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        } else {
            beginMillis = start.toZoned().toInstant().toEpochMilli()
            endMillis = beginMillis + length.toMillis()
        }
        return RemoteEvent(
            id = "${event.uid}@${start.occurrenceKey()}",
            calendarId = calendarId,
            title = event.summary,
            location = event.location,
            description = event.description,
            beginMillis = beginMillis,
            endMillis = maxOf(endMillis, beginMillis),
            allDay = start.allDay,
            color = null,
        )
    }

    /** DTEND − DTSTART, else DURATION, else one day (all-day) or zero (timed). */
    private fun lengthOf(event: IcsEvent): Duration {
        val end = event.end
        return when {
            end != null && event.start.allDay -> Duration.ofDays(ChronoUnit.DAYS.between(event.start.date, end.date))
            end != null -> Duration.between(event.start.toZoned(), end.toZoned())
            event.duration != null -> event.duration
            event.start.allDay -> Duration.ofDays(1)
            else -> Duration.ZERO
        }.let { if (it.isNegative) Duration.ZERO else it }
    }

    private class Rule(
        val freq: String,
        val interval: Int,
        val count: Int?,
        val until: IcsTime?,
        /** (ordinal or null, weekday): "2MO" = second Monday, "-1FR" = last Friday. */
        val byDay: List<Pair<Int?, DayOfWeek>>,
        val byMonthDay: List<Int>,
        val byMonth: List<Int>,
        val supported: Boolean,
    ) {
        fun matchesFilters(date: LocalDate): Boolean =
            (byMonth.isEmpty() || date.monthValue in byMonth) &&
                (byMonthDay.isEmpty() || date.dayOfMonth in byMonthDay) &&
                (byDay.isEmpty() || byDay.any { it.second == date.dayOfWeek })
    }

    private fun parseRule(text: String): Rule? {
        val parts = text.split(';').mapNotNull { part ->
            val eq = part.indexOf('=')
            if (eq <= 0) null else part.substring(0, eq).uppercase() to part.substring(eq + 1)
        }.toMap()
        val freq = parts["FREQ"]?.uppercase() ?: return null
        val unsupportedParts = setOf("BYSETPOS", "BYWEEKNO", "BYYEARDAY", "BYHOUR", "BYMINUTE", "BYSECOND")
        val byDay = parts["BYDAY"]?.split(',')?.mapNotNull(::parseByDay).orEmpty()
        val yearlyOrdinalWithoutMonth = freq == "YEARLY" && parts["BYMONTH"] == null && byDay.any { it.first != null }
        return Rule(
            freq = freq,
            interval = parts["INTERVAL"]?.toIntOrNull()?.coerceAtLeast(1) ?: 1,
            count = parts["COUNT"]?.toIntOrNull(),
            until = parts["UNTIL"]?.let { IcsParser.parseValue(it, null, ZoneOffset.UTC) },
            byDay = byDay,
            byMonthDay = parts["BYMONTHDAY"]?.split(',')?.mapNotNull { it.toIntOrNull() }.orEmpty(),
            byMonth = parts["BYMONTH"]?.split(',')?.mapNotNull { it.toIntOrNull() }.orEmpty(),
            supported = freq in setOf("DAILY", "WEEKLY", "MONTHLY", "YEARLY") &&
                parts.keys.none { it in unsupportedParts } && !yearlyOrdinalWithoutMonth,
        )
    }

    private fun parseByDay(text: String): Pair<Int?, DayOfWeek>? {
        val match = Regex("^([+-]?\\d{1,2})?(MO|TU|WE|TH|FR|SA|SU)$").find(text.trim().uppercase()) ?: return null
        val day = when (match.groupValues[2]) {
            "MO" -> DayOfWeek.MONDAY
            "TU" -> DayOfWeek.TUESDAY
            "WE" -> DayOfWeek.WEDNESDAY
            "TH" -> DayOfWeek.THURSDAY
            "FR" -> DayOfWeek.FRIDAY
            "SA" -> DayOfWeek.SATURDAY
            else -> DayOfWeek.SUNDAY
        }
        return match.groupValues[1].takeIf { it.isNotEmpty() }?.toIntOrNull() to day
    }
}
