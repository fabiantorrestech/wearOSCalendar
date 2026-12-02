package dev.fblz.wearcalendar.complication

import android.app.PendingIntent
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Log
import androidx.wear.protolayout.expression.DynamicBuilders.DynamicInstant
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationText
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.CountDownTimeReference
import androidx.wear.watchface.complications.data.LongTextComplicationData
import androidx.wear.watchface.complications.data.MonochromaticImage
import androidx.wear.watchface.complications.data.NoDataComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.data.TimeDifferenceComplicationText
import androidx.wear.watchface.complications.data.TimeDifferenceStyle
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceService
import androidx.wear.watchface.complications.datasource.ComplicationDataTimeline
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.TimeInterval
import androidx.wear.watchface.complications.datasource.TimelineEntry
import dev.fblz.wearcalendar.R
import dev.fblz.wearcalendar.data.CalendarEvent
import dev.fblz.wearcalendar.format.EventFormat
import dev.fblz.wearcalendar.surfaces.Upcoming
import dev.fblz.wearcalendar.ui.MainActivity
import dev.fblz.wearcalendar.ui.Routes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * Next event for the watch face, live:
 * - Short text: countdown ("12m", "3h") under the event title; "Now" while it runs.
 * - Long text: event title, with "10:30 · in 12 min" above it.
 * - Ranged value: a ring that fills while the event runs.
 *
 * Countdowns are time-dependent text the watch face updates itself; the timeline switches to
 * the following event when one ends. The app only wakes for real calendar changes.
 */
