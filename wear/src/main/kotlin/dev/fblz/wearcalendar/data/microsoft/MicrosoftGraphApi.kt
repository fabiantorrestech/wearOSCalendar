package dev.fblz.wearcalendar.data.microsoft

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
import dev.fblz.wearcalendar.data.ics.IcsParser
import dev.fblz.wearcalendar.data.net.Http
import dev.fblz.wearcalendar.data.net.HttpException
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Outlook.com, Hotmail and Microsoft 365 work/school calendars through Microsoft Graph (ADR 6).
 * Sign-in is the same phone-relayed PKCE as Google, as a public client (no secret).
 */
class MicrosoftGraphApi(private val oauth: OAuth) : ProviderClient {

    override fun calendars(account: Account): List<RemoteCalendar> = oauth.withAccessToken(account, CONFIG) { token ->
        val calendars = mutableListOf<RemoteCalendar>()
        var url: String? = "$BASE/me/calendars?\$select=id,name,hexColor,color,canEdit,isDefaultCalendar&\$top=100"
        while (url != null) {
            val json = getJson(url, token)
            val items = json.optJSONArray("value")
            for (i in 0 until (items?.length() ?: 0)) {
                val item = items!!.getJSONObject(i)
                calendars += RemoteCalendar(
                    id = item.getString("id"),
                    name = item.optString("name").ifBlank { "Calendar" },
                    color = parseHex(item.optString("hexColor")) ?: namedColor(item.optString("color")),
                    selected = true,
                    canWrite = item.optBoolean("canEdit", false),
                    primary = item.optBoolean("isDefaultCalendar", false),
                )
            }
            url = json.optString("@odata.nextLink").takeIf { it.isNotBlank() }
        }
        calendars
    }

    /** Graph has no cheap "not modified" for a calendar view, so every sync fetches the window. */
    override fun events(
        account: Account,
        calendar: RemoteCalendar,
        fromMillis: Long,
        toMillis: Long,
        etag: String?,
    ): EventsResult = oauth.withAccessToken(account, CONFIG) { token ->
        val events = mutableListOf<RemoteEvent>()
        var url: String? = buildString {
            append("$BASE/me/calendars/${Http.encode(calendar.id)}/calendarView")
            append("?startDateTime=${Http.encode(Instant.ofEpochMilli(fromMillis).toString())}")
            append("&endDateTime=${Http.encode(Instant.ofEpochMilli(toMillis).toString())}")
            append("&\$select=id,subject,location,bodyPreview,start,end,isAllDay,isCancelled,type,seriesMasterId")
            append("&\$top=500")
        }
        while (url != null) {
            val json = getJson(url, token)
            val items = json.optJSONArray("value")
            for (i in 0 until (items?.length() ?: 0)) {
                parseEvent(items!!.getJSONObject(i), calendar.id)?.let { events += it }
            }
            url = json.optString("@odata.nextLink").takeIf { it.isNotBlank() }
        }
        EventsResult.Fresh(events, etag = null)
    }

    override fun createEvent(account: Account, event: NewRemoteEvent): RemoteEvent = oauth.withAccessToken(account, CONFIG) { token ->
        val body = JSONObject()
            .put("subject", event.title)
            // Graph returns the existing event when a transactionId repeats (resend after a timeout).
            .put("transactionId", event.clientId)
            .put("isAllDay", event.allDay)
            .put("start", timeJson(event, event.startMillis, isEnd = false))
            .put("end", timeJson(event, event.endMillis, isEnd = true))
        event.description?.let { body.put("body", JSONObject().put("contentType", "text").put("content", it)) }
        event.location?.let { body.put("location", JSONObject().put("displayName", it)) }
        recurrenceJson(event)?.let { body.put("recurrence", it) }
        // Graph keeps one reminder per event; null leaves the calendar's default.
        event.reminders?.let { reminders ->
            body.put("isReminderOn", reminders.isNotEmpty())
            reminders.firstOrNull()?.let { body.put("reminderMinutesBeforeStart", it) }
        }
        val url = "$BASE/me/calendars/${Http.encode(event.calendarId)}/events"
        val response = Http.postJson(url, body.toString(), headers(token))
        if (!response.isSuccess) throw HttpException(response.code, response.body)
        val created = parseEvent(JSONObject(response.body), event.calendarId)
            ?: throw HttpException(response.code, "Microsoft returned an event without times")
        // The answer is the series master; its id deletes the whole series.
        if (event.repeat != Repeat.NONE) created.copy(seriesId = created.id) else created
    }

    /** An occurrence id deletes that occurrence only; the series master id deletes them all. */
    override fun deleteEvent(account: Account, event: RemoteEvent, wholeSeries: Boolean) =
        oauth.withAccessToken(account, CONFIG) { token ->
            val id = if (wholeSeries) event.seriesId ?: event.id else event.id
            val response = Http.delete("$BASE/me/events/${Http.encode(id)}", headers(token))
            if (!response.isSuccess && response.code != 404 && response.code != 410) {
                throw HttpException(response.code, response.body)
            }
        }

