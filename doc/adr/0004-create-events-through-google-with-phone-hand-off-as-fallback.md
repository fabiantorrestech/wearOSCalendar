# 4. Create events through Google, with phone hand-off as fallback

Date: 2026-12-01

## Status

Accepted

## Context

The owner wants to add events from the watch: by holding a date in the month view, or with a + button on a day's list. The watch's built-in calendar store (ADR 2) is read-only to apps, so a new event has to be written somewhere else. Two paths exist. The app can call the Google Calendar API itself, which works with the phone away but needs a Google sign-in with permission to create events; ADR 3 asked only for read-only access. Or the watch can open a pre-filled event on the paired phone through Wear OS's remote-activity API (`androidx.wear:wear-remote-interactions`), where the user taps Save and Wear OS syncs the event back. That needs no sign-in, but the phone must be in reach and the event shows on the watch only after the phone syncs it. The owner chose to use Google when signed in and the phone otherwise (2026-12-01), and approved the extra library with that choice.

## Decision

New events go to Google Calendar from the watch when the user is signed in, granted the `calendar.events` scope, and has at least one calendar they own or can write to; otherwise the watch hands the event to the phone using Google Calendar's event-template link (`calendar.google.com/calendar/render?action=TEMPLATE…`) through `RemoteActivityHelper`. The sign-in now asks for `calendar.events` next to `calendar.readonly`. `calendar.readonly` stays because the calendar list needs it. The granted scopes are stored with the tokens, because Google's consent page lets the user untick a permission. `EventCreator` picks the path when the form opens. A Google save is added to the local cache at once and that calendar's ETag is dropped, so the next sync fetches it fresh. If a Google save fails, the form offers the phone instead. The form covers title, date, all-day, start time, duration and, for Google, the target calendar.

## Consequences

Events can be added with the phone away once Google sign-in is set up, and without any sign-in when the phone is near. People who signed in before this change have no `calendar.events` grant and are sent to the phone until they sign in again. The app now holds write access to the user's calendars, which raises the stakes of a leaked token; the token stays Keystore-encrypted as before. Phone hand-off depends on Google's undocumented template URL and on how the phone opens it (Calendar app or browser), and gives the watch no confirmation that the event was saved. The Google cache format moved to version 2, so an existing cache is dropped and fetched again once. Editing and deleting events, location, reminders and repeats are not covered; they would extend the same two paths.
