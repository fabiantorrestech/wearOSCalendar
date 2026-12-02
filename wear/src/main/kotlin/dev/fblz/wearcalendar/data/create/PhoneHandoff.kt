package dev.fblz.wearcalendar.data.create

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.wear.remote.interactions.RemoteActivityHelper
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Opens pages on the paired phone: a pre-filled "new event" for when the watch can't save to
 * Google itself (ADR 4), and the Google sign-in setup steps. Uses Google Calendar's event-template link: the phone opens it in the
 * Calendar app (or a browser) and the user taps Save there; Wear OS then syncs it back.
 */
class PhoneHandoff(private val context: Context) {

    /** Returns once the phone accepted the request. Throws [IOException] if it can't be reached. */
    suspend fun openNewEvent(draft: EventDraft, zone: ZoneId) = openOnPhone(templateUri(draft, zone))

    /** Opens any web page on the phone (e.g. a Google Cloud Console step). Throws [IOException]. */
    suspend fun openOnPhone(uri: Uri) {
        val intent = Intent(Intent.ACTION_VIEW, uri)
            .addCategory(Intent.CATEGORY_BROWSABLE)
        val future = RemoteActivityHelper(context, Executors.newSingleThreadExecutor())
            .startRemoteActivity(intent)
        suspendCancellableCoroutine { continuation ->
            future.addListener(
                {
                    try {
                        future.get()
                        continuation.resume(Unit)
                    } catch (e: ExecutionException) {
                        continuation.resumeWithException(IOException("Phone not reachable", e.cause ?: e))
                    }
                },
                Runnable::run,
            )
            continuation.invokeOnCancellation { future.cancel(true) }
        }
    }

    /**
     * `dates` is UTC "20261203T200000Z/…" for timed events, "20261203/20261205" for all-day (end
     * exclusive). Notes, place and repeat go along; reminders and color can't (the link has no
     * fields for them).
     */
    private fun templateUri(draft: EventDraft, zone: ZoneId): Uri {
        val dates = if (draft.allDay) {
            "${DAY.format(draft.startDate)}/${DAY.format(draft.endDate.plusDays(1))}"
        } else {
            "${utc(draft.startMillis(zone))}/${utc(draft.endMillis(zone))}"
        }
        val builder = Uri.parse(TEMPLATE_URL).buildUpon()
            .appendQueryParameter("action", "TEMPLATE")
            .appendQueryParameter("text", draft.title.trim())
            .appendQueryParameter("dates", dates)
        draft.notes.trim().takeIf { it.isNotEmpty() }?.let { builder.appendQueryParameter("details", it) }
        draft.location.trim().takeIf { it.isNotEmpty() }?.let { builder.appendQueryParameter("location", it) }
        draft.repeat.rrule(draft.startDate)?.let { builder.appendQueryParameter("recur", "RRULE:$it") }
        return builder.build()
    }

    private fun utc(millis: Long): String = UTC_TIME.format(Instant.ofEpochMilli(millis).atOffset(ZoneOffset.UTC))

    private companion object {
        const val TEMPLATE_URL = "https://calendar.google.com/calendar/render"
        val DAY: DateTimeFormatter = DateTimeFormatter.BASIC_ISO_DATE
        val UTC_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
    }
}
