package dev.fblz.wearcalendar.ui.settings

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Icon
import dev.fblz.wearcalendar.R
import dev.fblz.wearcalendar.data.accounts.Account
import dev.fblz.wearcalendar.data.accounts.Provider

/** The leading icon of a settings row. Decorative: the row's label says what it does. */
@Composable
internal fun RowIcon(@DrawableRes icon: Int) {
    Icon(
        painter = painterResource(icon),
        contentDescription = null,
        modifier = Modifier.size(ButtonDefaults.IconSize),
    )
}

/** iCloud is a CalDAV account whose server is Apple's. */
@DrawableRes
internal fun accountIcon(account: Account): Int =
    if (account.provider == Provider.CALDAV && account.server?.contains("icloud.com", ignoreCase = true) == true) {
        R.drawable.ic_cloud
    } else {
        providerIcon(account.provider)
    }

@DrawableRes
internal fun providerIcon(provider: Provider): Int = when (provider) {
    Provider.GOOGLE, Provider.MICROSOFT -> R.drawable.ic_account
    Provider.CALDAV -> R.drawable.ic_dns
    Provider.ICS -> R.drawable.ic_link
}
