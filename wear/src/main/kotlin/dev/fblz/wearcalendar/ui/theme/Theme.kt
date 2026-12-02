package dev.fblz.wearcalendar.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.dynamicColorScheme

/**
 * Material 3 Expressive. On Wear OS 6 Pixel watches the colors follow the watch face
 * (dynamic color); elsewhere the default Material 3 palette.
 */
@Composable
fun WearCalendarTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val colorScheme = remember { dynamicColorScheme(context) ?: ColorScheme() }
    MaterialTheme(colorScheme = colorScheme, content = content)
}
