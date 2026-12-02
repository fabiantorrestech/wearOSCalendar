package dev.fblz.wearcalendar.tile

import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.material3.CardColors
import androidx.wear.protolayout.material3.MaterialScope
import androidx.wear.protolayout.material3.Typography
import androidx.wear.protolayout.material3.primaryLayout
import androidx.wear.protolayout.material3.text
import androidx.wear.protolayout.material3.textEdgeButton
import androidx.wear.protolayout.material3.titleCard
import androidx.wear.protolayout.types.LayoutString
import androidx.wear.protolayout.types.argb
import androidx.wear.protolayout.types.layoutString
import androidx.wear.tiles.Material3TileService
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import dev.fblz.wearcalendar.data.CalendarEvent
import dev.fblz.wearcalendar.format.EventFormat
import dev.fblz.wearcalendar.surfaces.Upcoming
import dev.fblz.wearcalendar.ui.Routes
import java.time.ZoneId

/**
 * The event in progress or coming up next, as a card in its calendar color. Within an hour
 * of the start the headline counts down live; it flips to the following event when this one
 * ends, all without the app running (timeline).
 */
class NextEventTileService : Material3TileService() {

    override suspend fun MaterialScope.tileResponse(requestParams: RequestBuilders.TileRequest): TileBuilders.Tile {
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val events = Upcoming.load(this@NextEventTileService, now, zone)
        val updated = lastUpdatedLabel(this@NextEventTileService, now, zone)
        val timeline = timelineOf(now, Upcoming.boundaries(events, now, zone)) { at -> layoutAt(events, at, zone, updated) }
        return TileBuilders.Tile.Builder()
            .setTileTimeline(timeline)
            .setFreshnessIntervalMillis(TILE_FRESHNESS_MILLIS)
            .build()
    }

    private fun MaterialScope.layoutAt(events: List<CalendarEvent>, at: Long, zone: ZoneId, updated: String?): LayoutElement {
        val event = Upcoming.focusAt(events, at)
        return primaryLayout(
            titleSlot = { text(headline(event, at, zone)) },
            mainSlot = {
                val content = if (event == null) {
                    text("No upcoming events".layoutString, typography = Typography.BODY_MEDIUM, maxLines = 2)
                } else {
                    eventCard(event, zone)
                }
                withLastUpdated(content, updated)
            },
            bottomSlot = {
                textEdgeButton(
                    onClick = openApp(this@NextEventTileService, Routes.AGENDA, "agenda"),
                    labelContent = { text("Agenda".layoutString) },
                )
            },
        )
    }

    private fun headline(event: CalendarEvent?, at: Long, zone: ZoneId): LayoutString = when {
        event == null -> "Calendar".layoutString
        event.isOngoingAt(at) -> "Until ${EventFormat.time(this, event.endMillis, zone)}".layoutString
        event.beginMillis - at <= Upcoming.COUNTDOWN_WINDOW_MILLIS -> countdownText(event.beginMillis, at)
        else -> EventFormat.startsLabel(this, event, at, zone).layoutString
    }

    private fun MaterialScope.eventCard(event: CalendarEvent, zone: ZoneId): LayoutElement {
        val onColor = EventFormat.onColor(event.color).argb
        val detail = event.location ?: EventFormat.timeRange(this@NextEventTileService, event, zone)
        return titleCard(
            onClick = openApp(this@NextEventTileService, Routes.event(event.key, event.startDate(zone)), "event"),
            title = { text(event.title.layoutString, maxLines = 2) },
            content = { text(detail.layoutString, maxLines = 1) },
            colors = CardColors(backgroundColor = event.color.argb, titleColor = onColor, contentColor = onColor),
        )
    }
}
