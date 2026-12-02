package dev.fblz.wearcalendar.data.accounts

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.wear.phone.interactions.authentication.CodeChallenge
import androidx.wear.phone.interactions.authentication.CodeVerifier
import androidx.wear.phone.interactions.authentication.OAuthRequest
import androidx.wear.phone.interactions.authentication.OAuthResponse
import androidx.wear.phone.interactions.authentication.RemoteAuthClient
import dev.fblz.wearcalendar.data.net.Http
import dev.fblz.wearcalendar.data.net.HttpException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** One OAuth provider's endpoints and this build's client (from local.properties). */
data class OAuthConfig(
    val provider: Provider,
    val authUrl: String,
    val tokenUrl: String,
    val revokeUrl: String?,
    val clientId: String,
    /** Null for a public client (Microsoft): PKCE alone protects the code exchange. */
    val clientSecret: String?,
    val scopes: String,
    val extraAuthParams: Map<String, String>,
    /** Microsoft's v2 token endpoint wants the scopes repeated on code and refresh requests. */
    val scopeOnTokenRequests: Boolean,
) {
    /** False when this build has no client id: Settings shows the setup guide instead. */
    val isConfigured: Boolean get() = clientId.isNotBlank()
}

/** Sign-in failed or no longer works; [message] is shown to the user. */
class OAuthException(message: String) : IOException(message)

data class OAuthSignIn(val email: String?, val credentials: Credentials.OAuth)

/**
 * OAuth 2.0 authorization code + PKCE without Play Services (ADR 3, ADR 6). The consent page opens
 * on the paired phone through [RemoteAuthClient], which relays the redirect back. After that the
 * watch refreshes tokens on its own, phone or not.
 */
class OAuth(private val context: Context, private val store: AccountStore) {
    private val locks = ConcurrentHashMap<String, Any>()

    /** Opens the consent page on the phone and waits for the user. Throws on failure. */
    suspend fun signIn(config: OAuthConfig): OAuthSignIn {
        check(config.isConfigured) { "No ${config.provider.label} client configured" }
        val verifier = CodeVerifier()
        val providerUrl = Uri.parse(config.authUrl).buildUpon()
            .appendQueryParameter("scope", config.scopes)
            .apply { config.extraAuthParams.forEach { (key, value) -> appendQueryParameter(key, value) } }
            .build()
        val request = OAuthRequest.Builder(context)
            .setAuthProviderUrl(providerUrl)
            .setCodeChallenge(CodeChallenge(verifier))
            .setClientId(config.clientId)
            .build()
        val responseUrl = requestOnPhone(request)
        val code = responseUrl.getQueryParameter("code")
            ?: throw OAuthException(responseUrl.getQueryParameter("error_description")
                ?: responseUrl.getQueryParameter("error") ?: "No code came back")
        return withContext(Dispatchers.IO) {
            val form = buildMap {
                put("grant_type", "authorization_code")
                put("code", code)
                put("code_verifier", verifier.value)
                put("redirect_uri", request.redirectUrl)
                putClient(config)
            }
            val json = postToken(config, form)
            val refreshToken = json.optString("refresh_token").takeIf { it.isNotBlank() }
                ?: throw OAuthException("${config.provider.label} sent no refresh token")
            Log.i(TAG, "${config.provider.label} sign-in done")
            OAuthSignIn(
                email = json.optString("id_token").takeIf { it.isNotBlank() }?.let(::emailFromIdToken),
                credentials = Credentials.OAuth(
                    refreshToken = refreshToken,
                    accessToken = json.getString("access_token"),
                    accessTokenExpiresAtMillis = expiresAt(json),
                    scopes = AccountStore.parseScopes(json.optString("scope")).ifEmpty { AccountStore.parseScopes(config.scopes) },
                ),
            )
        }
    }

    /**
     * Runs [block] with a valid access token for [account]. On a 401 it refreshes once and
     * retries. Blocking: call from Dispatchers.IO.
     */
    fun <T> withAccessToken(account: Account, config: OAuthConfig, block: (String) -> T): T {
        val token = accessToken(account, config, forceRefresh = false)
        return try {
            block(token)
        } catch (e: HttpException) {
            if (e.code != 401) throw e
            block(accessToken(account, config, forceRefresh = true))
        }
    }

    /** Scopes the user granted to [account]; empty if unknown. */
    fun grantedScopes(account: Account): Set<String> =
        (store.credentials(account.id) as? Credentials.OAuth)?.scopes.orEmpty()

    /** Best effort: also revoke on the provider's side so the app disappears from the account. */
    fun revoke(account: Account, config: OAuthConfig) {
        val credentials = store.credentials(account.id) as? Credentials.OAuth ?: return
        val url = config.revokeUrl ?: return
        runCatching { Http.postForm(url, mapOf("token" to credentials.refreshToken)) }
    }

