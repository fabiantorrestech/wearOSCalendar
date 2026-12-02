package dev.fblz.wearcalendar.surfaces

import dev.fblz.wearcalendar.data.CalendarEvent
import java.time.LocalDate

/** One line in an agenda day: an event chip or the "now" line. */
sealed interface AgendaEntry {
    /** [past]: finished already, drawn dimmed. */
    data class Event(val event: CalendarEvent, val past: Boolean) : AgendaEntry

    data object Now : AgendaEntry
}

/** A date with its entries; drawn with the date on the left, entries on the right. */
data class AgendaDay(val date: LocalDate, val entries: List<AgendaEntry>)

/** [hiddenEvents]: events cut off by the event limit (for a "+N more" label). */
data class AgendaPlanResult(val days: List<AgendaDay>, val hiddenEvents: Int)

/**
 * The Google Calendar widget-style agenda shared by the Agenda tile and screen. Today always
 * comes first and holds the "now" line: all-day events and events that have started go above
 * it, events still to come go below. Of today's finished events only the last [keepPast] stay,
 * dimmed, so the line shows where you are in the day. Later days list all their events.
 */
object AgendaPlan {

    /**
     * @param eventsByDay from `EventRepository.eventsByDay`: events per day they touch, in
     *   calendar order (multi-day events appear on each day).
     * @param today the day at [atMillis]; earlier days in [eventsByDay] are ignored.
     * @param maxEvents cap on event chips (the now line doesn't count).
     */
    fun build(
        eventsByDay: Map<LocalDate, List<CalendarEvent>>,
        atMillis: Long,
        today: LocalDate,
        keepPast: Int,
        maxEvents: Int = Int.MAX_VALUE,
    ): AgendaPlanResult {
        val days = mutableListOf(AgendaDay(today, todayEntries(eventsByDay[today].orEmpty(), atMillis, keepPast)))
        eventsByDay.keys.filter { it.isAfter(today) }.sorted().forEach { date ->
            val events = eventsByDay[date].orEmpty()
            if (events.isNotEmpty()) days += AgendaDay(date, events.map { AgendaEntry.Event(it, past = false) })
        }
        return limit(days, maxEvents)
    }

    private fun todayEntries(events: List<CalendarEvent>, atMillis: Long, keepPast: Int): List<AgendaEntry> {
        val (allDay, timed) = events.partition { it.allDay }
        val finished = timed.filter { it.endMillis <= atMillis }.sortedBy { it.endMillis }.takeLast(keepPast)
        val started = timed.filter { it.beginMillis <= atMillis && it.endMillis > atMillis }
        val upcoming = timed.filter { it.beginMillis > atMillis }
        return buildList {
            allDay.forEach { add(AgendaEntry.Event(it, past = false)) }
            finished.forEach { add(AgendaEntry.Event(it, past = true)) }
            started.forEach { add(AgendaEntry.Event(it, past = false)) }
            add(AgendaEntry.Now)
            upcoming.forEach { add(AgendaEntry.Event(it, past = false)) }
        }
    }

    /** Keeps the first [maxEvents] chips in order; days left empty (except today) are dropped. */
    private fun limit(days: List<AgendaDay>, maxEvents: Int): AgendaPlanResult {
        var shown = 0
        var hidden = 0
        val kept = days.mapIndexedNotNull { index, day ->
            val entries = day.entries.filter { entry ->
                when {
                    entry is AgendaEntry.Now -> true
                    shown < maxEvents -> { shown++; true }
                    else -> { hidden++; false }
                }
            }
            day.copy(entries = entries).takeIf { index == 0 || entries.isNotEmpty() }
        }
        return AgendaPlanResult(kept, hidden)
    }
}
