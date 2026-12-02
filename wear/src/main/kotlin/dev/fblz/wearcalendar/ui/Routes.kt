package dev.fblz.wearcalendar.ui

import android.net.Uri
import java.time.LocalDate
import java.time.LocalTime

/** Screen addresses. Tiles and complications open the app at one of these (MainActivity.EXTRA_ROUTE). */
object Routes {
    const val MONTH = "month"
    const val DAY = "day/{day}"
    const val AGENDA = "agenda"
    const val EVENT = "event?key={key}&day={day}"
    const val SETTINGS = "settings"
    const val CALENDARS = "calendars"
    const val GOOGLE_SETUP = "google-setup"
    const val MICROSOFT_SETUP = "microsoft-setup"
    const val ACCOUNT = "account/{id}"
    const val ADD_ACCOUNT = "add-account"
    const val ADD_CALDAV = "add-caldav/{icloud}"
    const val ADD_LINK = "add-link"

    fun account(id: String) = "account/${Uri.encode(id)}"

    fun addCalDav(iCloud: Boolean) = "add-caldav/$iCloud"
    const val NEW_EVENT = "new/{day}"
    const val PICK_DATE = "pick/date/{result}/{day}"
    const val PICK_TIME = "pick/time/{result}/{minute}"
    const val PICK_REMINDERS = "pick/reminders?code={code}&allDay={allDay}&max={max}"
    const val PICK_COLOR = "pick/color?color={color}"
    const val PICK_CALENDAR = "pick/calendar?id={id}"

    fun day(date: LocalDate) = "day/${date.toEpochDay()}"

    fun newEvent(date: LocalDate) = "new/${date.toEpochDay()}"

    /** [result]: the key the picked value is handed back under (NewEventResults). */
    fun pickDate(result: String, date: LocalDate) = "pick/date/$result/${date.toEpochDay()}"

    fun pickTime(result: String, time: LocalTime) = "pick/time/$result/${time.toSecondOfDay() / 60}"

    fun pickReminders(code: String, allDay: Boolean, max: Int) =
        "pick/reminders?code=${Uri.encode(code)}&allDay=$allDay&max=$max"

    fun pickColor(colorId: String) = "pick/color?color=${Uri.encode(colorId)}"

    fun pickCalendar(id: String) = "pick/calendar?id=${Uri.encode(id)}"

    fun event(key: String, date: LocalDate) = "event?key=${Uri.encode(key)}&day=${date.toEpochDay()}"

    /** Only our own screens may be opened from outside (the activity is exported). */
    fun isAllowedExternal(route: String): Boolean =
        route == MONTH || route == AGENDA || route.startsWith("day/") || route.startsWith("event?")
}
