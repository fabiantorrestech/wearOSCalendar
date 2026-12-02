package dev.fblz.wearcalendar.data.accounts

import dev.fblz.wearcalendar.data.CalendarEvent
import dev.fblz.wearcalendar.data.CalendarInfo
import dev.fblz.wearcalendar.data.CalendarSource
import dev.fblz.wearcalendar.data.SourceType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

/** An account event found by its app-wide key, with what's needed to delete it. */
data class LocatedEvent(val account: Account, val calendar: RemoteCalendar, val event: RemoteEvent)

/**
 * Serves every account's events from the local cache ([AccountSync] fills it), with the queue of
 * changes not sent yet laid over it (ADR 8). Never touches the network.
 */
class AccountsSource(
    private val store: AccountStore,
    private val cache: AccountCache,
    private val pending: PendingChanges,
) : CalendarSource {
    override val type = SourceType.ACCOUNT

    override suspend fun events(fromMillis: Long, toMillis: Long): List<CalendarEvent> =
        located().mapNotNull { (account, calendar, event) ->
            event.takeIf { it.endMillis > fromMillis && it.beginMillis < toMillis }?.toCalendarEvent(account, calendar)
        }

    /** The account event behind a [CalendarEvent.key], or null (watch store event, or gone). */
    suspend fun locate(eventKey: String): LocatedEvent? =
        located().firstOrNull { (account, calendar, event) -> eventKey(account, calendar.id, event.id) == eventKey }

    /** Cached events minus queued deletes, plus queued new events (shown as pending). */
    private suspend fun located(): List<LocatedEvent> {
        val queue = pending.changes.value
        val deletes = queue.filterIsInstance<PendingChange.Delete>()
        val creates = queue.filterIsInstance<PendingChange.Create>()
        return store.accounts.value.flatMap { account ->
            val snapshot = cache.read(account.id)
            val calendars = snapshot.calendars.associateBy { it.id }
            val accountDeletes = deletes.filter { it.accountId == account.id }
            val cached = snapshot.eventsByCalendar.flatMap { (calendarId, cachedEvents) ->
                val calendar = calendars[calendarId] ?: return@flatMap emptyList()
                cachedEvents.events
                    .filterNot { event -> accountDeletes.any { it.removes(event) } }
                    .map { LocatedEvent(account, calendar, it) }
            }
            val queued = creates.filter { it.accountId == account.id }.mapNotNull { create ->
                calendars[create.preview.calendarId]?.let { LocatedEvent(account, it, create.preview) }
            }
            cached + queued
        }
    }

    override suspend fun calendars(): List<CalendarInfo> =
        store.accounts.value.flatMap { account ->
            cache.read(account.id).calendars.map {
                CalendarInfo(calendarKey(account, it.id), it.name, it.color, SourceType.ACCOUNT, account = account.name)
            }
        }

    override fun changes(): Flow<Unit> = merge(cache.changes, store.accounts.drop(1).map { }, pending.updates)

    private fun RemoteEvent.toCalendarEvent(account: Account, calendar: RemoteCalendar): CalendarEvent {
        val calendarKey = calendarKey(account, calendar.id)
        return CalendarEvent(
            key = eventKey(account, calendar.id, id),
            source = SourceType.ACCOUNT,
            calendarKey = calendarKey,
            calendarName = calendar.name,
            title = title,
            location = location,
            description = description,
            beginMillis = beginMillis,
            endMillis = endMillis,
            allDay = allDay,
            color = color ?: calendar.color,
            pending = pending,
        )
    }

    companion object {
        /** The app-wide key of one account event occurrence ([CalendarEvent.key]). */
        fun eventKey(account: Account, calendarId: String, eventId: String): String =
            "${calendarKey(account, calendarId)}:$eventId"

        /**
         * Unique per calendar per account; used for hiding calendars and as list keys. The account
         * id is in it because one calendar (holidays, birthdays, a shared calendar) can sit in
         * two accounts. Hidden keys from before accounts ("google:<calendarId>") are rewritten
         * once by [legacyGoogleKey].
         */
        fun calendarKey(account: Account, calendarId: String): String =
            "${account.provider.keyPrefix}:${account.id}:$calendarId"

        /**
         * Maps a pre-accounts hidden key "google:<calendarId>" to [owner]'s key (the oldest Google
         * account, which is the one moved from before accounts). Null for keys already in the
         * per-account form of any of [googleAccounts], so running it again changes nothing.
         */
        fun legacyGoogleKey(key: String, owner: Account, googleAccounts: List<Account>): String? {
            if (!key.startsWith("google:")) return null
            val rest = key.removePrefix("google:")
            if (googleAccounts.any { rest.startsWith("${it.id}:") }) return null
            return calendarKey(owner, rest)
        }
    }
}
