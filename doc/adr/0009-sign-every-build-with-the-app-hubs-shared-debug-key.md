# 9. Sign every build with the app hub's shared debug key

Date: 2026-12-02

## Status

Accepted

## Context

Wear Calendar is now published on the owner's app hub (`fabiantorrestech/android-apps`), which serves one rolling release per app with a release APK and a debug APK, and checks each APK's signer against a pinned key. Until now release builds were signed with whatever `~/.android/debug.keystore` the building PC had. On the owner's PC that keystore is the hub's `DEBUG_SHARED` key (SHA-256 `8b189cae…c852`), which is already kept in 1Password (hub ADR 5) and installed as the debug keystore on every build PC by the hub's `setup-signing.ps1` (hub ADR 6). The app is installed on the owner's Pixel Watch 3 with that key, signed in to two Google accounts. Android only installs an update signed with the same key, so moving to another key means uninstalling the app and signing in to every account again. The hub also requires a debug build that installs next to the release one, under `applicationIdSuffix ".debug"`, signed with the app's release key (hub ADR 7).

## Decision

We will sign both build types with `DEBUG_SHARED` through the standard debug signing config, and pin that key for the app in the hub. We chose it over a new dedicated key and over the hub's `PERSONAL` key because it is the key the installed app already has, so no reinstall is needed, and it is already managed by the hub's 1Password setup. The debug build gets the `.debug` suffix, which gives it its own OAuth redirect URI (`https://wear.googleapis.com/3p_auth/dev.fblz.wearcalendar.debug`); sign-in in the debug app works only after that URI is added to the Google and Microsoft app registrations.

## Consequences

Updates from any build PC that ran `setup-signing.ps1` install over the copy on the watch, and nothing new has to be stored or rotated. The key is shared with AccountabiliBuddy, PixelWatchNotificationGuru, LockMyPhone Extended and Touch Wallpaper, so a leak of it lets someone sign updates for all five apps at once. A PC whose `~/.android/debug.keystore` is its own key builds APKs that won't install over the published app; the hub's publish script catches this by checking the signer. Moving to another key later costs one uninstall and re-sign-in on every watch, unless APK Signature Scheme v3 key rotation is set up first. Local `:wear:assembleDebug` builds are now a separate app with their own accounts.
