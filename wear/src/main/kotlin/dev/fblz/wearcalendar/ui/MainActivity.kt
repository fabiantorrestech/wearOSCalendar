package dev.fblz.wearcalendar.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.DatePicker
import androidx.wear.compose.material3.TimePicker
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import dev.fblz.wearcalendar.appGraph
import dev.fblz.wearcalendar.debug.StoreProbe
import dev.fblz.wearcalendar.ui.agenda.AgendaScreen
import dev.fblz.wearcalendar.ui.day.DayPagerScreen
import dev.fblz.wearcalendar.ui.detail.EventDetailScreen
import dev.fblz.wearcalendar.ui.month.MonthScreen
import dev.fblz.wearcalendar.ui.newevent.CalendarPickerScreen
import dev.fblz.wearcalendar.ui.newevent.ColorPickerScreen
import dev.fblz.wearcalendar.ui.newevent.NewEventResults
import dev.fblz.wearcalendar.ui.newevent.NewEventScreen
import dev.fblz.wearcalendar.ui.newevent.ReminderCode
import dev.fblz.wearcalendar.ui.newevent.RemindersPickerScreen
import dev.fblz.wearcalendar.ui.settings.CalendarsScreen
import dev.fblz.wearcalendar.ui.settings.AccountScreen
import dev.fblz.wearcalendar.ui.settings.AddAccountScreen
import dev.fblz.wearcalendar.ui.settings.CalDavAccountScreen
import dev.fblz.wearcalendar.ui.settings.GOOGLE_SETUP
import dev.fblz.wearcalendar.ui.settings.IcsAccountScreen
import dev.fblz.wearcalendar.ui.settings.MICROSOFT_SETUP
import dev.fblz.wearcalendar.ui.settings.SetupGuideScreen
import dev.fblz.wearcalendar.ui.settings.SettingsScreen
import dev.fblz.wearcalendar.ui.theme.WearCalendarTheme
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime

class MainActivity : ComponentActivity() {
    /** A screen a tile or complication asked for; consumed by [AppRoot]. */
    private var pendingRoute by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) pendingRoute = routeFrom(intent)
        if (intent?.getBooleanExtra(EXTRA_PROBE, false) == true) {
            lifecycleScope.launch { StoreProbe.run(this@MainActivity) }
        }
        setContent {
            WearCalendarTheme {
                AppRoot(pendingRoute = pendingRoute, onRouteHandled = { pendingRoute = null })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        pendingRoute = routeFrom(intent)
    }

    private fun routeFrom(intent: Intent?): String? =
        intent?.getStringExtra(EXTRA_ROUTE)?.takeIf { Routes.isAllowedExternal(it) }

    companion object {
        const val EXTRA_ROUTE = "route"
        /** Diagnostic: log the watch calendar store's contents (StoreProbe). */
        private const val EXTRA_PROBE = "probe"

        fun intent(context: Context, route: String?): Intent =
            Intent(context, MainActivity::class.java)
                // Started from tiles/complications (no activity context); singleTask reuses the task.
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .apply { if (route != null) putExtra(EXTRA_ROUTE, route) }
    }
}