    private fun accessToken(account: Account, config: OAuthConfig, forceRefresh: Boolean): String =
        synchronized(locks.getOrPut(account.id) { Any() }) {
            val credentials = store.credentials(account.id) as? Credentials.OAuth
                ?: throw OAuthException("Sign in to ${account.name} again")
            val stillValid = credentials.accessTokenExpiresAtMillis - System.currentTimeMillis() > EXPIRY_MARGIN_MILLIS
            if (stillValid && !forceRefresh) return credentials.accessToken
            refresh(account, config, credentials).accessToken
        }

    private fun refresh(account: Account, config: OAuthConfig, credentials: Credentials.OAuth): Credentials.OAuth {
        val form = buildMap {
            put("grant_type", "refresh_token")
            put("refresh_token", credentials.refreshToken)
            putClient(config)
        }
        val response = Http.postForm(config.tokenUrl, form)
        if (response.code == 400 && response.body.contains("invalid_grant")) {
            // Revoked, password changed, or Google's 7-day limit for a "Testing" consent screen.
            Log.w(TAG, "${config.provider.label} refused the refresh token")
            throw OAuthException("Sign-in expired. Remove ${account.name} and add it again.")
        }
        if (!response.isSuccess) throw HttpException(response.code, response.body)
        val json = JSONObject(response.body)
        val updated = credentials.copy(
            accessToken = json.getString("access_token"),
            accessTokenExpiresAtMillis = expiresAt(json),
            // Microsoft rotates refresh tokens; Google usually doesn't send a new one.
            refreshToken = json.optString("refresh_token").takeIf { it.isNotBlank() } ?: credentials.refreshToken,
            scopes = AccountStore.parseScopes(json.optString("scope")).ifEmpty { credentials.scopes },
        )
        store.saveCredentials(account.id, updated)
        return updated
    }

    private fun MutableMap<String, String>.putClient(config: OAuthConfig) {
        put("client_id", config.clientId)
        config.clientSecret?.takeIf { it.isNotBlank() }?.let { put("client_secret", it) }
        if (config.scopeOnTokenRequests) put("scope", config.scopes)
    }

    private fun postToken(config: OAuthConfig, form: Map<String, String>): JSONObject {
        val response = Http.postForm(config.tokenUrl, form)
        if (!response.isSuccess) throw HttpException(response.code, response.body)
        return JSONObject(response.body)
    }

    private suspend fun requestOnPhone(request: OAuthRequest): Uri {
        val client = RemoteAuthClient.create(context)
        try {
            return suspendCancellableCoroutine { continuation ->
                client.sendAuthorizationRequest(
                    request,
                    ContextCompat.getMainExecutor(context),
                    object : RemoteAuthClient.Callback() {
                        override fun onAuthorizationResponse(request: OAuthRequest, response: OAuthResponse) {
                            val url = response.responseUrl
                            if (url != null) {
                                continuation.resume(url)
                            } else {
                                continuation.resumeWithException(OAuthException("The phone sent no answer"))
                            }
                        }

                        override fun onAuthorizationError(request: OAuthRequest, errorCode: Int) {
                            val message = when (errorCode) {
                                RemoteAuthClient.ERROR_PHONE_UNAVAILABLE -> "Phone not connected"
                                RemoteAuthClient.ERROR_UNSUPPORTED -> "This watch or phone can't relay sign-in"
                                else -> "Sign-in failed (code $errorCode)"
                            }
                            continuation.resumeWithException(OAuthException(message))
                        }
                    },
                )
            }
        } finally {
            client.close()
        }
    }

    private fun expiresAt(json: JSONObject): Long =
        System.currentTimeMillis() + json.optLong("expires_in", DEFAULT_EXPIRES_IN_SECONDS) * 1000

    /** Reads the email claim (Microsoft: preferred_username). Display only, so not verified. */
    private fun emailFromIdToken(idToken: String): String? = try {
        val payload = idToken.split('.')[1]
        val bytes = Base64.decode(payload, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val claims = JSONObject(String(bytes, Charsets.UTF_8))
        listOf("email", "preferred_username", "upn").firstNotNullOfOrNull { claim ->
            claims.optString(claim).takeIf { it.isNotBlank() }
        }
    } catch (e: Exception) {
        Log.w(TAG, "Can't read the ID token", e)
        null
    }

    private companion object {
        const val TAG = "WearCalendar"
        const val EXPIRY_MARGIN_MILLIS = 60_000L
        const val DEFAULT_EXPIRES_IN_SECONDS = 3600L
    }
}
