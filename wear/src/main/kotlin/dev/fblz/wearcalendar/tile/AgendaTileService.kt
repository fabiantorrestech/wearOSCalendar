package dev.fblz.wearcalendar.tile

import android.content.Context
import androidx.wear.protolayout.ColorBuilders
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.material3.MaterialScope
import androidx.wear.protolayout.material3.primaryLayout
import androidx.wear.protolayout.material3.text
import androidx.wear.protolayout.material3.textEdgeButton
import androidx.wear.protolayout.types.layoutString
import androidx.wear.tiles.Material3TileService
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import dev.fblz.wearcalendar.appGraph
import dev.fblz.wearcalendar.data.CalendarEvent
import dev.fblz.wearcalendar.format.EventFormat
import dev.fblz.wearcalendar.surfaces.AgendaDay
import dev.fblz.wearcalendar.surfaces.AgendaEntry
import dev.fblz.wearcalendar.surfaces.AgendaPlan
import dev.fblz.wearcalendar.surfaces.Upcoming
import dev.fblz.wearcalendar.ui.Routes
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/**
 * Google Calendar widget style: each day's date on the left, its events as colored chips on the
 * right, and a "now" line with a dot between what has started and what's still to come. The
 * timeline moves the line at every event start and end without waking the app.
 */
class AgendaTileService : Material3TileService() {

    override suspend fun MaterialScope.tileResponse(requestParams: RequestBuilders.TileRequest): TileBuilders.Tile {
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val today = LocalDate.now(zone)
        val eventsByDay = appGraph.repository.eventsByDay(today, today.plusDays(HORIZON_DAYS), zone)
        val events = eventsByDay.values.flatten().distinctBy { it.key }
        val boundaries = Upcoming.boundaries(events, now, zone, withCountdown = false)
        val updated = lastUpdatedLabel(this@AgendaTileService, now, zone)
        val timeline = timelineOf(now, boundaries) { at -> layoutAt(eventsByDay, at, zone, updated) }
        return TileBuilders.Tile.Builder()
            .setTileTimeline(timeline)
            .setFreshnessIntervalMillis(TILE_FRESHNESS_MILLIS)
            .build()
    }

