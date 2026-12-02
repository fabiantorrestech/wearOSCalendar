package dev.fblz.wearcalendar.data.accounts

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId

/** A change made on the watch that hasn't reached the server yet (ADR 8). */
sealed interface PendingChange {
    val id: String
    val accountId: String

    /** [preview] is what the app shows until it's sent: the first occurrence, marked pending. */
    data class Create(
        override val id: String,
        override val accountId: String,
        val event: NewRemoteEvent,
        val preview: RemoteEvent,
    ) : PendingChange

    data class Delete(
        override val id: String,
        override val accountId: String,
        val event: RemoteEvent,
        val wholeSeries: Boolean,
    ) : PendingChange {
        /** Whether [other] (an event of the same account) is gone once this is sent. */
        fun removes(other: RemoteEvent): Boolean = other.isRemovedBy(event, wholeSeries)
    }
}

/** Whether deleting [deleted] (with [wholeSeries]: its whole series) removes this event of the same account. */
internal fun RemoteEvent.isRemovedBy(deleted: RemoteEvent, wholeSeries: Boolean): Boolean {
    if (calendarId != deleted.calendarId) return false
    if (id == deleted.id) return true
    return wholeSeries && deleted.seriesId != null && seriesId == deleted.seriesId
}

/**
 * The queue of [PendingChange]s, oldest first, in `files/pending.json` (ADR 8). Small, so it's
 * read once and kept in memory. Also keeps the titles of changes the server refused for good,
 * for Settings.
 */
class PendingChanges(context: Context) {
    private val file = AtomicFile(File(context.filesDir, "pending.json"))
    private val lock = Mutex()
    private val _changes: MutableStateFlow<List<PendingChange>>
    private val _refused: MutableStateFlow<List<String>>

    init {
        val (changes, refused) = readFile()
        _changes = MutableStateFlow(changes)
        _refused = MutableStateFlow(refused)
    }

    val changes: StateFlow<List<PendingChange>> = _changes.asStateFlow()

    /** "Couldn't save "Lunch"" lines, until the user clears them in Settings. */
    val refused: StateFlow<List<String>> = _refused.asStateFlow()

    /** Emits after every change to the queue (not on start). */
    val updates: Flow<Unit> = merge(_changes.drop(1), _refused.drop(1)).map { }

    suspend fun add(change: PendingChange) = update { changes, refused -> (changes + change) to refused }

    suspend fun remove(id: String) = update { changes, refused -> changes.filterNot { it.id == id } to refused }

    /** Drops [id] and remembers [message] for Settings. */
    suspend fun refuse(id: String, message: String) =
        update { changes, refused -> changes.filterNot { it.id == id } to (refused + message).takeLast(MAX_REFUSED) }

    suspend fun clearRefused() = update { changes, _ -> changes to emptyList() }

    /** Everything queued for an account that was just removed. */
    suspend fun forget(accountId: String) = update { changes, refused -> changes.filterNot { it.accountId == accountId } to refused }

    private suspend fun update(change: (List<PendingChange>, List<String>) -> Pair<List<PendingChange>, List<String>>) {
        lock.withLock {
            val (changes, refused) = change(_changes.value, _refused.value)
            withContext(Dispatchers.IO) { writeFile(changes, refused) }
            _changes.value = changes
            _refused.value = refused
        }
    }

