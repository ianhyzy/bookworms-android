# Connect Hardcover

In **Settings → Sources → Hardcover**, select **Connect**. Bookworms uses Hardcover's device link (the OAuth 2.0 device authorization grant, RFC 8628):

1. On your phone or computer, go to **hardcover.app/link**, or scan the on-screen QR code.
2. Enter the code shown on the TV and select **Authorize**.
3. Bookworms connects automatically after you approve.

The TV requests the code from `https://hardcover.app/oauth2/device` and polls `https://hardcover.app/oauth2/token` at the interval Hardcover returns, slowing down when asked. An expired code is replaced automatically. **Get a new code** restarts the flow; **Cancel** or closing the dialog stops polling. The device code and the approved token stay in memory until the account is verified; only the verified token is saved, encrypted with an Android Keystore-backed key.

The app requests only these read scopes, using the same OAuth client as the tvOS app:

- `read:me:content`
- `read:library`
- `read:catalog:data`
- `read:social`
- `read:users`

The last two scopes enable Following, Side by Side, and Shared Reads. The app makes fixed read-only requests; Hardcover enforces permissions.

## Use an access token instead

Select **Use an access token instead** to paste a Personal Access Token. Scan the QR code or open [hardcover.app/account/api](https://hardcover.app/account/api), then create a token with only the read scopes above. Leave write permissions and full access (`all`) off.

Neither QR code contains a credential or device-specific code; each opens a public Hardcover page.

### Paste with your phone

1. Create and copy the token on your phone, then select **Enter token** in Bookworms.
2. Connect your phone and TV to the same Wi-Fi network. Open the **Google TV** app on Android or iPhone.
3. Select **TVs nearby**, choose your TV, enter the pairing code shown on the TV, and select **Pair**.
4. Select the **Personal access token** field in Bookworms to open the TV keyboard. Open the keyboard in the Google TV phone remote and paste the token.
5. Press **Back** on the TV remote to close the keyboard, then select **Verify and connect**.

The on-screen TV keyboard remains available for manual entry. **Setup instructions** returns to the QR code and scope list. Canceling or closing the dialog discards the entered token. Bookworms trims surrounding whitespace, accepts an optional `Bearer ` prefix, and rejects tokens containing spaces or control characters. It verifies the account before saving credentials encrypted with an Android Keystore-backed key. Credentials stay out of logs, exports, OS backup, and device transfer.

See Google’s [Android instructions](https://support.google.com/googletv/answer/11136134?hl=en) and [iPhone instructions](https://support.google.com/googletv/answer/11136134?co=GENIE.Platform%3DiOS&hl=en). Real phone-keyboard paste and couch-distance QR scanning require physical-device verification; emulator tests exercise the token instructions, native field, and remote navigation only. JVM tests cover the device-link requests and every polling state against a local mock server; approving a real code needs a manual check with a Hardcover account.

## QR resources

`app/src/main/res/drawable/hardcover_link_qr.xml` (hardcover.app/link) and `hardcover_api_qr.xml` (hardcover.app/account/api) are bundled, opaque black-and-white vectors with a four-module quiet zone. They render offline without a runtime QR library or image request. Regenerate or check them from this Android repository:

```sh
uv run scripts/generate-hardcover-qr.py
uv run scripts/generate-hardcover-qr.py --check
```
