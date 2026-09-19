# Security reports

Report suspected credential exposure, cross-account data leaks, unsafe source requests, or backup/restore vulnerabilities to Ian through the existing private collaboration channel for this repository. Do not post these details in public issues. If the repository becomes public, establish and verify a private reporting channel before changing its visibility.

Include affected code or app versions, a minimal reproduction using fictional data, and the expected versus actual behavior. Do not send API tokens, passwords, keystores, complete backups, or screenshots of credential entry. If a credential may have been disclosed, revoke it through its issuing service.

The current development branch receives security fixes. No long-term maintenance window or response-time guarantee is offered for this initial version.

Bookworms accesses connected libraries read-only. Credentials belong in the Android Keystore-backed vault; authorized development preparation reads them into host memory only. See [Privacy](docs/PRIVACY.md) and [contributor instructions](AGENTS.md) for the data boundaries.
