package dev.fblz.wearcalendar.data.create

import android.util.Log
import dev.fblz.wearcalendar.data.accounts.Account
import dev.fblz.wearcalendar.data.accounts.AccountStore
import dev.fblz.wearcalendar.data.accounts.AccountSync
import dev.fblz.wearcalendar.data.accounts.LocatedEvent
import dev.fblz.wearcalendar.data.accounts.NewRemoteEvent
import dev.fblz.wearcalendar.data.accounts.OAuthException
import dev.fblz.wearcalendar.data.accounts.PendingChange
import dev.fblz.wearcalendar.data.accounts.PendingChanges
import dev.fblz.wearcalendar.data.accounts.PermanentChangeException
import dev.fblz.wearcalendar.data.accounts.Provider
import dev.fblz.wearcalendar.data.accounts.RemoteEvent
import dev.fblz.wearcalendar.data.google.GoogleCalendarApi
import dev.fblz.wearcalendar.data.net.Connectivity
import dev.fblz.wearcalendar.data.net.HttpException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.ZoneOffset
import java.util.UUID

/** What happened to an add or delete. */
sealed interface WriteOutcome {
    /** The server has it; the account syncs right after. */
    data object Sent : WriteOutcome

    /** In the queue; it goes out on the next connection (ADR 8). */
    data object Queued : WriteOutcome

    /** No internet, or the connection dropped while sending: ask "Push anyway / Cancel". */
    data object Offline : WriteOutcome

    data class Failed(val message: String) : WriteOutcome
}

/**
 * Adds and deletes account events: sent right away when the watch is online (then that account
 * syncs at once), otherwise queued if the user agrees (ADR 8). Also sends the queue.
 */
