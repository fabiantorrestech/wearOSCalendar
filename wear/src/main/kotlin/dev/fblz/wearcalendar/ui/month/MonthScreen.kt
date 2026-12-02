package dev.fblz.wearcalendar.ui.month

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.CompactButton
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import dev.fblz.wearcalendar.R
import dev.fblz.wearcalendar.appGraph
import dev.fblz.wearcalendar.data.CalendarEvent
import dev.fblz.wearcalendar.data.EventRepository
import dev.fblz.wearcalendar.format.EventFormat
import dev.fblz.wearcalendar.ui.components.produceLiveState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

/** Rows of the scrolling month list: each month is a header followed by its weeks. */
private sealed interface MonthRow {
    val month: YearMonth

    data class Header(override val month: YearMonth) : MonthRow

    /** [days] has 7 entries; null = a day of the neighboring month (drawn empty). */
    data class Week(override val month: YearMonth, val days: List<LocalDate?>) : MonthRow
}

private fun buildRows(first: YearMonth, last: YearMonth, weekStart: DayOfWeek): List<MonthRow> {
    val rows = mutableListOf<MonthRow>()
    var month = first
    while (!month.isAfter(last)) {
        rows += MonthRow.Header(month)
        val firstDay = month.atDay(1)
        var weekFirst = weekOf(firstDay, weekStart).first()
        repeat(weeksInMonth(firstDay, weekStart)) {
            val days = (0L until 7L).map { offset ->
                weekFirst.plusDays(offset).takeIf { YearMonth.from(it) == month }
            }
            rows += MonthRow.Week(month, days)
            weekFirst = weekFirst.plusWeeks(1)
        }
        month = month.plusMonths(1)
    }
    return rows
}

/** Loads each month's events on first sight and reloads the loaded ones when data changes. */
@Stable
private class MonthEvents(
    private val repository: EventRepository,
    private val scope: CoroutineScope,
    private val zone: ZoneId,
) {
    private val loaded = mutableStateMapOf<YearMonth, Map<LocalDate, List<CalendarEvent>>>()
    private val requested = mutableSetOf<YearMonth>()

    fun eventsOf(month: YearMonth): Map<LocalDate, List<CalendarEvent>>? = loaded[month]

    fun request(month: YearMonth) {
        if (requested.add(month)) scope.launch { load(month) }
    }

    suspend fun reloadAll() {
        requested.toList().forEach { load(it) }
    }

    private suspend fun load(month: YearMonth) {
        loaded[month] = repository.eventsByDay(month.atDay(1), month.atEndOfMonth(), zone)
    }
}

/**
 * The app's home: a vertical list of months, each a grid of weeks with colored event bars.
 * Opens with today's week in the middle; the crown scrolls through months.
 *
 * @param reloadKey changes when calendar access is granted, to reload from scratch.
 */
@OptIn(FlowPreview::class)
@Composable
fun MonthScreen(
    reloadKey: Any,
    onDayClick: (LocalDate) -> Unit,
    onDayLongClick: (LocalDate) -> Unit,
    onAgendaClick: () -> Unit,
    onSettingsClick: () -> Unit,
    onAddClick: () -> Unit,
) {
    val graph = LocalContext.current.appGraph
    val zone = remember { ZoneId.systemDefault() }
    val today = remember { LocalDate.now(zone) }
    val weekStart by produceLiveState(initial = graph.settings.weekStart) { settings.weekStart }
    val currentMonth = YearMonth.from(today)
    val rows = remember(weekStart) {
        buildRows(currentMonth.minusMonths(MONTHS_BACK), currentMonth.plusMonths(MONTHS_AHEAD), weekStart)
    }
    val todayRow = remember(rows) {
        rows.indexOfFirst { it is MonthRow.Week && today in it.days }.coerceAtLeast(0)
    }

    val scope = rememberCoroutineScope()
    val monthEvents = remember(reloadKey, weekStart) { MonthEvents(graph.repository, scope, zone) }
    LaunchedEffect(monthEvents) {
        graph.repository.changes().debounce(RELOAD_DEBOUNCE_MILLIS).collect { monthEvents.reloadAll() }
    }

    val listState = rememberTransformingLazyColumnState(initialAnchorItemIndex = todayRow)
    val todayInView by remember(listState, todayRow) {
        derivedStateOf { listState.layoutInfo.visibleItems.any { it.index == todayRow } }
    }
    ScreenScaffold(scrollState = listState) { contentPadding ->
        Box(modifier = Modifier.fillMaxSize()) {
            TransformingLazyColumn(
                state = listState,
                contentPadding = contentPadding,
                modifier = Modifier.padding(horizontal = GRID_SIDE_PADDING),
            ) {
                items(rows.size, key = { index -> rowKey(rows[index]) }) { index ->
                    when (val row = rows[index]) {
                        is MonthRow.Header -> MonthHeader(row.month, weekStart)
                        is MonthRow.Week -> {
                            LaunchedEffect(row.month) { monthEvents.request(row.month) }
                            WeekRow(
                                days = row.days,
                                today = today,
                                eventsByDay = monthEvents.eventsOf(row.month),
                                zone = zone,
                                onDayClick = onDayClick,
                                onDayLongClick = onDayLongClick,
                            )
                        }
                    }
                }
            }
            // Shown only once today's week has scrolled out of view.
            AnimatedVisibility(
                visible = !todayInView,
                enter = fadeIn() + scaleIn(initialScale = 0.8f),
                exit = fadeOut() + scaleOut(targetScale = 0.8f),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = TODAY_BUTTON_BOTTOM_PADDING),
            ) {
                CompactButton(
                    onClick = { scope.launch { listState.animateScrollToItem(todayRow) } },
                    colors = ButtonDefaults.filledTonalButtonColors(),
                ) {
                    Text("Today")
                }
            }
            // Agenda and Settings open the same screens from any month, so they stay put.
            CornerButtons(onAgendaClick, onSettingsClick)
            AddButton(onAddClick)
        }
    }
}

