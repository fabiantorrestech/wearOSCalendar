package dev.fblz.wearcalendar.data.accounts

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File

/** Events of one calendar plus the ETag/version that lets the next sync skip it. */
data class CachedCalendarEvents(val etag: String?, val events: List<RemoteEvent>)

/** Everything the last sync of one account fetched. */
data class AccountSnapshot(
    val syncedAtMillis: Long,
    val windowFromMillis: Long,
    val windowToMillis: Long,
    val calendars: List<RemoteCalendar>,
    val eventsByCalendar: Map<String, CachedCalendarEvents>,
) {
    companion object {
        val EMPTY = AccountSnapshot(0, 0, 0, emptyList(), emptyMap())
    }
}

/**
 * Synced data, one JSON file per account in app storage (a few hundred events each: small
 * enough to keep in memory, so no database). Tiles and complications read it without the network.
 */
class AccountCache(context: Context) {
    private val directory = File(context.filesDir, "accounts")
    private val lock = Mutex()
    private val loaded = HashMap<String, AccountSnapshot>()
    private val version = MutableStateFlow(0)

    /** Emits after every write or delete. */
    val changes: Flow<Unit> = version.drop(1).map { }

    suspend fun read(accountId: String): AccountSnapshot = lock.withLock {
        loaded[accountId] ?: withContext(Dispatchers.IO) { readFile(accountId) }.also { loaded[accountId] = it }
    }

    suspend fun write(accountId: String, snapshot: AccountSnapshot) {
        lock.withLock {
            withContext(Dispatchers.IO) {
                directory.mkdirs()
                val file = fileOf(accountId)
                val temp = File(directory, "${file.name}.tmp")
                temp.writeText(toJson(snapshot).toString())
                // Rename = the file is either old or new, never half-written.
                if (!temp.renameTo(file)) {
                    file.delete()
                    temp.renameTo(file)
                }
            }
            loaded[accountId] = snapshot
        }
        version.update { it + 1 }
    }

    /** After an account is removed: its synced copy goes too. */
    suspend fun delete(accountId: String) {
        lock.withLock {
            withContext(Dispatchers.IO) { fileOf(accountId).delete() }
            loaded.remove(accountId)
        }
        version.update { it + 1 }
    }

    /**
     * One-time: takes over the pre-accounts Google cache file (same layout, format 2 there) for
     * [accountId], so the first sync after the move sees no "new" calendars and re-hides nothing.
     * The old file is removed either way. Blocking; call once at startup.
     */
    fun importLegacyGoogleCache(legacyFile: File, accountId: String) {
        if (!legacyFile.exists()) return
        try {
            val json = JSONObject(legacyFile.readText()).put("version", FORMAT_WITHOUT_SERIES)
            directory.mkdirs()
            fileOf(accountId).writeText(json.toString())
        } catch (e: JSONException) {
            Log.w(TAG, "Old Google cache unreadable; the first sync fetches everything", e)
        } finally {
            legacyFile.delete()
        }
    }

    private fun fileOf(accountId: String) = File(directory, "$accountId.json")

    private fun readFile(accountId: String): AccountSnapshot {
        val file = fileOf(accountId)
        if (!file.exists()) return AccountSnapshot.EMPTY
        return try {
            fromJson(JSONObject(file.readText()))
        } catch (e: JSONException) {
            Log.w(TAG, "Cache of $accountId unreadable; starting empty", e)
            AccountSnapshot.EMPTY
        }
    }

    private fun toJson(snapshot: AccountSnapshot): JSONObject {
        val calendars = JSONArray()
        snapshot.calendars.forEach { calendar ->
            calendars.put(
                JSONObject()
                    .put("id", calendar.id)
                    .put("name", calendar.name)
                    .put("color", calendar.color)
                    .put("selected", calendar.selected)
                    .put("canWrite", calendar.canWrite)
                    .put("primary", calendar.primary)
                    .put("version", calendar.version.orEmpty())
            )
        }
        val byCalendar = JSONObject()
        snapshot.eventsByCalendar.forEach { (calendarId, cached) ->
            val events = JSONArray()
            cached.events.forEach { events.put(it.toJson()) }
            byCalendar.put(calendarId, JSONObject().put("etag", cached.etag.orEmpty()).put("events", events))
        }
        return JSONObject()
            .put("version", FORMAT_VERSION)
            .put("syncedAt", snapshot.syncedAtMillis)
            .put("windowFrom", snapshot.windowFromMillis)
            .put("windowTo", snapshot.windowToMillis)
            .put("calendars", calendars)
            .put("events", byCalendar)
    }

