package dev.fblz.wearcalendar.data.accounts

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import dev.fblz.wearcalendar.data.google.GoogleTokenStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID

/** What an account signs in with. Stored encrypted. */
sealed interface Credentials {
    /** Google, Microsoft. [scopes]: what the user granted (they can untick some). */
    data class OAuth(
        val refreshToken: String,
        val accessToken: String,
        val accessTokenExpiresAtMillis: Long,
        val scopes: Set<String>,
    ) : Credentials

    /** CalDAV: username + (app-specific) password. */
    data class Password(val username: String, val password: String) : Credentials

    /** ICS: the subscription link, which often contains a private token. */
    data class Link(val url: String) : Credentials
}

/**
 * The account list (plain JSON in app-private prefs) and each account's [Credentials]
 * (AES-GCM, Keystore key: a copied prefs file is useless on its own). One process; writes are
 * synchronized.
 */
class AccountStore(context: Context) {
    private val prefs = context.getSharedPreferences("accounts", Context.MODE_PRIVATE)
    private val cipher = KeystoreCipher(KEY_ALIAS)
    private val _accounts = MutableStateFlow(readAccounts())

    /** Every account, in the order they were added. */
    val accounts: StateFlow<List<Account>> = _accounts.asStateFlow()

    fun find(id: String): Account? = _accounts.value.firstOrNull { it.id == id }

    fun newId(provider: Provider): String = "${provider.keyPrefix}-${UUID.randomUUID().toString().take(8)}"

    @Synchronized
    fun add(account: Account, credentials: Credentials) {
        saveCredentials(account.id, credentials)
        writeAccounts(_accounts.value.filterNot { it.id == account.id } + account)
    }

    @Synchronized
    fun remove(id: String) {
        prefs.edit { remove(credentialsKey(id)) }
        writeAccounts(_accounts.value.filterNot { it.id == id })
    }

    /** Null when missing or undecryptable (e.g. app data restored onto another watch). */
    fun credentials(id: String): Credentials? {
        val encrypted = prefs.getString(credentialsKey(id), null) ?: return null
        val json = cipher.decrypt(encrypted) ?: return null
        return try {
            credentialsFromJson(JSONObject(json))
        } catch (e: JSONException) {
            Log.w(TAG, "Stored credentials are damaged", e)
            null
        }
    }

    @Synchronized
    fun saveCredentials(id: String, credentials: Credentials) {
        prefs.edit { putString(credentialsKey(id), cipher.encrypt(credentialsToJson(credentials).toString())) }
    }

    /**
     * One-time move of the single Google sign-in from before accounts existed, so the owner stays
     * signed in. Returns the moved account (the caller moves its hidden calendars and cache), or
     * null when there was nothing to move.
     */
    @Synchronized
    fun migrateLegacyGoogle(legacy: GoogleTokenStore): Account? {
        val tokens = legacy.load() ?: return null
        var moved: Account? = null
        if (_accounts.value.none { it.provider == Provider.GOOGLE }) {
            val account = Account(newId(Provider.GOOGLE), Provider.GOOGLE, tokens.email ?: "Google account")
            add(account, Credentials.OAuth(tokens.refreshToken, tokens.accessToken, tokens.accessTokenExpiresAtMillis, tokens.scopes))
            Log.i(TAG, "Moved the Google sign-in into the account list")
            moved = account
        }
        legacy.clear()
        return moved
    }

    private fun readAccounts(): List<Account> {
        val text = prefs.getString(KEY_ACCOUNTS, null) ?: return emptyList()
        return try {
            val array = JSONArray(text)
            (0 until array.length()).mapNotNull { i ->
                val item = array.getJSONObject(i)
                val provider = runCatching { Provider.valueOf(item.getString("provider")) }.getOrNull() ?: return@mapNotNull null
                Account(
                    id = item.getString("id"),
                    provider = provider,
                    name = item.getString("name"),
                    server = item.optString("server").takeIf { it.isNotBlank() },
                )
            }
        } catch (e: JSONException) {
            Log.w(TAG, "Account list is damaged", e)
            emptyList()
        }
    }

    private fun writeAccounts(accounts: List<Account>) {
        val array = JSONArray()
        accounts.forEach {
            array.put(
                JSONObject()
                    .put("id", it.id)
                    .put("provider", it.provider.name)
                    .put("name", it.name)
                    .put("server", it.server.orEmpty())
            )
        }
        prefs.edit { putString(KEY_ACCOUNTS, array.toString()) }
        _accounts.value = accounts
    }

    private fun credentialsToJson(credentials: Credentials): JSONObject = when (credentials) {
        is Credentials.OAuth -> JSONObject()
            .put("type", "oauth")
            .put("refresh", credentials.refreshToken)
            .put("access", credentials.accessToken)
            .put("expires", credentials.accessTokenExpiresAtMillis)
            .put("scopes", credentials.scopes.joinToString(" "))
        is Credentials.Password -> JSONObject()
            .put("type", "password")
            .put("username", credentials.username)
            .put("password", credentials.password)
        is Credentials.Link -> JSONObject().put("type", "link").put("url", credentials.url)
    }

    private fun credentialsFromJson(json: JSONObject): Credentials? = when (json.getString("type")) {
        "oauth" -> Credentials.OAuth(
            refreshToken = json.getString("refresh"),
            accessToken = json.getString("access"),
            accessTokenExpiresAtMillis = json.getLong("expires"),
            scopes = parseScopes(json.optString("scopes")),
        )
        "password" -> Credentials.Password(json.getString("username"), json.getString("password"))
        "link" -> Credentials.Link(json.getString("url"))
        else -> null
    }

    private fun credentialsKey(id: String) = "cred.$id"

    companion object {
        private const val TAG = "WearCalendar"
        private const val KEY_ACCOUNTS = "accounts"
        private const val KEY_ALIAS = "wearcalendar_accounts"

        /** OAuth token answers list granted scopes space-separated. */
        fun parseScopes(text: String?): Set<String> = text.orEmpty().split(' ').filter { it.isNotBlank() }.toSet()
    }
}
