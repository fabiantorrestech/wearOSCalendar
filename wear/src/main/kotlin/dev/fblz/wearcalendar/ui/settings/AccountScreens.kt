package dev.fblz.wearcalendar.ui.settings

import android.net.Uri
import android.util.Log
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import dev.fblz.wearcalendar.AppGraph
import dev.fblz.wearcalendar.R
import dev.fblz.wearcalendar.appGraph
import dev.fblz.wearcalendar.data.accounts.Account
import dev.fblz.wearcalendar.data.accounts.Provider
import dev.fblz.wearcalendar.data.caldav.CalDavClient
import dev.fblz.wearcalendar.data.net.HttpException
import dev.fblz.wearcalendar.format.EventFormat
import dev.fblz.wearcalendar.ui.components.WatchTextField
import dev.fblz.wearcalendar.ui.components.produceLiveState
import dev.fblz.wearcalendar.ui.day.Message
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.IOException

/** After an account is added: background sync starts, tiles follow when it lands. */
private fun AppGraph.afterAdding() {
    refreshScheduler.ensureScheduled(hasAccounts = true)
    refreshScheduler.syncNow()
}

/** A short, human message for a failed add. */
private fun addError(e: Exception): String = when {
    e is HttpException && e.code == 401 -> "Wrong username or password"
    e is HttpException && e.code == 404 -> "Nothing found at that address"
    e is HttpException -> "Server error ${e.code}"
    e is IOException -> e.message ?: "Couldn't connect"
    else -> e.message ?: "Couldn't add the account"
}

/**
 * Pick a kind of account. Google and Microsoft sign in on the phone (or show their setup guide
 * when this build has no client for them); the others open a form.
 */
@Composable
fun AddAccountScreen(
    onGoogleSetup: () -> Unit,
    onMicrosoftSetup: () -> Unit,
    onICloud: () -> Unit,
    onCalDav: () -> Unit,
    onLink: () -> Unit,
    onDone: () -> Unit,
) {
    val graph = LocalContext.current.appGraph
    val scope = rememberCoroutineScope()
    var signingIn by remember { mutableStateOf<Provider?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val listState = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()

    fun signIn(provider: Provider) {
        if (signingIn != null) return
        signingIn = provider
        error = null
        scope.launch {
            try {
                graph.accounts.addOAuth(provider)
                graph.afterAdding()
                onDone()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("WearCalendar", "${provider.label} sign-in failed", e)
                error = addError(e)
            } finally {
                signingIn = null
            }
        }
    }

    ScreenScaffold(scrollState = listState) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding) {
            item {
                ListHeader(
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) { Text("Add account") }
            }
            error?.let { item { Message(it) } }
            listOf(
                Triple(Provider.GOOGLE, "Google", onGoogleSetup),
                Triple(Provider.MICROSOFT, "Outlook / Microsoft 365", onMicrosoftSetup),
            ).forEach { (provider, label, onSetup) ->
                val configured = graph.accounts.oauthConfig(provider)?.isConfigured == true
                item(key = provider.name) {
                    FilledTonalButton(
                        onClick = { if (configured) signIn(provider) else onSetup() },
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                        transformation = SurfaceTransformation(spec),
                        label = { Text(label) },
                        icon = { RowIcon(R.drawable.ic_account) },
                        secondaryLabel = {
                            Text(
                                when {
                                    signingIn == provider -> "Approve on your phone…"
                                    configured -> "Approve on your phone"
                                    else -> "Set up first (10 min)"
                                }
                            )
                        },
                    )
                }
            }
            item {
                FilledTonalButton(
                    onClick = onICloud,
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    label = { Text("iCloud") },
                        icon = { RowIcon(R.drawable.ic_cloud) },
                    secondaryLabel = { Text("Apple ID + app password") },
                )
            }
            item {
                FilledTonalButton(
                    onClick = onCalDav,
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    label = { Text("Other CalDAV") },
                        icon = { RowIcon(R.drawable.ic_dns) },
                    secondaryLabel = { Text("Fastmail, Nextcloud…") },
                )
            }
            item {
                FilledTonalButton(
                    onClick = onLink,
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    label = { Text("Calendar link") },
                        icon = { RowIcon(R.drawable.ic_link) },
                    secondaryLabel = { Text(".ics or webcal://, read-only") },
                )
            }
        }
    }
}

