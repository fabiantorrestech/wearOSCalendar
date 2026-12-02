package dev.fblz.wearcalendar.data.create

import android.util.Log
import dev.fblz.wearcalendar.data.Settings
import dev.fblz.wearcalendar.data.accounts.AccountStore
import dev.fblz.wearcalendar.data.accounts.AccountSync
import dev.fblz.wearcalendar.data.accounts.WritableCalendar
import java.io.IOException
import java.time.ZoneId

/** Where a new event goes, decided when the form opens. */
sealed interface SaveTarget {
    /** Saved from the watch to one of [calendars] (every account's, main calendars first). */
    data class Accounts(val calendars: List<WritableCalendar>) : SaveTarget

    /** Opened on the phone. [reason] says why no account is used, or null when there are none. */
    data class Phone(val reason: String?) : SaveTarget
}

sealed interface SaveOutcome {
    data object Saved : SaveOutcome
    /** Waiting in the queue for a connection (ADR 8). */
    data object Queued : SaveOutcome
    /** No internet: ask "Push anyway / Cancel". */
    data object Offline : SaveOutcome
    data object OpenedOnPhone : SaveOutcome
    /** [canTryPhone]: the account failed, so offer the phone instead. */
    data class Failed(val message: String, val canTryPhone: Boolean) : SaveOutcome
}

/** Adds events: to an account's calendar when one can take it, otherwise via the phone (ADR 4, ADR 5, ADR 8). */
class EventCreator(
    private val store: AccountStore,
    private val sync: AccountSync,
    private val writer: EventWriter,
    private val phone: PhoneHandoff,
    private val settings: Settings,
) {
    suspend fun target(): SaveTarget {
        if (store.accounts.value.isEmpty()) return SaveTarget.Phone(reason = null)
        val calendars = sync.writableCalendars()
        if (calendars.isEmpty()) {
            return SaveTarget.Phone("No calendar you can add to yet. Try Refresh, or sign in to Google again in Settings.")
        }
        return SaveTarget.Accounts(calendars)
    }

    /** The calendar to preselect: the last one used, else the first main calendar. */
    fun defaultCalendar(calendars: List<WritableCalendar>): WritableCalendar =
        calendars.firstOrNull { it.id == settings.lastNewEventCalendar } ?: calendars.first()

    /** [queueIfOffline]: the user chose "Push anyway" after an [SaveOutcome.Offline]. */
    suspend fun save(
        draft: EventDraft,
        target: WritableCalendar,
        zone: ZoneId,
        clientId: String,
        queueIfOffline: Boolean,
    ): SaveOutcome {
        val outcome = writer.create(target.account, draft.toRemote(target.calendar.id, zone, clientId), queueIfOffline)
        return when (outcome) {
            WriteOutcome.Sent -> SaveOutcome.Saved
            WriteOutcome.Queued -> SaveOutcome.Queued
            WriteOutcome.Offline -> SaveOutcome.Offline
            is WriteOutcome.Failed -> SaveOutcome.Failed(outcome.message, canTryPhone = true)
        }.also { if (it == SaveOutcome.Saved || it == SaveOutcome.Queued) settings.lastNewEventCalendar = target.id }
    }

    suspend fun openOnPhone(draft: EventDraft, zone: ZoneId): SaveOutcome = try {
        phone.openNewEvent(draft, zone)
        SaveOutcome.OpenedOnPhone
    } catch (e: IOException) {
        Log.w(TAG, "Phone hand-off failed", e)
        SaveOutcome.Failed("Phone not reachable", canTryPhone = false)
    }

    private companion object {
        const val TAG = "WearCalendar"
    }
}
