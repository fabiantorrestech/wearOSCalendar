package dev.fblz.wearcalendar.ui.agenda

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import dev.fblz.wearcalendar.data.CalendarEvent
import dev.fblz.wearcalendar.format.EventFormat
import dev.fblz.wearcalendar.surfaces.AgendaDay
import dev.fblz.wearcalendar.surfaces.AgendaEntry
import dev.fblz.wearcalendar.surfaces.AgendaPlan
import dev.fblz.wearcalendar.ui.components.produceLiveState
import dev.fblz.wearcalendar.ui.day.Message
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/**
 * The next two weeks, Google Calendar widget style (same as the Agenda tile): the date on the
 * left, colored event chips on the right, and a "now" line in today's list. Today's finished
 * events stay, dimmed; the line moves every minute while the screen is open.
 */
@Composable
fun AgendaScreen(onEventClick: (CalendarEvent, LocalDate) -> Unit) {
    val zone = remember { ZoneId.systemDefault() }
    val eventsByDay by produceLiveState(initial = null as Map<LocalDate, List<CalendarEvent>>?) {
        val today = LocalDate.now(zone)
        repository.eventsByDay(today, today.plusDays(DAYS - 1), zone)
    }
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(MINUTE_MILLIS - System.currentTimeMillis() % MINUTE_MILLIS)
            value = System.currentTimeMillis()
        }
    }
    val days = remember(eventsByDay, now) {
        eventsByDay?.let { byDay ->
            val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            AgendaPlan.build(byDay, now, today, keepPast = Int.MAX_VALUE).days
        }
    }
    val listState = rememberTransformingLazyColumnState()

    ScreenScaffold(scrollState = listState) { contentPadding ->
        TransformingLazyColumn(
            state = listState,
            contentPadding = contentPadding,
            modifier = Modifier.padding(horizontal = SIDE_PADDING),
        ) {
            item { ListHeader { Text("Agenda") } }
            val loaded = days
            if (loaded == null) {
                item { Message("Loading…") }
            } else {
                items(loaded.size, key = { loaded[it].date.toEpochDay() }) { index ->
                    DayRow(loaded[index], isToday = index == 0, zone = zone, onEventClick = onEventClick)
                }
                if (loaded.size == 1 && loaded[0].entries.size == 1) {
                    item { Message("Nothing in the next two weeks") }
                }
            }
        }
    }
}

@Composable
private fun DayRow(
    day: AgendaDay,
    isToday: Boolean,
    zone: ZoneId,
    onEventClick: (CalendarEvent, LocalDate) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        DateBlock(day.date, isToday)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            day.entries.forEach { entry ->
                when (entry) {
                    is AgendaEntry.Event -> Chip(entry, zone) { onEventClick(entry.event, day.date) }
                    AgendaEntry.Now -> NowLine()
                }
            }
        }
    }
}

/** "TUE" over the day number; today's number in a filled circle. */
@Composable
private fun DateBlock(date: LocalDate, isToday: Boolean) {
    val colors = MaterialTheme.colorScheme
    Column(modifier = Modifier.width(DATE_COLUMN), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()).uppercase(Locale.getDefault()),
            style = MaterialTheme.typography.labelSmall,
            color = if (isToday) colors.primary else colors.onSurfaceVariant,
        )
        Box(
            modifier = Modifier
                .size(NUMBER_CIRCLE)
                .then(if (isToday) Modifier.background(colors.primary, CircleShape) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = date.dayOfMonth.toString(),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = if (isToday) colors.onPrimary else colors.onSurface,
            )
        }
    }
}

/** Filled chip in the calendar's color: title, then the time. Finished events are dimmed. */
@Composable
private fun Chip(entry: AgendaEntry.Event, zone: ZoneId, onClick: () -> Unit) {
    val context = LocalContext.current
    val event = entry.event
    val alpha = if (entry.past) PAST_ALPHA else 1f
    // Dimmed chips sit on black, so their text is light whatever the calendar color.
    val textColor = if (entry.past) Color.White.copy(alpha = 0.7f) else Color(EventFormat.onColor(event.color))
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(event.color).copy(alpha = alpha), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(
            text = event.title,
            style = MaterialTheme.typography.labelMedium,
            color = textColor,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = EventFormat.timeRange(context, event, zone),
            style = MaterialTheme.typography.bodySmall,
            color = textColor,
            maxLines = 1,
        )
    }
}

/** Dot plus line, like Google Calendar's current-time marker. */
@Composable
private fun NowLine() {
    val color = MaterialTheme.colorScheme.error
    Row(modifier = Modifier.fillMaxWidth().height(NOW_DOT), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(NOW_DOT).background(color, CircleShape))
        Box(Modifier.weight(1f).height(2.dp).background(color, RoundedCornerShape(1.dp)))
    }
}

private const val DAYS = 14L
private const val MINUTE_MILLIS = 60_000L
private const val PAST_ALPHA = 0.4f
private val SIDE_PADDING = 10.dp
private val DATE_COLUMN = 34.dp
private val NUMBER_CIRCLE = 28.dp
private val NOW_DOT = 8.dp
