package dev.fblz.wearcalendar.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import dev.fblz.wearcalendar.appGraph
import dev.fblz.wearcalendar.data.CalendarInfo
import dev.fblz.wearcalendar.data.SourceType
import dev.fblz.wearcalendar.ui.components.produceLiveState
import dev.fblz.wearcalendar.ui.day.Message

private class CalendarRow(val info: CalendarInfo, val visible: Boolean)

/** One switch per calendar, grouped by phone calendars and then by account. Hidden calendars vanish everywhere. */
@Composable
fun CalendarsScreen() {
    val rows by produceLiveState(initial = null as List<CalendarRow>?) {
        val hidden = settings.hiddenCalendars()
        repository.calendars()
            .sortedWith(compareBy({ it.source }, { it.account.orEmpty().lowercase() }, { it.name.lowercase() }))
            .map { CalendarRow(it, visible = it.key !in hidden) }
    }
    val listState = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    val settings = LocalContext.current.appGraph.settings

    ScreenScaffold(scrollState = listState) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding) {
            val loaded = rows
            when {
                loaded == null -> item { Message("Loading…") }
                loaded.isEmpty() -> item { Message("No calendars yet") }
                else -> {
                    var lastGroup: String? = null
                    loaded.forEach { row ->
                        val group = "${row.info.source}|${row.info.account}"
                        if (group != lastGroup) {
                            lastGroup = group
                            val title = when (row.info.source) {
                                SourceType.WEAR_STORE -> "Phone calendars"
                                SourceType.ACCOUNT -> row.info.account ?: "Account"
                            }
                            item(key = "h-$group") {
                                ListHeader(
                                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                                    transformation = SurfaceTransformation(spec),
                                ) { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            }
                        }
                        item(key = row.info.key) {
                            SwitchButton(
                                checked = row.visible,
                                onCheckedChange = { visible -> settings.setCalendarHidden(row.info.key, hidden = !visible) },
                                modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                                transformation = SurfaceTransformation(spec),
                                icon = { Box(Modifier.size(12.dp).background(Color(row.info.color), CircleShape)) },
                                label = { Text(row.info.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                }
            }
        }
    }
}
