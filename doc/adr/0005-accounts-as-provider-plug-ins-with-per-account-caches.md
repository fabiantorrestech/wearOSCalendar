# 5. Accounts as provider plug-ins with per-account caches

Date: 2026-12-01

## Status

Accepted

## Context

Until now the app had exactly one remote source: a single Google sign-in, with its tokens in one encrypted prefs entry and its events in one cache file. The owner asked for several Google accounts plus Microsoft (Outlook.com and work/school), iCloud, other CalDAV servers and calendar subscription links, with adding events where the provider allows it (2026-12-01). Each provider signs in differently (OAuth, password, a link), talks a different protocol, and has its own way of saying "nothing changed". Everything above the data layer (month view, agenda, tiles, complications, de-duplication, hiding calendars) already worked against one merged event list and should not have to change per provider.

## Decision

We will keep a list of accounts, each with a provider (Google, Microsoft, CalDAV, ICS), a display name and, for CalDAV, the server address. `AccountStore` keeps that list in app-private prefs and each account's credentials (OAuth tokens, username and password, or the link) separately, AES-GCM-encrypted with an Android Keystore key. Every provider implements one `ProviderClient` interface (calendars, events in a window with an optional ETag or version, create event) and handles its own sign-in. `AccountSync` syncs every account into `AccountCache`, one JSON file per account, and `AccountsSource` serves all of them to the repository as a single source, so the watch store and accounts are still merged and de-duplicated as before. The single Google sign-in that existed before is moved into the list once, without signing in again. Google calendars keep their old calendar keys, so calendars that were hidden stay hidden; other providers' keys include the account id. New events can go to any writable calendar of any account, with the phone hand-off kept as the fallback (ADR 4).

## Consequences

Adding a provider means one new `ProviderClient` and an add-account screen; the UI, tiles and complications are untouched. One failing account no longer blocks the others: errors are kept per account and shown in Settings. Two accounts that share a calendar show its events once, through the existing de-duplication. Each sync now walks every account in turn, so many accounts mean a longer sync; the hourly default should be revisited if that shows up in battery numbers. The background sync work was renamed, so the old Google sync job is cancelled once on update. Removing an account revokes its OAuth token where the provider supports that and deletes its cache, but calendar visibility settings for it stay in prefs (harmless, a few bytes).
