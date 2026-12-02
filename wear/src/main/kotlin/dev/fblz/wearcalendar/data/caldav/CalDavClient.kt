package dev.fblz.wearcalendar.data.caldav

import android.graphics.Color
import android.util.Xml
import dev.fblz.wearcalendar.data.accounts.Account
import dev.fblz.wearcalendar.data.accounts.AccountStore
import dev.fblz.wearcalendar.data.accounts.Credentials
import dev.fblz.wearcalendar.data.accounts.EventsResult
import dev.fblz.wearcalendar.data.accounts.NewRemoteEvent
import dev.fblz.wearcalendar.data.accounts.PermanentChangeException
import dev.fblz.wearcalendar.data.accounts.Provider
import dev.fblz.wearcalendar.data.accounts.ProviderClient
import dev.fblz.wearcalendar.data.accounts.RemoteCalendar
import dev.fblz.wearcalendar.data.accounts.RemoteEvent
import dev.fblz.wearcalendar.data.accounts.Repeat
import dev.fblz.wearcalendar.data.ics.IcsParser
import dev.fblz.wearcalendar.data.ics.IcsTime
import dev.fblz.wearcalendar.data.ics.IcsWriter
import dev.fblz.wearcalendar.data.ics.Recurrence
import dev.fblz.wearcalendar.data.net.HttpException
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.IOException
import java.io.StringReader
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * CalDAV (RFC 4791): iCloud, Fastmail, Nextcloud and other servers (ADR 7). Signs in with a
 * username and an (app-specific) password over HTTPS basic auth. Finds the calendars from just
 * the server address, skips calendars whose ctag hasn't changed, and expands repeats on the watch.
 */
class CalDavClient(private val store: AccountStore) : ProviderClient {
    // Redirects are followed by hand in [request]: OkHttp drops the password on a host change
    // (so discovery would fail as "wrong password") and turns REPORT into GET on 301/302.
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    /** Account id → its calendar home URL, found once per process. */
    private val homes = ConcurrentHashMap<String, String>()

    /**
     * Finds the calendar home for [server] with these credentials: the check behind "Add account".
     * Throws [HttpException] 401 for a wrong password, [IOException] otherwise.
     */
    fun discoverHome(server: String, username: String, password: String): String {
        val auth = okhttp3.Credentials.basic(username, password, Charsets.UTF_8)
        val base = normalize(server)
        val baseUrl = try {
            base.toHttpUrl()
        } catch (e: IllegalArgumentException) {
            throw IOException("That server address isn't valid")
        }
        val principal = listOfNotNull(base, baseUrl.resolve("/.well-known/caldav")?.toString())
            .firstNotNullOfOrNull { candidate ->
                runCatching { propfindHref(candidate, auth, PRINCIPAL_BODY, "current-user-principal") }
                    .onFailure { if (it is HttpException && it.code == 401) throw it }
                    .getOrNull()
            } ?: throw IOException("No calendar server found at that address")
        return propfindHref(principal, auth, HOME_BODY, "calendar-home-set")
            ?: throw IOException("The server has no calendars for this user")
    }

    override fun calendars(account: Account): List<RemoteCalendar> {
        val (auth, home) = session(account)
        val answer = request("PROPFIND", home, auth, CALENDARS_BODY, depth = "1")
        return multistatus(answer.body).mapNotNull { response ->
            val type = response.props["resourcetype"] ?: return@mapNotNull null
            if ("calendar" !in type.childNames) return@mapNotNull null
            val components = response.props["supported-calendar-component-set"]?.compNames.orEmpty()
            if (components.isNotEmpty() && "VEVENT" !in components) return@mapNotNull null
            val privileges = response.props["current-user-privilege-set"]?.childNames
            RemoteCalendar(
                id = answer.url.toHttpUrl().resolve(response.href)?.toString() ?: return@mapNotNull null,
                name = response.props["displayname"]?.text?.takeIf { it.isNotBlank() } ?: "Calendar",
                color = parseColor(response.props["calendar-color"]?.text) ?: DEFAULT_COLOR,
                selected = true,
                canWrite = privileges == null || privileges.any { it in WRITE_PRIVILEGES },
                primary = false,
                version = response.props["getctag"]?.text?.takeIf { it.isNotBlank() },
            )
        }
    }

