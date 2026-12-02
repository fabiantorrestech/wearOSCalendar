package dev.fblz.wearcalendar

import android.app.Application
import android.content.Context
import dev.fblz.wearcalendar.data.EventRepository
import dev.fblz.wearcalendar.data.Settings
import dev.fblz.wearcalendar.data.accounts.Account
import dev.fblz.wearcalendar.data.accounts.AccountCache
import dev.fblz.wearcalendar.data.accounts.AccountStore
import dev.fblz.wearcalendar.data.accounts.AccountSync
import dev.fblz.wearcalendar.data.accounts.Accounts
import dev.fblz.wearcalendar.data.accounts.AccountsSource
import dev.fblz.wearcalendar.data.accounts.OAuth
import dev.fblz.wearcalendar.data.accounts.PendingChanges
import dev.fblz.wearcalendar.data.accounts.Provider
import dev.fblz.wearcalendar.data.caldav.CalDavClient
import dev.fblz.wearcalendar.data.create.EventCreator
import dev.fblz.wearcalendar.data.create.EventWriter
import dev.fblz.wearcalendar.data.create.PhoneHandoff
import dev.fblz.wearcalendar.data.google.GoogleCalendarApi
import dev.fblz.wearcalendar.data.google.GoogleTokenStore
import dev.fblz.wearcalendar.data.ics.IcsFeedClient
import dev.fblz.wearcalendar.data.microsoft.MicrosoftGraphApi
import dev.fblz.wearcalendar.data.net.Connectivity
import dev.fblz.wearcalendar.data.wearstore.WearStoreSource
import dev.fblz.wearcalendar.refresh.RefreshScheduler
import dev.fblz.wearcalendar.refresh.SurfaceRefresher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import java.io.File

/** Every long-lived object, built once per process. Plain constructor wiring, no DI library. */
class AppGraph(context: Context) {
    private val appContext = context.applicationContext

    val settings = Settings(appContext)
    val wearStoreSource = WearStoreSource(appContext)

    // Accounts (ADR 5): one store, one cache, one client per provider.
    val accountStore = AccountStore(appContext)
    /** The single pre-accounts Google sign-in, if it was just moved into the account list. */
    val migratedLegacyGoogle: Account? = accountStore.migrateLegacyGoogle(GoogleTokenStore(appContext))
    private val oauth = OAuth(appContext, accountStore)
    private val googleApi = GoogleCalendarApi(oauth)
    private val calDav = CalDavClient(accountStore)
    private val icsFeeds = IcsFeedClient(accountStore)
    private val accountCache = AccountCache(appContext).also { cache ->
        // Keep the moved account's events, so its first sync re-hides nothing.
        migratedLegacyGoogle?.let { cache.importLegacyGoogleCache(File(appContext.filesDir, LEGACY_GOOGLE_CACHE), it.id) }
        // Calendars hidden before accounts were keyed "google:<calendarId>"; move them to the
        // oldest Google account's keys. Runs every start: a no-op once nothing is left to move.
        val googleAccounts = accountStore.accounts.value.filter { it.provider == Provider.GOOGLE }
        googleAccounts.firstOrNull()?.let { owner ->
            settings.renameHiddenCalendars { AccountsSource.legacyGoogleKey(it, owner, googleAccounts) }
        }
    }
    val accountSync: AccountSync = AccountSync(
        store = accountStore,
        cache = accountCache,
        clients = mapOf(
            Provider.GOOGLE to googleApi,
            Provider.MICROSOFT to MicrosoftGraphApi(oauth),
            Provider.CALDAV to calDav,
            Provider.ICS to icsFeeds,
        ),
        settings = settings,
        // Evaluated at call time, when `accounts` exists.
        canCreateIn = { accounts.canCreateIn(it) },
    )
    /** Adds and deletes made while offline, waiting to be sent (ADR 8). */
    val pendingChanges = PendingChanges(appContext)
    val accounts: Accounts = Accounts(accountStore, oauth, accountSync, googleApi, calDav, icsFeeds, pendingChanges)

    val accountsSource = AccountsSource(accountStore, accountCache, pendingChanges)
    val repository = EventRepository(listOf(wearStoreSource, accountsSource), settings)
    val surfaceRefresher = SurfaceRefresher(appContext)
    val refreshScheduler = RefreshScheduler(appContext, settings)

    /** Work that outlives a screen, e.g. the sync right after adding an event. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val eventWriter = EventWriter(
        store = accountStore,
        sync = accountSync,
        pending = pendingChanges,
        connectivity = Connectivity(appContext),
        schedulePush = { refreshScheduler.pushPending() },
        scope = scope,
        refreshSurfaces = { surfaceRefresher.refreshAll() },
    )
    val phoneHandoff = PhoneHandoff(appContext)
    val eventCreator = EventCreator(accountStore, accountSync, eventWriter, phoneHandoff, settings)
}

/** Where the single Google account kept its events before accounts (ADR 5). */
private const val LEGACY_GOOGLE_CACHE = "google_cache.json"

val Context.appGraph: AppGraph get() = (applicationContext as WearCalendarApp).graph

class WearCalendarApp : Application() {
    lateinit var graph: AppGraph
        private set

    @OptIn(FlowPreview::class)
    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        val scope = graph.scope
        val hasAccounts = graph.accountStore.accounts.value.isNotEmpty()
        graph.refreshScheduler.ensureScheduled(hasAccounts)
        if (graph.migratedLegacyGoogle != null) graph.refreshScheduler.syncNow()
        // Changes queued before the app last stopped (ADR 8).
        if (graph.pendingChanges.changes.value.isNotEmpty()) graph.refreshScheduler.pushPending()
        // While the process lives, push changes to tiles/complications right away. The
        // WorkManager triggers cover the times it doesn't.
        scope.launch {
            graph.repository.changes()
                .debounce(REFRESH_DEBOUNCE_MILLIS)
                .collect { graph.surfaceRefresher.refreshAll() }
        }
    }

    private companion object {
        const val REFRESH_DEBOUNCE_MILLIS = 1500L
    }
}
