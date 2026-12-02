import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// The Google OAuth client is personal to whoever builds the app (README, "Google sign-in setup").
// It lives in the untracked local.properties so no secret is ever committed.
val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

fun localProperty(key: String): String = localProperties.getProperty(key, "")

// App hub builds (android-apps publish-local.ps1) pass -PomitGoogleCredentials=true: a public APK must not
// carry the owner's Google client secret, so those builds show the Google setup guide instead (ADR 10).
val omitGoogleCredentials = providers.gradleProperty("omitGoogleCredentials").map { it.toBoolean() }.getOrElse(false)

fun googleProperty(key: String): String = if (omitGoogleCredentials) "" else localProperty(key)

android {
    namespace = "dev.fblz.wearcalendar"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "dev.fblz.wearcalendar"
        minSdk = 30
        targetSdk = 37
        // Commit count (android-apps ADR 3): every new commit is a higher version, so an update never looks like a downgrade.
        versionCode = providers.exec { commandLine("git", "rev-list", "--count", "HEAD") }
            .standardOutput.asText.get().trim().toInt()
        versionName = "0.1.0"

        buildConfigField("String", "GOOGLE_CLIENT_ID", "\"${googleProperty("google.clientId")}\"")
        buildConfigField("String", "GOOGLE_CLIENT_SECRET", "\"${googleProperty("google.clientSecret")}\"")
        // Microsoft is a public client: an id, no secret (doc/microsoft-sign-in.md).
        buildConfigField("String", "MICROSOFT_CLIENT_ID", "\"${localProperty("microsoft.clientId")}\"")
    }

    // Both build types are signed with ~/.android/debug.keystore, which must be the app hub's DEBUG_SHARED key
    // (android-apps ADR 6; its setup-signing.ps1 installs it on a new PC). Never change it: installs over the
    // existing app need the same key (ADR 9).
    buildTypes {
        debug {
            // A separate app next to the release one (android-apps ADR 7). Its OAuth redirect URI ends in .debug.
            applicationIdSuffix = ".debug"
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.core.ktx)

    // App UI: Material 3 Expressive for Wear, swipe-to-go-back navigation.
    implementation(libs.wear.compose.material3)
    implementation(libs.wear.compose.foundation)
    implementation(libs.wear.compose.navigation)

    // Watch calendar store (WearableCalendarContract), synced by Wear OS from the paired phone.
    implementation(libs.wear)
    // Google sign-in: OAuth PKCE consent shown on the paired phone (RemoteAuthClient).
    implementation(libs.wear.phone.interactions)
    // New events without Google sign-in: open a pre-filled event on the phone (ADR 4).
    implementation(libs.wear.remote.interactions)

    // Tiles (Material 3 layouts with dynamic watch-face colors) and complications.
    implementation(libs.wear.tiles)
    implementation(libs.wear.protolayout)
    implementation(libs.wear.protolayout.expression)
    implementation(libs.wear.protolayout.material3)
    implementation(libs.wear.complications.data.source.ktx)

    // Account syncs, calendar-change triggers and the midnight refresh.
    implementation(libs.work.runtime)

    // CalDAV needs PROPFIND/REPORT, which HttpURLConnection refuses (ADR 7). Approved in Plan 1.
    implementation(libs.okhttp)
}