    /**
     * Local wall-clock times in the watch's zone, so a repeating event stays at the same local
     * time across daylight saving. Graph takes Windows zone names and IANA names.
     */
    private fun timeJson(event: NewRemoteEvent, millis: Long, isEnd: Boolean): JSONObject {
        val dateTime = if (event.allDay) {
            (if (isEnd) event.endDate.plusDays(1) else event.startDate).atStartOfDay()
        } else {
            LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), event.zone)
        }
        return JSONObject().put("dateTime", GRAPH_TIME.format(dateTime)).put("timeZone", graphZone(event.zone))
    }

    /** Graph's own repeat format (it doesn't take RRULE strings). */
    private fun recurrenceJson(event: NewRemoteEvent): JSONObject? {
        val start = event.startDate
        val pattern = JSONObject().put("interval", 1)
        when (event.repeat) {
            Repeat.NONE -> return null
            Repeat.DAILY -> pattern.put("type", "daily")
            Repeat.WEEKDAYS -> pattern.put("type", "weekly").put("firstDayOfWeek", "sunday")
                .put("daysOfWeek", JSONArray(listOf("monday", "tuesday", "wednesday", "thursday", "friday")))
            Repeat.WEEKLY -> pattern.put("type", "weekly").put("firstDayOfWeek", "sunday")
                .put("daysOfWeek", JSONArray(listOf(start.dayOfWeek.name.lowercase())))
            Repeat.MONTHLY -> pattern.put("type", "absoluteMonthly").put("dayOfMonth", start.dayOfMonth)
            Repeat.YEARLY -> pattern.put("type", "absoluteYearly").put("dayOfMonth", start.dayOfMonth).put("month", start.monthValue)
        }
        val range = JSONObject().put("type", "noEnd").put("startDate", start.toString())
        return JSONObject().put("pattern", pattern).put("range", range)
    }

    /** The Windows name when we know it (Outlook's own form), else the IANA id. */
    private fun graphZone(zone: ZoneId): String =
        IcsParser.windowsZoneName(zone.id) ?: zone.id

    /**
     * Graph sends times as local date-times in the zone the Prefer header asks for (UTC here).
     * All-day events start and end at midnight; only their dates matter.
     */
    private fun parseEvent(item: JSONObject, calendarId: String): RemoteEvent? {
        if (item.optBoolean("isCancelled", false)) return null
        val start = item.optJSONObject("start")?.optString("dateTime")?.takeIf { it.isNotBlank() } ?: return null
        val end = item.optJSONObject("end")?.optString("dateTime")?.takeIf { it.isNotBlank() } ?: start
        val allDay = item.optBoolean("isAllDay", false)
        val beginMillis = toMillis(start, allDay)
        return RemoteEvent(
            id = item.getString("id"),
            calendarId = calendarId,
            title = item.optString("subject").ifBlank { "(No title)" },
            location = item.optJSONObject("location")?.optString("displayName")?.takeIf { it.isNotBlank() },
            description = item.optString("bodyPreview").takeIf { it.isNotBlank() },
            beginMillis = beginMillis,
            endMillis = maxOf(toMillis(end, allDay), beginMillis),
            allDay = allDay,
            color = null,
            // Occurrences and changed occurrences of a series point at their master.
            seriesId = item.optString("seriesMasterId").takeIf { it.isNotBlank() && item.optString("type") != "singleInstance" },
        )
    }

    /** "2026-12-02T15:00:00.0000000" in UTC → millis. All-day: that date's UTC midnight (app convention). */
    private fun toMillis(graphTime: String, allDay: Boolean): Long {
        val local = LocalDateTime.parse(graphTime.take(GRAPH_TIME_LENGTH))
        return if (allDay) {
            local.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        } else {
            local.toInstant(ZoneOffset.UTC).toEpochMilli()
        }
    }

    private fun getJson(url: String, token: String): JSONObject {
        val response = Http.get(url, headers(token))
        if (!response.isSuccess) throw HttpException(response.code, response.body)
        return JSONObject(response.body)
    }

    private fun headers(token: String) = mapOf(
        "Authorization" to "Bearer $token",
        "Prefer" to "outlook.timezone=\"UTC\"",
    )

    private fun parseHex(hex: String?): Int? =
        hex?.takeIf { it.startsWith("#") && it.length == 7 }?.let { runCatching { Color.parseColor(it) }.getOrNull() }

    /** Graph's named calendar colors, approximated. */
    private fun namedColor(name: String?): Int = when (name) {
        "lightBlue" -> 0xFF5B9BD5
        "lightGreen" -> 0xFF70AD47
        "lightOrange" -> 0xFFED7D31
        "lightGray" -> 0xFFA5A5A5
        "lightYellow" -> 0xFFFFC000
        "lightTeal" -> 0xFF4BACC6
        "lightPink" -> 0xFFE57ABA
        "lightBrown" -> 0xFFB08B5B
        "lightRed" -> 0xFFE74C3C
        else -> 0xFF0078D4 // Microsoft blue for "auto"
    }.toInt()

    companion object {
        val CONFIG = OAuthConfig(
            provider = Provider.MICROSOFT,
            // "common": personal Microsoft accounts and work/school accounts.
            authUrl = "https://login.microsoftonline.com/common/oauth2/v2.0/authorize",
            tokenUrl = "https://login.microsoftonline.com/common/oauth2/v2.0/token",
            revokeUrl = null,
            clientId = BuildConfig.MICROSOFT_CLIENT_ID,
            clientSecret = null,
            scopes = "openid email offline_access User.Read Calendars.ReadWrite",
            extraAuthParams = mapOf("prompt" to "select_account"),
            scopeOnTokenRequests = true,
        )

        private const val BASE = "https://graph.microsoft.com/v1.0"
        private val GRAPH_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")
        /** "2026-12-02T15:00:00"; Graph adds up to 7 fraction digits, which we drop. */
        private const val GRAPH_TIME_LENGTH = 19
    }
}
