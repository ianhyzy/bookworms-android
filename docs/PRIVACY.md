# Privacy

Bookworms has no analytics, advertising, cloud synchronization, or remote crash-reporting SDK.

| Recipient | Data and purpose |
| --- | --- |
| Hardcover | An access token from the hardcover.app/link device code (or a user-provided read-only personal access token) authenticates metadata, library, profile, following, block-list, activity, rating, and review queries. Library queries include Currently Reading status, start dates, progress, audiobook listening length, and every series each book belongs to, with its name. Feed queries include each book's genres, community ratings, release year, and editions. Each following refresh and community-review request first reads the account's Hardcover block list, which is never saved. Selecting a book's ratings in details sends that book's ID to fetch its community reviews; browsing never does. Library and feed queries send the TV's language code so cover choice can consider other editions in that language. After a library sync, series queries send the IDs of series in the library. The device-link requests send only the public client ID, the requested read scopes, and the device code; renewing a linked login sends the client ID and the saved refresh token. |
| Configured CWA server | An OPDS username/password authenticates catalog and cover requests. Settings does not offer CWA while `OFFERS_CWA` is false. |
| Image hosts supplied by Hardcover metadata | Public HTTPS requests retrieve cover images and reader profile photos. |

QR codes on screen hold only public Hardcover URLs: the sign-in page with the code shown beside it, and, only when turned on, the reader's profile, which shows the username to anyone in the room. Scanning one is the viewer's own request to Hardcover.

Each recipient has its own privacy practices. Network recipients can observe connection metadata such as IP addresses. HTTPS is required; CWA credentials never follow a redirect to another origin.

Credentials, including a linked login's refresh token, are encrypted on-device using Android Keystore. They are excluded from OS cloud backup and device transfer. Source snapshots contain personal reading metadata. The Hardcover account's saved configuration also keeps the signed-in reader's name and profile photo address for the drawer, until Disconnect removes the account. Social snapshots contain followed-reader information, reviews, and the rated library of the selected comparison reader and, while Friends' Picks is on, the books up to 10 more followed readers rated 4 or higher, each refreshed at most daily unless the user selects **Sync now**; they remain in the local app database.

Disconnecting a source clears its local credentials, source snapshot, and protected artwork; if the credentials can't be deleted, Disconnect clears the rest and reports the failure. Disconnecting a Hardcover device link also asks Hardcover to revoke that login. Uninstalling removes local application data. Bookworms never changes or deletes the upstream library.

The developer operates no servers and receives no user data. The [published privacy policy](https://ian.gay/bookworms-privacy-policy/) covers the Apple TV, iPhone, and Mac apps, not this Android app. Adding Android to it is a [store gate](RELEASE_READINESS.md#store-and-distribution-gates) for the next Play release. Keep the policy, this document, and the Play Data safety answers consistent, and update them before offering CWA.
