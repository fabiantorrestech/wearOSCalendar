# 7. CalDAV and ICS with our own parsers and OkHttp

Date: 2026-12-01

## Status

Accepted

## Context

The owner wants iCloud, other CalDAV servers (Fastmail, Nextcloud) and calendar subscription links (2026-12-01). CalDAV needs the WebDAV methods PROPFIND and REPORT, which `HttpURLConnection` refuses to send. Both CalDAV and ICS deliver iCalendar text, and repeating events arrive as rules (RRULE) that the client must expand. The full-featured options are ical4j (BSD, large) for iCalendar and a WebDAV library on top of OkHttp. OkHttp was already in the dependency list the owner approved with Plan 1 ("ICS/CalDAV later"); ical4j was not. The owner saw "own small parser, common rules only" in the plan and approved it.

## Decision

We will use OkHttp (5.5.0) for CalDAV only, and Android's built-in XmlPullParser for the 207 Multi-Status answers. Calendars are found from the server address alone (current-user-principal, then calendar-home-set, trying `/.well-known/caldav` too), with HTTPS basic auth and an app-specific password. A calendar whose ctag hasn't changed isn't fetched again; otherwise a calendar-query REPORT returns the window's iCalendar data. New events are written with PUT and `If-None-Match: *`, with an optional VALARM for the reminder. ICS links are plain GETs with ETag. A small in-house iCalendar reader (`IcsParser`) and expander (`Recurrence`) cover DAILY, WEEKLY, MONTHLY and YEARLY rules with INTERVAL, COUNT, UNTIL, BYDAY (with ordinals), BYMONTHDAY and BYMONTH, plus RDATE, EXDATE and changed occurrences (RECURRENCE-ID); time zones come from TZID names (IANA, Mozilla-prefixed and common Windows names). Rules outside that set show their first occurrence only.

## Consequences

One new library (Apache-2.0), no iCalendar library. The expander covers what calendars commonly produce; on 2026-12-01 Apple's US holiday feed (yearly rules with COUNT and "3rd Monday of January") expanded to the right dates on the watch. Rarer rules (BYSETPOS, BYWEEKNO, hourly) are shown once, which can hide occurrences; switching to ical4j stays possible behind the same `Recurrence.expand` call. Server-side recurrence expansion isn't used, so all servers behave the same. CalDAV "calendar default" reminders don't exist, so Default and None both add no alarm. Typing a server address and password on the watch keyboard is slow; iCloud only needs the Apple ID and app password.
