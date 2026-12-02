package dev.fblz.wearcalendar.data

import kotlinx.coroutines.flow.Flow

/**
 * One place events come from (ADR 2). New sources (ICS, CalDAV, Outlook) only add an
 * implementation; [EventRepository] merges them.
 */
interface CalendarSource {
    val type: SourceType

    /** Events overlapping [fromMillis, toMillis). May return a little extra; callers filter by day. */
    suspend fun events(fromMillis: Long, toMillis: Long): List<CalendarEvent>

    /** Calendars this source knows about, for the show/hide toggles in Settings. */
    suspend fun calendars(): List<CalendarInfo>

    /** Emits whenever this source's data may have changed. */
    fun changes(): Flow<Unit>
}
