# 8. Queue event changes made offline and push them later

Date: 2026-12-02

## Status

Accepted

## Context

The watch can now add and delete events in any writable account calendar (Google, Microsoft,
iCloud, other CalDAV). The owner asked for every change to go to the server right away, and for
a choice when the watch has no internet: push it anyway so it goes out on the next connection,
or cancel. A watch is often offline for a while (phone out of range, no Wi-Fi), so a change made
then has to survive the app being closed and the process being killed.

The app has no database: each account's synced events live in one JSON file (ADR 5), and every
sync rewrites that file from the server's answer. A change that only exists locally would be
wiped by the next sync, or a deleted event brought back, if it were written into that cache.
Deleting also needs more than the event's occurrence id: Google and Microsoft delete a whole
series by its series id, and CalDAV deletes or edits the resource file the event lives in.
No new dependency was wanted; WorkManager is already in the app.

## Decision

We will keep changes that could not be sent in a separate queue file (`files/pending.json`),
in the order they were made: "create this event in this calendar" and "delete this event (or
its whole series)". The queue is not part of the account caches. `AccountsSource` lays it over
the cached events when it serves them: queued new events are added (marked as waiting) and
queued deletes are hidden. A sync therefore never undoes a queued change.

A WorkManager job with a "connected" network constraint sends the queue oldest first, removes
each change once the server accepts it, then syncs the accounts it touched and refreshes tiles.
Network errors leave the change queued and retry with back-off. A change the server refuses for
good (other than "already gone" for a delete, which counts as done) is dropped and listed in
Settings so it isn't lost silently.

When the watch is online, changes are sent immediately and the account syncs right after. The
"Push anyway / Cancel" prompt appears only when there is no validated internet connection of
any kind (Wi-Fi, the phone over Bluetooth, or LTE), or when a send fails because the connection
dropped.

To delete, each cached event also records its series id (Google `recurringEventId`, Microsoft
`seriesMasterId`, the iCalendar UID for CalDAV), and for CalDAV the resource URL, its ETag and
the occurrence's original start. Deleting one occurrence of a CalDAV series adds an EXDATE to
the resource and writes it back with `If-Match`. The cache format version goes up, so every
account downloads in full once after the update.

## Consequences

Changes made offline show up in the app and tiles at once and are not lost when the process
dies, and syncs can run at any time without coordinating with the queue. Recovery is simple: the
queue is one small file, readable on its own.

The overlay means the app shows what it expects the server to hold, not what it holds, until
the queue drains. If a queued change is refused later (calendar deleted, permission removed),
the event appears and then disappears; the Settings notice is the only trace. A queued delete
of an event that changed on the server meanwhile still deletes it. Events created offline get a
temporary id until the first sync after sending replaces them with the server's copy; deleting
such an event before it was sent simply removes it from the queue. Editing events is not covered
and would need its own queue entry type. Moving away from this design later means migrating or
draining `pending.json` first.
