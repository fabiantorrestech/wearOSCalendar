package dev.fblz.wearcalendar.data.google

import android.graphics.Color
import dev.fblz.wearcalendar.BuildConfig
import dev.fblz.wearcalendar.data.accounts.Account
import dev.fblz.wearcalendar.data.accounts.EventsResult
import dev.fblz.wearcalendar.data.accounts.NewRemoteEvent
import dev.fblz.wearcalendar.data.accounts.OAuth
import dev.fblz.wearcalendar.data.accounts.OAuthConfig
import dev.fblz.wearcalendar.data.accounts.Provider
import dev.fblz.wearcalendar.data.accounts.ProviderClient
import dev.fblz.wearcalendar.data.accounts.RemoteCalendar
import dev.fblz.wearcalendar.data.accounts.RemoteEvent
import dev.fblz.wearcalendar.data.accounts.Repeat
import dev.fblz.wearcalendar.data.net.Http
import dev.fblz.wearcalendar.data.net.HttpException
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap

/** Google Calendar API v3 (ADR 3): calendar list, colors, events with ETags, creating and deleting events. */
class GoogleCalendarApi(private val oauth: OAuth) : ProviderClient {
    /** Event color ids ("1".."11") per account, fetched with the calendar list. */
    private val eventColors = ConcurrentHashMap<String, Map<String, Int>>()

    /** Signed in with permission to add events (users can untick it on the consent page). */
    fun canCreateEvents(account: Account): Boolean = EVENTS_SCOPE in oauth.grantedScopes(account)

    override fun calendars(account: Account): List<RemoteCalendar> = oauth.withAccessToken(account, CONFIG) { token ->
        eventColors[account.id] = fetchEventColors(token)
        val calendars = mutableListOf<RemoteCalendar>()
        var pageToken: String? = null
        do {
            val url = buildString {
                append("$BASE/users/me/calendarList?minAccessRole=reader&maxResults=250")
                append("&fields=nextPageToken,items(id,summary,summaryOverride,backgroundColor,selected,accessRole,primary)")
                pageToken?.let { append("&pageToken=${Http.encode(it)}") }
            }
            val json = getJson(url, token)
            val items = json.optJSONArray("items")
            for (i in 0 until (items?.length() ?: 0)) {
                val item = items!!.getJSONObject(i)
                calendars += RemoteCalendar(
                    id = item.getString("id"),
                    name = item.optString("summaryOverride").ifBlank { item.optString("summary", item.getString("id")) },
                    color = parseColor(item.optString("backgroundColor")) ?: DEFAULT_COLOR,
                    selected = item.optBoolean("selected", false),
                    canWrite = item.optString("accessRole") in WRITE_ROLES,
                    primary = item.optBoolean("primary", false),
                )
            }
            pageToken = json.optString("nextPageToken").takeIf { it.isNotBlank() }
        } while (pageToken != null)
        calendars
    }

    /** With [etag] Google may answer 304, which costs almost nothing. */
    override fun events(
        account: Account,
        calendar: RemoteCalendar,
        fromMillis: Long,
        toMillis: Long,
        etag: String?,
    ): EventsResult = oauth.withAccessToken(account, CONFIG) { token ->
        val colors = eventColors[account.id].orEmpty()
        val events = mutableListOf<RemoteEvent>()
        var newEtag: String? = null
        var pageToken: String? = null
        do {
            val url = buildString {
                append("$BASE/calendars/${Http.encode(calendar.id)}/events")
                append("?singleEvents=true&orderBy=startTime&maxResults=2500")
                append("&timeMin=${Http.encode(Instant.ofEpochMilli(fromMillis).toString())}")
                append("&timeMax=${Http.encode(Instant.ofEpochMilli(toMillis).toString())}")
                append("&fields=etag,nextPageToken,items(id,status,summary,location,description,start,end,colorId,recurringEventId)")
                pageToken?.let { append("&pageToken=${Http.encode(it)}") }
            }
            // Only the first page can be skipped as a whole.
            val headers = buildMap {
                put("Authorization", "Bearer $token")
                if (pageToken == null && etag != null) put("If-None-Match", etag)
            }
            val response = Http.get(url, headers)
            if (response.code == 304) return@withAccessToken EventsResult.NotModified
            if (!response.isSuccess) throw HttpException(response.code, response.body)
            val json = JSONObject(response.body)
            if (newEtag == null) newEtag = response.header("ETag") ?: json.optString("etag").takeIf { it.isNotBlank() }
            val items = json.optJSONArray("items")
            for (i in 0 until (items?.length() ?: 0)) {
                parseEvent(items!!.getJSONObject(i), calendar.id, colors)?.let { events += it }
            }
            pageToken = json.optString("nextPageToken").takeIf { it.isNotBlank() }
        } while (pageToken != null)
        EventsResult.Fresh(events, newEtag)
    }

