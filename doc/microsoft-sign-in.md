# Set up Microsoft sign-in for Wear Calendar

For Outlook.com, Hotmail and Microsoft 365 (work or school). Free. About 10 minutes. Works on a phone or a computer.

1. **Get a directory.**
   - **Work or school account:** you already have one. Your IT admin may need to allow the app.
   - **Personal account (Outlook.com, Hotmail):** sign up for a free Azure account first: <https://azure.microsoft.com/free/>
2. **Register the app:** <https://entra.microsoft.com/#view/Microsoft_AAD_RegisteredApps/CreateApplicationBlade>
   - Name: `Wear Calendar`.
   - Supported account types: **Accounts in any organizational directory and personal Microsoft accounts**.
   - Tap **Register**.
3. **Add the redirect:** open the app → **Authentication** → **Add a platform** → **Mobile and desktop applications**. Under *Custom redirect URIs*, paste:
   ```
   https://wear.googleapis.com/3p_auth/dev.fblz.wearcalendar
   ```
   Tap **Configure**. Optional, for the debug build (a separate app, `dev.fblz.wearcalendar.debug`): under the same platform, add `https://wear.googleapis.com/3p_auth/dev.fblz.wearcalendar.debug` and tap **Save**.
4. **Allow calendar:** **API permissions** → **Add a permission** → **Microsoft Graph** → **Delegated permissions**. Tick `Calendars.ReadWrite` and `offline_access`, then tap **Add permissions**.
5. **Copy the Application (client) ID** from the app's **Overview**. Send it to whoever installs the app for you. There's no secret to copy.
6. **On the watch:** **Settings** → **Add account** → **Outlook / Microsoft 365**, then approve on your phone.

---

**For whoever builds the app:** put the ID in `local.properties` in the repo root, then rebuild and install:

```properties
microsoft.clientId=PASTE_APPLICATION_CLIENT_ID
```
