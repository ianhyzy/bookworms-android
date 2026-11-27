# Connect Hardcover

On a fresh launch without a saved account or library snapshot, a welcome popup offers **Connect Hardcover** and **Explore sample library**. **Connect Hardcover** receives focus by default. Down moves to the sample choice; Up returns to Hardcover. The popup appears after startup checks saved state. Choosing the sample library completes the welcome flow without contacting Hardcover.

Select **Connect Hardcover** in the popup, or open **Settings → Sources → Hardcover → Connect Hardcover**, to use the sign-in card. The card uses Hardcover's device link (the OAuth 2.0 device authorization grant, RFC 8628). It shows the instructions and the link code on the left and a QR code on the right. When Hardcover's code response includes `verification_uri_complete` on `https://hardcover.app`, the QR code opens that page with the code filled in; otherwise it opens hardcover.app/link:

1. Scan the QR code with your phone, or go to **hardcover.app/link** on your phone or computer.
2. Enter the code shown on the TV, if the page hasn't filled it in, and select **Authorize**.
3. Bookworms connects automatically after you approve.

The TV requests the code from `https://api.hardcover.app/oauth2/device` and polls `https://api.hardcover.app/oauth2/token` at the interval Hardcover returns, the documented endpoints that the Apple TV, iPhone, and Mac apps use too, slowing down when asked. An expired code is replaced automatically. **New code** restarts the flow. When Hardcover rejects the code, the card says "Hardcover rejected this sign-in code. Select New code to try again." In Settings, Back closes the card and stops polling. Back from sign-in in the welcome flow returns to the two welcome choices. The device code and the approved login stay in memory until the account is verified; only the verified login (its access token, refresh token, and the access token's expiry) is saved, encrypted with an Android Keystore-backed key.

The welcome popup then shows **Preparing your library** while the app loads covers and arranges the shelf. It closes when that preparation finishes. Transitions fade between stages and respect animations settings. Back from the initial choices closes the popup without completing setup, so it appears again on the next launch. Back during preparation completes setup and closes the popup. Choosing the sample library or completing setup persists the welcome completion flag. Saved accounts and snapshots also prevent the popup from appearing, including accounts whose source is disabled.

The app requests only these read scopes, using the same OAuth client as the tvOS app:

- `read:me:content`
- `read:library`
- `read:catalog:data`
- `read:social`
- `read:users`

The last two scopes enable Feed, Compare Shelves, Book Club, and Friends' Picks. The app makes fixed read-only requests; Hardcover enforces permissions. When Hardcover withholds one, Sources says which data Bookworms couldn't read and to disconnect Hardcover, then connect it again, because the login still works and a new sign-in asks for every scope. Sources names a request Hardcover didn't answer in time as a timeout.

While a login works, **Settings → Sources** shows **Disconnect Hardcover** instead of opening the card. Selecting it acts at once, with no confirmation, as on the Apple TV: it removes the account's credentials, local snapshot, and protected artwork from the TV, and the button becomes **Connect Hardcover**. For a device link, it also asks Hardcover to revoke the login at `oauth2/revoke`, so Hardcover's Authorized Apps page stops listing the TV. Bookworms sends that request once and ignores a failure, for example when the TV is offline; you can still remove the TV on Hardcover's site. It also revokes a link it doesn't keep: one whose connection fails or is canceled before it's saved, one that reconnecting replaces, and a renewed login that arrives after Disconnect or a new connection. A personal access token is never revoked, because you might use it elsewhere. If the TV can't delete the saved login, Disconnect still removes the snapshot and protected artwork and asks Hardcover to revoke a device link, and Sources says "The saved Hardcover login could not be removed."

## Stay signed in

Hardcover documents device-link access tokens as lasting one week and refresh tokens as lasting six months and rotating on every use. During a sync, or when you load community reviews, Bookworms renews the access token with the saved refresh token one day before it expires, or halfway through a token that lasts under two days, and again whenever Hardcover rejects the access token: with HTTP 401, with the `invalid-jwt` or `invalid-headers` GraphQL error that its Hasura API sends with HTTP 200, or by finding no account for it. Which of these Hardcover sends for an expired device-link token has not been checked against a live login. It saves the new access and refresh tokens, with when they were issued, before using them; a login saved without its issue time renews one day before it expires until its next renewal. One object in the app spends refresh tokens, one renewal at a time, and a renewal finishes even if the sync that started it is canceled, because sending a spent refresh token again ends the whole login. A renewal that finishes after **Disconnect Hardcover** or a new connection discards its result and revokes the new login. Hardcover ends the login only when it answers a renewal with HTTP 400 or 401 and the OAuth error `invalid_grant`, which RFC 6749 sends for a refresh token that expired, was revoked, or was spent; the Apple TV, iPhone, and Mac apps use the same rule. If a renewal fails any other way, such as on the network, with a rate limit, a server error, or another 4xx status, or with another OAuth error, such as `invalid_client`, or a reply that isn't an OAuth error, the current access token stays in use and the next sync tries again.

Personal access tokens, and links saved before Bookworms kept refresh tokens, have no refresh token. Reconnect once Hardcover rejects them.

A saved login that the TV can't read for a reason that may pass, such as Android Keystore being briefly unavailable, stays saved; that sync fails and says the TV couldn't read the saved login. If the next sync before the app closes can't read it either, Sources asks to reconnect, and the new login replaces the unreadable one. Only a login whose encryption key is gone or no longer matches is deleted, and Sources then asks to reconnect.

If Hardcover rejects the saved login during a sync and can't renew it, or Bookworms cannot confirm that the login belongs to the saved account, Sources says "The Hardcover login is invalid or expired." and offers **Reconnect Hardcover**, which opens the same card with a reminder to sign in again with the same Hardcover account. **Disconnect Hardcover** stays available beside it. The saved login stays until a new link replaces it or you disconnect. **Sync now** is unavailable until you sign in again, unless another enabled source can sync.

## Use an access token instead

Select **Use an access token instead** to paste a Personal Access Token. Scan the QR code or open [hardcover.app/account/api](https://hardcover.app/account/api), then create a token with only the read scopes above. Leave write permissions and full access (`all`) off.

Neither QR code contains a credential or device-specific code; each opens a public Hardcover page.

### Paste with your phone

1. Create and copy the token on your phone, then select **Enter token** in Bookworms.
2. Connect your phone and TV to the same Wi-Fi network. Open the **Google TV** app on Android or iPhone.
3. Select **TVs nearby**, choose your TV, enter the pairing code shown on the TV, and select **Pair**.
4. Select the **Personal access token** field in Bookworms to open the TV keyboard. Open the keyboard in the Google TV phone remote and paste the token.
5. Press **Back** on the TV remote to close the keyboard, then select **Verify and connect**.

The on-screen TV keyboard remains available for manual entry. **Setup instructions** returns to the QR code and scope list. Canceling or closing the dialog discards the entered token. Bookworms trims surrounding whitespace, accepts an optional `Bearer ` prefix, and rejects tokens containing spaces or control characters. It verifies the account before saving credentials encrypted with an Android Keystore-backed key. Credentials stay out of logs, OS backup, and device transfer.

See Google’s [Android instructions](https://support.google.com/googletv/answer/11136134?hl=en) and [iPhone instructions](https://support.google.com/googletv/answer/11136134?co=GENIE.Platform%3DiOS&hl=en). Real phone-keyboard paste and couch-distance QR scanning require physical-device verification; emulator tests exercise the sign-in card with a fictional device-link service, the token instructions, native field, and remote navigation only. JVM tests cover the device-link requests, every polling state, and token renewal against a local mock server, and the renewal rules against a fake vault; instrumented repository tests cover a sync that renews a login, finds it ended, or can't reach Hardcover to renew it, with a fake token exchange; approving a real code and renewing a real login need a manual check with a Hardcover account.

## QR codes

The sign-in card's codes for hardcover.app/link and hardcover.app/account/api, and the prefilled link page, render on the device with the app's ZXing encoder (`QrCode.kt`): black modules on white with a four-module quiet zone, with no image request.
