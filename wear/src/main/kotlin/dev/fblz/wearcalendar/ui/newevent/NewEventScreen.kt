package dev.fblz.wearcalendar.ui.newevent

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import dev.fblz.wearcalendar.R
import dev.fblz.wearcalendar.appGraph
import dev.fblz.wearcalendar.data.accounts.Repeat
import dev.fblz.wearcalendar.data.accounts.WritableCalendar
import dev.fblz.wearcalendar.data.create.EventDraft
import dev.fblz.wearcalendar.data.create.SaveOutcome
import dev.fblz.wearcalendar.data.create.SaveTarget
import dev.fblz.wearcalendar.data.google.GoogleCalendarApi
import dev.fblz.wearcalendar.format.EventFormat
import dev.fblz.wearcalendar.ui.components.OfflineDialog
import dev.fblz.wearcalendar.ui.day.Message
import dev.fblz.wearcalendar.ui.settings.RowIcon
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import java.util.UUID

/** Keys the picker screens use to hand their result back (SavedStateHandle). */
object NewEventResults {
    const val START_DATE = "picked_start_date"
    const val END_DATE = "picked_end_date"
    const val START_TIME = "picked_start_time"
    const val END_TIME = "picked_end_time"
    const val REMINDERS = "picked_reminders"
    const val COLOR = "picked_color"
    const val CALENDAR = "picked_calendar"
}

/** Reminders as one saveable string: [DEFAULT] (the calendar's), "" (none), or "10,60". */
object ReminderCode {
    const val DEFAULT = "default"

    fun encode(reminders: List<Int>?): String = reminders?.joinToString(",") ?: DEFAULT

    fun decode(code: String): List<Int>? =
        if (code == DEFAULT) null else code.split(',').mapNotNull { it.trim().toIntOrNull() }
}

/**
 * The New event form (ADR 4, ADR 8): title, notes, place, all day, start and end, repeat,
 * reminders, color (Google) and calendar. Saves to an account's calendar when one can take it,
 * otherwise opens a pre-filled event on the phone. Pickers are their own screens and report back
 * through [results]; the form's fields are saveable so they survive that trip.
 */
