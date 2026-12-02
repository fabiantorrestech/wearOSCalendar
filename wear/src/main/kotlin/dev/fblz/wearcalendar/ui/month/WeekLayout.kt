package dev.fblz.wearcalendar.ui.month

import dev.fblz.wearcalendar.data.CalendarEvent
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** One colored bar in a week row: [event] drawn in [lane] across columns [startColumn]..[endColumn]. */
data class WeekBar(val event: CalendarEvent, val lane: Int, val startColumn: Int, val endColumn: Int)

/** Bars to draw for one week, plus how many events per column didn't fit. */
class WeekBars(val bars: List<WeekBar>, val hiddenPerColumn: IntArray)

/**
 * Lays out event bars for one week row, Google-Calendar style: a multi-day event is one bar
 * across its days and keeps the same lane, so bars line up. Longer events get the top lanes.
 * Pure function: no Android or Compose code.
 *
 * @param days the 7 dates of the row; null for cells outside the month (left empty).
 */
fun layoutWeek(
    days: List<LocalDate?>,
    eventsByDay: Map<LocalDate, List<CalendarEvent>>,
    maxLanes: Int,
    zone: ZoneId,
): WeekBars {
    val columnOf = days.withIndex().filter { it.value != null }.associate { it.value!! to it.index }
    val firstColumn = columnOf.values.minOrNull() ?: return WeekBars(emptyList(), IntArray(7))
    val lastColumn = columnOf.values.max()
    val rowStart = days[firstColumn]!!
    val rowEnd = days[lastColumn]!!

    val events = columnOf.keys.flatMap { eventsByDay[it].orEmpty() }.distinctBy { it.key }
    val spans = events.map { event ->
        val start = maxOf(event.startDate(zone), rowStart)
        val end = minOf(event.lastDate(zone), rowEnd)
        Triple(event, columnOf.getValue(start), columnOf.getValue(end))
    }.sortedWith(
        compareByDescending<Triple<CalendarEvent, Int, Int>> { it.third - it.second }
            .thenByDescending { it.first.allDay }
            .thenBy { it.first.beginMillis }
    )

    val occupied = Array(maxLanes) { BooleanArray(7) }
    val hidden = IntArray(7)
    val bars = mutableListOf<WeekBar>()
    for ((event, start, end) in spans) {
        val lane = (0 until maxLanes).firstOrNull { lane -> (start..end).none { occupied[lane][it] } }
        if (lane == null) {
            for (column in start..end) hidden[column]++
        } else {
            for (column in start..end) occupied[lane][column] = true
            bars += WeekBar(event, lane, start, end)
        }
    }
    return WeekBars(bars, hidden)
}

/** The 7 dates of the week containing [anyDay], starting on [weekStart]. */
fun weekOf(anyDay: LocalDate, weekStart: java.time.DayOfWeek): List<LocalDate> {
    val offset = (anyDay.dayOfWeek.value - weekStart.value + 7) % 7
    val first = anyDay.minusDays(offset.toLong())
    return (0L until 7L).map { first.plusDays(it) }
}

/** Number of week rows a month needs with the given week start. */
fun weeksInMonth(firstOfMonth: LocalDate, weekStart: java.time.DayOfWeek): Int {
    val firstRowStart = weekOf(firstOfMonth, weekStart).first()
    val lastDay = firstOfMonth.withDayOfMonth(firstOfMonth.lengthOfMonth())
    return (ChronoUnit.DAYS.between(firstRowStart, lastDay) / 7 + 1).toInt()
}
