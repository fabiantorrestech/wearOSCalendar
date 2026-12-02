package dev.fblz.wearcalendar.data.accounts

import dev.fblz.wearcalendar.data.caldav.CalDavClient
import dev.fblz.wearcalendar.data.google.GoogleCalendarApi
import dev.fblz.wearcalendar.data.ics.IcsFeedClient
import dev.fblz.wearcalendar.data.microsoft.MicrosoftGraphApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI

/** Adding and removing accounts (ADR 5): what Settings calls. Each add checks the sign-in first. */
class Accounts(
    val store: AccountStore,
    private val oauth: OAuth,
    private val sync: AccountSync,
    private val google: GoogleCalendarApi,
    private val calDav: CalDavClient,
    private val icsFeeds: IcsFeedClient,
    private val pending: PendingChanges,
) {
    /** OAuth setup for [provider], or null for password/link providers. */
    fun oauthConfig(provider: Provider): OAuthConfig? = when (provider) {
        Provider.GOOGLE -> GoogleCalendarApi.CONFIG
        Provider.MICROSOFT -> MicrosoftGraphApi.CONFIG
        else -> null
    }

    /** Google: only with the calendar.events grant. Links are read-only. */
    fun canCreateIn(account: Account): Boolean = when (account.provider) {
        Provider.GOOGLE -> google.canCreateEvents(account)
        Provider.ICS -> false
        Provider.MICROSOFT, Provider.CALDAV -> true
    }

    /**
     * Google or Microsoft: consent on the phone. Signing in to an account that's already listed
     * refreshes its sign-in instead of adding it twice.
     */
    suspend fun addOAuth(provider: Provider): Account {
        val config = oauthConfig(provider) ?: error("$provider doesn't use OAuth")
        val result = oauth.signIn(config)
        val name = result.email ?: "${provider.label} account"
        val existing = store.accounts.value.firstOrNull { it.provider == provider && it.name.equals(name, ignoreCase = true) }
        val account = existing ?: Account(store.newId(provider), provider, name)
        store.add(account, result.credentials)
        return account
    }

    /** iCloud or another CalDAV server. Finds the calendars before saving, so a typo fails here. */
    suspend fun addCalDav(server: String, username: String, password: String): Account = withContext(Dispatchers.IO) {
        val normalized = CalDavClient.normalize(server)
        calDav.discoverHome(normalized, username.trim(), password)
        val account = Account(store.newId(Provider.CALDAV), Provider.CALDAV, username.trim(), server = normalized)
        store.add(account, Credentials.Password(username.trim(), password))
        account
    }

    /** A calendar link. Downloads it once to check it's a calendar and to read its name. */
    suspend fun addIcs(url: String, name: String?): Account = withContext(Dispatchers.IO) {
        val httpUrl = IcsFeedClient.httpUrl(url)
        val feedName = icsFeeds.check(httpUrl)
        val title = name?.takeIf { it.isNotBlank() } ?: feedName ?: runCatching { URI(httpUrl).host }.getOrNull() ?: "Calendar link"
        val account = Account(store.newId(Provider.ICS), Provider.ICS, title)
        store.add(account, Credentials.Link(httpUrl))
        account
    }

    /** Signs out (revoking OAuth tokens where possible) and drops the account's synced events. */
    suspend fun remove(account: Account) {
        withContext(Dispatchers.IO) { oauthConfig(account.provider)?.let { oauth.revoke(account, it) } }
        store.remove(account.id)
        sync.forget(account)
        pending.forget(account.id)
    }
}
