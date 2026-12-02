package dev.fblz.wearcalendar.tile

import android.content.Context
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.expression.DynamicBuilders.DynamicInstant
import androidx.wear.protolayout.expression.DynamicBuilders.DynamicString
import androidx.wear.protolayout.material3.MaterialScope
import androidx.wear.protolayout.material3.Typography
import androidx.wear.protolayout.material3.text
import androidx.wear.protolayout.types.LayoutColor
import androidx.wear.protolayout.types.LayoutString
import androidx.wear.protolayout.types.asLayoutConstraint
import androidx.wear.protolayout.types.asLayoutString
import androidx.wear.protolayout.types.layoutString
import dev.fblz.wearcalendar.appGraph
import dev.fblz.wearcalendar.format.EventFormat
import dev.fblz.wearcalendar.ui.MainActivity
import java.time.Instant
import java.time.ZoneId

/** Tiles re-request at least this often, as a safety net behind timelines and push updates. */
internal const val TILE_FRESHNESS_MILLIS = 60 * 60_000L

/** Tap target that opens the app, optionally at a screen (see Routes). */
internal fun openApp(context: Context, route: String?, id: String): ModifiersBuilders.Clickable {
    val activity = ActionBuilders.AndroidActivity.Builder()
        .setPackageName(context.packageName)
        .setClassName(MainActivity::class.java.name)
    if (route != null) {
        activity.addKeyToExtraMapping(
            MainActivity.EXTRA_ROUTE,
            ActionBuilders.AndroidStringExtra.Builder().setValue(route).build(),
        )
    }
    return ModifiersBuilders.Clickable.Builder()
        .setId(id)
        .setOnClick(ActionBuilders.LaunchAction.Builder().setAndroidActivity(activity.build()).build())
        .build()
}

/**
 * A timeline with one entry per stretch: [nowMillis] until the first boundary, then from each
 * boundary to the next; the last entry stays until the tile is requested again.
 */
internal fun timelineOf(
    nowMillis: Long,
    boundaries: List<Long>,
    layoutAt: (Long) -> LayoutElement,
): TimelineBuilders.Timeline {
    val starts = listOf(nowMillis) + boundaries
    val timeline = TimelineBuilders.Timeline.Builder()
    starts.forEachIndexed { index, start ->
        val validity = TimelineBuilders.TimeInterval.Builder()
        if (index > 0) validity.setStartMillis(start)
        boundaries.getOrNull(index)?.let { validity.setEndMillis(it) }
        timeline.addTimelineEntry(
            TimelineBuilders.TimelineEntry.Builder()
                .setLayout(LayoutElementBuilders.Layout.fromLayoutElement(layoutAt(start)))
                .setValidity(validity.build())
                .build()
        )
    }
    return timeline.build()
}

/**
 * "Updated 1:05 PM": the last time any account pulled events. Null without accounts, since the
 * watch's own calendar store is always current.
 */
internal suspend fun lastUpdatedLabel(context: Context, nowMillis: Long, zone: ZoneId): String? {
    val graph = context.appGraph
    if (graph.accountStore.accounts.value.isEmpty()) return null
    val syncedAt = graph.accountSync.lastSyncedAtMillis()
    return if (syncedAt > 0) EventFormat.updatedLabel(context, syncedAt, nowMillis, zone) else "Not synced yet"
}

/** The small, dim "Updated …" line. */
internal fun MaterialScope.lastUpdatedText(label: String): LayoutElement =
    text(label.layoutString, typography = Typography.BODY_EXTRA_SMALL, color = colorScheme.onSurfaceVariant, maxLines = 1)

/** [content] with the "Updated …" line under it, or just [content] when there's no label. */
internal fun MaterialScope.withLastUpdated(content: LayoutElement, label: String?): LayoutElement {
    if (label == null) return content
    // Full width, or cards inside (which fill their parent) shrink to nothing.
    return LayoutElementBuilders.Column.Builder()
        .setWidth(expand())
        .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
        .addContent(content)
        .addContent(verticalSpace(2f))
        .addContent(lastUpdatedText(label))
        .build()
}

/** "In 12 min", counting down live on the watch (no tile refresh needed). */
internal fun countdownText(beginMillis: Long, atMillis: Long): LayoutString {
    val staticMinutes = ((beginMillis - atMillis + 59_999) / 60_000).coerceAtLeast(1)
    // Round up: at 9 min 30 s it says "In 10 min", like a calendar would.
    val minutes = DynamicInstant.platformTimeWithSecondsPrecision()
        .durationUntil(DynamicInstant.withSecondsPrecision(Instant.ofEpochMilli(beginMillis)))
        .toIntSeconds()
        .plus(59)
        .div(60)
    return DynamicString.constant("In ")
        .concat(minutes.format())
        .concat(DynamicString.constant(" min"))
        .asLayoutString("In $staticMinutes min", "In 00 min".asLayoutConstraint())
}

/** A rounded color stripe, the tile version of the app's event card stripe. */
internal fun colorStripe(color: Int, heightDp: Float): LayoutElement =
    LayoutElementBuilders.Box.Builder()
        .setWidth(dp(4f))
        .setHeight(dp(heightDp))
        .setModifiers(
            ModifiersBuilders.Modifiers.Builder()
                .setBackground(
                    ModifiersBuilders.Background.Builder()
                        .setColor(ColorBuilders.argb(color))
                        .setCorner(ModifiersBuilders.Corner.Builder().setRadius(dp(2f)).build())
                        .build()
                )
                .build()
        )
        .build()

/** A theme color as a ColorProp, keeping its dynamic (watch-face) value when it has one. */
internal fun LayoutColor.toColorProp(): ColorBuilders.ColorProp {
    val builder = ColorBuilders.ColorProp.Builder(staticArgb)
    dynamicArgb?.let { builder.setDynamicValue(it) }
    return builder.build()
}

internal fun horizontalSpace(widthDp: Float): LayoutElement =
    LayoutElementBuilders.Spacer.Builder().setWidth(dp(widthDp)).build()

internal fun verticalSpace(heightDp: Float): LayoutElement =
    LayoutElementBuilders.Spacer.Builder().setHeight(dp(heightDp)).build()
