package dev.fblz.wearcalendar.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import dev.fblz.wearcalendar.R
import dev.fblz.wearcalendar.appGraph
import dev.fblz.wearcalendar.data.CalendarEvent
import dev.fblz.wearcalendar.data.accounts.LocatedEvent
import dev.fblz.wearcalendar.data.create.WriteOutcome
import dev.fblz.wearcalendar.ui.components.OfflineDialog
import dev.fblz.wearcalendar.format.EventFormat
import dev.fblz.wearcalendar.ui.components.produceLiveState
import dev.fblz.wearcalendar.ui.day.Message
import dev.fblz.wearcalendar.ui.settings.RowIcon
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * Holder so "not found" (null event) differs from "still loading" (null holder). [located] is
 * the account event behind it (null for watch store events, which can't be deleted here).
 */
private class Lookup(val event: CalendarEvent?, val located: LocatedEvent?)

/** Where the Delete button is: closed, asking to confirm, or sending. */
private enum class DeleteStep { IDLE, CONFIRM, SENDING }

/**
 * Everything about one event: title, when, calendar, place, notes. Account events on a
 * writable calendar can be deleted (two taps; "This event" / "All events" for repeating ones).
 */
@Composable
fun EventDetailScreen(eventKey: String, day: LocalDate, onDeleted: () -> Unit) {
    val lookup by produceLiveState(eventKey, day, initial = null as Lookup?) {
        Lookup(repository.find(eventKey, day), accountsSource.locate(eventKey))
    }
    val context = LocalContext.current
    val writer = context.appGraph.eventWriter
    val scope = rememberCoroutineScope()
    val listState = rememberTransformingLazyColumnState()

    var step by remember { mutableStateOf(DeleteStep.IDLE) }
    var message by remember { mutableStateOf<String?>(null) }
    // The delete that hit "no internet", kept for "Push anyway". Null = no dialog.
    var offlineWholeSeries by remember { mutableStateOf<Boolean?>(null) }

    fun delete(located: LocatedEvent, wholeSeries: Boolean, queueIfOffline: Boolean) {
        step = DeleteStep.SENDING
        message = null
        scope.launch {
            val outcome = writer.delete(located, wholeSeries, queueIfOffline)
            step = DeleteStep.IDLE
            when (outcome) {
                WriteOutcome.Sent, WriteOutcome.Queued -> onDeleted()
                WriteOutcome.Offline -> offlineWholeSeries = wholeSeries
                is WriteOutcome.Failed -> message = outcome.message
            }
        }
    }

    OfflineDialog(
        visible = offlineWholeSeries != null,
        onPushAnyway = {
            val wholeSeries = offlineWholeSeries ?: return@OfflineDialog
            offlineWholeSeries = null
            lookup?.located?.let { delete(it, wholeSeries, queueIfOffline = true) }
        },
        onCancel = { offlineWholeSeries = null },
    )

    ScreenScaffold(scrollState = listState) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding) {
            val current = lookup
            val event = current?.event
            when {
                current == null -> item { Message("Loading…") }
                event == null -> item { Message("This event is gone") }
                else -> {
                    item {
                        // Color pill above the title, not beside it: a wide title row gets
                        // cut off by the round screen's top corners.
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                        ) {
                            Box(Modifier.size(width = 24.dp, height = 4.dp).background(Color(event.color), CircleShape))
                            Text(
                                text = event.title,
                                style = MaterialTheme.typography.titleMedium,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                    item { Centered(EventFormat.fullDate(event.startDate(java.time.ZoneId.systemDefault()))) }
                    item { Centered(EventFormat.timeRange(context, event), MaterialTheme.colorScheme.primary) }
                    item { Centered(event.calendarName, MaterialTheme.colorScheme.onSurfaceVariant) }
                    event.location?.let { location -> item { Centered("📍 $location") } }
                    event.description?.let { description ->
                        item {
                            Text(
                                text = description,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp, start = 8.dp, end = 8.dp),
                            )
                        }
                    }
                    if (event.pending) item { Centered("Waiting to sync", MaterialTheme.colorScheme.tertiary) }
                    val located = current.located
                    // Only account events on calendars we can write to (not the watch store or links).
                    if (located != null && writer.cannotDelete(located, wholeSeries = true) != "This calendar is read-only") {
                        val repeating = located.event.seriesId != null && !located.event.pending
                        when (step) {
                            DeleteStep.IDLE -> item {
                                DeleteButton("Delete") { step = DeleteStep.CONFIRM }
                            }
                            DeleteStep.CONFIRM -> if (repeating) {
                                item { Centered("Delete which?", MaterialTheme.colorScheme.onSurfaceVariant) }
                                item { DeleteButton("This event") { delete(located, wholeSeries = false, queueIfOffline = false) } }
                                item { DeleteButton("All events") { delete(located, wholeSeries = true, queueIfOffline = false) } }
                            } else {
                                item { DeleteButton("Tap again to delete") { delete(located, wholeSeries = false, queueIfOffline = false) } }
                            }
                            DeleteStep.SENDING -> item { Message("Deleting…") }
                        }
                        message?.let { text -> item { Message(text) } }
                    }
                }
            }
        }
    }
}

@Composable
private fun DeleteButton(label: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
            iconColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
        icon = { RowIcon(R.drawable.ic_delete) },
        label = { Text(label) },
    )
}

@Composable
private fun Centered(text: String, color: Color = MaterialTheme.colorScheme.onSurface) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = color,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
}
