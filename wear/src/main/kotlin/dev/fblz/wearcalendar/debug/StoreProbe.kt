package dev.fblz.wearcalendar.debug

import android.content.Context
import android.util.Log
import androidx.wear.provider.WearableCalendarContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Diagnostic: logs what the watch calendar store really holds (columns, events per day, how
 * far ahead it reaches). Run with
 * `adb shell am start -n dev.fblz.wearcalendar/.ui.MainActivity --ez probe true`
 * and read `adb logcat -s WearCalendarProbe`. Answers ADR 2's open question about the window.
 */
object StoreProbe {
    private const val TAG = "WearCalendarProbe"

    suspend fun run(context: Context) = withContext(Dispatchers.IO) {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val from = today.minusDays(7).atStartOfDay(zone).toInstant().toEpochMilli()
        val to = today.plusDays(120).atStartOfDay(zone).toInstant().toEpochMilli()
        val uri = WearableCalendarContract.Instances.CONTENT_URI.buildUpon()
            .appendPath(from.toString()).appendPath(to.toString()).build()
        try {
            context.contentResolver.query(uri, null, null, null, null).use { cursor ->
                if (cursor == null) {
                    Log.i(TAG, "Query returned no cursor")
                    return@withContext
                }
                Log.i(TAG, "Columns: ${cursor.columnNames.joinToString()}")
                val beginIndex = cursor.getColumnIndex("begin")
                val colorIndex = cursor.getColumnIndex("displayColor")
                val perDay = sortedMapOf<LocalDate, Int>()
                var withColor = 0
                while (cursor.moveToNext()) {
                    if (beginIndex >= 0) {
                        val day = Instant.ofEpochMilli(cursor.getLong(beginIndex)).atZone(zone).toLocalDate()
                        perDay[day] = (perDay[day] ?: 0) + 1
                    }
                    if (colorIndex >= 0 && !cursor.isNull(colorIndex) && cursor.getInt(colorIndex) != 0) withColor++
                }
                Log.i(TAG, "Rows: ${cursor.count}, with displayColor: $withColor")
                Log.i(TAG, "Last day with events: ${perDay.keys.lastOrNull()} (today $today)")
                perDay.forEach { (day, count) -> Log.i(TAG, "  $day: $count") }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Probe failed", e)
        }
    }
}