    override fun createEvent(account: Account, event: NewRemoteEvent): RemoteEvent = oauth.withAccessToken(account, CONFIG) { token ->
        val body = JSONObject()
            // Our own id (hex is valid base32hex): a resend after a timeout gets 409, not a copy.
            .put("id", event.clientId)
            .put("summary", event.title)
            .put("start", timeJson(event, event.startMillis, isEnd = false))
            .put("end", timeJson(event, event.endMillis, isEnd = true))
        event.description?.let { body.put("description", it) }
        event.location?.let { body.put("location", it) }
        event.colorId?.let { body.put("colorId", it) }
        // A repeating event needs start.timeZone, which timeJson always sets for timed events.
        event.repeat.rrule(event.startDate)?.let { body.put("recurrence", JSONArray().put("RRULE:$it")) }
        remindersJson(event)?.let { body.put("reminders", it) }
        val headers = mapOf("Authorization" to "Bearer $token")
        val events = "$BASE/calendars/${Http.encode(event.calendarId)}/events"
        val fields = "?fields=id,status,summary,location,description,start,end,colorId,recurringEventId"
        var response = Http.postJson(events + fields, body.toString(), headers)
        // 409: an earlier try already created it (its answer got lost); use that one.
        if (response.code == 409) response = Http.get("$events/${Http.encode(event.clientId)}$fields", headers)
        if (!response.isSuccess) throw HttpException(response.code, response.body)
        val created = parseEvent(JSONObject(response.body), event.calendarId, EVENT_COLORS)
            ?: throw HttpException(response.code, "Google returned an event without times")
        // Google answers with the series itself; its id deletes the whole series.
        if (event.repeat != Repeat.NONE) created.copy(seriesId = created.id) else created
    }

    /** An occurrence id deletes that occurrence only; the series id deletes them all. */
    override fun deleteEvent(account: Account, event: RemoteEvent, wholeSeries: Boolean) =
        oauth.withAccessToken(account, CONFIG) { token ->
            val id = if (wholeSeries) event.seriesId ?: event.id else event.id
            val url = "$BASE/calendars/${Http.encode(event.calendarId)}/events/${Http.encode(id)}"
            val response = Http.delete(url, mapOf("Authorization" to "Bearer $token"))
            // 404 / 410: already deleted (elsewhere, or by an earlier try).
            if (!response.isSuccess && response.code != 404 && response.code != 410) {
                throw HttpException(response.code, response.body)
            }
        }

    /** Null = leave out, so Google applies the calendar's defaults. Otherwise these popups (or none). */
    private fun remindersJson(event: NewRemoteEvent): JSONObject? {
        val reminders = event.reminders ?: return null
        val overrides = JSONArray()
        reminders.take(Provider.GOOGLE.maxReminders).forEach { minutes ->
            overrides.put(JSONObject().put("method", "popup").put("minutes", minutes))
        }
        return JSONObject().put("useDefault", false).put("overrides", overrides)
    }

    /** All-day: {"date"} with an exclusive end (the day after the last). Timed: {"dateTime","timeZone"}. */
    private fun timeJson(event: NewRemoteEvent, millis: Long, isEnd: Boolean): JSONObject =
        if (event.allDay) {
            val date = if (isEnd) event.endDate.plusDays(1) else event.startDate
            JSONObject().put("date", date.toString())
        } else {
            JSONObject()
                // Explicit seconds: OffsetDateTime.toString() drops ":00", which Google rejects (400).
                .put("dateTime", RFC3339.format(OffsetDateTime.ofInstant(Instant.ofEpochMilli(millis), event.zone)))
                .put("timeZone", event.zone.id)
        }

