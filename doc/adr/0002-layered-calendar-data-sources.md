# 2. Layered calendar data sources

Date: 2026-12-01

## Status

Accepted

## Context

The app must run on the watch with no phone app of ours, yet show a full month of events with calendar colors, and keep tiles and complications current. A Wear OS watch can get calendar data in two ways. Wear OS itself syncs the paired Android phone's calendars into a watch-side store (`WearableCalendarContract`); it needs no sign-in, costs no extra battery and covers every account on the phone, but is believed to hold only a short window ahead (to be measured on the owner's Pixel Watch 3). Alternatively the watch can fetch from the calendar servers itself, which gives any window and works with no phone at all, but needs a sign-in per provider and network time. The owner uses Google Calendar, CalDAV, Outlook/Exchange and ICS feeds, and wants Google working first; the others come later. The owner chose this layered approach over direct sync only and over a phone companion app (2026-12-01).

## Decision

We will read events through one `CalendarSource` interface, with each provider as its own implementation, merged by `EventRepository`. The first source is the watch's built-in calendar store (`WearStoreSource`); the second is Google Calendar, synced directly from the watch into a local cache (`GoogleSource` + `GoogleSync`). The repository merges enabled sources, drops events reported by both (same title, start, end and all-day flag; the Google copy wins), then removes calendars the user has hidden. Tiles, complications and the app read only from the repository, never from the network. ICS, CalDAV and Outlook will be added later as further `CalendarSource` implementations; a phone companion stays an optional later step.

## Consequences

The app works the moment calendar access is granted, before any sign-in, and every phone account appears for the next few days. Google sign-in fills the rest of the month and keeps working with the phone away. Adding a provider touches no UI, tile or complication code. Duplicate detection is heuristic: an event edited on one side only, or titled differently, can briefly appear twice until the next sync. Two sources mean two sets of calendar toggles in Settings for the same calendar. The `CalendarSource` shape (range query plus change flow) is now the contract every future provider must fit; a provider that can only push, or that needs paging by sync token, will need adapting to it.