    private fun MaterialScope.layoutAt(
        eventsByDay: Map<LocalDate, List<CalendarEvent>>,
        at: Long,
        zone: ZoneId,
        updated: String?,
    ): LayoutElement {
        val today = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
        val plan = AgendaPlan.build(eventsByDay, at, today, keepPast = 1, maxEvents = MAX_CHIPS)
        return primaryLayout(
            // The title slot is otherwise empty here, so the "Updated …" line costs no chips.
            titleSlot = updated?.let { label -> { lastUpdatedText(label) } },
            mainSlot = {
                val column = LayoutElementBuilders.Column.Builder()
                    .setWidth(expand())
                    .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_START)
                plan.days.forEachIndexed { index, day ->
                    if (index > 0) column.addContent(verticalSpace(DAY_GAP_DP))
                    column.addContent(dayRow(day, today, zone))
                }
                column.build()
            },
            bottomSlot = {
                textEdgeButton(
                    onClick = openApp(this@AgendaTileService, Routes.AGENDA, "agenda"),
                    labelContent = {
                        text((if (plan.hiddenEvents > 0) "+${plan.hiddenEvents} more" else "Agenda").layoutString)
                    },
                )
            },
        )
    }

    /** Date block on the left, the day's chips (and the now line) on the right. */
    private fun MaterialScope.dayRow(day: AgendaDay, today: LocalDate, zone: ZoneId): LayoutElement {
        val entries = LayoutElementBuilders.Column.Builder()
            .setWidth(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_START)
        day.entries.forEachIndexed { index, entry ->
            if (index > 0) entries.addContent(verticalSpace(CHIP_GAP_DP))
            entries.addContent(
                when (entry) {
                    is AgendaEntry.Event -> chip(entry, day.date, zone)
                    AgendaEntry.Now -> nowLine()
                }
            )
        }
        return LayoutElementBuilders.Row.Builder()
            .setWidth(expand())
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_TOP)
            .addContent(dateBlock(day.date, isToday = day.date == today))
            .addContent(horizontalSpace(4f))
            .addContent(entries.build())
            .build()
    }

    /** "TUE" over a big "1"; today's number sits in a circle of the theme color. */
    private fun MaterialScope.dateBlock(date: LocalDate, isToday: Boolean): LayoutElement {
        val weekday = date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()).uppercase(Locale.getDefault())
        val number = plainText(
            date.dayOfMonth.toString(),
            sizeSp = NUMBER_SP,
            color = if (isToday) colorScheme.onPrimary.toColorProp() else colorScheme.onSurface.toColorProp(),
            bold = true,
        )
        val numberBox = LayoutElementBuilders.Box.Builder()
            .setWidth(dp(NUMBER_CIRCLE_DP))
            .setHeight(dp(NUMBER_CIRCLE_DP))
            .addContent(number)
        if (isToday) numberBox.setModifiers(rounded(colorScheme.primary.toColorProp(), NUMBER_CIRCLE_DP / 2))
        return LayoutElementBuilders.Column.Builder()
            .setWidth(dp(DATE_COLUMN_DP))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(
                plainText(
                    weekday,
                    sizeSp = WEEKDAY_SP,
                    color = (if (isToday) colorScheme.primary else colorScheme.onSurfaceVariant).toColorProp(),
                    bold = false,
                )
            )
            .addContent(numberBox.build())
            .build()
    }

    /** Filled chip in the calendar's color: "3:50 PM  Title" (all-day: just the title). */
    private fun chip(entry: AgendaEntry.Event, date: LocalDate, zone: ZoneId): LayoutElement {
        val context: Context = this
        val event = entry.event
        val label = if (event.allDay) event.title else "${EventFormat.time(context, event.beginMillis, zone)}  ${event.title}"
        val background = if (entry.past) dimmed(event.color) else event.color
        // Dimmed chips sit on black, so their text is light whatever the calendar color.
        val textColor = if (entry.past) PAST_TEXT else EventFormat.onColor(event.color)
        return LayoutElementBuilders.Box.Builder()
            .setWidth(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_START)
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setBackground(
                        ModifiersBuilders.Background.Builder()
                            .setColor(ColorBuilders.argb(background))
                            .setCorner(ModifiersBuilders.Corner.Builder().setRadius(dp(CHIP_CORNER_DP)).build())
                            .build()
                    )
                    .setPadding(
                        ModifiersBuilders.Padding.Builder()
                            .setStart(dp(6f)).setEnd(dp(6f)).setTop(dp(2f)).setBottom(dp(2f))
                            .build()
                    )
                    .setClickable(openApp(context, Routes.event(event.key, date), "e-$date-${event.key}"))
                    .build()
            )
            .addContent(plainText(label, sizeSp = CHIP_SP, color = ColorBuilders.argb(textColor), bold = false))
            .build()
    }

    /** A dot and a line across the chip column, like Google Calendar's current-time marker. */
    private fun MaterialScope.nowLine(): LayoutElement {
        val color = colorScheme.error.toColorProp()
        return LayoutElementBuilders.Row.Builder()
            .setWidth(expand())
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(
                LayoutElementBuilders.Box.Builder()
                    .setWidth(dp(NOW_DOT_DP))
                    .setHeight(dp(NOW_DOT_DP))
                    .setModifiers(rounded(color, NOW_DOT_DP / 2))
                    .build()
            )
            .addContent(
                LayoutElementBuilders.Box.Builder()
                    .setWidth(expand())
                    .setHeight(dp(NOW_LINE_DP))
                    .setModifiers(rounded(color, NOW_LINE_DP / 2))
                    .build()
            )
            .build()
    }

    private fun plainText(value: String, sizeSp: Float, color: ColorBuilders.ColorProp, bold: Boolean): LayoutElement =
        LayoutElementBuilders.Text.Builder()
            .setText(value)
            .setMaxLines(1)
            .setOverflow(LayoutElementBuilders.TEXT_OVERFLOW_ELLIPSIZE)
            .setMultilineAlignment(LayoutElementBuilders.TEXT_ALIGN_START)
            .setFontStyle(
                LayoutElementBuilders.FontStyle.Builder()
                    .setSize(sp(sizeSp))
                    .setColor(color)
                    .setWeight(if (bold) LayoutElementBuilders.FONT_WEIGHT_BOLD else LayoutElementBuilders.FONT_WEIGHT_NORMAL)
                    .build()
            )
            .build()

    private fun rounded(color: ColorBuilders.ColorProp, radiusDp: Float): ModifiersBuilders.Modifiers =
        ModifiersBuilders.Modifiers.Builder()
            .setBackground(
                ModifiersBuilders.Background.Builder()
                    .setColor(color)
                    .setCorner(ModifiersBuilders.Corner.Builder().setRadius(dp(radiusDp)).build())
                    .build()
            )
            .build()

    /** Finished events: same hue at 40% opacity. */
    private fun dimmed(color: Int): Int = (color and 0x00FFFFFF) or (PAST_ALPHA shl 24)

    private companion object {
        const val HORIZON_DAYS = 7L
        const val MAX_CHIPS = 5
        const val DATE_COLUMN_DP = 30f
        const val NUMBER_CIRCLE_DP = 22f
        const val WEEKDAY_SP = 9f
        const val NUMBER_SP = 14f
        const val CHIP_SP = 11f
        const val CHIP_CORNER_DP = 6f
        const val CHIP_GAP_DP = 3f
        const val DAY_GAP_DP = 5f
        const val NOW_DOT_DP = 6f
        const val NOW_LINE_DP = 2f
        const val PAST_ALPHA = 0x66
        /** 70% white. */
        const val PAST_TEXT = 0xB3FFFFFF.toInt()
    }
}