class EventWriter(
    private val store: AccountStore,
    private val sync: AccountSync,
    private val pending: PendingChanges,
    private val connectivity: Connectivity,
    /** Starts the background job that sends the queue once there's a connection. */
    private val schedulePush: () -> Unit,
    /** Sync of one account and a tile refresh, run after a change without making the user wait. */
    private val scope: CoroutineScope,
    private val refreshSurfaces: () -> Unit,
) {
    /** Held while the queue is being sent, and while a queued event is taken out of it. */
    private val queueLock = Mutex()

    /** [queueIfOffline]: the user already chose "Push anyway". */
    suspend fun create(account: Account, event: NewRemoteEvent, queueIfOffline: Boolean): WriteOutcome {
        if (!connectivity.isOnline()) return if (queueIfOffline) queueCreate(account, event) else WriteOutcome.Offline
        return send(account, queueIfOffline, queue = { queueCreate(account, event) }) {
            sync.createEvent(account, event)
        }
    }

    /**
     * Why [located] can't be deleted from the watch, or null if it can. Calendar links and
     * read-only calendars can't; events synced before the app kept series and file ids need a
     * Refresh first.
     */
    fun cannotDelete(located: LocatedEvent, wholeSeries: Boolean): String? {
        val event = located.event
        return when {
            event.pending -> null
            located.account.provider == Provider.ICS || !located.calendar.canWrite -> "This calendar is read-only"
            located.account.provider == Provider.CALDAV && event.resourceUrl == null -> REFRESH_FIRST
            located.account.provider == Provider.CALDAV && !wholeSeries && event.seriesId != null && event.occurrenceKey == null -> REFRESH_FIRST
            // Just created and not synced yet: its id is the whole series, not one occurrence.
            !wholeSeries && event.seriesId != null && event.seriesId == event.id && located.account.provider != Provider.CALDAV -> REFRESH_FIRST
            else -> null
        }
    }

    suspend fun delete(located: LocatedEvent, wholeSeries: Boolean, queueIfOffline: Boolean): WriteOutcome {
        val event = located.event
        // Never sent: taking it out of the queue is the whole delete. Under the queue lock, so
        // it can't race a push that is sending this very event.
        if (event.pending) {
            return queueLock.withLock {
                val create = pending.changes.value
                    .filterIsInstance<PendingChange.Create>()
                    .firstOrNull { it.preview.id == event.id }
                if (create == null) {
                    WriteOutcome.Failed("It was just sent. Try again in a moment.")
                } else {
                    pending.remove(create.id)
                    WriteOutcome.Sent
                }
            }
        }
        cannotDelete(located, wholeSeries)?.let { return WriteOutcome.Failed(it) }
        val account = located.account
        if (!connectivity.isOnline()) {
            return if (queueIfOffline) queueDelete(account, event, wholeSeries) else WriteOutcome.Offline
        }
        return send(account, queueIfOffline, queue = { queueDelete(account, event, wholeSeries) }) {
            sync.deleteEvent(account, event, wholeSeries)
        }
    }

    /**
     * Sends the queue oldest first (the background job calls this). Returns false when something
     * is left to retry later (no connection, sign-in trouble, server busy).
     */
    suspend fun pushPending(): Boolean {
        val touched = linkedSetOf<Account>()
        // One account's trouble (sign-in, server down) holds back only that account's changes,
        // which stay in order; the other accounts' changes still go out.
        val waiting = mutableSetOf<String>()
        // Only one push at a time (worker, sync worker and Settings → Refresh may all ask), or
        // the same queued event could be sent twice.
        queueLock.withLock {
            for (change in pending.changes.value.toList()) {
                if (change.accountId in waiting) continue
                val account = store.accounts.value.firstOrNull { it.id == change.accountId }
                if (account == null) {
                    pending.remove(change.id)
                    continue
                }
                // Send and take it off the queue as one step: stopping in between would send it again.
                val result = withContext(NonCancellable) { sendQueued(change, account) }
                when (result) {
                    QueuedResult.SENT -> touched += account
                    QueuedResult.RETRY -> waiting += account.id
                    QueuedResult.REFUSED -> Unit
                }
            }
        }
        touched.forEach { sync.sync(it) }
        if (touched.isNotEmpty()) refreshSurfaces()
        return waiting.isEmpty()
    }

    private enum class QueuedResult { SENT, RETRY, REFUSED }

    private suspend fun sendQueued(change: PendingChange, account: Account): QueuedResult = try {
        when (change) {
            is PendingChange.Create -> sync.createEvent(account, change.event)
            is PendingChange.Delete -> sync.deleteEvent(account, change.event, change.wholeSeries)
        }
        pending.remove(change.id)
        QueuedResult.SENT
    } catch (e: OAuthException) {
        Log.w(TAG, "Queued change waits for a new sign-in", e)
        QueuedResult.RETRY
    } catch (e: HttpException) {
        if (isRetryable(e)) {
            QueuedResult.RETRY
        } else {
            Log.w(TAG, "${account.provider.label} refused a queued change", e)
            pending.refuse(change.id, refusedMessage(change, account, "error ${e.code}"))
            QueuedResult.REFUSED
        }
    } catch (e: IOException) {
        QueuedResult.RETRY
    } catch (e: PermanentChangeException) {
        Log.w(TAG, "A queued change can't be sent", e)
        pending.refuse(change.id, refusedMessage(change, account, e.message ?: "can't be sent"))
        QueuedResult.REFUSED
    } catch (e: Exception) {
        // Odd answer from the server: don't block the rest of the queue on it.
        Log.w(TAG, "A queued change broke", e)
        pending.refuse(change.id, refusedMessage(change, account, "unexpected answer"))
        QueuedResult.REFUSED
    }

    /**
     * Worth trying again later: sign-in trouble, timeouts, rate limits (Google sends those as
     * 403 with "rateLimitExceeded"), server errors.
     */
    private fun isRetryable(e: HttpException): Boolean = when {
        e.code == 401 || e.code == 408 || e.code == 429 || e.code >= 500 -> true
        e.code == 403 -> RATE_LIMIT_REASONS.any { e.body.contains(it) }
        else -> false
    }

    /** Runs [operation]; a dropped connection becomes [WriteOutcome.Offline] (or queues, if agreed). */
    private suspend fun send(
        account: Account,
        queueIfOffline: Boolean,
        queue: suspend () -> WriteOutcome,
        operation: suspend () -> Unit,
    ): WriteOutcome = try {
        operation()
        afterSending(account)
        WriteOutcome.Sent
    } catch (e: CancellationException) {
        throw e
    } catch (e: OAuthException) {
        WriteOutcome.Failed(e.message ?: "Sign in to ${account.provider.label} again")
    } catch (e: PermanentChangeException) {
        WriteOutcome.Failed(e.message ?: "This change can't be made")
    } catch (e: HttpException) {
        Log.w(TAG, "${account.provider.label} refused the change", e)
        WriteOutcome.Failed(
            if (e.code == 401 || e.code == 403) "${account.provider.label} refused it; check the account in Settings"
            else "${account.provider.label} refused it (error ${e.code})"
        )
    } catch (e: IOException) {
        Log.w(TAG, "Connection dropped while sending", e)
        if (queueIfOffline) queue() else WriteOutcome.Offline
    } catch (e: Exception) {
        Log.w(TAG, "Unexpected answer from ${account.provider.label}", e)
        WriteOutcome.Failed("Unexpected answer from ${account.provider.label}")
    }

    /** "Sync right away": this account in the background, plus anything still queued. */
    private fun afterSending(account: Account) {
        if (pending.changes.value.isNotEmpty()) schedulePush()
        scope.launch {
            sync.sync(account)
            refreshSurfaces()
        }
    }

    private suspend fun queueCreate(account: Account, event: NewRemoteEvent): WriteOutcome {
        val id = UUID.randomUUID().toString()
        pending.add(PendingChange.Create(id, account.id, event, preview(id, event)))
        schedulePush()
        return WriteOutcome.Queued
    }

    private suspend fun queueDelete(account: Account, event: RemoteEvent, wholeSeries: Boolean): WriteOutcome {
        pending.add(PendingChange.Delete(UUID.randomUUID().toString(), account.id, event, wholeSeries))
        schedulePush()
        return WriteOutcome.Queued
    }

    /** How a queued new event shows until it's sent: its first occurrence, in the app's time convention. */
    private fun preview(id: String, event: NewRemoteEvent) = RemoteEvent(
        id = "pending-$id",
        calendarId = event.calendarId,
        title = event.title,
        location = event.location,
        description = event.description,
        beginMillis = if (event.allDay) event.startDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() else event.startMillis,
        endMillis = if (event.allDay) event.endDate.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() else event.endMillis,
        allDay = event.allDay,
        color = event.colorId?.let { GoogleCalendarApi.EVENT_COLORS[it] },
        pending = true,
    )

    private fun refusedMessage(change: PendingChange, account: Account, why: String): String = when (change) {
        is PendingChange.Create -> "Couldn't add \"${change.event.title}\" (${account.provider.label} $why)"
        is PendingChange.Delete -> "Couldn't delete \"${change.event.title}\" (${account.provider.label} $why)"
    }

    private companion object {
        const val TAG = "WearCalendar"
        const val REFRESH_FIRST = "Refresh first (Settings), then try again"
        val RATE_LIMIT_REASONS = listOf("rateLimitExceeded", "userRateLimitExceeded", "usageLimits")
    }
}
