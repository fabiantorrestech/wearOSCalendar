package dev.fblz.wearcalendar.data.wearstore

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.database.Cursor
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract.Instances
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.wear.provider.WearableCalendarContract
import dev.fblz.wearcalendar.data.CalendarEvent
import dev.fblz.wearcalendar.data.CalendarInfo
import dev.fblz.wearcalendar.data.CalendarSource
import dev.fblz.wearcalendar.data.SourceType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext

/**
 * Reads the calendar Wear OS keeps on the watch, synced from the paired phone's calendars
 * (every account on the phone, no sign-in here). It only holds a short window ahead;
 * Google sync fills the rest (ADR 2).
 */
class WearStoreSource(private val context: Context) : CalendarSource {
    override val type = SourceType.WEAR_STORE

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED

    override suspend fun events(fromMillis: Long, toMillis: Long): List<CalendarEvent> =
        withContext(Dispatchers.IO) {
            if (!hasPermission()) return@withContext emptyList()
            val uri = WearableCalendarContract.Instances.CONTENT_URI.buildUpon()
                .appendPath(fromMillis.toString())
                .appendPath(toMillis.toString())
                .build()
            val events = mutableListOf<CalendarEvent>()
            try {
                // No projection: the store's columns are not documented, so read whatever exists.
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    val columns = Columns(cursor)
                    while (cursor.moveToNext()) events += columns.read(cursor)
                }
            } catch (e: SecurityException) {
                Log.w(TAG, "Watch calendar store refused the query", e)
            }
            events
        }

    override suspend fun calendars(): List<CalendarInfo> {
        val now = System.currentTimeMillis()
        return events(now - CALENDAR_SCAN_BACK_MILLIS, now + CALENDAR_SCAN_AHEAD_MILLIS)
            .distinctBy { it.calendarKey }
            .map { CalendarInfo(it.calendarKey, it.calendarName, it.color, SourceType.WEAR_STORE, account = null) }
    }

    override fun changes(): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        val registered = try {
            context.contentResolver.registerContentObserver(WearableCalendarContract.CONTENT_URI, true, observer)
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Can't watch the calendar store", e)
            false
        }
        awaitClose { if (registered) context.contentResolver.unregisterContentObserver(observer) }
    }

    /** Column positions, looked up once per query; -1 when the store lacks a column. */
    private class Columns(cursor: Cursor) {
        private val id = cursor.getColumnIndex(Instances._ID)
        private val eventId = cursor.getColumnIndex(Instances.EVENT_ID)
        private val begin = cursor.getColumnIndex(Instances.BEGIN)
        private val end = cursor.getColumnIndex(Instances.END)
        private val title = cursor.getColumnIndex(Instances.TITLE)
        private val allDay = cursor.getColumnIndex(Instances.ALL_DAY)
        private val displayColor = cursor.getColumnIndex(Instances.DISPLAY_COLOR)
        private val eventColor = cursor.getColumnIndex(Instances.EVENT_COLOR)
        private val calendarColor = cursor.getColumnIndex(Instances.CALENDAR_COLOR)
        private val calendarId = cursor.getColumnIndex(Instances.CALENDAR_ID)
        private val calendarName = cursor.getColumnIndex(Instances.CALENDAR_DISPLAY_NAME)
        private val location = cursor.getColumnIndex(Instances.EVENT_LOCATION)
        private val description = cursor.getColumnIndex(Instances.DESCRIPTION)

        fun read(c: Cursor): CalendarEvent {
            val beginMillis = c.longOr(begin, 0L)
            val occurrenceId = c.stringOr(eventId, null) ?: c.stringOr(id, null) ?: "${c.position}"
            val calendar = c.stringOr(calendarId, null) ?: "default"
            return CalendarEvent(
                key = "wear:$occurrenceId:$beginMillis",
                source = SourceType.WEAR_STORE,
                calendarKey = "wear:$calendar",
                // The Pixel Watch 3 store leaves calendar_displayName empty and has no calendars
                // table, so the id is the only way to tell phone calendars apart.
                calendarName = c.stringOr(calendarName, null) ?: "Phone calendar $calendar",
                title = c.stringOr(title, null)?.takeIf { it.isNotBlank() } ?: "(No title)",
                location = c.stringOr(location, null)?.takeIf { it.isNotBlank() },
                description = c.stringOr(description, null)?.takeIf { it.isNotBlank() },
                beginMillis = beginMillis,
                endMillis = c.longOr(end, beginMillis),
                allDay = c.longOr(allDay, 0L) == 1L,
                color = firstColor(c, displayColor, eventColor, calendarColor),
            )
        }

        private fun firstColor(c: Cursor, vararg indexes: Int): Int {
            for (index in indexes) {
                if (index >= 0 && !c.isNull(index)) {
                    val color = c.getInt(index)
                    if (color != 0) return color or OPAQUE
                }
            }
            return FALLBACK_COLOR
        }

        private fun Cursor.longOr(index: Int, fallback: Long): Long =
            if (index >= 0 && !isNull(index)) getLong(index) else fallback

        private fun Cursor.stringOr(index: Int, fallback: String?): String? =
            if (index >= 0 && !isNull(index)) getString(index) else fallback
    }

    private companion object {
        const val TAG = "WearCalendar"
        const val OPAQUE = 0xFF000000.toInt()
        const val FALLBACK_COLOR = 0xFF7BAAF7.toInt()
        const val CALENDAR_SCAN_BACK_MILLIS = 30L * 24 * 60 * 60 * 1000
        const val CALENDAR_SCAN_AHEAD_MILLIS = 90L * 24 * 60 * 60 * 1000
    }
}
