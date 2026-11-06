# Connect Hardcover

In **Settings → Library sources → Hardcover**, select **Connect**. The setup guide uses native Android TV focus, scrolling, controls, and keyboard input.

## Create a token

Scan the QR code with your phone camera or open [hardcover.app/account/api](https://hardcover.app/account/api). Sign in and create a Personal Access Token with only these read scopes:

- `read:me:content`
- `read:library`
- `read:catalog:data`
- `read:social`
- `read:users`

Leave write permissions and full access (`all`) off. The last two scopes enable Feed, Compare Shelves, Book Club, and Friends' Picks. The app makes fixed read-only requests; it cannot inspect an opaque token to certify its granted scopes. Hardcover enforces permissions.

The QR code contains only the public API-page URL. It does not pair devices, contain a credential, or transfer a token.

## Paste with your phone

1. Create and copy the token on your phone, then select **Enter token** in Bookworms.
2. Connect your phone and TV to the same Wi-Fi network. Open the **Google TV** app on Android or iPhone.
3. Select **TVs nearby**, choose your TV, enter the pairing code shown on the TV, and select **Pair**.
4. Select the **Personal access token** field in Bookworms to open the TV keyboard. Open the keyboard in the Google TV phone remote and paste the token.
5. Press **Back** on the TV remote to close the keyboard, then select **Verify and connect**.

The on-screen TV keyboard remains available for manual entry. **Setup instructions** returns to the QR code and scope list. Canceling or closing the dialog discards the entered token. Bookworms accepts the `hc_pat_` prefix, trims surrounding whitespace, and accepts an optional `Bearer ` prefix. It verifies the account before saving credentials encrypted with an Android Keystore-backed key. Credentials stay out of logs, exports, OS backup, and device transfer.

See Google’s [Android instructions](https://support.google.com/googletv/answer/11136134?hl=en) and [iPhone instructions](https://support.google.com/googletv/answer/11136134?co=GENIE.Platform%3DiOS&hl=en). Real phone-keyboard paste and couch-distance QR scanning require physical-device verification; emulator tests exercise the instructions, native field, and remote navigation only.

## Link code

The connect dialog requests a Hardcover link code as soon as it opens and draws `verification_uri_complete` as a QR code, encoded off the main thread. An expired code is replaced automatically. **New code** replaces the shown code; after a failed or rejected connection the button reads **Get link code**. A sign-in whose login the app doesn't keep, such as one whose library download fails, is revoked at Hardcover.

## Token renewal

Hardcover OAuth access tokens expire and refresh tokens work once: a renewal returns a new access token and a new refresh token. Bookworms keeps the TV signed in this way:

- The vault holds the access token, refresh token, lifetime, and the time the app received them, as one encrypted entry.
- Library sync, social sync, and community reviews renew a token before using it when it's due: a day before it expires, or halfway through a lifetime shorter than two days. Each renews once and retries when Hardcover rejects a request with HTTP 401.
- One renewal runs at a time; callers that need a token meanwhile share its result. The renewal runs outside the sync that started it, so cancelling a sync doesn't lose rotated tokens. A renewal is never retried.
- Only an HTTP 400 or 401 reply with the OAuth error `invalid_grant` rejects the refresh token; the app keeps using the access token, which can work until it expires, and doesn't send the rejected refresh token again. Any other failure keeps the saved tokens and tries again at the next sync.
- If the vault refuses renewed tokens, the app uses them for the rest of the process and saves them again at the next request.
- **Disconnect** removes the login from the TV and sends Hardcover one revocation request for the refresh token, so Hardcover's Authorized Apps page stops listing the TV. A renewal that finishes after a disconnect or account replacement revokes the token it received. A failed revocation is not retried; revoke Bookworms on that page instead. Personal access tokens have no refresh token and are never revoked.

## QR resource

`app/src/main/res/drawable/hardcover_api_qr.xml` is a bundled, opaque black-and-white vector with a four-module quiet zone. It renders offline without a runtime QR library or image request. Regenerate or check it from this Android repository:

```sh
uv run scripts/generate-hardcover-qr.py
uv run scripts/generate-hardcover-qr.py --check
```
