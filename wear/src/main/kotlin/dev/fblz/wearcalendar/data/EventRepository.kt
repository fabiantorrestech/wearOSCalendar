package dev.fblz.wearcalendar.data

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.merge
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The one place the UI, tiles and complications read events from. Merges every enabled
 * source, drops events reported twice (watch store + Google; the Google copy wins because it
 * has the better color and description), then removes hidden calendars.
 */
class EventRepository(
    private val sources: List<CalendarSource>,
    private val settings: Settings,
) {
    private val manualReloads = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Events touching any day in [first]..[last], in calendar order. */
    suspend fun eventsBetween(
        first: LocalDate,
        last: LocalDate,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<CalendarEvent> {
        // One extra day each side: all-day events are stored at UTC midnight, which can fall
        // on the neighboring local day.
        val from = first.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val to = last.plusDays(2).atStartOfDay(zone).toInstant().toEpochMilli()
        return load(from, to)
            .filter { it.overlaps(first, last, zone) }
            .sortedWith(eventOrder(zone))
    }

    /** Events per day for [first]..[last]; a multi-day event appears on every day it touches. */
    suspend fun eventsByDay(
        first: LocalDate,
        last: LocalDate,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Map<LocalDate, List<CalendarEvent>> {
        val byDay = HashMap<LocalDate, MutableList<CalendarEvent>>()
        for (event in eventsBetween(first, last, zone)) {
            var day = maxOf(event.startDate(zone), first)
            val end = minOf(event.lastDate(zone), last)
            while (!day.isAfter(end)) {
                byDay.getOrPut(day) { mutableListOf() }.add(event)
                day = day.plusDays(1)
            }
        }
        return byDay
    }

    /** Events not yet over at [nowMillis], up to [horizonDays] ahead, in calendar order. */
    suspend fun upcoming(
        nowMillis: Long,
        horizonDays: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<CalendarEvent> {
        val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        return eventsBetween(today, today.plusDays(horizonDays), zone)
            .filterNot { it.hasEndedBy(nowMillis, zone) }
    }

    /** Finds one occurrence by key; [around] is a day it touches, to keep the lookup small. */
    suspend fun find(key: String, around: LocalDate, zone: ZoneId = ZoneId.systemDefault()): CalendarEvent? =
        eventsBetween(around.minusDays(1), around.plusDays(1), zone).firstOrNull { it.key == key }

    /** All calendars of enabled sources, for Settings. */
    suspend fun calendars(): List<CalendarInfo> =
        enabledSources().flatMap { source -> safely(source.type.name, emptyList()) { source.calendars() } }

    /** Emits when any source or setting changes. Consumers debounce. */
    fun changes(): Flow<Unit> =
        merge(settings.changes, manualReloads, *sources.map { it.changes() }.toTypedArray())

    /** Settings → Refresh: makes every screen, tile and complication reload, even if no data changed. */
    fun requestReload() {
        manualReloads.tryEmit(Unit)
    }

    private suspend fun load(fromMillis: Long, toMillis: Long): List<CalendarEvent> {
        val raw = enabledSources().flatMap { source ->
            safely(source.type.name, emptyList()) { source.events(fromMillis, toMillis) }
        }
        val deduplicated = raw.groupBy { it.dedupKey }.values.map { copies ->
            // The account copy wins: full details, and the watch store only reaches a few days.
            copies.firstOrNull { it.source == SourceType.ACCOUNT } ?: copies.first()
        }
        val hidden = settings.hiddenCalendars()
        return deduplicated.filter { it.calendarKey !in hidden }
    }

    private fun enabledSources(): List<CalendarSource> = sources.filter { settings.isSourceEnabled(it.type) }

    /** A failing source must not blank the whole calendar: log it and use [fallback]. */
    private suspend fun <T> safely(sourceName: String, fallback: T, block: suspend () -> T): T =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Source $sourceName failed", e)
            fallback
        }

    private companion object {
        const val TAG = "WearCalendar"
    }
}
