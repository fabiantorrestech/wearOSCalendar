package dev.fblz.wearcalendar.data.google

import android.content.Context
import androidx.core.content.edit
import dev.fblz.wearcalendar.data.accounts.AccountStore
import dev.fblz.wearcalendar.data.accounts.KeystoreCipher
import org.json.JSONObject

/** What the single Google sign-in (before accounts existed) left behind. */
data class GoogleTokens(
    val refreshToken: String,
    val accessToken: String,
    val accessTokenExpiresAtMillis: Long,
    val email: String?,
    val scopes: Set<String>,
)

/**
 * Legacy, read-only: where the one Google sign-in was stored before the account list (ADR 5).
 * Only [AccountStore.migrateLegacyGoogle] uses it, once, then clears it.
 */
class GoogleTokenStore(context: Context) {
    private val prefs = context.getSharedPreferences("google_auth", Context.MODE_PRIVATE)
    private val cipher = KeystoreCipher("wearcalendar_google_tokens")

    fun load(): GoogleTokens? {
        val encrypted = prefs.getString(KEY_TOKENS, null) ?: return null
        val json = cipher.decrypt(encrypted)?.let(::JSONObject) ?: return null
        return GoogleTokens(
            refreshToken = json.getString("refresh"),
            accessToken = json.getString("access"),
            accessTokenExpiresAtMillis = json.getLong("expires"),
            email = json.optString("email").takeIf { it.isNotBlank() },
            scopes = AccountStore.parseScopes(json.optString("scopes")),
        )
    }

    fun clear() {
        prefs.edit { remove(KEY_TOKENS) }
    }

    private companion object {
        const val KEY_TOKENS = "tokens"
    }
}
