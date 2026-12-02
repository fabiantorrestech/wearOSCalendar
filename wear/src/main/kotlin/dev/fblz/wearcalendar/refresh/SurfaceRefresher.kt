package dev.fblz.wearcalendar.refresh

import android.content.ComponentName
import android.content.Context
import android.util.Log
import androidx.wear.tiles.TileService
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import dev.fblz.wearcalendar.complication.NextEventComplicationService
import dev.fblz.wearcalendar.tile.AgendaTileService
import dev.fblz.wearcalendar.tile.MonthTileService
import dev.fblz.wearcalendar.tile.NextEventTileService

/**
 * Asks Wear OS to re-request every tile and complication. Called after anything that changes
 * what they show (calendar change, Google sync, settings, midnight). Between those, their
 * timelines flip content at event boundaries on their own.
 */
class SurfaceRefresher(private val context: Context) {

    fun refreshAll() {
        val tiles = TileService.getUpdater(context)
        TILES.forEach { tiles.requestUpdate(it) }
        COMPLICATIONS.forEach {
            ComplicationDataSourceUpdateRequester.create(context, ComponentName(context, it)).requestUpdateAll()
        }
        Log.d(TAG, "Asked tiles and complications to refresh")
    }

    private companion object {
        const val TAG = "WearCalendar"
        val TILES = listOf(
            NextEventTileService::class.java,
            AgendaTileService::class.java,
            MonthTileService::class.java,
        )
        val COMPLICATIONS = listOf(NextEventComplicationService::class.java)
    }
}
