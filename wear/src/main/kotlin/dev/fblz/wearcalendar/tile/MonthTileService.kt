package dev.fblz.wearcalendar.tile

import androidx.wear.protolayout.ColorBuilders
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.material3.MaterialScope
import androidx.wear.protolayout.material3.primaryLayout
import androidx.wear.protolayout.material3.text
import androidx.wear.protolayout.types.LayoutColor
import androidx.wear.protolayout.types.layoutString
import androidx.wear.tiles.Material3TileService
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import dev.fblz.wearcalendar.appGraph
import dev.fblz.wearcalendar.data.CalendarEvent
import dev.fblz.wearcalendar.format.EventFormat
import dev.fblz.wearcalendar.surfaces.Upcoming
import dev.fblz.wearcalendar.ui.Routes
import dev.fblz.wearcalendar.ui.month.weekOf
import dev.fblz.wearcalendar.ui.month.weeksInMonth
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/** This month as a mini grid: today circled, a dot in the first event's color on busy days. */
class MonthTileService : Material3TileService() {

    override suspend fun MaterialScope.tileResponse(requestParams: RequestBuilders.TileRequest): TileBuilders.Tile {
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val today = LocalDate.now(zone)
        val firstOfMonth = today.withDayOfMonth(1)
        val graph = appGraph
        val weekStart = graph.settings.weekStart
        val updated = lastUpdatedLabel(this@MonthTileService, now, zone)
        val eventsByDay = graph.repository.eventsByDay(firstOfMonth, firstOfMonth.plusMonths(1).minusDays(1), zone)
        // Only the day changing alters this tile.
        val timeline = timelineOf(now, listOf(Upcoming.nextMidnight(now, zone))) { at ->
            val day = java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
            layout(day, weekStart, eventsByDay, updated)
        }
        return TileBuilders.Tile.Builder()
            .setTileTimeline(timeline)
            .setFreshnessIntervalMillis(TILE_FRESHNESS_MILLIS)
            .build()
    }

    private fun MaterialScope.layout(
        today: LocalDate,
        weekStart: DayOfWeek,
        eventsByDay: Map<LocalDate, List<CalendarEvent>>,
        updated: String?,
    ): LayoutElement {
        val firstOfMonth = today.withDayOfMonth(1)
        // At midnight on the 1st the entry shows the new month without events; the
        // midnight push refresh reloads it right after.
        val cellWidth = ((deviceConfiguration.screenWidthDp * GRID_WIDTH_FRACTION) / 7f).toInt().toFloat()
        val grid = LayoutElementBuilders.Column.Builder()
            .addContent(weekdayRow(weekStart, cellWidth))
        var rowStart = weekOf(firstOfMonth, weekStart).first()
        repeat(weeksInMonth(firstOfMonth, weekStart)) {
            val row = LayoutElementBuilders.Row.Builder()
            for (offset in 0L until 7L) {
                val day = rowStart.plusDays(offset).takeIf { it.month == firstOfMonth.month }
                row.addContent(dayCell(day, today, day?.let { eventsByDay[it] }.orEmpty(), cellWidth))
            }
            grid.addContent(row.build())
            rowStart = rowStart.plusWeeks(1)
        }
        return primaryLayout(
            titleSlot = { text(EventFormat.monthName(today).layoutString) },
            mainSlot = { withLastUpdated(grid.build(), updated) },
            onClick = openApp(this@MonthTileService, Routes.MONTH, "month"),
        )
    }

    private fun MaterialScope.weekdayRow(weekStart: DayOfWeek, cellWidth: Float): LayoutElement {
        val row = LayoutElementBuilders.Row.Builder()
        for (offset in 0L until 7L) {
            val letter = weekStart.plus(offset).getDisplayName(TextStyle.NARROW, Locale.getDefault())
            row.addContent(cell(cellWidth, smallText(letter, colorScheme.onSurfaceVariant, bold = false)))
        }
        return row.build()
    }

    private fun MaterialScope.dayCell(day: LocalDate?, today: LocalDate, events: List<CalendarEvent>, cellWidth: Float): LayoutElement {
        if (day == null) return cell(cellWidth, null)
        val isToday = day == today
        val number = smallText(day.dayOfMonth.toString(), if (isToday) colorScheme.onPrimary else colorScheme.onSurface, bold = isToday)
        val numberBox = if (isToday) {
            LayoutElementBuilders.Box.Builder()
                .setWidth(dp(TODAY_CIRCLE_DP))
                .setHeight(dp(TODAY_CIRCLE_DP))
                .setModifiers(background(colorScheme.primary.toColorProp(), TODAY_CIRCLE_DP / 2))
                .addContent(number)
                .build()
        } else {
            number
        }
        val dot = events.firstOrNull()?.let { event ->
            LayoutElementBuilders.Box.Builder()
                .setWidth(dp(DOT_DP))
                .setHeight(dp(DOT_DP))
                .setModifiers(background(ColorBuilders.argb(event.color), DOT_DP / 2))
                .build()
        } ?: verticalSpace(DOT_DP)
        val column = LayoutElementBuilders.Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(numberBox)
            .addContent(dot)
            .build()
        return cell(cellWidth, column)
    }

    private fun cell(width: Float, content: LayoutElement?): LayoutElement {
        val box = LayoutElementBuilders.Box.Builder()
            .setWidth(dp(width))
            .setHeight(dp(CELL_HEIGHT_DP))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
        content?.let { box.addContent(it) }
        return box.build()
    }

    private fun smallText(value: String, color: LayoutColor, bold: Boolean): LayoutElement =
        LayoutElementBuilders.Text.Builder()
            .setText(value)
            .setMaxLines(1)
            .setFontStyle(
                LayoutElementBuilders.FontStyle.Builder()
                    .setSize(sp(TEXT_SP))
                    .setColor(color.toColorProp())
                    .setWeight(
                        if (bold) LayoutElementBuilders.FONT_WEIGHT_BOLD else LayoutElementBuilders.FONT_WEIGHT_NORMAL
                    )
                    .build()
            )
            .build()

    private fun background(color: ColorBuilders.ColorProp, radiusDp: Float): ModifiersBuilders.Modifiers =
        ModifiersBuilders.Modifiers.Builder()
            .setBackground(
                ModifiersBuilders.Background.Builder()
                    .setColor(color)
                    .setCorner(ModifiersBuilders.Corner.Builder().setRadius(dp(radiusDp)).build())
                    .build()
            )
            .build()

    private companion object {
        const val GRID_WIDTH_FRACTION = 0.74f
        const val CELL_HEIGHT_DP = 16f
        const val TODAY_CIRCLE_DP = 13f
        const val DOT_DP = 3f
        const val TEXT_SP = 10f
    }
}
