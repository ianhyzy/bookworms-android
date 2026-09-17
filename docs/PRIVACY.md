# Privacy

Bookworms has no analytics, advertising, cloud synchronization, or remote crash-reporting SDK.

| Recipient | Data and purpose |
| --- | --- |
| Hardcover | A user-provided read-only PAT authenticates metadata, library, following, activity, rating, and review queries. |
| Configured CWA server | An OPDS username/password authenticates catalog and cover requests. |
| Cover hosts supplied by library metadata | Public HTTPS requests retrieve cover images. |
| User-selected document provider | Manual export/import transfers a credential-free backup when explicitly requested. |

Servers and document providers have their own privacy practices. Network recipients can observe connection metadata such as IP addresses. HTTPS is required; CWA credentials never follow a redirect to another origin.

Credentials are encrypted on-device using Android Keystore. They are excluded from export, OS cloud backup, and device transfer. Source snapshots contain personal reading metadata. Social snapshots contain followed-reader information and reviews; they remain in the local app database. The local request history contains service, status, duration, and timestamp, without tokens, URLs, bodies, or library content.

Manual backup files include settings, reading metadata, and non-secret source configuration. They exclude credentials, social caches, artwork, and diagnostics. Backups are plain JSON; their confidentiality depends on the storage location selected by the user.

Disconnecting a source clears its local credentials, source snapshot, and protected artwork. Uninstalling removes local application data. Previously exported files remain wherever the user saved them. Bookworms never changes or deletes the upstream library.

A public privacy-policy URL and accurate Play Data safety declarations are required before public distribution. This document describes the app and is the source for that published policy; it is not itself a hosted URL.
