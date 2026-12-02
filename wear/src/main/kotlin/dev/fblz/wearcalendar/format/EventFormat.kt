package dev.fblz.wearcalendar.format

import android.content.Context
import android.graphics.Color
import dev.fblz.wearcalendar.data.CalendarEvent
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Every human-readable date/time string, shared by the app, tiles and complications. */
object EventFormat {

    /** "10:30 AM" or "10:30", following the watch's 12/24-hour setting. */
    fun time(context: Context, millis: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val format = android.text.format.DateFormat.getTimeFormat(context)
        format.timeZone = TimeZone.getTimeZone(zone)
        return format.format(Date(millis))
    }

    /** "All day", "10:30 – 11:00", or with dates when it spans days. */
    fun timeRange(context: Context, event: CalendarEvent, zone: ZoneId = ZoneId.systemDefault()): String {
        val firstDay = event.startDate(zone)
        val lastDay = event.lastDate(zone)
        if (event.allDay) {
            return if (firstDay == lastDay) "All day" else "${shortDate(firstDay)} – ${shortDate(lastDay)}"
        }
        val start = time(context, event.beginMillis, zone)
        val end = time(context, event.endMillis, zone)
        return if (firstDay == lastDay) "$start – $end" else "${shortDate(firstDay)} $start – ${shortDate(lastDay)} $end"
    }

    /** When events were last pulled: "Updated 1:05 PM" today, else "Updated Dec 1, 1:05 PM". */
    fun updatedLabel(context: Context, millis: Long, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val day = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val time = time(context, millis, zone)
        return if (day == today) "Updated $time" else "Updated ${shortDate(day)}, $time"
    }

    /** "Today", "Tomorrow", "Yesterday", else "Wed, Dec 3". */
    fun dayLabel(date: LocalDate, today: LocalDate): String = when (date) {
        today -> "Today"
        today.plusDays(1) -> "Tomorrow"
        today.minusDays(1) -> "Yesterday"
        else -> longDay(date)
    }

    /** "Wed, Dec 3". */
    fun longDay(date: LocalDate): String =
        DateTimeFormatter.ofPattern("EEE, MMM d", Locale.getDefault()).format(date)

    /** "Dec 3". */
    fun shortDate(date: LocalDate): String =
        DateTimeFormatter.ofPattern("MMM d", Locale.getDefault()).format(date)

    /** "December 2026". */
    fun monthTitle(year: Int, month: Int): String =
        DateTimeFormatter.ofPattern("LLLL yyyy", Locale.getDefault()).format(LocalDate.of(year, month, 1))

    /** "December". */
    fun monthName(date: LocalDate): String =
        date.month.getDisplayName(TextStyle.FULL_STANDALONE, Locale.getDefault())

    /** "Full date" for the detail screen: "Wednesday, December 3, 2026". */
    fun fullDate(date: LocalDate): String =
        DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(Locale.getDefault()).format(date)

    /** When an upcoming event starts, relative to [nowMillis]: "Now", "10:30", "Tomorrow 10:30", "Wed 10:30". */
    fun startsLabel(context: Context, event: CalendarEvent, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        if (event.isOngoingAt(nowMillis)) return "Now"
        val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val day = event.startDate(zone)
        if (event.allDay) return dayLabel(day, today)
        val clock = time(context, event.beginMillis, zone)
        return when (day) {
            today -> clock
            today.plusDays(1) -> "Tomorrow $clock"
            else -> "${day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())} $clock"
        }
    }

    /** Black or white, whichever reads better on [background]. */
    fun onColor(background: Int): Int {
        val luminance = (0.299 * Color.red(background) + 0.587 * Color.green(background) + 0.114 * Color.blue(background)) / 255
        return if (luminance > 0.6) 0xFF1F1F1F.toInt() else 0xFFFFFFFF.toInt()
    }
}
