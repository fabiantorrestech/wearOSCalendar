# 6. Microsoft sign-in as a public client relayed through the phone

Date: 2026-12-01

## Status

Accepted

## Context

The owner wants Outlook.com/Hotmail and Microsoft 365 work/school calendars (2026-12-01). Microsoft Graph serves both through one API, and its sign-in is standard OAuth 2.0, so the phone-relayed PKCE flow already used for Google (ADR 3) can be reused without any Microsoft SDK. A FOSS repo can't ship a client registration, so, as with Google, each person who builds the app registers their own. Microsoft deprecated registering apps outside a directory: a personal Microsoft account now needs a free Azure directory before it can register one (Microsoft Q&A, 2024). Work and school tenants often block apps their admin hasn't approved. Microsoft allows public clients (no secret) for mobile and desktop apps, which suits an app whose binary can't keep a secret.

## Decision

We will sign in to Microsoft with authorization code + PKCE through `RemoteAuthClient`, against the `common` endpoint (personal and work/school accounts), as a public client with no client secret, using the same redirect URI as Google (`https://wear.googleapis.com/3p_auth/dev.fblz.wearcalendar`) registered under the "Mobile and desktop applications" platform. The scopes are `openid email offline_access User.Read Calendars.ReadWrite`; Microsoft's v2 token endpoint gets the scopes again on code and refresh requests, and rotated refresh tokens are saved. Events come from Graph's calendar view in UTC (`Prefer: outlook.timezone="UTC"`); new events are sent in UTC. The client id comes from `local.properties` (`microsoft.clientId`), and `doc/microsoft-sign-in.md` plus a watch screen walk through the registration.

## Consequences

No proprietary dependency is added, and Google and Microsoft share one OAuth implementation. Without a client id in the build, the watch shows the setup guide instead of a sign-in button. Graph has no cheap "not modified" answer for a calendar view, so each sync downloads the whole window for every Microsoft calendar; a delta query could replace this later. All-day events read through UTC can land a day early for users east of UTC if Graph converts them; this is untested and flagged for the first real account. Work/school sign-in may be refused by the tenant, which the app can only report. The phone relay with a Microsoft redirect is untested on the owner's phones.
