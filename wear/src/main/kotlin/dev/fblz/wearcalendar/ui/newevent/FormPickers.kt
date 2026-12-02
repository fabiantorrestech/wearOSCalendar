package dev.fblz.wearcalendar.ui.newevent

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.CheckboxButton
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.RadioButton
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import dev.fblz.wearcalendar.appGraph
import dev.fblz.wearcalendar.data.accounts.WritableCalendar
import dev.fblz.wearcalendar.data.create.EventDraft
import dev.fblz.wearcalendar.data.create.SaveTarget
import dev.fblz.wearcalendar.data.google.GoogleCalendarApi
import dev.fblz.wearcalendar.ui.day.Message

/**
 * Reminders for a new event: the calendar's default, or up to [max] picked from the usual
 * choices. [code] is a [ReminderCode]; [onDone] gets the new one.
 */
@Composable
fun RemindersPickerScreen(code: String, allDay: Boolean, max: Int, onDone: (String) -> Unit) {
    var useDefault by rememberSaveable { mutableStateOf(code == ReminderCode.DEFAULT) }
    var picked by rememberSaveable { mutableStateOf(ReminderCode.decode(code).orEmpty().joinToString(",")) }
    val pickedMinutes = picked.split(',').mapNotNull { it.toIntOrNull() }.toSet()

    val listState = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    ScreenScaffold(
        scrollState = listState,
        edgeButton = {
            EdgeButton(onClick = {
                onDone(if (useDefault) ReminderCode.DEFAULT else ReminderCode.encode(pickedMinutes.sorted()))
            }) { Text("Done") }
        },
    ) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding) {
            item {
                ListHeader(
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) { Text("Reminders") }
            }
            item {
                SwitchButton(
                    checked = useDefault,
                    onCheckedChange = { useDefault = it },
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    label = { Text("Calendar default") },
                )
            }
            if (!useDefault) {
                item { Message(if (max == 1) "Pick one, or none" else "Pick up to $max, or none") }
                EventDraft.reminderChoices(allDay).forEach { minutes ->
                    item {
                        val checked = minutes in pickedMinutes
                        CheckboxButton(
                            checked = checked,
                            onCheckedChange = { nowChecked ->
                                val next = when {
                                    !nowChecked -> pickedMinutes - minutes
                                    max == 1 -> setOf(minutes)
                                    pickedMinutes.size >= max -> pickedMinutes
                                    else -> pickedMinutes + minutes
                                }
                                picked = next.sorted().joinToString(",")
                            },
                            modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                            transformation = SurfaceTransformation(spec),
                            label = { Text(reminderLabel(minutes, allDay)) },
                        )
                    }
                }
            }
        }
    }
}

/** Google's 11 event colors, or the calendar's own color ([colorId] ""). */
@Composable
fun ColorPickerScreen(colorId: String, onPicked: (String) -> Unit) {
    val listState = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    val choices = listOf("") + GoogleCalendarApi.EVENT_COLORS.keys.sortedBy { it.toInt() }
    ScreenScaffold(scrollState = listState) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding) {
            item {
                ListHeader(
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) { Text("Color") }
            }
            choices.forEach { id ->
                item {
                    RadioButton(
                        selected = id == colorId,
                        onSelect = { onPicked(id) },
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                        transformation = SurfaceTransformation(spec),
                        icon = { GoogleCalendarApi.EVENT_COLORS[id]?.let { ColorDot(it) } },
                        label = { Text(eventColorName(id)) },
                    )
                }
            }
        }
    }
}

/** Every calendar new events can go to, grouped by account order. */
@Composable
fun CalendarPickerScreen(calendarId: String, onPicked: (String) -> Unit) {
    val creator = LocalContext.current.appGraph.eventCreator
    var calendars by remember { mutableStateOf<List<WritableCalendar>?>(null) }
    LaunchedEffect(Unit) {
        calendars = (creator.target() as? SaveTarget.Accounts)?.calendars.orEmpty()
    }
    val listState = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    ScreenScaffold(scrollState = listState) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding) {
            item {
                ListHeader(
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) { Text("Calendar") }
            }
            val loaded = calendars
            if (loaded == null) item { Message("Loading…") }
            loaded?.forEach { calendar ->
                item {
                    FilledTonalButton(
                        onClick = { onPicked(calendar.id) },
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                        transformation = SurfaceTransformation(spec),
                        icon = { ColorDot(calendar.calendar.color) },
                        label = {
                            Text(
                                (if (calendar.id == calendarId) "✓ " else "") + calendar.calendar.name,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        secondaryLabel = { Text(calendar.account.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }
        }
    }
}