@Composable
fun NewEventScreen(
    initialDate: LocalDate,
    results: SavedStateHandle,
    onPickDate: (resultKey: String, LocalDate) -> Unit,
    onPickTime: (resultKey: String, LocalTime) -> Unit,
    onPickReminders: (code: String, allDay: Boolean, max: Int) -> Unit,
    onPickColor: (colorId: String) -> Unit,
    onPickCalendar: (calendarId: String) -> Unit,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val creator = context.appGraph.eventCreator
    val zone = remember { ZoneId.systemDefault() }
    val scope = rememberCoroutineScope()

    val initial = remember { EventDraft.forDay(initialDate, LocalDateTime.now(zone)) }
    var title by rememberSaveable { mutableStateOf(initial.title) }
    var notes by rememberSaveable { mutableStateOf(initial.notes) }
    var location by rememberSaveable { mutableStateOf(initial.location) }
    var allDay by rememberSaveable { mutableStateOf(initial.allDay) }
    var startDay by rememberSaveable { mutableStateOf(initial.startDate.toEpochDay()) }
    var startMinute by rememberSaveable { mutableStateOf(initial.startTime.toSecondOfDay() / 60) }
    var endDay by rememberSaveable { mutableStateOf(initial.endDate.toEpochDay()) }
    var endMinute by rememberSaveable { mutableStateOf(initial.endTime.toSecondOfDay() / 60) }
    var repeat by rememberSaveable { mutableStateOf(initial.repeat.name) }
    var reminderCode by rememberSaveable { mutableStateOf(ReminderCode.encode(initial.reminders)) }
    var colorId by rememberSaveable { mutableStateOf("") }
    var calendarId by rememberSaveable { mutableStateOf<String?>(null) }
    // One id per form: every retry of this event sends the same one (no duplicates, ADR 8).
    val clientId = rememberSaveable { UUID.randomUUID().toString().replace("-", "") }

    var target by remember { mutableStateOf<SaveTarget?>(null) }
    var saving by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<SaveOutcome?>(null) }

    val draft = EventDraft(
        title = title,
        notes = notes,
        location = location,
        allDay = allDay,
        startDate = LocalDate.ofEpochDay(startDay),
        startTime = LocalTime.ofSecondOfDay(startMinute * 60L),
        endDate = LocalDate.ofEpochDay(endDay),
        endTime = LocalTime.ofSecondOfDay(endMinute * 60L),
        repeat = Repeat.valueOf(repeat),
        reminders = ReminderCode.decode(reminderCode),
        colorId = colorId.ifEmpty { null },
    )

    fun applyTimes(updated: EventDraft) {
        startDay = updated.startDate.toEpochDay()
        startMinute = updated.startTime.toSecondOfDay() / 60
        endDay = updated.endDate.toEpochDay()
        endMinute = updated.endTime.toSecondOfDay() / 60
    }

    val accountsTarget = target as? SaveTarget.Accounts
    val calendar: WritableCalendar? = accountsTarget?.calendars?.firstOrNull { it.id == calendarId }
    val provider = calendar?.account?.provider

    LaunchedEffect(Unit) {
        val loaded = creator.target()
        target = loaded
        if (loaded is SaveTarget.Accounts && calendarId == null) calendarId = creator.defaultCalendar(loaded.calendars).id
    }
    // A calendar of another kind may take fewer reminders, or no colors.
    LaunchedEffect(provider) {
        if (provider == null) return@LaunchedEffect
        if (!provider.hasEventColors) colorId = ""
        ReminderCode.decode(reminderCode)?.let { reminderCode = ReminderCode.encode(it.take(provider.maxReminders)) }
    }

    // Results from the picker screens. Starting later keeps the length, as Google Calendar does.
    OnResult<Long>(results, NewEventResults.START_DATE) { applyTimes(draft.withStart(LocalDate.ofEpochDay(it), draft.startTime)) }
    OnResult<Int>(results, NewEventResults.START_TIME) { applyTimes(draft.withStart(draft.startDate, LocalTime.ofSecondOfDay(it * 60L))) }
    OnResult<Long>(results, NewEventResults.END_DATE) { endDay = it }
    OnResult<Int>(results, NewEventResults.END_TIME) { endMinute = it }
    OnResult<String>(results, NewEventResults.REMINDERS) { reminderCode = it }
    OnResult<String>(results, NewEventResults.COLOR) { colorId = it }
    OnResult<String>(results, NewEventResults.CALENDAR) { calendarId = it }

    if (outcome == SaveOutcome.OpenedOnPhone) {
        FinishOnPhone(onDone)
        return
    }

    fun save(viaPhone: Boolean, queueIfOffline: Boolean = false) {
        if (saving || !draft.isComplete) return
        saving = true
        outcome = null
        scope.launch {
            val result = if (!viaPhone && calendar != null) {
                creator.save(draft, calendar, zone, clientId, queueIfOffline)
            } else {
                creator.openOnPhone(draft, zone)
            }
            saving = false
            outcome = result
            if (result == SaveOutcome.Saved || result == SaveOutcome.Queued) onDone()
        }
    }

    OfflineDialog(
        visible = outcome == SaveOutcome.Offline,
        onPushAnyway = { save(viaPhone = false, queueIfOffline = true) },
        onCancel = { outcome = null },
    )

    val listState = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    ScreenScaffold(
        scrollState = listState,
        edgeButton = {
            EdgeButton(
                onClick = { save(viaPhone = accountsTarget == null) },
                enabled = draft.isComplete && target != null && !saving,
            ) {
                Text(
                    when {
                        saving -> "Saving…"
                        accountsTarget == null -> "Open on phone"
                        else -> "Save"
                    }
                )
            }
        },
    ) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding) {
            item {
                ListHeader(
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) { Text("New event") }
            }
            item {
                FormField(title, { title = it }, "Title", singleLine = true, modifier = Modifier.transformedHeight(this, spec))
            }
            item {
                FormField(notes, { notes = it }, "Notes", singleLine = false, modifier = Modifier.transformedHeight(this, spec))
            }
            item {
                FormField(location, { location = it }, "Location", singleLine = true, modifier = Modifier.transformedHeight(this, spec))
            }
            item {
                SwitchButton(
                    checked = allDay,
                    onCheckedChange = {
                        allDay = it
                        // Timed and all-day reminders differ: back to the calendar's default.
                        reminderCode = ReminderCode.DEFAULT
                    },
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    label = { Text("All day") },
                )
            }
            item {
                FormRow(
                    label = "Starts",
                    value = EventFormat.longDay(draft.startDate),
                    icon = R.drawable.ic_date_range,
                    onClick = { onPickDate(NewEventResults.START_DATE, draft.startDate) },
                    modifier = Modifier.transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                )
            }
            if (!allDay) {
                item {
                    FormRow(
                        label = "Start time",
                        value = EventFormat.time(context, draft.startMillis(zone), zone),
                        icon = R.drawable.ic_schedule,
                        onClick = { onPickTime(NewEventResults.START_TIME, draft.startTime) },
                        modifier = Modifier.transformedHeight(this, spec),
                        transformation = SurfaceTransformation(spec),
                    )
                }
            }
            item {
                FormRow(
                    label = "Ends",
                    value = EventFormat.longDay(draft.endDate),
                    icon = R.drawable.ic_date_range,
                    onClick = { onPickDate(NewEventResults.END_DATE, draft.endDate) },
                    modifier = Modifier.transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                )
            }
            if (!allDay) {
                item {
                    FormRow(
                        label = "End time",
                        value = EventFormat.time(context, draft.endMillis(zone), zone),
                        icon = R.drawable.ic_schedule,
                        onClick = { onPickTime(NewEventResults.END_TIME, draft.endTime) },
                        modifier = Modifier.transformedHeight(this, spec),
                        transformation = SurfaceTransformation(spec),
                    )
                }
            }
            if (!draft.endsAfterStart) item { Message("It ends before it starts") }
            item {
                FormRow(
                    label = "Repeat",
                    value = repeatLabel(draft.repeat, draft.startDate),
                    icon = R.drawable.ic_refresh,
                    onClick = { repeat = nextRepeat(draft.repeat).name },
                    modifier = Modifier.transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                )
            }
            if (accountsTarget != null && calendar != null) {
                // The phone hand-off link can't carry reminders or a color: accounts only.
                item {
                    FormRow(
                        label = "Reminders",
                        value = remindersSummary(draft.reminders, allDay),
                        icon = R.drawable.ic_notifications,
                        onClick = { onPickReminders(reminderCode, allDay, calendar.account.provider.maxReminders) },
                        modifier = Modifier.transformedHeight(this, spec),
                        transformation = SurfaceTransformation(spec),
                    )
                }
                if (calendar.account.provider.hasEventColors) {
                    item {
                        FilledTonalButton(
                            onClick = { onPickColor(colorId) },
                            modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                            transformation = SurfaceTransformation(spec),
                            icon = { ColorDot(GoogleCalendarApi.EVENT_COLORS[colorId] ?: calendar.calendar.color) },
                            label = { Text("Color") },
                            secondaryLabel = { Text(eventColorName(colorId)) },
                        )
                    }
                }
                item {
                    FilledTonalButton(
                        onClick = { onPickCalendar(calendar.id) },
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                        transformation = SurfaceTransformation(spec),
                        icon = { ColorDot(calendar.calendar.color) },
                        label = { Text("Calendar") },
                        secondaryLabel = {
                            Text("${calendar.calendar.name} · ${calendar.account.name}", maxLines = 2, overflow = TextOverflow.Ellipsis)
                        },
                    )
                }
            }
            when (val current = target) {
                null -> item { Message("Loading…") }
                is SaveTarget.Phone -> item {
                    Message(current.reason ?: "You'll finish on your phone. Add an account in Settings to save from the watch.")
                }
                is SaveTarget.Accounts -> Unit
            }
            (outcome as? SaveOutcome.Failed)?.let { failed ->
                item { Message(failed.message) }
                if (failed.canTryPhone) {
                    item {
                        Button(
                            onClick = { save(viaPhone = true) },
                            modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                            transformation = SurfaceTransformation(spec),
                            label = { Text("Open on phone instead") },
                        )
                    }
                }
            }
        }
    }
}

