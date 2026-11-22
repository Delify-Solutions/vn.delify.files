# Changelog

## 0.3.1

- Rebranded the product to **DeFiles** by Delify Solutions (delify.vn).
- Android `0.3.1`, desktop `1.0.1`, iOS `1.0.1` builds.
- Desktop migrates existing `Delify Files` config data to `DeFiles`.
- Android package and OAuth redirect scheme stay `vn.delify.files` / `delifyfiles`
  so existing installs and registered OAuth clients keep working.

## 0.3.0

### Accounts and sync

- Email/password registration and login against the self-hostable sync server.
- OAuth/OIDC login for Google, Microsoft/Outlook, Discord, and Telegram
  (Authorization Code + PKCE, server-side code exchange).
- Vault passphrase setup/unlock. The passphrase never leaves the device; losing it
  makes the synced vault unrecoverable.
- End-to-end encrypted sync of the folder tree and files:
  - manifest encrypted with AES-256-GCM (PBKDF2-HMAC-SHA256, 210k iterations)
  - file blobs uploaded in the `.enc` chunked format
  - optimistic concurrency via revision/ETag, client-side merge, tombstones
- Android: Account screen, Custom Tabs OAuth, encrypted sync E2E verified. **APK 0.3.0.**
- Server: Ktor + SQLite, content-addressed encrypted object storage, quota,
  provider allowlist, 22 tests, Docker image.

### Platform work

- Shared JVM `core` module extracted from the Android app (S3, WebDAV, SigV4,
  EncFile, presets). 33 core tests.
- macOS/Windows desktop app (Compose Desktop): local file browser, ZIP, S3/WebDAV,
  encrypted upload/download, accounts + encrypted vault sync, real brand logos,
  `.dmg` packaging, 33 tests.
- iOS app (SwiftUI): local files, S3/WebDAV, encrypted remote files, accounts +
  encrypted vault sync, 23 brand logos, 37 tests.
- CI for Android, desktop (macOS + Windows), iOS, server, and releases.
- GitHub repository under `Delify-Solutions/vn.delify.files`.

## 0.2.0

- Renamed from ZipFiles to Delify Files (`vn.delify.files`, Delify Solutions).
- Real brand logos for all storage providers.
- Shared core module preparation; Android build remains functional.

## 0.1.0

- Initial Android file manager: local storage, ZIP, S3-compatible storage, WebDAV,
  Telegram storage via TDLib, encrypted uploads, image/video preview.
