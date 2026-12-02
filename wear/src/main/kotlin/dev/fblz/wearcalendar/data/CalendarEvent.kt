package dev.fblz.wearcalendar.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Where an event came from. Each source is one [CalendarSource] implementation: the watch's own
 * store, or the signed-in accounts (Google, Microsoft, CalDAV, ICS; ADR 5).
 */
enum class SourceType { WEAR_STORE, ACCOUNT }

/**
 * One occurrence of a calendar event (repeating events are already expanded by the source).
 *
 * Time convention (same as Android's CalendarContract): timed events use real instants;
 * all-day events start at UTC midnight of their first day and end at UTC midnight after
 * their last day (exclusive). [startDate] / [lastDate] hide that difference.
 */
data class CalendarEvent(
    /** Unique across all sources, stable for one occurrence. */
    val key: String,
    val source: SourceType,
    /** Unique across all sources, e.g. "wear:3" or "google:me@example.com" (see AccountsSource.calendarKey). */
    val calendarKey: String,
    val calendarName: String,
    val title: String,
    val location: String?,
    val description: String?,
    val beginMillis: Long,
    val endMillis: Long,
    val allDay: Boolean,
    /** ARGB color of the event (its own color, else its calendar's). */
    val color: Int,
    /** Made on the watch and not sent to the server yet (ADR 8). */
    val pending: Boolean = false,
) {
    /** Same event reported by two sources (watch store + an account, or two accounts) gets the same value. */
    val dedupKey: String get() = "$title|$beginMillis|$endMillis|$allDay"

    fun startDate(zone: ZoneId): LocalDate = dateOf(beginMillis, zone)

    /** Last day the event touches (inclusive). */
    fun lastDate(zone: ZoneId): LocalDate {
        val lastInstant = if (endMillis > beginMillis) endMillis - 1 else beginMillis
        return dateOf(lastInstant, zone)
    }

    fun overlaps(first: LocalDate, last: LocalDate, zone: ZoneId): Boolean =
        !startDate(zone).isAfter(last) && !lastDate(zone).isBefore(first)

    /** Start in local time; all-day events start at local midnight of their first day. */
    fun localStartMillis(zone: ZoneId): Long =
        if (allDay) startDate(zone).atStartOfDay(zone).toInstant().toEpochMilli() else beginMillis

    /** End in local time; all-day events end at local midnight after their last day. */
    fun localEndMillis(zone: ZoneId): Long =
        if (allDay) lastDate(zone).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() else endMillis

    fun hasEndedBy(nowMillis: Long, zone: ZoneId): Boolean = localEndMillis(zone) <= nowMillis

    fun isOngoingAt(nowMillis: Long): Boolean = !allDay && beginMillis <= nowMillis && nowMillis < endMillis

    private fun dateOf(millis: Long, zone: ZoneId): LocalDate =
        Instant.ofEpochMilli(millis).atZone(if (allDay) ZoneOffset.UTC else zone).toLocalDate()
}

/** Calendar-like ordering: day, then all-day before timed, then start time, then title. */
fun eventOrder(zone: ZoneId): Comparator<CalendarEvent> =
    compareBy<CalendarEvent>({ it.startDate(zone) }, { !it.allDay }, { it.beginMillis }, { it.title })

/** A calendar the user can show or hide in Settings. */
data class CalendarInfo(
    val key: String,
    val name: String,
    val color: Int,
    val source: SourceType,
    /** Account that owns it, if the source knows (shown under the name). */
    val account: String?,
)