    /** [etag] holds the calendar's ctag from the last fetch: same ctag = nothing changed. */
    override fun events(
        account: Account,
        calendar: RemoteCalendar,
        fromMillis: Long,
        toMillis: Long,
        etag: String?,
    ): EventsResult {
        if (calendar.version != null && calendar.version == etag) return EventsResult.NotModified
        val (auth, _) = session(account)
        val body = QUERY_BODY.replace("{start}", utc(fromMillis)).replace("{end}", utc(toMillis))
        val zone = ZoneId.systemDefault()
        val answer = request("REPORT", calendar.id, auth, body, depth = "1")
        val base = answer.url.toHttpUrl()
        // One resource = one event (or one series): expanded on its own, so every occurrence
        // knows the file it lives in and that file's ETag (needed to delete it).
        val events = multistatus(answer.body).flatMap { response ->
            val data = response.props["calendar-data"]?.text ?: return@flatMap emptyList()
            val resource = base.resolve(response.href)?.toString()
            val etag = response.props["getetag"]?.text?.takeIf { it.isNotBlank() }
            Recurrence.expand(IcsParser.parse(data, zone).events, calendar.id, fromMillis, toMillis)
                .map { it.copy(resourceUrl = resource, resourceEtag = etag) }
        }
        return EventsResult.Fresh(events, calendar.version)
    }

    override fun createEvent(account: Account, event: NewRemoteEvent): RemoteEvent {
        val (auth, _) = session(account)
        // Our id as the UID and file name: a resend after a timeout hits If-None-Match (412).
        val uid = event.clientId
        val url = calendarUrl(event.calendarId).toHttpUrl().resolve("$uid.ics")!!.toString()
        val request = Request.Builder()
            .url(url)
            .header("Authorization", auth)
            .header("If-None-Match", "*")
            .put(toIcs(uid, event).toRequestBody("text/calendar; charset=utf-8".toMediaType()))
            .build()
        val etag = http.newCall(request).execute().use { response ->
            when {
                response.isSuccessful -> response.header("ETag")
                response.code == 412 -> null // created by an earlier try; the next sync reads its ETag
                else -> throw HttpException(response.code, "")
            }
        }
        val start = if (event.allDay) IcsTime(event.startDate, null, event.zone)
        else IcsTime(event.startDate, Instant.ofEpochMilli(event.startMillis).atZone(event.zone).toLocalTime(), event.zone)
        return RemoteEvent(
            id = "$uid@${start.occurrenceKey()}",
            calendarId = event.calendarId,
            title = event.title,
            location = event.location,
            description = event.description,
            beginMillis = if (event.allDay) event.startDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() else event.startMillis,
            endMillis = if (event.allDay) event.endDate.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() else event.endMillis,
            allDay = event.allDay,
            color = null,
            seriesId = uid.takeIf { event.repeat != Repeat.NONE },
            resourceUrl = url,
            resourceEtag = etag,
            occurrenceKey = start.occurrenceKey(),
        )
    }

    /**
     * The whole series (or a single event): DELETE its resource. One occurrence of a series: an
     * EXDATE added to the resource, written back with If-Match (retried once if it changed meanwhile).
     */
    override fun deleteEvent(account: Account, event: RemoteEvent, wholeSeries: Boolean) {
        val url = event.resourceUrl ?: throw PermanentChangeException("Refresh first, then try again")
        val (auth, _) = session(account)
        if (wholeSeries || event.seriesId == null) {
            deleteResource(url, auth)
            return
        }
        val key = event.occurrenceKey ?: throw PermanentChangeException("Refresh first, then try again")
        repeat(2) { attempt ->
            val (text, etag) = getResource(url, auth) ?: return // already gone
            val updated = try {
                IcsWriter.withoutOccurrence(text, key, ZoneId.systemDefault())
            } catch (e: RuntimeException) {
                throw PermanentChangeException("This event's data couldn't be changed", e)
            }
            if (updated == null) {
                deleteResource(url, auth)
                return
            }
            val builder = Request.Builder()
                .url(url)
                .header("Authorization", auth)
                .put(updated.toRequestBody("text/calendar; charset=utf-8".toMediaType()))
            etag?.let { builder.header("If-Match", it) }
            val code = http.newCall(builder.build()).execute().use { it.code }
            if (code in 200..299) return
            // 412: someone changed the event since we read it; read it again once.
            if (code != 412 || attempt > 0) throw HttpException(code, "")
        }
    }

