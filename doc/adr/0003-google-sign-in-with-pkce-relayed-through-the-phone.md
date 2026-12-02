# 3. Google sign-in with PKCE relayed through the phone

Date: 2026-12-01

## Status

Accepted

## Context

Direct Google Calendar sync (ADR 2) needs an OAuth access token on the watch with the `calendar.readonly` scope. The app is GPL-3.0 FOSS, so it should not depend on proprietary Google Play Services libraries. A watch has no practical browser or keyboard for a Google consent page. Google's device-code flow for limited-input devices is believed not to allow Calendar scopes (unverified). A FOSS repository cannot ship a shared OAuth client secret, and a project-owned verified client would need weeks of Google review. Google's consent screens left in "Testing" expire refresh tokens after seven days.

## Decision

We will sign in with the OAuth 2.0 authorization-code flow with PKCE, sent through androidx `RemoteAuthClient` (`wear-phone-interactions`): the consent page opens on the paired phone, and the phone relays the redirect (`https://wear.googleapis.com/3p_auth/dev.fblz.wearcalendar`) back to the watch. The watch exchanges the code itself and from then on refreshes tokens on its own. Each person who builds the app creates their own Google Cloud OAuth client (type "Web application", consent screen published to production) and puts its id and secret in the untracked `local.properties`; the build copies them into `BuildConfig`. Tokens are stored encrypted with an Android Keystore AES-GCM key.

## Consequences

The app stays free of Play Services, and after one sign-in Google sync works with the phone disconnected. Sign-in itself needs the paired phone once, and an iPhone-paired watch can't use this path. Every builder must do about ten minutes of Google Cloud setup, documented in the README, and the client secret is embedded in their own APK (acceptable for a personal client, not for a published one). If the Pixel Watch companion refuses to relay a personal client's redirect, the fallbacks are the device-code flow (if Google allows the scope) or Play Services' authorization client, which would reverse the FOSS-clean choice. Changing the package name changes the redirect URL and breaks every existing OAuth client setup.