private fun rowKey(row: MonthRow): String = when (row) {
    is MonthRow.Header -> "h-${row.month}"
    is MonthRow.Week -> "w-${row.month}-${row.days.firstNotNullOf { it }}"
}

@Composable
private fun MonthHeader(month: YearMonth, weekStart: DayOfWeek) {
    Column(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(
            text = EventFormat.monthTitle(month.year, month.monthValue),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
            (0L until 7L).forEach { offset ->
                Text(
                    text = weekStart.plus(offset).getDisplayName(TextStyle.NARROW, Locale.getDefault()),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/**
 * Agenda top-left, Settings top-right, fixed over the scrolling months. Placed on a circle
 * inside the screen edge (round screens cut off the real corners) and below the clock.
 */
@Composable
private fun BoxScope.CornerButtons(onAgendaClick: () -> Unit, onSettingsClick: () -> Unit) {
    BoxWithConstraints(modifier = Modifier.matchParentSize()) {
        val radius = minOf(maxWidth, maxHeight) / 2
        val angle = Math.toRadians(CORNER_BUTTON_ANGLE_DEGREES)
        val fromCenterX = radius * CORNER_BUTTON_RADIUS_FRACTION * sin(angle).toFloat()
        val fromCenterY = radius * CORNER_BUTTON_RADIUS_FRACTION * cos(angle).toFloat()
        val half = IconButtonDefaults.ExtraSmallButtonSize / 2
        val top = maxHeight / 2 - fromCenterY - half
        Box(Modifier.offset(x = maxWidth / 2 - fromCenterX - half, y = top)) {
            HeaderButton(R.drawable.ic_agenda, "Agenda", onAgendaClick)
        }
        Box(Modifier.offset(x = maxWidth / 2 + fromCenterX - half, y = top)) {
            HeaderButton(R.drawable.ic_settings, "Settings", onSettingsClick)
        }
    }
}

/** "+" at about half past four on the round screen: a new event, starting today. */
@Composable
private fun BoxScope.AddButton(onClick: () -> Unit) {
    BoxWithConstraints(modifier = Modifier.matchParentSize()) {
        val radius = minOf(maxWidth, maxHeight) / 2
        val angle = Math.toRadians(ADD_BUTTON_ANGLE_DEGREES)
        val half = IconButtonDefaults.ExtraSmallButtonSize / 2
        val x = maxWidth / 2 + radius * ADD_BUTTON_RADIUS_FRACTION * sin(angle).toFloat() - half
        val y = maxHeight / 2 - radius * ADD_BUTTON_RADIUS_FRACTION * cos(angle).toFloat() - half
        FilledIconButton(
            onClick = onClick,
            modifier = Modifier.offset(x = x, y = y).size(IconButtonDefaults.ExtraSmallButtonSize),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_add),
                contentDescription = "New event",
                modifier = Modifier.size(IconButtonDefaults.SmallIconSize),
            )
        }
    }
}

@Composable
private fun HeaderButton(icon: Int, description: String, onClick: () -> Unit) {
    FilledTonalIconButton(
        onClick = onClick,
        modifier = Modifier.size(IconButtonDefaults.ExtraSmallButtonSize),
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = description,
            modifier = Modifier.size(IconButtonDefaults.SmallIconSize),
        )
    }
}

@Composable
private fun WeekRow(
    days: List<LocalDate?>,
    today: LocalDate,
    eventsByDay: Map<LocalDate, List<CalendarEvent>>?,
    zone: ZoneId,
    onDayClick: (LocalDate) -> Unit,
    onDayLongClick: (LocalDate) -> Unit,
) {
    val layout = remember(days, eventsByDay) { layoutWeek(days, eventsByDay.orEmpty(), MAX_LANES, zone) }
    val overflowColor = MaterialTheme.colorScheme.onSurfaceVariant

    Box(modifier = Modifier.fillMaxWidth().height(ROW_HEIGHT)) {
        Row(modifier = Modifier.fillMaxWidth().fillMaxHeight()) {
            days.forEach { day ->
                val cellModifier = Modifier.weight(1f).fillMaxHeight()
                if (day == null) {
                    Box(cellModifier)
                } else {
                    Box(
                        // Hold a day to add an event on it.
                        modifier = cellModifier.combinedClickable(
                            onClickLabel = EventFormat.longDay(day),
                            onLongClickLabel = "New event",
                            onLongClick = { onDayLongClick(day) },
                            onClick = { onDayClick(day) },
                        ),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        DayNumber(day, isToday = day == today)
                    }
                }
            }
        }
        // Bars are drawn over the cells; Canvas takes no touches, so taps reach the day.
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(BARS_HEIGHT)
                .align(Alignment.BottomStart)
        ) {
            val cellWidth = size.width / 7
            val inset = BAR_INSET.toPx()
            val barHeight = BAR_HEIGHT.toPx()
            val laneStep = barHeight + LANE_GAP.toPx()
            val corner = CornerRadius(barHeight / 2, barHeight / 2)
            layout.bars.forEach { bar ->
                val left = bar.startColumn * cellWidth + inset
                val right = (bar.endColumn + 1) * cellWidth - inset
                drawRoundRect(
                    color = Color(bar.event.color),
                    topLeft = Offset(left, bar.lane * laneStep),
                    size = Size(right - left, barHeight),
                    cornerRadius = corner,
                )
            }
            // A small dot under a day whose events didn't all fit.
            val dotRadius = OVERFLOW_DOT.toPx() / 2
            layout.hiddenPerColumn.forEachIndexed { column, hidden ->
                if (hidden > 0) {
                    drawCircle(
                        color = overflowColor,
                        radius = dotRadius,
                        center = Offset((column + 0.5f) * cellWidth, MAX_LANES * laneStep + dotRadius),
                    )
                }
            }
        }
    }
}

@Composable
private fun DayNumber(day: LocalDate, isToday: Boolean) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .padding(top = 1.dp)
            .size(DAY_CIRCLE)
            .then(if (isToday) Modifier.background(colors.primary, CircleShape) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = day.dayOfMonth.toString(),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
            color = if (isToday) colors.onPrimary else colors.onSurface,
        )
    }
}

private const val MONTHS_BACK = 3L
private const val MONTHS_AHEAD = 12L
private const val MAX_LANES = 3
private const val RELOAD_DEBOUNCE_MILLIS = 300L
private val GRID_SIDE_PADDING = 6.dp
private val DAY_CIRCLE = 20.dp
private val BAR_HEIGHT = 4.dp
private val LANE_GAP = 2.dp
private val BAR_INSET = 1.5.dp
private val OVERFLOW_DOT = 3.dp
private val BARS_HEIGHT = 22.dp
private val ROW_HEIGHT = 44.dp
/** Corner buttons sit on a circle this far out (of the screen radius), this many degrees from 12 o'clock. */
private const val CORNER_BUTTON_RADIUS_FRACTION = 0.84f
private const val CORNER_BUTTON_ANGLE_DEGREES = 36.0
// Clockwise from 12 o'clock: 135° is half past four, mirroring the corner buttons' distance.
private const val ADD_BUTTON_ANGLE_DEGREES = 135.0
private const val ADD_BUTTON_RADIUS_FRACTION = 0.84f
/** Keeps the Today pill clear of the round screen's bottom edge. */
private val TODAY_BUTTON_BOTTOM_PADDING = 12.dp