@Composable
private fun AppRoot(pendingRoute: String?, onRouteHandled: () -> Unit) {
    val graph = LocalContext.current.appGraph
    val navController = rememberSwipeDismissableNavController()
    var hasCalendarAccess by remember { mutableStateOf(graph.wearStoreSource.hasPermission()) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasCalendarAccess = granted
        if (granted) graph.surfaceRefresher.refreshAll()
    }
    LaunchedEffect(Unit) {
        if (!hasCalendarAccess) permissionLauncher.launch(Manifest.permission.READ_CALENDAR)
    }
    LaunchedEffect(pendingRoute) {
        val route = pendingRoute ?: return@LaunchedEffect
        try {
            navController.navigate(route) { launchSingleTop = true }
        } catch (e: IllegalArgumentException) {
            Log.w("WearCalendar", "Unknown route $route", e)
        }
        onRouteHandled()
    }

    AppScaffold {
        SwipeDismissableNavHost(navController = navController, startDestination = Routes.MONTH) {
            composable(Routes.MONTH) {
                MonthScreen(
                    reloadKey = hasCalendarAccess,
                    onDayClick = { navController.navigate(Routes.day(it)) },
                    onDayLongClick = { navController.navigate(Routes.newEvent(it)) },
                    onAddClick = { navController.navigate(Routes.newEvent(LocalDate.now())) },
                    onAgendaClick = { navController.navigate(Routes.AGENDA) },
                    onSettingsClick = { navController.navigate(Routes.SETTINGS) },
                )
            }
            composable(Routes.DAY, arguments = listOf(navArgument("day") { type = NavType.LongType })) { entry ->
                val date = LocalDate.ofEpochDay(entry.arguments?.getLong("day") ?: LocalDate.now().toEpochDay())
                DayPagerScreen(
                    startDate = date,
                    onEventClick = { event, day -> navController.navigate(Routes.event(event.key, day)) },
                    onAddClick = { day -> navController.navigate(Routes.newEvent(day)) },
                    onBack = { navController.popBackStack() },
                )
            }
            composable(Routes.NEW_EVENT, arguments = listOf(navArgument("day") { type = NavType.LongType })) { entry ->
                val date = LocalDate.ofEpochDay(entry.arguments?.getLong("day") ?: LocalDate.now().toEpochDay())
                NewEventScreen(
                    initialDate = date,
                    results = entry.savedStateHandle,
                    onPickDate = { result, date -> navController.navigate(Routes.pickDate(result, date)) },
                    onPickTime = { result, time -> navController.navigate(Routes.pickTime(result, time)) },
                    onPickReminders = { code, allDay, max -> navController.navigate(Routes.pickReminders(code, allDay, max)) },
                    onPickColor = { navController.navigate(Routes.pickColor(it)) },
                    onPickCalendar = { navController.navigate(Routes.pickCalendar(it)) },
                    onDone = { navController.popBackStack() },
                )
            }
            // Pickers hand their result to the form below them, then close.
            fun returnResult(key: String, value: Any) {
                navController.previousBackStackEntry?.savedStateHandle?.set(key, value)
                navController.popBackStack()
            }
            composable(
                Routes.PICK_DATE,
                arguments = listOf(navArgument("result") { type = NavType.StringType }, navArgument("day") { type = NavType.LongType }),
            ) { entry ->
                val result = entry.arguments?.getString("result").orEmpty()
                DatePicker(
                    initialDate = LocalDate.ofEpochDay(entry.arguments?.getLong("day") ?: LocalDate.now().toEpochDay()),
                    onDatePicked = { picked -> returnResult(result, picked.toEpochDay()) },
                )
            }
            composable(
                Routes.PICK_TIME,
                arguments = listOf(navArgument("result") { type = NavType.StringType }, navArgument("minute") { type = NavType.IntType }),
            ) { entry ->
                val result = entry.arguments?.getString("result").orEmpty()
                TimePicker(
                    initialTime = LocalTime.ofSecondOfDay((entry.arguments?.getInt("minute") ?: 540) * 60L),
                    onTimePicked = { picked -> returnResult(result, picked.toSecondOfDay() / 60) },
                )
            }
            composable(
                Routes.PICK_REMINDERS,
                arguments = listOf(
                    navArgument("code") { type = NavType.StringType; defaultValue = ReminderCode.DEFAULT },
                    navArgument("allDay") { type = NavType.BoolType; defaultValue = false },
                    navArgument("max") { type = NavType.IntType; defaultValue = 5 },
                ),
            ) { entry ->
                RemindersPickerScreen(
                    code = entry.arguments?.getString("code") ?: ReminderCode.DEFAULT,
                    allDay = entry.arguments?.getBoolean("allDay") ?: false,
                    max = entry.arguments?.getInt("max") ?: 5,
                    onDone = { returnResult(NewEventResults.REMINDERS, it) },
                )
            }
            composable(Routes.PICK_COLOR, arguments = listOf(navArgument("color") { type = NavType.StringType; defaultValue = "" })) { entry ->
                ColorPickerScreen(
                    colorId = entry.arguments?.getString("color").orEmpty(),
                    onPicked = { returnResult(NewEventResults.COLOR, it) },
                )
            }
            composable(Routes.PICK_CALENDAR, arguments = listOf(navArgument("id") { type = NavType.StringType; defaultValue = "" })) { entry ->
                CalendarPickerScreen(
                    calendarId = entry.arguments?.getString("id").orEmpty(),
                    onPicked = { returnResult(NewEventResults.CALENDAR, it) },
                )
            }
            composable(Routes.AGENDA) {
                AgendaScreen(onEventClick = { event, date -> navController.navigate(Routes.event(event.key, date)) })
            }
            composable(
                Routes.EVENT,
                arguments = listOf(
                    navArgument("key") { type = NavType.StringType; defaultValue = "" },
                    navArgument("day") { type = NavType.LongType; defaultValue = 0L },
                ),
            ) { entry ->
                val key = entry.arguments?.getString("key").orEmpty()
                val day = LocalDate.ofEpochDay(entry.arguments?.getLong("day") ?: 0L)
                EventDetailScreen(eventKey = key, day = day, onDeleted = { navController.popBackStack() })
            }
            composable(Routes.SETTINGS) {
                SettingsScreen(
                    hasCalendarAccess = hasCalendarAccess,
                    onRequestCalendarAccess = { permissionLauncher.launch(Manifest.permission.READ_CALENDAR) },
                    onCalendarsClick = { navController.navigate(Routes.CALENDARS) },
                    onAccountClick = { navController.navigate(Routes.account(it)) },
                    onAddAccountClick = { navController.navigate(Routes.ADD_ACCOUNT) },
                )
            }
            composable(Routes.CALENDARS) { CalendarsScreen() }
            composable(Routes.GOOGLE_SETUP) { SetupGuideScreen(GOOGLE_SETUP) }
            composable(Routes.MICROSOFT_SETUP) { SetupGuideScreen(MICROSOFT_SETUP) }
            composable(Routes.ADD_ACCOUNT) {
                AddAccountScreen(
                    onGoogleSetup = { navController.navigate(Routes.GOOGLE_SETUP) },
                    onMicrosoftSetup = { navController.navigate(Routes.MICROSOFT_SETUP) },
                    onICloud = { navController.navigate(Routes.addCalDav(iCloud = true)) },
                    onCalDav = { navController.navigate(Routes.addCalDav(iCloud = false)) },
                    onLink = { navController.navigate(Routes.ADD_LINK) },
                    onDone = { navController.popBackStack(Routes.SETTINGS, inclusive = false) },
                )
            }
            composable(Routes.ADD_CALDAV, arguments = listOf(navArgument("icloud") { type = NavType.BoolType })) { entry ->
                CalDavAccountScreen(
                    iCloud = entry.arguments?.getBoolean("icloud") ?: false,
                    onDone = { navController.popBackStack(Routes.SETTINGS, inclusive = false) },
                )
            }
            composable(Routes.ADD_LINK) {
                IcsAccountScreen(onDone = { navController.popBackStack(Routes.SETTINGS, inclusive = false) })
            }
            composable(Routes.ACCOUNT, arguments = listOf(navArgument("id") { type = NavType.StringType })) { entry ->
                AccountScreen(
                    accountId = entry.arguments?.getString("id").orEmpty(),
                    onDone = { navController.popBackStack() },
                )
            }
        }
    }
}
