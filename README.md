# Wear Calendar

A free and open-source (GPL-3.0) calendar for Wear OS watches. It runs on the watch alone, with no phone app of its own.

- **Month view:** scroll through months with the crown. Each day shows colored bars for its events, and multi-day events stretch across days like in Google Calendar. Tap a day to see its events.
- **Agenda:** the next two weeks in Google Calendar widget style: the date on the left, colored event chips, and a "now" line with a dot in today's list.
- **Add events:** tap **+** at the bottom right of the month view, hold a date, or tap **+** on a day. The form has title, notes, location, all day, start and end, repeat (daily, weekdays, weekly, monthly, yearly), reminders (up to 5; Outlook 1), color (Google) and calendar. With an account added, the event saves from the watch and that account syncs right away. Otherwise your phone opens a pre-filled event (title, notes, place, dates, repeat) and you tap Save there.
- **Delete events:** open an event from an account calendar → **Delete**, tap again to confirm. For a repeating event pick **This event** or **All events**. Phone-store events and calendar links (ICS) are read-only.
- **No internet:** adding or deleting asks *No internet — Push anyway?* "Push anyway" keeps the change on the watch (marked *Waiting to sync*) and sends it on the next connection; Settings shows how many are waiting, and any the server refused.
- **Refresh:** *Settings → Refresh* pulls new events from every account and redraws the tiles.
- **Tiles:** *Next event* (live countdown), *Agenda* (the same widget-style agenda, with a now line that moves by itself), *Month* (mini grid with busy days marked).
- **Complications:** *Next event* as short text, long text, or a progress ring that fills during the event. There is also a plain *Calendar* launcher icon.
- **Material 3 Expressive:** on Wear OS 6 Pixel watches the colors follow your watch face.

Tiles and complications stay current on their own. They switch to the next event when one ends and count down without waking the app, and they refresh when a calendar changes.

## Where events come from

| Source | Setup | Covers |
|---|---|---|
| Phone calendars | Allow calendar access | Your paired Android phone's calendars, for about the next 3 days (measured on a Pixel Watch 3). Wear OS syncs these to the watch, and it may leave some calendars out. |
| Google (any number of accounts) | *Settings → Add account → Google*, approve on your phone | Last month through 3 months ahead; read and add. Syncs hourly over Wi-Fi/LTE, even with the phone away. |
| Outlook.com, Hotmail, Microsoft 365 | *Add account → Outlook / Microsoft 365*, approve on your phone | Same window; read and add. Needs a one-time app registration ([guide](doc/microsoft-sign-in.md)). Work accounts may need IT approval. |
| iCloud | *Add account → iCloud*: Apple ID and an [app-specific password](https://account.apple.com/account/manage) | Same window; read and add. |
| Other CalDAV (Fastmail, Nextcloud…) | *Add account → Other CalDAV*: server, username, password | Same window; read and add. |
| Calendar link (.ics, webcal://) | *Add account → Calendar link* | Same window; read-only. Common repeat rules are expanded on the watch. |

Events that come from more than one source show once. You can hide any calendar under *Settings → Show calendars*.

## Download

Signed APKs are on the [app hub](https://fabiantorrestech.github.io/android-apps/) (always the newest build): [WearCalendar.apk](https://github.com/fabiantorrestech/android-apps/releases/download/wearcalendar/WearCalendar.apk) and [WearCalendar-debug.apk](https://github.com/fabiantorrestech/android-apps/releases/download/wearcalendar/WearCalendar-debug.apk) (a separate app, `dev.fblz.wearcalendar.debug`). Install with `adb install -r` as below.

These APKs carry no Google or Microsoft client (see [sign-in setup](#google-and-microsoft-sign-in-setup)), so Google and Outlook sign-in show the setup steps instead. iCloud, CalDAV, calendar links and phone calendars work as is. For Google or Outlook, build the app yourself with your own client.

## Build and install

Requirements: Android Studio (it includes the JDK and SDK), and a Wear OS 3+ watch with developer options on.

```powershell
# Windows, from the repo root
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat :wear:assembleRelease
```

APK: `wear/build/outputs/apk/release/wear-release.apk` (about 3 MB). Use the release build on a watch, because the debug build is much slower. Both are signed with your local debug key; the debug build is a separate app (dev.fblz.wearcalendar.debug).

Install over Wi-Fi:

1. On the watch, go to *Settings → Developer options → Wireless debugging*, turn it on, and tap *Pair new device*.
2. On the PC, run `adb pair <ip:port> <code>` with the pairing port and code the watch shows, then `adb connect <ip:port>` with the port shown on the main *Wireless debugging* screen.
3. Run `adb install -r wear/build/outputs/apk/release/wear-release.apk`.

## Google and Microsoft sign-in setup

The app ships no shared Google or Microsoft client: a FOSS repo can't ship one, so each person who builds it registers their own. Each is free and takes about 10 minutes. iCloud, CalDAV and calendar links need no setup.

- **Step-by-step guides, with links:** [`doc/google-sign-in.md`](doc/google-sign-in.md) and [`doc/microsoft-sign-in.md`](doc/microsoft-sign-in.md). They're short enough to send to someone who isn't technical.
- **On the watch:** in a build without a key, *Settings → Add account → Google* (or *Outlook / Microsoft 365*) shows the same steps, and tapping one opens its page on your phone.
- **Google:** publish the app on the consent screen (step 4 of the guide). In *Testing* mode, Google signs you out every 7 days.
- **Microsoft:** a personal Microsoft account needs a free Azure directory before it can register an app.

## Diagnostics

- Logs: `adb logcat -s WearCalendar`
- See what the watch's built-in calendar store holds (columns, events per day, how far ahead): `adb shell am start -n dev.fblz.wearcalendar/.ui.MainActivity --ez probe true`, then `adb logcat -s WearCalendarProbe`.

## Design decisions

See [`doc/adr/`](doc/adr/README.md).

## License

GPL-3.0. See [LICENSE](LICENSE). Icons are from Google's Material Symbols (Apache-2.0).
