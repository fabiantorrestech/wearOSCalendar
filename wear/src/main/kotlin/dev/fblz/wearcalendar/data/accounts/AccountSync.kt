package dev.fblz.wearcalendar.data.accounts

import android.util.Log
import dev.fblz.wearcalendar.data.Settings
import dev.fblz.wearcalendar.data.net.HttpException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId

sealed interface SyncOutcome {
    data class Success(val eventCount: Int) : SyncOutcome
    data object NoAccounts : SyncOutcome
    /** At least one account failed (network, server, sign-in); worth retrying later. */
    data class Failed(val message: String) : SyncOutcome
}

/** A calendar new events can go to, with the account it belongs to. */
data class WritableCalendar(val account: Account, val calendar: RemoteCalendar) {
    /** Stable id for "last used calendar" (Settings). */
    val id: String get() = "${account.id}|${calendar.id}"
}

/**
 * Pulls every account into [AccountCache]: last month through three months ahead. The window
 * moves only once a month, so most syncs send each calendar's ETag (or compare its version)
 * and skip unchanged calendars.
 */
class AccountSync(
    private val store: AccountStore,
    private val cache: AccountCache,
    private val clients: Map<Provider, ProviderClient>,
    private val settings: Settings,
    /** Extra per-provider "may add events" check (Google scopes). */
    private val canCreateIn: (Account) -> Boolean,
) {
    private val lock = Mutex()
    private val _errors = MutableStateFlow<Map<String, String>>(emptyMap())

    /** Account id → message of its last failed sync. Shown in Settings. */
    val errors: StateFlow<Map<String, String>> = _errors.asStateFlow()

    suspend fun syncAll(): SyncOutcome {
        val accounts = store.accounts.value
        if (accounts.isEmpty()) return SyncOutcome.NoAccounts
        var count = 0
        val failures = mutableListOf<String>()
        accounts.forEach { account ->
            when (val outcome = sync(account)) {
                is SyncOutcome.Success -> count += outcome.eventCount
                is SyncOutcome.Failed -> failures += "${account.name}: ${outcome.message}"
                SyncOutcome.NoAccounts -> Unit
            }
        }
        return if (failures.isEmpty()) SyncOutcome.Success(count) else SyncOutcome.Failed(failures.joinToString("; "))
    }

    suspend fun sync(account: Account): SyncOutcome = lock.withLock {
        withContext(Dispatchers.IO) {
            val outcome = try {
                syncWith(account)
            } catch (e: IOException) {
                Log.w(TAG, "${account.provider.label} sync failed", e)
                SyncOutcome.Failed(friendly(e))
            } catch (e: JSONException) {
                Log.w(TAG, "${account.provider.label} sent unexpected data", e)
                SyncOutcome.Failed("Unexpected answer from ${account.provider.label}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Feeds are untrusted input (odd dates, huge intervals, keystore trouble): one
                // account failing must not stop the others or crash Refresh.
                Log.w(TAG, "${account.provider.label} sync broke", e)
                SyncOutcome.Failed("Unexpected data from ${account.provider.label}")
            }
            _errors.update { errors ->
                if (outcome is SyncOutcome.Failed) errors + (account.id to outcome.message) else errors - account.id
            }
            Log.i(TAG, "${account.provider.label} sync: $outcome")
            outcome
        }
    }

    /** When the last good sync of any account finished; 0 = never. */
    suspend fun lastSyncedAtMillis(): Long = store.accounts.value.maxOfOrNull { cache.read(it.id).syncedAtMillis } ?: 0L

    suspend fun lastSyncedAtMillis(account: Account): Long = cache.read(account.id).syncedAtMillis

    /** Calendars new events can go to, every account's main calendar first. From the last sync. */
    suspend fun writableCalendars(): List<WritableCalendar> =
        store.accounts.value
            .filter { canCreateIn(it) }
            .flatMap { account ->
                cache.read(account.id).calendars.filter { it.canWrite }.map { WritableCalendar(account, it) }
            }
            .sortedByDescending { it.calendar.primary }

    /**
     * Saves [event] to the account, then adds it to the cache right away so the month view and
     * tiles show it before the next sync. Throws [IOException] on failure.
     */
    suspend fun createEvent(account: Account, event: NewRemoteEvent): RemoteEvent = withContext(Dispatchers.IO) {
        val created = client(account).createEvent(account, event)
        lock.withLock {
            val snapshot = cache.read(account.id)
            val before = snapshot.eventsByCalendar[event.calendarId] ?: CachedCalendarEvents(null, emptyList())
            // Dropping the ETag makes the next sync fetch the calendar fresh instead of a stale 304.
            val updated = CachedCalendarEvents(etag = null, events = before.events + created)
            cache.write(account.id, snapshot.copy(eventsByCalendar = snapshot.eventsByCalendar + (event.calendarId to updated)))
        }
        Log.i(TAG, "Created a ${account.provider.label} event")
        created
    }

    /**
     * Deletes [event] (or its whole series) on the server, then drops it from the cache right
     * away so the app and tiles stop showing it before the next sync. Throws [IOException].
     */
    suspend fun deleteEvent(account: Account, event: RemoteEvent, wholeSeries: Boolean) = withContext(Dispatchers.IO) {
        client(account).deleteEvent(account, event, wholeSeries)
        lock.withLock {
            val snapshot = cache.read(account.id)
            val before = snapshot.eventsByCalendar[event.calendarId] ?: return@withLock
            val updated = CachedCalendarEvents(etag = null, events = before.events.filterNot { it.isRemovedBy(event, wholeSeries) })
            cache.write(account.id, snapshot.copy(eventsByCalendar = snapshot.eventsByCalendar + (event.calendarId to updated)))
        }
        Log.i(TAG, "Deleted a ${account.provider.label} event${if (wholeSeries) " series" else ""}")
    }

    /** After the account is removed: drops its cache and error. */
    suspend fun forget(account: Account) {
        cache.delete(account.id)
        _errors.update { it - account.id }
    }

    private suspend fun syncWith(account: Account): SyncOutcome {
        val client = client(account)
        val previous = cache.read(account.id)
        val calendars = client.calendars(account)

        val zone = ZoneId.systemDefault()
        val thisMonth = LocalDate.now(zone).withDayOfMonth(1)
        val fromMillis = thisMonth.minusMonths(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val toMillis = thisMonth.plusMonths(4).atStartOfDay(zone).toInstant().toEpochMilli()
        val sameWindow = previous.windowFromMillis == fromMillis && previous.windowToMillis == toMillis

        val eventsByCalendar = calendars.associate { calendar ->
            val before = previous.eventsByCalendar[calendar.id]
            val etag = if (sameWindow) before?.etag else null
            val updated = try {
                when (val result = client.events(account, calendar, fromMillis, toMillis, etag)) {
                    EventsResult.NotModified -> before ?: CachedCalendarEvents(null, emptyList())
                    is EventsResult.Fresh -> CachedCalendarEvents(result.etag, result.events)
                }
            } catch (e: HttpException) {
                if (e.code == 401) throw e
                // One broken calendar (e.g. a shared one just removed) keeps its old data.
                Log.w(TAG, "A ${account.provider.label} calendar failed to sync", e)
                before ?: CachedCalendarEvents(null, emptyList())
            }
            calendar.id to updated
        }

        hideNewCalendarsUnchecked(account, calendars, previous)
        cache.write(account.id, AccountSnapshot(System.currentTimeMillis(), fromMillis, toMillis, calendars, eventsByCalendar))
        return SyncOutcome.Success(eventsByCalendar.values.sumOf { it.events.size })
    }

    /** A calendar seen for the first time starts hidden if it's unchecked in the provider's own app. */
    private fun hideNewCalendarsUnchecked(account: Account, calendars: List<RemoteCalendar>, previous: AccountSnapshot) {
        val known = previous.calendars.map { it.id }.toSet()
        calendars
            .filter { it.id !in known && !it.selected }
            .forEach { settings.setCalendarHidden(AccountsSource.calendarKey(account, it.id), hidden = true) }
    }

    private fun client(account: Account): ProviderClient =
        clients[account.provider] ?: throw IOException("${account.provider.label} isn't supported in this build")

    private fun friendly(e: IOException): String = when {
        e is OAuthException -> e.message ?: "Sign in again"
        e is HttpException && (e.code == 401 || e.code == 403) -> "Sign-in rejected; check the password or add the account again"
        e is HttpException -> "Server error ${e.code}"
        else -> e.message ?: e.javaClass.simpleName
    }

    private companion object {
        const val TAG = "WearCalendar"
    }
}
