package dev.fblz.wearcalendar.refresh

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.wear.provider.WearableCalendarContract
import dev.fblz.wearcalendar.appGraph
import dev.fblz.wearcalendar.data.Settings
import dev.fblz.wearcalendar.data.accounts.SyncOutcome
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/**
 * All background work in one place:
 * - Sync of every account every N hours (network required) and on demand.
 * - A content trigger on the watch calendar store, so a change made on the phone refreshes
 *   tiles and complications even while the app isn't running.
 * - A refresh just after midnight (the "today" highlight and agenda move).
 */
class RefreshScheduler(private val context: Context, private val settings: Settings) {
    private val workManager get() = WorkManager.getInstance(context)

    /** Safe to call often (app start, after adding an account); keeps existing work. */
    fun ensureScheduled(hasAccounts: Boolean) {
        // Before accounts, the sync work had other names and a worker class that no longer exists.
        LEGACY_NAMES.forEach { workManager.cancelUniqueWork(it) }
        CalendarChangeWorker.enqueue(workManager, ExistingWorkPolicy.KEEP)
        MidnightWorker.enqueue(workManager, ExistingWorkPolicy.KEEP)
        if (hasAccounts) scheduleSync(ExistingPeriodicWorkPolicy.KEEP) else cancelSync()
    }

    /** After the sync interval setting changes. */
    fun rescheduleSync() = scheduleSync(ExistingPeriodicWorkPolicy.UPDATE)

    /** In the background, e.g. right after an account is added. */
    fun syncNow() {
        val request = OneTimeWorkRequestBuilder<AccountSyncWorker>()
            .setConstraints(networkConstraint())
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        workManager.enqueueUniqueWork(SYNC_NOW, ExistingWorkPolicy.REPLACE, request)
    }

    /**
     * Sends the queue of offline changes once there's a connection (ADR 8). Appended after a
     * run in progress, so a change queued while it finishes still goes out.
     */
    fun pushPending() {
        val request = OneTimeWorkRequestBuilder<PendingChangesWorker>()
            .setConstraints(networkConstraint())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        workManager.enqueueUniqueWork(PUSH_PENDING, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    fun cancelSync() {
        workManager.cancelUniqueWork(SYNC_PERIODIC)
        workManager.cancelUniqueWork(SYNC_NOW)
    }

    private fun scheduleSync(policy: ExistingPeriodicWorkPolicy) {
        val request = PeriodicWorkRequestBuilder<AccountSyncWorker>(settings.syncHours.toLong(), TimeUnit.HOURS)
            .setConstraints(networkConstraint())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
            .build()
        workManager.enqueueUniquePeriodicWork(SYNC_PERIODIC, policy, request)
    }

    private fun networkConstraint() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    private companion object {
        const val SYNC_PERIODIC = "account-sync"
        const val SYNC_NOW = "account-sync-now"
        const val PUSH_PENDING = "push-pending"
        val LEGACY_NAMES = listOf("google-sync", "google-sync-now")
    }
}

class AccountSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val graph = applicationContext.appGraph
        // Queued changes first, so the sync below already includes them.
        if (graph.pendingChanges.changes.value.isNotEmpty()) graph.eventWriter.pushPending()
        return when (graph.accountSync.syncAll()) {
            is SyncOutcome.Success -> {
                graph.surfaceRefresher.refreshAll()
                Result.success()
            }
            SyncOutcome.NoAccounts -> Result.success()
            // Some accounts may have synced: refresh anyway, retry the rest later.
            is SyncOutcome.Failed -> {
                graph.surfaceRefresher.refreshAll()
                if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
            }
        }
    }

    private companion object {
        const val MAX_ATTEMPTS = 3
    }
}

/** Sends the queue of changes made offline (ADR 8); retried with back-off while that fails. */
class PendingChangesWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        if (applicationContext.appGraph.eventWriter.pushPending()) Result.success() else Result.retry()
}

/** Runs when the watch calendar store changes, then waits for the next change. */
class CalendarChangeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        Log.d(TAG, "Watch calendar store changed")
        applicationContext.appGraph.surfaceRefresher.refreshAll()
        // A content trigger fires once; queue the next one to run after this one finishes.
        enqueue(WorkManager.getInstance(applicationContext), ExistingWorkPolicy.APPEND_OR_REPLACE)
        return Result.success()
    }

    companion object {
        private const val NAME = "calendar-change"
        private const val TAG = "WearCalendar"

        fun enqueue(workManager: WorkManager, policy: ExistingWorkPolicy) {
            val constraints = Constraints.Builder()
                .addContentUriTrigger(WearableCalendarContract.CONTENT_URI, true)
                // Phone syncs arrive in bursts: wait for a quiet second, at most 10 s.
                .setTriggerContentUpdateDelay(Duration.ofSeconds(1))
                .setTriggerContentMaxDelay(Duration.ofSeconds(10))
                .build()
            val request = OneTimeWorkRequestBuilder<CalendarChangeWorker>().setConstraints(constraints).build()
            workManager.enqueueUniqueWork(NAME, policy, request)
        }
    }
}

/** Refreshes surfaces just after local midnight, then queues itself for the next one. */
class MidnightWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        applicationContext.appGraph.surfaceRefresher.refreshAll()
        enqueue(WorkManager.getInstance(applicationContext), ExistingWorkPolicy.APPEND_OR_REPLACE)
        return Result.success()
    }

    companion object {
        private const val NAME = "midnight"

        fun enqueue(workManager: WorkManager, policy: ExistingWorkPolicy) {
            val zone = ZoneId.systemDefault()
            val nextMidnight = LocalDate.now(zone).plusDays(1).atStartOfDay(zone).plusSeconds(30)
            val delay = Duration.between(ZonedDateTime.now(zone), nextMidnight)
            val request = OneTimeWorkRequestBuilder<MidnightWorker>().setInitialDelay(delay).build()
            workManager.enqueueUniqueWork(NAME, policy, request)
        }
    }
}
