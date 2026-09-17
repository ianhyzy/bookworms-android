# Connect Hardcover

In **Settings → Library sources → Hardcover**, select **Connect**. The setup guide uses native Android TV focus, scrolling, controls, and keyboard input.

## Create a token

Scan the QR code with your phone camera or open [hardcover.app/account/api](https://hardcover.app/account/api). Sign in and create a Personal Access Token with only these read scopes:

- `read:me:content`
- `read:library`
- `read:catalog:data`
- `read:social`
- `read:users`

Leave write permissions and full access (`all`) off. The last two scopes enable Following, Side by Side, and Shared Reads. The app makes fixed read-only requests; it cannot inspect an opaque token to certify its granted scopes. Hardcover enforces permissions.

The QR code contains only the public API-page URL. It does not pair devices, contain a credential, or transfer a token.

## Paste with your phone

1. Create and copy the token on your phone, then select **Enter token** in Bookworms.
2. Connect your phone and TV to the same Wi-Fi network. Open the **Google TV** app on Android or iPhone.
3. Select **TVs nearby**, choose your TV, enter the pairing code shown on the TV, and select **Pair**.
4. Select the **Personal access token** field in Bookworms to open the TV keyboard. Open the keyboard in the Google TV phone remote and paste the token.
5. Press **Back** on the TV remote to close the keyboard, then select **Verify and connect**.

The on-screen TV keyboard remains available for manual entry. **Setup instructions** returns to the QR code and scope list. Canceling or closing the dialog discards the entered token. Bookworms accepts the `hc_pat_` prefix, trims surrounding whitespace, and accepts an optional `Bearer ` prefix. It verifies the account before saving credentials encrypted with an Android Keystore-backed key. Credentials stay out of logs, exports, OS backup, and device transfer.

See Google’s [Android instructions](https://support.google.com/googletv/answer/11136134?hl=en) and [iPhone instructions](https://support.google.com/googletv/answer/11136134?co=GENIE.Platform%3DiOS&hl=en). Real phone-keyboard paste and couch-distance QR scanning require physical-device verification; emulator tests exercise the instructions, native field, and remote navigation only.

## QR resource

`app/src/main/res/drawable/hardcover_api_qr.xml` is a bundled, opaque black-and-white vector with a four-module quiet zone. It renders offline without a runtime QR library or image request. Regenerate or check it from this Android repository:

```sh
uv run scripts/generate-hardcover-qr.py
uv run scripts/generate-hardcover-qr.py --check
```
