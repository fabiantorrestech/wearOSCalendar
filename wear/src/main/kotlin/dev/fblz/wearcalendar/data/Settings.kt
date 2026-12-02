package dev.fblz.wearcalendar.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.time.DayOfWeek
import java.time.temporal.WeekFields
import java.util.Locale

/** User settings, kept in plain SharedPreferences (one process: app, tiles and complications). */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val version = MutableStateFlow(0)

    /** Emits after any setting changes. */
    val changes: Flow<Unit> = version.drop(1).map { }

    var weekStart: DayOfWeek
        get() {
            val stored = prefs.getInt(KEY_WEEK_START, 0)
            return if (stored in 1..7) DayOfWeek.of(stored) else WeekFields.of(Locale.getDefault()).firstDayOfWeek
        }
        set(value) = write { putInt(KEY_WEEK_START, value.value) }

    /** Read the calendar Wear OS syncs from the paired phone. */
    var wearStoreEnabled: Boolean
        get() = prefs.getBoolean(KEY_WEAR_STORE, true)
        set(value) = write { putBoolean(KEY_WEAR_STORE, value) }

    /** Hours between background syncs of all accounts. */
    var syncHours: Int
        get() = prefs.getInt(KEY_SYNC_HOURS, DEFAULT_SYNC_HOURS)
        set(value) = write { putInt(KEY_SYNC_HOURS, value) }

    /** `WritableCalendar.id` the last new event went to; preselected next time. */
    var lastNewEventCalendar: String?
        get() = prefs.getString(KEY_LAST_NEW_EVENT_CALENDAR, null)
        set(value) = prefs.edit { putString(KEY_LAST_NEW_EVENT_CALENDAR, value) }

    fun hiddenCalendars(): Set<String> = prefs.getStringSet(KEY_HIDDEN, emptySet()).orEmpty()

    fun setCalendarHidden(calendarKey: String, hidden: Boolean) {
        val updated = hiddenCalendars().toMutableSet().apply { if (hidden) add(calendarKey) else remove(calendarKey) }
        write { putStringSet(KEY_HIDDEN, updated) }
    }

    /** Rewrites hidden calendar keys once (account migration); [rename] returns null to keep a key. */
    fun renameHiddenCalendars(rename: (String) -> String?) {
        val current = hiddenCalendars()
        val updated = current.map { rename(it) ?: it }.toSet()
        if (updated != current) write { putStringSet(KEY_HIDDEN, updated) }
    }

    fun isSourceEnabled(type: SourceType): Boolean = when (type) {
        SourceType.WEAR_STORE -> wearStoreEnabled
        // With no accounts it returns nothing, so it needs no separate switch.
        SourceType.ACCOUNT -> true
    }

    private fun write(block: android.content.SharedPreferences.Editor.() -> Unit) {
        prefs.edit { block() }
        version.update { it + 1 }
    }

    companion object {
        const val DEFAULT_SYNC_HOURS = 1
        val SYNC_HOUR_CHOICES = listOf(1, 3, 6, 12)
        private const val KEY_WEEK_START = "week_start"
        private const val KEY_WEAR_STORE = "wear_store_enabled"
        private const val KEY_SYNC_HOURS = "google_sync_hours"
        private const val KEY_HIDDEN = "hidden_calendars"
        private const val KEY_LAST_NEW_EVENT_CALENDAR = "last_new_event_calendar"
    }
}
