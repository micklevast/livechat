# Third-party code bundled with LiveChat

## stomp.umd.min.js

| | |
|---|---|
| Library | `@stomp/stompjs` (STOMP over WebSocket client for browsers) |
| Version | 7.5.0 (pinned) |
| Source | https://cdn.jsdelivr.net/npm/@stomp/stompjs@7.5.0/bundles/stomp.umd.min.js |
| Licence | Apache-2.0, see `LICENSE-stompjs.txt` |
| Size | 22,792 bytes |
| SHA-256 (hex) | `1cac8e0d31d3a70bf89fa7f2200243a00e02b2e8636e00fa5e760adb7d04f6fd` |
| SHA-256 (base64, as published by jsdelivr) | `HKyODTHTpwv4n6fyIAJDoA4CsuhjbgD6XnYK230E9v0=` |

The page loads this copy instead of a CDN, so it keeps working when a third-party host is down, slow or blocked,
and nobody else's server can change the code your users run.

### Updating it

1. Pick a new version number, then download the bundle from the same URL pattern into an empty temporary folder.
2. Compare its SHA-256 (base64) with the hash on `https://data.jsdelivr.com/v1/packages/npm/@stomp/stompjs@<version>?structure=flat`.
3. Run the test suite and try the chat in two browser windows before committing.
4. Replace the file, the licence and the numbers in this table.
