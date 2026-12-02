package dev.fblz.wearcalendar.data.accounts

import java.time.LocalDate
import java.time.ZoneId

/** The kinds of accounts the app can sign in to (ADR 5). */
enum class Provider(val label: String, val keyPrefix: String) {
    GOOGLE("Google", "google"),
    MICROSOFT("Microsoft", "ms"),
    CALDAV("CalDAV", "caldav"),
    ICS("Calendar link", "ics");

    /** Reminders one new event can carry: Microsoft has a single reminder per event. */
    val maxReminders: Int get() = if (this == MICROSOFT) 1 else 5

    /** Only Google has per-event colors (its 11 event colors). */
    val hasEventColors: Boolean get() = this == GOOGLE
}

/** How a new event repeats. Kept to what Google, Microsoft and CalDAV all express the same way. */
enum class Repeat {
    NONE, DAILY, WEEKDAYS, WEEKLY, MONTHLY, YEARLY;

    /** The iCalendar RRULE value for an event starting on [start] (Google and CalDAV); null = no repeat. */
    fun rrule(start: LocalDate): String? = when (this) {
        NONE -> null
        DAILY -> "FREQ=DAILY"
        WEEKDAYS -> "FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR"
        WEEKLY -> "FREQ=WEEKLY;BYDAY=${start.dayOfWeek.name.take(2)}"
        MONTHLY -> "FREQ=MONTHLY;BYMONTHDAY=${start.dayOfMonth}"
        YEARLY -> "FREQ=YEARLY;BYMONTH=${start.monthValue};BYMONTHDAY=${start.dayOfMonth}"
    }
}

/** A signed-in account. Its secrets (tokens, password, link) live in [AccountStore], not here. */
data class Account(
    val id: String,
    val provider: Provider,
    /** Email, Apple ID or link title: shown in Settings and above the account's calendars. */
    val name: String,
    /** CalDAV server address as the user typed it; null for other providers. */
    val server: String? = null,
)

/** A calendar inside an account. */
data class RemoteCalendar(
    val id: String,
    val name: String,
    val color: Int,
    /** Checked in the provider's own app; used as the default visibility. */
    val selected: Boolean,
    /** New events can go here. */
    val canWrite: Boolean,
    /** The account's main calendar; preferred for new events. */
    val primary: Boolean,
    /** A token that changes whenever the calendar's events change (CalDAV ctag), if the provider has one. */
    val version: String? = null,
)

/** One expanded occurrence, already in the app's time convention (see CalendarEvent). */
data class RemoteEvent(
    val id: String,
    val calendarId: String,
    val title: String,
    val location: String?,
    val description: String?,
    val beginMillis: Long,
    val endMillis: Long,
    val allDay: Boolean,
    /** Null = use the calendar's color. */
    val color: Int?,
    /**
     * The repeating series this occurrence belongs to: Google `recurringEventId`, Microsoft
     * `seriesMasterId`, the iCalendar UID for CalDAV. Null = a single event (or not known yet).
     */
    val seriesId: String? = null,
    /** CalDAV: the .ics resource holding the event, and its ETag. Needed to delete it. */
    val resourceUrl: String? = null,
    val resourceEtag: String? = null,
    /** CalDAV: this occurrence's original start (IcsTime.occurrenceKey), for an EXDATE. */
    val occurrenceKey: String? = null,
    /** Made on the watch and waiting in the queue, not on the server yet (ADR 8). Never cached. */
    val pending: Boolean = false,
)

/** Result of a conditional events request. */
sealed interface EventsResult {
    data object NotModified : EventsResult
    data class Fresh(val events: List<RemoteEvent>, val etag: String?) : EventsResult
}

/**
 * A new event as the user filled it in. Timed: [startMillis]..[endMillis] (and [startDate] is the
 * local start day). All-day: [startDate]..[endDate], both days included.
 */
data class NewRemoteEvent(
    val calendarId: String,
    val title: String,
    val description: String?,
    val location: String?,
    val allDay: Boolean,
    val startDate: LocalDate,
    val endDate: LocalDate,
    val startMillis: Long,
    val endMillis: Long,
    val zone: ZoneId,
    val repeat: Repeat,
    /** Null = the calendar's default reminders. Otherwise minutes before the start; empty = none. */
    val reminders: List<Int>?,
    /** Google event color id ("1".."11"); null = the calendar's color. */
    val colorId: String?,
    /**
     * Chosen once per new event (lowercase hex, 32 characters) and sent as its id, so sending
     * it again after a timeout finds the first copy instead of making a second one (ADR 8).
     */
    val clientId: String,
)

/**
 * A change that can never succeed as it is (e.g. stored event data we can't edit). Not an
 * IOException on purpose: the queue drops it instead of retrying forever (ADR 8).
 */
class PermanentChangeException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * One provider's calendar API. Calls block on the network: run them on Dispatchers.IO.
 * Implementations handle their own sign-in (token refresh, passwords) through [AccountStore].
 * Errors are [java.io.IOException]s; an `HttpException` with code 401/403 means the sign-in
 * no longer works.
 */
interface ProviderClient {
    fun calendars(account: Account): List<RemoteCalendar>

    /**
     * Every occurrence (repeats expanded) in [fromMillis, toMillis). With [etag] from the last
     * fetch, the provider may answer [EventsResult.NotModified].
     */
    fun events(account: Account, calendar: RemoteCalendar, fromMillis: Long, toMillis: Long, etag: String?): EventsResult

    /** Creates [event] and returns it as stored (for a repeating event: its first occurrence). Read-only providers throw. */
    fun createEvent(account: Account, event: NewRemoteEvent): RemoteEvent

    /**
     * Deletes [event], or with [wholeSeries] every occurrence of its series. An event that is
     * already gone on the server counts as deleted. Read-only providers throw.
     */
    fun deleteEvent(account: Account, event: RemoteEvent, wholeSeries: Boolean)
}
