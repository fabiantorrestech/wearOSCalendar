package dev.fblz.wearcalendar.ui.day

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.wear.compose.foundation.GestureInclusion
import androidx.wear.compose.foundation.pager.HorizontalPager
import androidx.wear.compose.foundation.pager.PagerDefaults
import androidx.wear.compose.foundation.pager.rememberPagerState
import androidx.wear.compose.material3.AnimatedPage
import androidx.wear.compose.material3.HorizontalPagerScaffold
import androidx.compose.ui.res.painterResource
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import dev.fblz.wearcalendar.R
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import dev.fblz.wearcalendar.data.CalendarEvent
import dev.fblz.wearcalendar.format.EventFormat
import dev.fblz.wearcalendar.ui.components.EventCard
import dev.fblz.wearcalendar.ui.components.produceLiveState
import java.time.LocalDate
import kotlin.math.cos
import kotlin.math.sin

/**
 * Days side by side, opened on [startDate]: swipe left for the next day, right for the one before.
 * Back is a swipe from the left edge (the pager's edge zone), as in any Wear OS pager.
 */
@Composable
fun DayPagerScreen(
    startDate: LocalDate,
    onEventClick: (CalendarEvent, LocalDate) -> Unit,
    onAddClick: (LocalDate) -> Unit,
    onBack: () -> Unit,
) {
    val pagerState = rememberPagerState(initialPage = PAGER_DAYS_EACH_WAY) { PAGER_DAYS_EACH_WAY * 2 + 1 }
    Box(modifier = Modifier.fillMaxSize()) {
        // No page dots: hundreds of days make them meaningless; the header names the day.
        HorizontalPagerScaffold(pagerState = pagerState, pageIndicator = null) {
            HorizontalPager(state = pagerState, gestureInclusion = LeftEdgeGoesBack) { page ->
                val date = startDate.plusDays((page - PAGER_DAYS_EACH_WAY).toLong())
                AnimatedPage(pageIndex = page, pagerState = pagerState) {
                    DayScreen(
                        date = date,
                        onEventClick = { onEventClick(it, date) },
                        onAddClick = { onAddClick(date) },
                    )
                }
            }
        }
        // Sideways swipes change the day, so "back" gets its own button; fixed, not paged.
        BackButton(onBack)
    }
}

/**
 * Back arrow at about 2 o'clock, where the month screen has its Settings button: on a circle
 * inside the screen edge (round screens cut off the real corner) and below the clock.
 */
@Composable
private fun BoxScope.BackButton(onClick: () -> Unit) {
    BoxWithConstraints(modifier = Modifier.matchParentSize()) {
        val radius = minOf(maxWidth, maxHeight) / 2
        val angle = Math.toRadians(BACK_BUTTON_ANGLE_DEGREES)
        val half = IconButtonDefaults.ExtraSmallButtonSize / 2
        val x = maxWidth / 2 + radius * BACK_BUTTON_RADIUS_FRACTION * sin(angle).toFloat() - half
        val y = maxHeight / 2 - radius * BACK_BUTTON_RADIUS_FRACTION * cos(angle).toFloat() - half
        FilledTonalIconButton(
            onClick = onClick,
            modifier = Modifier.offset(x = x, y = y).size(IconButtonDefaults.ExtraSmallButtonSize),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_arrow_back),
                contentDescription = "Back",
                modifier = Modifier.size(IconButtonDefaults.SmallIconSize),
            )
        }
    }
}

/**
 * The stock pager only lets the left-edge swipe go back on its first page; this day pager opens
 * in the middle, so the left edge is kept for "back" on every page.
 */
private object LeftEdgeGoesBack : GestureInclusion {
    override fun ignoreGestureStart(offset: Offset, layoutCoordinates: LayoutCoordinates): Boolean {
        val x = layoutCoordinates.localToRoot(offset).x
        val screenWidth = layoutCoordinates.findRootCoordinates().size.width
        return x < screenWidth * PagerDefaults.LeftEdgeZoneFraction
    }
}

/** All events of one day, all-day first, with a + button to add one. */
@Composable
private fun DayScreen(date: LocalDate, onEventClick: (CalendarEvent) -> Unit, onAddClick: () -> Unit) {
    val events by produceLiveState(date, initial = null as List<CalendarEvent>?) {
        repository.eventsBetween(date, date)
    }
    val listState = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()

    ScreenScaffold(
        scrollState = listState,
        edgeButton = {
            EdgeButton(onClick = onAddClick) {
                Icon(painter = painterResource(R.drawable.ic_add), contentDescription = "New event")
            }
        },
    ) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding) {
            item {
                ListHeader(
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) {
                    // Pushed down so the fixed back button above it never covers the date.
                    Text(EventFormat.dayLabel(date, LocalDate.now()), modifier = Modifier.padding(top = HEADER_TOP_PADDING))
                }
            }
            val loaded = events
            when {
                loaded == null -> item { Message("Loading…") }
                loaded.isEmpty() -> item { Message("No events") }
                else -> items(loaded.size, key = { loaded[it].key }) { index ->
                    val event = loaded[index]
                    EventCard(
                        event = event,
                        onClick = { onEventClick(event) },
                        modifier = Modifier.transformedHeight(this, spec),
                        transformation = SurfaceTransformation(spec),
                    )
                }
            }
        }
    }
}

@Composable
internal fun Message(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** How far the day pager reaches from the day it opened on, in each direction. */
private const val PAGER_DAYS_EACH_WAY = 366

// Same spot as the month screen's Settings button (MonthScreen CORNER_BUTTON_*).
private const val BACK_BUTTON_ANGLE_DEGREES = 36.0
private const val BACK_BUTTON_RADIUS_FRACTION = 0.84f
private val HEADER_TOP_PADDING = 18.dp