/** iCloud ([iCloud] = true: server filled in) or any CalDAV server. Checked before it's saved. */
@Composable
fun CalDavAccountScreen(iCloud: Boolean, onDone: () -> Unit) {
    val graph = LocalContext.current.appGraph
    val scope = rememberCoroutineScope()
    var server by rememberSaveable { mutableStateOf(if (iCloud) CalDavClient.ICLOUD_SERVER else "") }
    var username by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val listState = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    val complete = server.isNotBlank() && username.isNotBlank() && password.isNotBlank()

    fun add() {
        if (adding || !complete) return
        adding = true
        message = "Checking…"
        scope.launch {
            try {
                graph.accounts.addCalDav(server, username, password)
                graph.afterAdding()
                onDone()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("WearCalendar", "Adding a CalDAV account failed", e)
                message = addError(e)
            } finally {
                adding = false
            }
        }
    }

    ScreenScaffold(
        scrollState = listState,
        edgeButton = { EdgeButton(onClick = { add() }, enabled = complete && !adding) { Text(if (adding) "Checking…" else "Add") } },
    ) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding) {
            item {
                ListHeader(
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) { Text(if (iCloud) "iCloud" else "CalDAV") }
            }
            if (iCloud) {
                item { Message("Use an app-specific password, not your Apple ID password.") }
                item {
                    Button(
                        onClick = {
                            scope.launch {
                                message = try {
                                    graph.phoneHandoff.openOnPhone(Uri.parse(APPLE_APP_PASSWORDS))
                                    "Opened on your phone: Sign-In and Security → App-Specific Passwords"
                                } catch (e: IOException) {
                                    "Phone not reachable"
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                        transformation = SurfaceTransformation(spec),
                        label = { Text("Make one on phone") },
                        icon = { RowIcon(R.drawable.ic_smartphone) },
                    )
                }
            } else {
                item {
                    WatchTextField(
                        value = server,
                        onValueChange = { server = it },
                        placeholder = "Server address",
                        keyboardType = KeyboardType.Uri,
                        modifier = Modifier.transformedHeight(this, spec),
                    )
                }
            }
            item {
                WatchTextField(
                    value = username,
                    onValueChange = { username = it },
                    placeholder = if (iCloud) "Apple ID email" else "Username",
                    keyboardType = KeyboardType.Email,
                    modifier = Modifier.transformedHeight(this, spec),
                )
            }
            item {
                WatchTextField(
                    value = password,
                    onValueChange = { password = it },
                    placeholder = if (iCloud) "App-specific password" else "Password",
                    password = true,
                    modifier = Modifier.transformedHeight(this, spec),
                )
            }
            message?.let { item { Message(it) } }
        }
    }
}

/** A calendar subscription link (.ics / webcal://). Downloaded once to check it before saving. */
@Composable
fun IcsAccountScreen(onDone: () -> Unit) {
    val graph = LocalContext.current.appGraph
    val scope = rememberCoroutineScope()
    var link by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val listState = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()

    fun add() {
        if (adding || link.isBlank()) return
        adding = true
        message = "Checking…"
        scope.launch {
            try {
                graph.accounts.addIcs(link, name)
                graph.afterAdding()
                onDone()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("WearCalendar", "Adding a calendar link failed", e)
                message = addError(e)
            } finally {
                adding = false
            }
        }
    }

    ScreenScaffold(
        scrollState = listState,
        edgeButton = { EdgeButton(onClick = { add() }, enabled = link.isNotBlank() && !adding) { Text(if (adding) "Checking…" else "Add") } },
    ) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding) {
            item {
                ListHeader(
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) { Text("Calendar link") }
            }
            item {
                WatchTextField(
                    value = link,
                    onValueChange = { link = it },
                    placeholder = "https:// or webcal://",
                    keyboardType = KeyboardType.Uri,
                    modifier = Modifier.transformedHeight(this, spec),
                )
            }
            item {
                WatchTextField(
                    value = name,
                    onValueChange = { name = it },
                    placeholder = "Name (optional)",
                    modifier = Modifier.transformedHeight(this, spec),
                )
            }
            message?.let { item { Message(it) } }
        }
    }
}

/** One account: status and Remove (tap twice). */
@Composable
fun AccountScreen(accountId: String, onDone: () -> Unit) {
    val context = LocalContext.current
    val graph = context.appGraph
    val scope = rememberCoroutineScope()
    val accounts by graph.accountStore.accounts.collectAsState()
    val account: Account? = accounts.firstOrNull { it.id == accountId }
    val errors by graph.accountSync.errors.collectAsState()
    val syncedAt by produceLiveState(accountId, initial = 0L) {
        account?.let { accountSync.lastSyncedAtMillis(it) } ?: 0L
    }
    var confirmRemove by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    val listState = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()

    ScreenScaffold(scrollState = listState) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding) {
            if (account == null) {
                item { Message("Account removed") }
                return@TransformingLazyColumn
            }
            item {
                ListHeader(
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) { Text(account.name, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
            item { Message(account.provider.label + (account.server?.let { " · ${Uri.parse(it).host ?: it}" } ?: "")) }
            item {
                Message(
                    errors[account.id]?.let { "Last sync failed: $it" }
                        ?: syncedAt.takeIf { it > 0 }?.let { "Synced ${EventFormat.time(context, it)}" }
                        ?: "Not synced yet"
                )
            }
            if (account.provider == Provider.ICS) item { Message("Read-only: new events can't go here.") }
            item {
                Button(
                    onClick = {
                        if (removing) return@Button
                        if (!confirmRemove) {
                            confirmRemove = true
                            return@Button
                        }
                        removing = true
                        scope.launch {
                            try {
                                graph.accounts.remove(account)
                                graph.refreshScheduler.ensureScheduled(hasAccounts = graph.accountStore.accounts.value.isNotEmpty())
                                graph.surfaceRefresher.refreshAll()
                                onDone()
                            } finally {
                                removing = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    label = { Text(if (confirmRemove) "Tap again to remove" else "Remove account") },
                        icon = { RowIcon(R.drawable.ic_delete) },
                    secondaryLabel = { Text("Its events leave the watch") },
                )
            }
        }
    }
}

private const val APPLE_APP_PASSWORDS = "https://account.apple.com/account/manage"
