package dev.fblz.wearcalendar.data.create

import dev.fblz.wearcalendar.data.accounts.NewRemoteEvent
import dev.fblz.wearcalendar.data.accounts.Repeat
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * The New event form's contents. Timed events run from [startDate] [startTime] to [endDate]
 * [endTime]; all-day events cover [startDate]..[endDate], both days included.
 */
data class EventDraft(
    val title: String,
    val notes: String,
    val location: String,
    val allDay: Boolean,
    val startDate: LocalDate,
    val startTime: LocalTime,
    val endDate: LocalDate,
    val endTime: LocalTime,
    val repeat: Repeat = Repeat.NONE,
    /** Null = the calendar's default reminders. Otherwise minutes before the start (accounts only). */
    val reminders: List<Int>? = null,
    /** Google event color id; null = the calendar's color. */
    val colorId: String? = null,
) {
    val start: LocalDateTime get() = startDate.atTime(startTime)
    val end: LocalDateTime get() = endDate.atTime(endTime)

    /** Ends after it starts (all-day: the last day isn't before the first). */
    val endsAfterStart: Boolean get() = if (allDay) !endDate.isBefore(startDate) else end.isAfter(start)

    /** The form needs a title and a sensible end; everything else has a default. */
    val isComplete: Boolean get() = title.isNotBlank() && endsAfterStart

    fun startMillis(zone: ZoneId): Long =
        if (allDay) startDate.atStartOfDay(zone).toInstant().toEpochMilli()
        else start.atZone(zone).toInstant().toEpochMilli()

    fun endMillis(zone: ZoneId): Long =
        if (allDay) endDate.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        else end.atZone(zone).toInstant().toEpochMilli()

    /** A new start that keeps the event's length (the end moves along, as in Google Calendar). */
    fun withStart(date: LocalDate, time: LocalTime): EventDraft {
        val newStart = date.atTime(time)
        return if (allDay) {
            val days = ChronoUnit.DAYS.between(startDate, endDate)
            copy(startDate = date, startTime = time, endDate = date.plusDays(days.coerceAtLeast(0)))
        } else {
            val length = Duration.between(start, end).let { if (it.isNegative) Duration.ZERO else it }
            val newEnd = newStart.plus(length)
            copy(startDate = date, startTime = time, endDate = newEnd.toLocalDate(), endTime = newEnd.toLocalTime())
        }
    }

    /** [clientId]: chosen once per form, so "Push anyway" after a dropped send reuses it. */
    fun toRemote(calendarId: String, zone: ZoneId, clientId: String) = NewRemoteEvent(
        calendarId = calendarId,
        title = title.trim(),
        description = notes.trim().takeIf { it.isNotEmpty() },
        location = location.trim().takeIf { it.isNotEmpty() },
        allDay = allDay,
        startDate = startDate,
        endDate = endDate,
        startMillis = startMillis(zone),
        endMillis = endMillis(zone),
        zone = zone,
        repeat = repeat,
        reminders = reminders,
        colorId = colorId,
        clientId = clientId,
    )

    companion object {
        /** Minutes before a timed event's start, offered on the Reminders screen. */
        val TIMED_REMINDERS = listOf(0, 5, 10, 15, 30, 60, 120, 1440, 2880, 10080)

        /**
         * All-day events start at midnight: 900 = the day before at 9 am, 420 = the day before at
         * 5 pm, 2340 = two days before at 9 am, 9540 = a week before at 9 am.
         */
        val ALL_DAY_REMINDERS = listOf(900, 420, 2340, 9540)

        fun reminderChoices(allDay: Boolean) = if (allDay) ALL_DAY_REMINDERS else TIMED_REMINDERS

        private const val DEFAULT_DURATION_MINUTES = 60L
        private val DEFAULT_START = LocalTime.of(9, 0)

        /** Today: the next full hour (9:00 once that's past 23:00). Other days: 9:00. One hour long. */
        fun forDay(date: LocalDate, now: LocalDateTime): EventDraft {
            val nextHour = now.toLocalTime().withMinute(0).withSecond(0).withNano(0).plusHours(1)
            val startTime = if (date == now.toLocalDate() && nextHour.hour != 0) nextHour else DEFAULT_START
            val end = date.atTime(startTime).plusMinutes(DEFAULT_DURATION_MINUTES)
            return EventDraft(
                title = "",
                notes = "",
                location = "",
                allDay = false,
                startDate = date,
                startTime = startTime,
                endDate = end.toLocalDate(),
                endTime = end.toLocalTime(),
            )
        }
    }
}
