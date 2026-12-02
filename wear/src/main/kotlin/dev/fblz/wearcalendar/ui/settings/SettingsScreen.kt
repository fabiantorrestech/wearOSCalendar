package dev.fblz.wearcalendar.ui.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import dev.fblz.wearcalendar.R
import dev.fblz.wearcalendar.appGraph
import dev.fblz.wearcalendar.data.Settings
import dev.fblz.wearcalendar.data.accounts.SyncOutcome
import dev.fblz.wearcalendar.format.EventFormat
import dev.fblz.wearcalendar.ui.components.produceLiveState
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale

/** Refresh, accounts (ADR 5), phone calendars, calendar visibility, week start, sync interval. */
@Composable
fun SettingsScreen(
    hasCalendarAccess: Boolean,
    onRequestCalendarAccess: () -> Unit,
    onCalendarsClick: () -> Unit,
    onAccountClick: (String) -> Unit,
    onAddAccountClick: () -> Unit,
) {
    val context = LocalContext.current
    val graph = context.appGraph
    val settings = graph.settings
    val scope = rememberCoroutineScope()
    val accountList by graph.accountStore.accounts.collectAsState()
    val errors by graph.accountSync.errors.collectAsState()
    val queued by graph.pendingChanges.changes.collectAsState()
    val refused by graph.pendingChanges.refused.collectAsState()
    val syncedAt by produceLiveState(accountList, initial = emptyMap<String, Long>()) {
        accountList.associate { it.id to accountSync.lastSyncedAtMillis(it) }
    }
    val wearStoreEnabled by produceLiveState(initial = settings.wearStoreEnabled) { settings.wearStoreEnabled }
    val weekStart by produceLiveState(initial = settings.weekStart) { settings.weekStart }
    val syncHours by produceLiveState(initial = settings.syncHours) { settings.syncHours }
    var refreshing by remember { mutableStateOf(false) }
    var refreshResult by remember { mutableStateOf<String?>(null) }

    val listState = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()

    ScreenScaffold(scrollState = listState) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding) {
            item {
                ListHeader(
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) { Text("Settings") }
            }
            item {
                Button(
                    onClick = {
                        if (refreshing) return@Button
                        refreshing = true
                        scope.launch {
                            try {
                                // Changes made offline go first, so the sync already has them (ADR 8).
                                if (graph.pendingChanges.changes.value.isNotEmpty()) graph.eventWriter.pushPending()
                                val outcome = graph.accountSync.syncAll()
                                graph.repository.requestReload()
                                graph.surfaceRefresher.refreshAll()
                                refreshResult = if (outcome is SyncOutcome.Failed) "Some accounts failed" else null
                            } finally {
                                refreshing = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    label = { Text(if (refreshing) "Refreshing…" else "Refresh") },
                        icon = { RowIcon(R.drawable.ic_refresh) },
                    secondaryLabel = {
                        Text(if (refreshing) "Pulling new events" else refreshResult ?: "Pull new events, update tiles")
                    },
                )
            }
            // Last time any account pulled events; the line updates when a sync lands.
            syncedAt.values.maxOrNull()?.let { lastSynced ->
                item {
                    Text(
                        text = if (lastSynced > 0) {
                            EventFormat.updatedLabel(context, lastSynced, System.currentTimeMillis())
                        } else {
                            "Not synced yet"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            // Offline changes still waiting, and ones the server refused (ADR 8).
            if (queued.isNotEmpty()) {
                item {
                    Text(
                        text = if (queued.size == 1) "1 change waiting to sync" else "${queued.size} changes waiting to sync",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            refused.forEach { line ->
                item {
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    )
                }
            }
            if (refused.isNotEmpty()) {
                item {
                    FilledTonalButton(
                        onClick = { scope.launch { graph.pendingChanges.clearRefused() } },
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                        transformation = SurfaceTransformation(spec),
                        icon = { RowIcon(R.drawable.ic_delete) },
                        label = { Text("Clear these") },
                    )
                }
            }

            if (!hasCalendarAccess) {
                item {
                    Button(
                        onClick = onRequestCalendarAccess,
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                        transformation = SurfaceTransformation(spec),
                        label = { Text("Allow calendar access") },
                        icon = { RowIcon(R.drawable.ic_lock) },
                        secondaryLabel = { Text("Needed for phone calendars") },
                    )
                }
            }

            item {
                ListHeader(
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) { Text("Accounts") }
            }
            accountList.forEach { account ->
                item(key = "account-${account.id}") {
                    FilledTonalButton(
                        onClick = { onAccountClick(account.id) },
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                        transformation = SurfaceTransformation(spec),
                        label = { Text(account.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        icon = { RowIcon(accountIcon(account)) },
                        secondaryLabel = {
                            val status = errors[account.id]?.let { "Failed" }
                                ?: syncedAt[account.id]?.takeIf { it > 0 }?.let { "Synced ${EventFormat.time(context, it)}" }
                                ?: "Not synced yet"
                            Text("${account.provider.label} · $status", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                    )
                }
            }
            item {
                Button(
                    onClick = onAddAccountClick,
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    label = { Text("Add account") },
                        icon = { RowIcon(R.drawable.ic_person_add) },
                    secondaryLabel = { Text("Google, Microsoft, iCloud, CalDAV, link") },
                )
            }
            if (accountList.isNotEmpty()) {
                item {
                    FilledTonalButton(
                        onClick = {
                            settings.syncHours = nextSyncHours(syncHours)
                            graph.refreshScheduler.rescheduleSync()
                        },
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                        transformation = SurfaceTransformation(spec),
                        label = { Text("Sync every") },
                        icon = { RowIcon(R.drawable.ic_schedule) },
                        secondaryLabel = { Text(if (syncHours == 1) "1 hour" else "$syncHours hours") },
                    )
                }
            }

            item {
                ListHeader(
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) { Text("Calendars") }
            }
            item {
                SwitchButton(
                    checked = wearStoreEnabled,
                    onCheckedChange = { settings.wearStoreEnabled = it },
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    label = { Text("Phone calendars") },
                        icon = { RowIcon(R.drawable.ic_smartphone) },
                    secondaryLabel = { Text("Next few days only") },
                )
            }
            item {
                FilledTonalButton(
                    onClick = onCalendarsClick,
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    label = { Text("Show calendars") },
                        icon = { RowIcon(R.drawable.ic_visibility) },
                    secondaryLabel = { Text("Pick which to show") },
                )
            }
            item {
                FilledTonalButton(
                    onClick = { settings.weekStart = nextWeekStart(weekStart) },
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    label = { Text("Week starts on") },
                        icon = { RowIcon(R.drawable.ic_date_range) },
                    secondaryLabel = { Text(weekStart.getDisplayName(TextStyle.FULL, Locale.getDefault())) },
                )
            }
        }
    }
}

private fun nextWeekStart(current: DayOfWeek): DayOfWeek = when (current) {
    DayOfWeek.MONDAY -> DayOfWeek.SUNDAY
    DayOfWeek.SUNDAY -> DayOfWeek.SATURDAY
    else -> DayOfWeek.MONDAY
}

private fun nextSyncHours(current: Int): Int {
    val choices = Settings.SYNC_HOUR_CHOICES
    return choices[(choices.indexOf(current) + 1) % choices.size]
}