/** Calls [onResult] once for each value a picker screen leaves under [key], then clears it. */
@Composable
private fun <T : Any> OnResult(results: SavedStateHandle, key: String, onResult: (T) -> Unit) {
    val latest by rememberUpdatedState(onResult)
    LaunchedEffect(results, key) {
        results.getStateFlow<T?>(key, null).collect { value ->
            if (value != null) {
                latest(value)
                results[key] = null
            }
        }
    }
}

/** One tappable form row: a label over its current value. */
@Composable
private fun FormRow(
    label: String,
    value: String,
    icon: Int,
    onClick: () -> Unit,
    modifier: Modifier,
    transformation: SurfaceTransformation,
) {
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        transformation = transformation,
        icon = { RowIcon(icon) },
        label = { Text(label) },
        secondaryLabel = { Text(value, maxLines = 2, overflow = TextOverflow.Ellipsis) },
    )
}

/** A color swatch in a row's icon slot. */
@Composable
internal fun ColorDot(color: Int) {
    Box(Modifier.size(ButtonDefaults.IconSize).background(Color(color), CircleShape))
}

/** Tapping it opens the watch keyboard (with its voice key). */
@Composable
private fun FormField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    singleLine: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.surfaceContainer, RoundedCornerShape(26.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        if (value.isEmpty()) {
            Text(placeholder, style = textStyle.copy(color = colors.onSurfaceVariant))
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = singleLine,
            maxLines = if (singleLine) 1 else 4,
            textStyle = textStyle,
            cursorBrush = SolidColor(colors.primary),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Sentences,
                imeAction = if (singleLine) ImeAction.Done else ImeAction.Default,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun FinishOnPhone(onDone: () -> Unit) {
    val listState = rememberTransformingLazyColumnState()
    ScreenScaffold(
        scrollState = listState,
        edgeButton = { EdgeButton(onClick = onDone) { Text("Done") } },
    ) { contentPadding ->
        // Side padding: the top of a round screen is narrow.
        TransformingLazyColumn(
            state = listState,
            contentPadding = contentPadding,
            modifier = Modifier.padding(horizontal = 20.dp),
        ) {
            item {
                Text(
                    text = "Finish on your phone",
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item { Message("Tap Save in Calendar on your phone. It shows here after the next sync.") }
        }
    }
}

private fun nextRepeat(current: Repeat): Repeat = Repeat.entries[(current.ordinal + 1) % Repeat.entries.size]

internal fun repeatLabel(repeat: Repeat, start: LocalDate): String = when (repeat) {
    Repeat.NONE -> "Doesn't repeat"
    Repeat.DAILY -> "Every day"
    Repeat.WEEKDAYS -> "Every weekday (Mon–Fri)"
    Repeat.WEEKLY -> "Every week on ${start.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())}"
    Repeat.MONTHLY -> "Every month on day ${start.dayOfMonth}"
    Repeat.YEARLY -> "Every year on ${EventFormat.shortDate(start)}"
}

private fun remindersSummary(reminders: List<Int>?, allDay: Boolean): String = when {
    reminders == null -> "Calendar default"
    reminders.isEmpty() -> "None"
    else -> reminders.sorted().joinToString(", ") { reminderLabel(it, allDay) }
}

/** "10 min before", "1 h before", "Day before, 9 am". */
internal fun reminderLabel(minutes: Int, allDay: Boolean): String = when {
    allDay && minutes == 900 -> "Day before, 9 am"
    allDay && minutes == 420 -> "Day before, 5 pm"
    allDay && minutes == 2340 -> "2 days before, 9 am"
    allDay && minutes == 9540 -> "Week before, 9 am"
    minutes == 0 -> "At start"
    minutes == 10080 -> "1 week before"
    minutes % 1440 == 0 -> "${minutes / 1440} day${if (minutes / 1440 > 1) "s" else ""} before"
    minutes % 60 == 0 -> "${minutes / 60} h before"
    else -> "$minutes min before"
}

/** Google's names for its event colors. */
internal fun eventColorName(colorId: String): String = when (colorId) {
    "1" -> "Lavender"
    "2" -> "Sage"
    "3" -> "Grape"
    "4" -> "Flamingo"
    "5" -> "Banana"
    "6" -> "Tangerine"
    "7" -> "Peacock"
    "8" -> "Graphite"
    "9" -> "Blueberry"
    "10" -> "Basil"
    "11" -> "Tomato"
    else -> "Calendar color"
}