class NextEventComplicationService : ComplicationDataSourceService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onComplicationRequest(request: ComplicationRequest, listener: ComplicationRequestListener) {
        scope.launch {
            val timeline = try {
                buildTimeline(request.complicationType)
            } catch (e: Exception) {
                Log.w(TAG, "Complication data failed", e)
                null
            }
            if (timeline != null) listener.onComplicationDataTimeline(timeline) else listener.onComplicationData(null)
        }
    }

    override fun getPreviewData(type: ComplicationType): ComplicationData? {
        val previewStart = System.currentTimeMillis() + 12 * 60_000L
        val preview = CalendarEvent(
            key = "preview", source = dev.fblz.wearcalendar.data.SourceType.WEAR_STORE, calendarKey = "preview",
            calendarName = "", title = "Team sync", location = null, description = null,
            beginMillis = previewStart, endMillis = previewStart + 30 * 60_000L, allDay = false, color = 0,
        )
        return dataAt(this, type, preview, System.currentTimeMillis(), tapAction = null)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun buildTimeline(type: ComplicationType): ComplicationDataTimeline? {
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val events = Upcoming.load(this, now, zone)
        val boundaries = Upcoming.boundaries(events, now, zone)

        fun entryAt(at: Long): ComplicationData? {
            val event = Upcoming.focusAt(events, at)
            return dataAt(this, type, event, at, tapAction(event, zone))
        }

        // The default covers now until the first boundary. The last entry gets a day: the
        // default would otherwise come back after it, showing an event that's over.
        val default = entryAt(now) ?: return null
        val entries = boundaries.mapIndexedNotNull { index, start ->
            val end = boundaries.getOrNull(index + 1) ?: (start + LAST_ENTRY_MILLIS)
            entryAt(start)?.let { TimelineEntry(TimeInterval(Instant.ofEpochMilli(start), Instant.ofEpochMilli(end)), it) }
        }
        return ComplicationDataTimeline(default, entries)
    }

    private fun tapAction(event: CalendarEvent?, zone: ZoneId): PendingIntent {
        val route = event?.let { Routes.event(it.key, it.startDate(zone)) } ?: Routes.AGENDA
        return PendingIntent.getActivity(
            this,
            route.hashCode(),
            MainActivity.intent(this, route),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private companion object {
        const val TAG = "WearCalendar"
        const val LAST_ENTRY_MILLIS = 24 * 60 * 60_000L

        fun dataAt(
            context: Context,
            type: ComplicationType,
            event: CalendarEvent?,
            at: Long,
            tapAction: PendingIntent?,
        ): ComplicationData? {
            val icon = MonochromaticImage.Builder(Icon.createWithResource(context, R.drawable.ic_event)).build()
            if (event == null) return emptyData(type, icon, tapAction)
            val ongoing = event.isOngoingAt(at)
            val title = plain(event.title)
            val description = plain(
                if (ongoing) "${event.title}, now" else "${event.title} at ${EventFormat.time(context, event.beginMillis)}"
            )
            // Live countdown to the start, e.g. "12m" / "3h".
            val countdown = TimeDifferenceComplicationText.Builder(
                TimeDifferenceStyle.SHORT_SINGLE_UNIT,
                CountDownTimeReference(Instant.ofEpochMilli(event.beginMillis)),
            ).setMinimumTimeUnit(TimeUnit.MINUTES).build()
            val whenText: ComplicationText = if (ongoing) plain("Now") else countdown

            return when (type) {
                ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(whenText, description)
                    .setTitle(title)
                    .setMonochromaticImage(icon)
                    .setTapAction(tapAction)
                    .build()
                ComplicationType.LONG_TEXT -> {
                    val startClock = EventFormat.time(context, event.beginMillis)
                    val header: ComplicationText = if (ongoing) {
                        plain("Now · until ${EventFormat.time(context, event.endMillis)}")
                    } else {
                        TimeDifferenceComplicationText.Builder(
                            TimeDifferenceStyle.SHORT_DUAL_UNIT,
                            CountDownTimeReference(Instant.ofEpochMilli(event.beginMillis)),
                        ).setMinimumTimeUnit(TimeUnit.MINUTES).setText("$startClock · in ^1").build()
                    }
                    LongTextComplicationData.Builder(title, description)
                        .setTitle(header)
                        .setMonochromaticImage(icon)
                        .setTapAction(tapAction)
                        .build()
                }
                ComplicationType.RANGED_VALUE -> rangedValue(event, ongoing, whenText, title, description, icon, tapAction)
                else -> null
            }
        }

        private fun rangedValue(
            event: CalendarEvent,
            ongoing: Boolean,
            whenText: ComplicationText,
            title: ComplicationText,
            description: ComplicationText,
            icon: MonochromaticImage,
            tapAction: PendingIntent?,
        ): ComplicationData {
            val durationSeconds = ((event.endMillis - event.beginMillis) / 1000).toFloat().coerceAtLeast(1f)
            val elapsedNow = ((System.currentTimeMillis() - event.beginMillis) / 1000f).coerceIn(0f, durationSeconds)
            val builder = when {
                !ongoing -> RangedValueComplicationData.Builder(0f, 0f, 1f, description)
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                    // Seconds elapsed since the start, computed by the watch face every second.
                    val elapsedSeconds = DynamicInstant.withSecondsPrecision(Instant.ofEpochMilli(event.beginMillis))
                        .durationUntil(DynamicInstant.platformTimeWithSecondsPrecision())
                        .toIntSeconds()
                        .asFloat()
                    RangedValueComplicationData.Builder(elapsedSeconds, elapsedNow, 0f, durationSeconds, description)
                }
                // Older watches: a static value, refreshed every UPDATE_PERIOD_SECONDS.
                else -> RangedValueComplicationData.Builder(elapsedNow, 0f, durationSeconds, description)
            }
            return builder
                .setText(whenText)
                .setTitle(title)
                .setMonochromaticImage(icon)
                .setTapAction(tapAction)
                .build()
        }

        private fun emptyData(type: ComplicationType, icon: MonochromaticImage, tapAction: PendingIntent?): ComplicationData =
            when (type) {
                ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(plain("—"), plain("No upcoming events"))
                    .setMonochromaticImage(icon)
                    .setTapAction(tapAction)
                    .build()
                ComplicationType.LONG_TEXT -> LongTextComplicationData.Builder(plain("No upcoming events"), plain("No upcoming events"))
                    .setMonochromaticImage(icon)
                    .setTapAction(tapAction)
                    .build()
                ComplicationType.RANGED_VALUE -> RangedValueComplicationData.Builder(0f, 0f, 1f, plain("No upcoming events"))
                    .setText(plain("—"))
                    .setMonochromaticImage(icon)
                    .setTapAction(tapAction)
                    .build()
                else -> NoDataComplicationData()
            }

        private fun plain(text: String) = PlainComplicationText.Builder(text).build()
    }
}
