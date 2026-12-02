# Set up Google sign-in for Wear Calendar

Free. About 10 minutes. Works on a phone or a computer.

1. **Create a project:** <https://console.cloud.google.com/projectcreate>
   Any name. Tap **Create**.
2. **Turn on Calendar:** <https://console.cloud.google.com/apis/library/calendar-json.googleapis.com>
   Tap **Enable**.
3. **Name the app:** <https://console.cloud.google.com/auth/branding>
   Tap **Get started**. Name: `Wear Calendar`. Pick your email. Audience: **External**. Tap **Create**.
4. **Publish it:** <https://console.cloud.google.com/auth/audience>
   Tap **Publish app**, then **Confirm**.
5. **Allow calendar:** <https://console.cloud.google.com/auth/scopes>
   Tap **Add or remove scopes**. Tick `calendar.readonly` and `calendar.events`. If you also see `openid` and `userinfo.email`, tick those too (optional). Tap **Update**, then **Save**.
6. **Make the key:** <https://console.cloud.google.com/auth/clients/create>
   Type: **Web application**. Under *Authorized redirect URIs*, tap **Add URI** and paste:
   ```
   https://wear.googleapis.com/3p_auth/dev.fblz.wearcalendar
   ```
   Optional, for the debug build (a separate app, `dev.fblz.wearcalendar.debug`): tap **Add URI** again and paste `https://wear.googleapis.com/3p_auth/dev.fblz.wearcalendar.debug`.
   Tap **Create**.
7. **Copy the Client ID and Client secret.** Send both to whoever installs the app for you.
8. **On the watch:** open **Settings** → **Add account** → **Google**, and approve on your phone. Repeat for each Google account you want.
   If you see "Google hasn't verified this app", tap **Advanced**, then **Go to Wear Calendar**. This is normal for a key you made yourself.
   If you see **"Access blocked … has not completed the Google verification process" (Error 403)**, the app is still in Testing. Redo step 4 until it says *In production*, then sign in again.

---

**For whoever builds the app:** put the two values in `local.properties` in the repo root, then rebuild and install:

```properties
google.clientId=PASTE_CLIENT_ID
google.clientSecret=PASTE_CLIENT_SECRET
```

Keep the secret private: don't commit it or share an APK built with it. The APKs on the [app hub](https://fabiantorrestech.github.io/android-apps/) are built without it (`-PomitGoogleCredentials=true`), so they show these steps instead of signing in.