    private fun writeFile(changes: List<PendingChange>, refused: List<String>) {
        val json = JSONObject()
            .put("version", FORMAT_VERSION)
            .put("changes", JSONArray().apply { changes.forEach { put(toJson(it)) } })
            .put("refused", JSONArray(refused))
        // AtomicFile writes a copy, syncs it to disk, then swaps it in: the file is old or new,
        // never empty, even if the battery dies right then.
        val stream = file.startWrite()
        try {
            stream.write(json.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (e: IOException) {
            file.failWrite(stream)
            throw e
        }
    }

    private fun readFile(): Pair<List<PendingChange>, List<String>> {
        if (!file.baseFile.exists()) return emptyList<PendingChange>() to emptyList()
        return try {
            val json = JSONObject(String(file.readFully(), Charsets.UTF_8))
            val changes = json.getJSONArray("changes")
            val refused = json.optJSONArray("refused") ?: JSONArray()
            (0 until changes.length()).mapNotNull { fromJson(changes.getJSONObject(it)) } to
                (0 until refused.length()).map { refused.getString(it) }
        } catch (e: JSONException) {
            Log.w(TAG, "Pending changes unreadable; starting empty", e)
            emptyList<PendingChange>() to emptyList()
        } catch (e: RuntimeException) {
            // A bad zone id or repeat name: same as unreadable, never a crash at startup.
            Log.w(TAG, "Pending changes unreadable; starting empty", e)
            emptyList<PendingChange>() to emptyList()
        }
    }

    private fun toJson(change: PendingChange): JSONObject = when (change) {
        is PendingChange.Create -> JSONObject()
            .put("type", "create")
            .put("id", change.id)
            .put("account", change.accountId)
            .put("event", newEventToJson(change.event))
            .put("preview", change.preview.toJson())
        is PendingChange.Delete -> JSONObject()
            .put("type", "delete")
            .put("id", change.id)
            .put("account", change.accountId)
            .put("calendar", change.event.calendarId)
            .put("event", change.event.toJson())
            .put("wholeSeries", change.wholeSeries)
    }

    private fun fromJson(json: JSONObject): PendingChange? = when (json.optString("type")) {
        "create" -> {
            val event = newEventFromJson(json.getJSONObject("event"))
            PendingChange.Create(
                id = json.getString("id"),
                accountId = json.getString("account"),
                event = event,
                preview = remoteEventFromJson(json.getJSONObject("preview"), event.calendarId).copy(pending = true),
            )
        }
        "delete" -> PendingChange.Delete(
            id = json.getString("id"),
            accountId = json.getString("account"),
            event = remoteEventFromJson(json.getJSONObject("event"), json.getString("calendar")),
            wholeSeries = json.getBoolean("wholeSeries"),
        )
        else -> null
    }

    private fun newEventToJson(event: NewRemoteEvent): JSONObject = JSONObject()
        .put("calendar", event.calendarId)
        .put("title", event.title)
        .put("description", event.description.orEmpty())
        .put("location", event.location.orEmpty())
        .put("allDay", event.allDay)
        .put("startDate", event.startDate.toString())
        .put("endDate", event.endDate.toString())
        .put("start", event.startMillis)
        .put("end", event.endMillis)
        .put("zone", event.zone.id)
        .put("repeat", event.repeat.name)
        .put("reminders", event.reminders?.let { JSONArray(it) } ?: JSONObject.NULL)
        .put("color", event.colorId.orEmpty())
        .put("clientId", event.clientId)

    private fun newEventFromJson(json: JSONObject): NewRemoteEvent {
        val reminders = json.optJSONArray("reminders")
        return NewRemoteEvent(
            calendarId = json.getString("calendar"),
            title = json.getString("title"),
            description = json.optString("description").takeIf { it.isNotBlank() },
            location = json.optString("location").takeIf { it.isNotBlank() },
            allDay = json.getBoolean("allDay"),
            startDate = LocalDate.parse(json.getString("startDate")),
            endDate = LocalDate.parse(json.getString("endDate")),
            startMillis = json.getLong("start"),
            endMillis = json.getLong("end"),
            zone = ZoneId.of(json.getString("zone")),
            repeat = Repeat.valueOf(json.getString("repeat")),
            reminders = reminders?.let { array -> (0 until array.length()).map { array.getInt(it) } },
            colorId = json.optString("color").takeIf { it.isNotBlank() },
            clientId = json.getString("clientId"),
        )
    }

    private companion object {
        const val TAG = "WearCalendar"
        const val FORMAT_VERSION = 1
        const val MAX_REFUSED = 10
    }
}
