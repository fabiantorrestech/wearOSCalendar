package dev.fblz.wearcalendar.surfaces

import android.content.Context
import dev.fblz.wearcalendar.appGraph
import dev.fblz.wearcalendar.data.CalendarEvent
import java.time.Instant
import java.time.ZoneId

/**
 * What tiles and complications show, and when it changes. Each surface is built as a
 * timeline: one layout per stretch of time between [boundaries], so the watch swaps content
 * at an event's start and end by itself, without waking the app.
 */
object Upcoming {
    /** Timed events starting within this window get a live "In N min" countdown. */
    const val COUNTDOWN_WINDOW_MILLIS = 60 * 60_000L

    private const val HORIZON_DAYS = 7L
    private const val TIMELINE_HORIZON_MILLIS = 24 * 60 * 60_000L
    /**
     * 11 boundaries = at most 12 timeline entries. The Pixel Watch 3 draws a black tile for
     * a 24-entry timeline (AI_Agents_Hub "Wear OS - Pixel Watch Fixes & Gotchas"); later
     * changes arrive with the tile's freshness refresh.
     */
    private const val MAX_BOUNDARIES = 11

    /** Events not over yet, for the next week, in calendar order. */
    suspend fun load(context: Context, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): List<CalendarEvent> =
        context.appGraph.repository.upcoming(nowMillis, HORIZON_DAYS, zone)

    /** The event to feature at [atMillis]: the one in progress, else the next timed one. */
    fun focusAt(events: List<CalendarEvent>, atMillis: Long): CalendarEvent? =
        events.filter { !it.allDay && it.endMillis > atMillis }.minByOrNull { it.beginMillis }

    /** Events still to show in a list at [atMillis] (all-day events last the whole day). */
    fun remainingAt(events: List<CalendarEvent>, atMillis: Long, zone: ZoneId): List<CalendarEvent> =
        events.filterNot { it.hasEndedBy(atMillis, zone) }

    /**
     * Times after [nowMillis] (next 24 h) when something on screen changes: an event starts or
     * ends, a countdown begins ([withCountdown]), or the day rolls over.
     */
    fun boundaries(
        events: List<CalendarEvent>,
        nowMillis: Long,
        zone: ZoneId,
        withCountdown: Boolean = true,
    ): List<Long> {
        val limit = nowMillis + TIMELINE_HORIZON_MILLIS
        val times = sortedSetOf<Long>()
        events.filterNot { it.allDay }.forEach { event ->
            if (withCountdown) times += event.beginMillis - COUNTDOWN_WINDOW_MILLIS
            times += event.beginMillis
            times += event.endMillis
        }
        events.filter { it.allDay }.forEach { times += it.localEndMillis(zone) }
        times += nextMidnight(nowMillis, zone)
        return times.filter { it in (nowMillis + 1)..limit }.take(MAX_BOUNDARIES)
    }

    fun nextMidnight(nowMillis: Long, zone: ZoneId): Long =
        Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate().plusDays(1)
            .atStartOfDay(zone).toInstant().toEpochMilli()
}