    /** DELETE; a resource that is already gone counts as deleted. */
    private fun deleteResource(url: String, auth: String) {
        val request = Request.Builder().url(url).header("Authorization", auth).delete().build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful && response.code != 404 && response.code != 410) throw HttpException(response.code, "")
        }
    }

    /** The resource's text and ETag; null if it no longer exists. */
    private fun getResource(url: String, auth: String): Pair<String, String?>? {
        val request = Request.Builder().url(url).header("Authorization", auth).get().build()
        return http.newCall(request).execute().use { response ->
            if (response.code == 404 || response.code == 410) return null
            if (!response.isSuccessful) throw HttpException(response.code, "")
            response.body.string() to response.header("ETag")
        }
    }

    private fun session(account: Account): Pair<String, String> {
        val credentials = store.credentials(account.id) as? Credentials.Password
            ?: throw IOException("Password missing; add the account again")
        val auth = okhttp3.Credentials.basic(credentials.username, credentials.password, Charsets.UTF_8)
        val home = homes[account.id] ?: discoverHome(
            account.server ?: throw IOException("Server missing; add the account again"),
            credentials.username,
            credentials.password,
        ).also { homes[account.id] = it }
        return auth to home
    }

    private fun propfindHref(url: String, auth: String, body: String, property: String): String? {
        val answer = request("PROPFIND", url, auth, body, depth = "0")
        val href = multistatus(answer.body).firstNotNullOfOrNull { it.props[property]?.hrefs?.firstOrNull() } ?: return null
        // Relative hrefs belong to the server that answered, which may differ after a redirect.
        return answer.url.toHttpUrl().resolve(href)?.toString()
    }

    /** A WebDAV answer and the URL that finally gave it. */
    private class DavAnswer(val body: String, val url: String)

    /**
     * Sends a WebDAV request, following redirects by hand: same method and body, the password
     * re-attached, and HTTPS only so the password never goes out in clear text. Server error
     * text isn't kept (it can echo private URLs into logs).
     */
    private fun request(method: String, url: String, auth: String, body: String, depth: String): DavAnswer {
        var current = url
        repeat(MAX_REDIRECTS + 1) {
            val request = Request.Builder()
                .url(current)
                .header("Authorization", auth)
                .header("Depth", depth)
                .method(method, body.toRequestBody("application/xml; charset=utf-8".toMediaType()))
                .build()
            http.newCall(request).execute().use { response ->
                if (response.code in REDIRECT_CODES) {
                    val location = response.header("Location") ?: throw HttpException(response.code, "")
                    val next = current.toHttpUrl().resolve(location) ?: throw IOException("The server sent a broken redirect")
                    if (!next.isHttps) throw IOException("The server redirected to an insecure address")
                    current = next.toString()
                    return@use
                }
                val text = response.body.string()
                if (response.code != 207 && !response.isSuccessful) throw HttpException(response.code, "")
                return DavAnswer(text, current)
            }
        }
        throw IOException("Too many redirects")
    }

    /** One <response> of a 207 Multi-Status, with only the properties the server answered 200 for. */
    private class DavResponse(val href: String, val props: Map<String, DavProp>)

    /** A property's text, the hrefs inside it, its child element names, and comp name="" values. */
    private class DavProp(val text: String, val hrefs: List<String>, val childNames: Set<String>, val compNames: List<String>)

    private fun multistatus(xml: String): List<DavResponse> {
        val parser = Xml.newPullParser()
        try {
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            parser.setInput(StringReader(xml))
            val responses = mutableListOf<DavResponse>()
            var href: String? = null
            var props = HashMap<String, DavProp>()
            var pending = HashMap<String, DavProp>()
            var status = ""
            // Inside one property: its name and what we collect from its subtree.
            var propName: String? = null
            var propDepth = 0
            val text = StringBuilder()
            val hrefs = mutableListOf<String>()
            val childNames = mutableSetOf<String>()
            val compNames = mutableListOf<String>()
            var inProp = false
            val path = ArrayDeque<String>()
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                when (parser.eventType) {
                    XmlPullParser.START_TAG -> {
                        val name = parser.name
                        when {
                            propName != null -> {
                                childNames += name
                                if (name == "comp") parser.getAttributeValue(null, "name")?.let { compNames += it }
                            }
                            inProp -> {
                                propName = name
                                propDepth = path.size + 1
                                text.clear(); hrefs.clear(); childNames.clear(); compNames.clear()
                            }
                            name == "response" -> { href = null; props = HashMap() }
                            name == "propstat" -> { pending = HashMap(); status = "" }
                            name == "prop" && path.lastOrNull() == "propstat" -> inProp = true
                        }
                        path.addLast(name)
                    }
                    XmlPullParser.TEXT -> {
                        val value = parser.text
                        when {
                            propName != null && path.lastOrNull() == "href" -> hrefs += value.trim()
                            propName != null -> text.append(value)
                            path.lastOrNull() == "href" && path.getOrNull(path.size - 2) == "response" -> href = value.trim()
                            path.lastOrNull() == "status" -> status += value
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val name = parser.name
                        if (propName != null && path.size == propDepth) {
                            pending[propName] = DavProp(text.toString().trim(), hrefs.toList(), childNames.toSet(), compNames.toList())
                            propName = null
                        } else if (name == "prop" && inProp && propName == null) {
                            inProp = false
                        } else if (name == "propstat") {
                            if (status.isBlank() || status.contains(" 200")) props.putAll(pending)
                        } else if (name == "response") {
                            href?.let { responses += DavResponse(it, props) }
                        }
                        path.removeLastOrNull()
                    }
                }
            }
            return responses
        } catch (e: XmlPullParserException) {
            throw IOException("The calendar server sent unreadable XML", e)
        }
    }

    private fun toIcs(uid: String, event: NewRemoteEvent): String {
        val rrule = event.repeat.rrule(event.startDate)
        // A repeating timed event is written in local time with its zone, so it stays at the
        // same wall-clock time across daylight saving; single events can simply use UTC.
        val localTimes = !event.allDay && rrule != null
        val lines = mutableListOf("BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Wear Calendar//EN")
        if (localTimes) lines += IcsWriter.vtimezone(event.zone)
        lines += listOf("BEGIN:VEVENT", "UID:$uid", "DTSTAMP:${IcsWriter.utc(System.currentTimeMillis())}")
        when {
            event.allDay -> {
                lines += "DTSTART;VALUE=DATE:${IcsWriter.day(event.startDate)}"
                lines += "DTEND;VALUE=DATE:${IcsWriter.day(event.endDate.plusDays(1))}"
            }
            localTimes -> {
                lines += "DTSTART;TZID=${event.zone.id}:${IcsWriter.local(localDateTime(event.startMillis, event.zone))}"
                lines += "DTEND;TZID=${event.zone.id}:${IcsWriter.local(localDateTime(event.endMillis, event.zone))}"
            }
            else -> {
                lines += "DTSTART:${IcsWriter.utc(event.startMillis)}"
                lines += "DTEND:${IcsWriter.utc(event.endMillis)}"
            }
        }
        lines += "SUMMARY:${IcsWriter.escape(event.title)}"
        event.description?.let { lines += "DESCRIPTION:${IcsWriter.escape(it)}" }
        event.location?.let { lines += "LOCATION:${IcsWriter.escape(it)}" }
        rrule?.let { lines += "RRULE:$it" }
        // CalDAV has no "calendar default" reminders to ask for: default and none both add no alarm.
        event.reminders.orEmpty().take(Provider.CALDAV.maxReminders).forEach { minutes ->
            lines += listOf("BEGIN:VALARM", "ACTION:DISPLAY", "DESCRIPTION:${IcsWriter.escape(event.title)}", "TRIGGER:-PT${minutes}M", "END:VALARM")
        }
        lines += listOf("END:VEVENT", "END:VCALENDAR")
        return IcsWriter.join(lines)
    }

    private fun localDateTime(millis: Long, zone: ZoneId): LocalDateTime =
        LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), zone)

    private fun calendarUrl(id: String) = if (id.endsWith("/")) id else "$id/"

    private fun utc(millis: Long): String = UTC.format(Instant.ofEpochMilli(millis).atOffset(ZoneOffset.UTC))

    /** "#RRGGBB" or Apple's "#RRGGBBAA". */
    private fun parseColor(text: String?): Int? =
        text?.trim()?.takeIf { it.startsWith("#") && it.length >= 7 }?.let { runCatching { Color.parseColor(it.take(7)) }.getOrNull() }

    companion object {
        /** iCloud's server; the account form fills it in. */
        const val ICLOUD_SERVER = "https://caldav.icloud.com/"

        /** "caldav.example.com" → "https://caldav.example.com/". */
        fun normalize(server: String): String {
            val trimmed = server.trim()
            val withScheme = when {
                // Passwords only over HTTPS: an http:// address is upgraded, not trusted.
                trimmed.startsWith("http://", ignoreCase = true) -> "https://" + trimmed.substring("http://".length)
                trimmed.contains("://") -> trimmed
                else -> "https://$trimmed"
            }
            return if (withScheme.endsWith("/")) withScheme else "$withScheme/"
        }

        private const val DEFAULT_COLOR = 0xFF7986CB.toInt()
        private const val MAX_REDIRECTS = 5
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val WRITE_PRIVILEGES = setOf("write", "write-content", "all")
        private val UTC: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")

        private const val PRINCIPAL_BODY = """<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:"><d:prop><d:current-user-principal/></d:prop></d:propfind>"""

        private const val HOME_BODY = """<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav"><d:prop><c:calendar-home-set/></d:prop></d:propfind>"""

        private const val CALENDARS_BODY = """<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav" xmlns:cs="http://calendarserver.org/ns/" xmlns:a="http://apple.com/ns/ical/">
<d:prop><d:resourcetype/><d:displayname/><cs:getctag/><a:calendar-color/><c:supported-calendar-component-set/><d:current-user-privilege-set/></d:prop>
</d:propfind>"""

        private const val QUERY_BODY = """<?xml version="1.0" encoding="utf-8"?>
<c:calendar-query xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav">
<d:prop><d:getetag/><c:calendar-data/></d:prop>
<c:filter><c:comp-filter name="VCALENDAR"><c:comp-filter name="VEVENT"><c:time-range start="{start}" end="{end}"/></c:comp-filter></c:comp-filter></c:filter>
</c:calendar-query>"""
    }
}