    private fun fromJson(json: JSONObject): AccountSnapshot {
        val version = json.optInt("version")
        if (version != FORMAT_VERSION && version != FORMAT_WITHOUT_SERIES) return AccountSnapshot.EMPTY
        // Format 1 lacks series and CalDAV resource ids (ADR 8): keep its events on screen, but
        // drop every ETag/ctag so the next sync fetches all events again and fills them in.
        val refetch = version == FORMAT_WITHOUT_SERIES
        val calendarsJson = json.getJSONArray("calendars")
        val calendars = (0 until calendarsJson.length()).map { i ->
            val item = calendarsJson.getJSONObject(i)
            RemoteCalendar(
                id = item.getString("id"),
                name = item.getString("name"),
                color = item.getInt("color"),
                selected = item.getBoolean("selected"),
                canWrite = item.getBoolean("canWrite"),
                primary = item.getBoolean("primary"),
                version = item.optString("version").takeIf { it.isNotBlank() && !refetch },
            )
        }
        val byCalendarJson = json.getJSONObject("events")
        val byCalendar = byCalendarJson.keys().asSequence().associateWith { calendarId ->
            val item = byCalendarJson.getJSONObject(calendarId)
            val events = item.getJSONArray("events")
            CachedCalendarEvents(
                etag = item.optString("etag").takeIf { it.isNotBlank() && !refetch },
                events = (0 until events.length()).map { remoteEventFromJson(events.getJSONObject(it), calendarId) },
            )
        }
        return AccountSnapshot(
            syncedAtMillis = json.getLong("syncedAt"),
            windowFromMillis = json.getLong("windowFrom"),
            windowToMillis = json.getLong("windowTo"),
            calendars = calendars,
            eventsByCalendar = byCalendar,
        )
    }

    private companion object {
        const val TAG = "WearCalendar"
        /** 2 = events carry series and CalDAV resource ids (ADR 8). */
        const val FORMAT_VERSION = 2
        const val FORMAT_WITHOUT_SERIES = 1
    }
}

/** Fully transparent black never comes from a provider, so it marks "no own color". */
private const val NO_COLOR = 0

/** One event as stored in the account cache and the pending-changes queue. */
internal fun RemoteEvent.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("title", title)
    .put("location", location.orEmpty())
    .put("description", description.orEmpty())
    .put("begin", beginMillis)
    .put("end", endMillis)
    .put("allDay", allDay)
    .put("color", color ?: NO_COLOR)
    .put("series", seriesId.orEmpty())
    .put("resource", resourceUrl.orEmpty())
    .put("resourceEtag", resourceEtag.orEmpty())
    .put("occurrence", occurrenceKey.orEmpty())

internal fun remoteEventFromJson(json: JSONObject, calendarId: String) = RemoteEvent(
    id = json.getString("id"),
    calendarId = calendarId,
    title = json.getString("title"),
    location = json.optString("location").takeIf { it.isNotBlank() },
    description = json.optString("description").takeIf { it.isNotBlank() },
    beginMillis = json.getLong("begin"),
    endMillis = json.getLong("end"),
    allDay = json.getBoolean("allDay"),
    color = json.getInt("color").takeIf { it != NO_COLOR },
    seriesId = json.optString("series").takeIf { it.isNotBlank() },
    resourceUrl = json.optString("resource").takeIf { it.isNotBlank() },
    resourceEtag = json.optString("resourceEtag").takeIf { it.isNotBlank() },
    occurrenceKey = json.optString("occurrence").takeIf { it.isNotBlank() },
)