    private fun fetchEventColors(token: String): Map<String, Int> {
        val json = getJson("$BASE/colors?fields=event", token)
        val event = json.optJSONObject("event") ?: return emptyMap()
        return event.keys().asSequence().mapNotNull { id ->
            parseColor(event.getJSONObject(id).optString("background"))?.let { id to it }
        }.toMap()
    }

    private fun parseEvent(item: JSONObject, calendarId: String, eventColors: Map<String, Int>): RemoteEvent? {
        if (item.optString("status") == "cancelled") return null
        val start = item.optJSONObject("start") ?: return null
        val end = item.optJSONObject("end") ?: start
        val allDay = start.has("date")
        val beginMillis = parseTime(start, allDay) ?: return null
        val endMillis = parseTime(end, allDay) ?: beginMillis
        return RemoteEvent(
            id = item.getString("id"),
            calendarId = calendarId,
            title = item.optString("summary").ifBlank { "(No title)" },
            location = item.optString("location").takeIf { it.isNotBlank() },
            description = item.optString("description").takeIf { it.isNotBlank() }?.take(MAX_DESCRIPTION),
            beginMillis = beginMillis,
            endMillis = endMillis,
            allDay = allDay,
            color = item.optString("colorId").takeIf { it.isNotBlank() }?.let(eventColors::get),
            seriesId = item.optString("recurringEventId").takeIf { it.isNotBlank() },
        )
    }

    /** All-day: "2026-12-03" → UTC midnight. Timed: RFC 3339 with offset. */
    private fun parseTime(time: JSONObject, allDay: Boolean): Long? = when {
        allDay && time.has("date") ->
            LocalDate.parse(time.getString("date")).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        time.has("dateTime") -> OffsetDateTime.parse(time.getString("dateTime")).toInstant().toEpochMilli()
        else -> null
    }

    private fun getJson(url: String, token: String): JSONObject {
        val response = Http.get(url, mapOf("Authorization" to "Bearer $token"))
        if (!response.isSuccess) throw HttpException(response.code, response.body)
        return JSONObject(response.body)
    }

    private fun parseColor(hex: String?): Int? =
        hex?.takeIf { it.startsWith("#") }?.let { runCatching { Color.parseColor(it) }.getOrNull() }

    companion object {
        /** Add events (ADR 4). calendar.readonly stays: the calendar list needs it. */
        private const val EVENTS_SCOPE = "https://www.googleapis.com/auth/calendar.events"

        val CONFIG = OAuthConfig(
            provider = Provider.GOOGLE,
            authUrl = "https://accounts.google.com/o/oauth2/v2/auth",
            tokenUrl = "https://oauth2.googleapis.com/token",
            revokeUrl = "https://oauth2.googleapis.com/revoke",
            clientId = BuildConfig.GOOGLE_CLIENT_ID,
            clientSecret = BuildConfig.GOOGLE_CLIENT_SECRET,
            scopes = "openid email https://www.googleapis.com/auth/calendar.readonly $EVENTS_SCOPE",
            // offline + consent: a refresh token every time, also when adding the same account again.
            // select_account: lets the user pick a second Google account on the phone.
            extraAuthParams = mapOf("access_type" to "offline", "prompt" to "consent select_account"),
            scopeOnTokenRequests = false,
        )

        private const val BASE = "https://www.googleapis.com/calendar/v3"
        private const val DEFAULT_COLOR = 0xFF4285F4.toInt()
        private const val MAX_DESCRIPTION = 2000
        private val WRITE_ROLES = setOf("owner", "writer")

        /**
         * Google's 11 event colors ("colorId" → color), as GET /colors returns them. Fixed by
         * Google, so the New event form can offer them before the first sync.
         */
        val EVENT_COLORS: Map<String, Int> = linkedMapOf(
            "1" to 0xFFA4BDFC.toInt(), "2" to 0xFF7AE7BF.toInt(), "3" to 0xFFDBADFF.toInt(),
            "4" to 0xFFFF887C.toInt(), "5" to 0xFFFBD75B.toInt(), "6" to 0xFFFFB878.toInt(),
            "7" to 0xFF46D6DB.toInt(), "8" to 0xFFE1E1E1.toInt(), "9" to 0xFF5484ED.toInt(),
            "10" to 0xFF51B749.toInt(), "11" to 0xFFDC2127.toInt(),
        )
        private val RFC3339: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX")
    }
}
