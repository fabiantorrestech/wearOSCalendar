# 10. Build app hub APKs without the Google client

Date: 2026-12-02

## Status

Accepted

## Context

Google sign-in (ADR 3) uses a "Web application" OAuth client whose id and secret are read from the untracked `local.properties` and compiled into `BuildConfig`. Anyone can unpack an APK and read them. `doc/google-sign-in.md` already told builders not to share an APK built with the secret. The app hub publishes APKs built on the owner's PC, from the same clone and the same `local.properties`, as public downloads. The Microsoft client (ADR 6) is a public client with no secret, so its id is not a secret.

## Decision

We will build the hub's APKs with `-PomitGoogleCredentials=true`, which leaves the Google client id and secret empty in `BuildConfig`. The hub's `publish-local.ps1` passes it from the app's `local.gradleArgs` in `apps.json`. Builds without the flag, the ones the owner installs on their own watch, keep the credentials. The owner chose this over shipping the credentials in the hub APKs. The Microsoft client id, when set, stays in hub builds.

## Consequences

The owner's Google client secret never leaves their PC in a published file. In hub APKs, *Add account → Google* shows the setup guide instead of signing in, so Google sync needs a self-built APK; an existing Google account on a watch stops syncing if a hub APK is installed over a self-built one (same package and key, so Android allows it). The flag is the only thing keeping the secret out: a hub publish that drops `gradleArgs` would ship it, so the published APK should be checked for the secret after a change to the publish setup.
