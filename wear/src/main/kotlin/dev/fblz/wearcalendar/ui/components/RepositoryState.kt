package dev.fblz.wearcalendar.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import dev.fblz.wearcalendar.AppGraph
import dev.fblz.wearcalendar.appGraph
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce

/**
 * Loads data with [load] and loads it again whenever a calendar source or setting changes,
 * so every screen stays live while it's open. Starts at [initial] (usually null = loading).
 */
@OptIn(FlowPreview::class)
@Composable
fun <T> produceLiveState(vararg keys: Any?, initial: T, load: suspend AppGraph.() -> T): State<T> {
    val graph = LocalContext.current.appGraph
    return produceState(initial, *keys) {
        value = graph.load()
        graph.repository.changes()
            .debounce(RELOAD_DEBOUNCE_MILLIS)
            .collect { value = graph.load() }
    }
}

private const val RELOAD_DEBOUNCE_MILLIS = 300L
