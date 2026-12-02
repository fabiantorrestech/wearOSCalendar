package dev.fblz.wearcalendar.complication

import android.app.PendingIntent
import android.graphics.drawable.Icon
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.MonochromaticImage
import androidx.wear.watchface.complications.data.MonochromaticImageComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import dev.fblz.wearcalendar.R
import dev.fblz.wearcalendar.ui.MainActivity

/** A plain calendar icon that opens the app. */
class LauncherComplicationService : SuspendingComplicationDataSourceService() {

    override fun getPreviewData(type: ComplicationType): ComplicationData? = data(type)

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? = data(request.complicationType)

    private fun data(type: ComplicationType): ComplicationData? {
        if (type != ComplicationType.MONOCHROMATIC_IMAGE) return null
        val open = PendingIntent.getActivity(
            this,
            0,
            MainActivity.intent(this, route = null),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return MonochromaticImageComplicationData.Builder(
            MonochromaticImage.Builder(Icon.createWithResource(this, R.drawable.ic_event)).build(),
            PlainComplicationText.Builder("Open calendar").build(),
        ).setTapAction(open).build()
    }
}
