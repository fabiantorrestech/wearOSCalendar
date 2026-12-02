package dev.fblz.wearcalendar.data.ics

import dev.fblz.wearcalendar.data.accounts.Account
import dev.fblz.wearcalendar.data.accounts.AccountStore
import dev.fblz.wearcalendar.data.accounts.Credentials
import dev.fblz.wearcalendar.data.accounts.EventsResult
import dev.fblz.wearcalendar.data.accounts.NewRemoteEvent
import dev.fblz.wearcalendar.data.accounts.ProviderClient
import dev.fblz.wearcalendar.data.accounts.RemoteCalendar
import dev.fblz.wearcalendar.data.accounts.RemoteEvent
import dev.fblz.wearcalendar.data.net.Http
import dev.fblz.wearcalendar.data.net.HttpException
import java.io.IOException
import java.time.ZoneId

/**
 * A calendar subscription link (.ics, webcal://), read-only (ADR 7). One link = one calendar.
 * The server's ETag makes an unchanged feed cost one small request.
 */
class IcsFeedClient(private val store: AccountStore) : ProviderClient {

    override fun calendars(account: Account): List<RemoteCalendar> = listOf(
        RemoteCalendar(
            id = FEED_CALENDAR_ID,
            name = account.name,
            color = colorFor(account.id),
            selected = true,
            canWrite = false,
            primary = false,
        )
    )

    override fun events(
        account: Account,
        calendar: RemoteCalendar,
        fromMillis: Long,
        toMillis: Long,
        etag: String?,
    ): EventsResult {
        val headers = buildMap {
            put("Accept", "text/calendar")
            if (etag != null) put("If-None-Match", etag)
        }
        val response = Http.get(httpUrl(linkOf(account)), headers)
        if (response.code == 304) return EventsResult.NotModified
        // No server text in the error: a 404 page can echo the link's private token into logs.
        if (!response.isSuccess) throw HttpException(response.code, "")
        val parsed = IcsParser.parse(response.body, ZoneId.systemDefault())
        return EventsResult.Fresh(Recurrence.expand(parsed.events, calendar.id, fromMillis, toMillis), response.header("ETag"))
    }

    override fun createEvent(account: Account, event: NewRemoteEvent): RemoteEvent =
        throw IOException("Calendar links are read-only")

    override fun deleteEvent(account: Account, event: RemoteEvent, wholeSeries: Boolean): Unit =
        throw IOException("Calendar links are read-only")

    /** Fetches and parses the link once; returns the feed's own name if it has one. Throws on failure. */
    fun check(url: String): String? {
        val response = Http.get(httpUrl(url), mapOf("Accept" to "text/calendar"))
        if (!response.isSuccess) throw HttpException(response.code, "")
        if (!response.body.contains("BEGIN:VCALENDAR")) throw IOException("That link isn't a calendar")
        return IcsParser.parse(response.body, ZoneId.systemDefault()).name
    }

    private fun linkOf(account: Account): String =
        (store.credentials(account.id) as? Credentials.Link)?.url ?: throw IOException("Link missing; add it again")

    companion object {
        private const val FEED_CALENDAR_ID = "feed"

        /** webcal:// is just https:// for calendars; http:// is upgraded so private links never go out in clear text. */
        fun httpUrl(url: String): String {
            val trimmed = url.trim()
            return when {
                trimmed.startsWith("webcal://", ignoreCase = true) -> "https://" + trimmed.substring("webcal://".length)
                trimmed.startsWith("webcals://", ignoreCase = true) -> "https://" + trimmed.substring("webcals://".length)
                trimmed.startsWith("http://", ignoreCase = true) -> "https://" + trimmed.substring("http://".length)
                trimmed.contains("://") -> trimmed
                else -> "https://$trimmed"
            }
        }

        /** Links carry no color: pick a stable one per account from a calendar-like palette. */
        private fun colorFor(accountId: String): Int {
            val palette = intArrayOf(
                0xFF039BE5.toInt(), 0xFF33B679.toInt(), 0xFF8E24AA.toInt(), 0xFFE67C73.toInt(),
                0xFFF6BF26.toInt(), 0xFFF4511E.toInt(), 0xFF0B8043.toInt(), 0xFF3F51B5.toInt(),
            )
            return palette[Math.floorMod(accountId.hashCode(), palette.size)]
        }
    }
}
