package dev.fblz.wearcalendar.ui.settings

import android.net.Uri
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import dev.fblz.wearcalendar.BuildConfig
import dev.fblz.wearcalendar.appGraph
import dev.fblz.wearcalendar.ui.day.Message
import kotlinx.coroutines.launch
import java.io.IOException

/** One setup step: tapping it opens [url] on the phone. */
data class SetupStep(val title: String, val hint: String, val url: String)

/** A provider's developer setup, shown when this build has no client for it. Same steps as its doc/ guide. */
data class SetupGuide(
    val title: String,
    val intro: String,
    val steps: List<SetupStep>,
    /** The last step, done off the watch. */
    val finalStep: String,
    /** The full guide's public page; null hides the button. */
    val fullGuideUrl: String?,
)

// The Wear OS relay redirects to this app's own package, so the .debug build has its own URI.
private const val REDIRECT_URI = "https://wear.googleapis.com/3p_auth/${BuildConfig.APPLICATION_ID}"

private const val DOC_BASE_URL = "https://github.com/fabiantorrestech/wearOSCalendar/blob/main/doc"

/** doc/google-sign-in.md */
val GOOGLE_SETUP = SetupGuide(
    title = "Google setup",
    intro = "Free, about 10 min. Tap a step to open it on your phone.",
    steps = listOf(
        SetupStep("Create a project", "Any name. Tap Create.", "https://console.cloud.google.com/projectcreate"),
        SetupStep("Turn on Calendar", "Tap Enable.", "https://console.cloud.google.com/apis/library/calendar-json.googleapis.com"),
        SetupStep(
            "Name the app",
            "Get started → name: Wear Calendar → your email → External → Create.",
            "https://console.cloud.google.com/auth/branding",
        ),
        SetupStep("Publish it", "Publish app → Confirm.", "https://console.cloud.google.com/auth/audience"),
        SetupStep(
            "Allow calendar",
            "Add or remove scopes → tick calendar.readonly + calendar.events → Update → Save.",
            "https://console.cloud.google.com/auth/scopes",
        ),
        SetupStep("Make the key", "Web application → Add URI: $REDIRECT_URI → Create.", "https://console.cloud.google.com/auth/clients/create"),
    ),
    finalStep = "Copy the Client ID and Client secret. Send both to whoever installs this app.",
    fullGuideUrl = "$DOC_BASE_URL/google-sign-in.md",
)

/** doc/microsoft-sign-in.md */
val MICROSOFT_SETUP = SetupGuide(
    title = "Microsoft setup",
    intro = "Free, about 10 min. Tap a step to open it on your phone.",
    steps = listOf(
        SetupStep(
            "Get a directory",
            "Work/school accounts have one. Personal (Outlook.com): sign up for a free Azure account first.",
            "https://azure.microsoft.com/free/",
        ),
        SetupStep(
            "Register the app",
            "New registration → name: Wear Calendar → Any org directory and personal accounts → Register.",
            "https://entra.microsoft.com/#view/Microsoft_AAD_RegisteredApps/CreateApplicationBlade",
        ),
        SetupStep(
            "Add the redirect",
            "Authentication → Add a platform → Mobile and desktop → custom URI: $REDIRECT_URI → Configure.",
            "https://entra.microsoft.com/#view/Microsoft_AAD_RegisteredApps/ApplicationsListBlade",
        ),
        SetupStep(
            "Allow calendar",
            "API permissions → Add → Microsoft Graph → Delegated → Calendars.ReadWrite + offline_access → Add.",
            "https://entra.microsoft.com/#view/Microsoft_AAD_RegisteredApps/ApplicationsListBlade",
        ),
    ),
    finalStep = "Copy the Application (client) ID. Send it to whoever installs this app.",
    fullGuideUrl = "$DOC_BASE_URL/microsoft-sign-in.md",
)

/** Each step opens its web page on the phone, where the setup is easier to do. */
@Composable
fun SetupGuideScreen(guide: SetupGuide) {
    val phone = LocalContext.current.appGraph.phoneHandoff
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    val listState = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()

    fun open(url: String) {
        scope.launch {
            status = try {
                phone.openOnPhone(Uri.parse(url))
                "Opened on your phone"
            } catch (e: IOException) {
                "Phone not reachable"
            }
        }
    }

    ScreenScaffold(scrollState = listState) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding) {
            item {
                ListHeader(
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) { Text(guide.title) }
            }
            item { Message(guide.intro) }
            status?.let { item { Message(it) } }
            guide.steps.forEachIndexed { index, step ->
                item {
                    FilledTonalButton(
                        onClick = { open(step.url) },
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                        transformation = SurfaceTransformation(spec),
                        label = { Text("${index + 1}. ${step.title}") },
                        // Full hint, never "…": some hold an address to type on the phone.
                        secondaryLabel = { Text(step.hint, maxLines = Int.MAX_VALUE) },
                    )
                }
            }
            item { Message("${guide.steps.size + 1}. ${guide.finalStep}") }
            guide.fullGuideUrl?.let { url ->
                item {
                    Button(
                        onClick = { open(url) },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).transformedHeight(this, spec),
                        transformation = SurfaceTransformation(spec),
                        label = { Text("Send full guide to phone") },
                    )
                }
            }
        }
    }
}
