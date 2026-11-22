# Delify Files — iOS

SwiftUI app for iOS 17+ (Swift 6, Xcode 26.6) by Delify Solutions.
Bundle id: `vn.delify.files`. Display name: **Delify Files**.

The app is a native client for the same remote protocols and encrypted file
format as the Android/Kotlin core in `core/`:

- S3-compatible storage with AWS Signature V4 (`S3Client.kt`, `SigV4.kt`).
- WebDAV with PROPFIND Depth 1, Basic auth, MKCOL/PUT/GET Range/DELETE
  (`WebDavClient.kt`).
- EncFile v1 (`EncFile.kt`): `ZFENC001`, PBKDF2-HMAC-SHA256 150,000 rounds,
  AES-GCM chunks of 1 MiB, `.enc` suffix.
- Zero-knowledge vault sync against `server/`, compatible with
  `core/src/main/kotlin/vn/delify/files/sync/`: PBKDF2-HMAC-SHA256
  (210,000 rounds) + AES-256-GCM manifest, content-addressed EncFile objects,
  optimistic concurrency with `If-Match`, and the Kotlin `VaultMerger` rules.

## Sync server (local development)

The default server URL in the app is `http://127.0.0.1:8787`. Run the real
Kotlin server from the repository root:

```sh
SYNC_JWT_SECRET='a-secret-with-at-least-32-characters' \
SYNC_DATA_DIR=/tmp/delify-sync \
PORT=8787 \
./gradlew :server:run
```

OAuth provider buttons come from `GET /auth/providers`. A provider only appears
when its client id/secret are configured:

```sh
GOOGLE_CLIENT_ID=... GOOGLE_CLIENT_SECRET=... \
MICROSOFT_CLIENT_ID=... MICROSOFT_CLIENT_SECRET=... \
DISCORD_CLIENT_ID=... DISCORD_CLIENT_SECRET=... \
TELEGRAM_CLIENT_ID=... TELEGRAM_CLIENT_SECRET=... \
OAUTH_REDIRECT_URIS=delifyfiles://auth/callback \
SYNC_JWT_SECRET=... SYNC_DATA_DIR=... ./gradlew :server:run
```

Register `delifyfiles://auth/callback` with each provider. The iOS client uses
`ASWebAuthenticationSession`, PKCE S256, and posts the code + verifier back to
the server. Without configured client ids the Account tab states that no
providers are available; no fake provider buttons are shown.

The server stores ciphertext only. A lost vault passphrase is unrecoverable:
there is no recovery code and no server-side key escrow.

## Build & run

```sh
cd ios
xcodegen generate

xcodebuild -project DelifyFiles.xcodeproj -scheme DelifyFiles \
  -destination 'platform=iOS Simulator,name=iPhone 17' build
```

Run the app:

```sh
xcrun simctl boot 'iPhone 17' || true
open -a Simulator
xcrun simctl install booted \
  "$(xcodebuild -project DelifyFiles.xcodeproj -scheme DelifyFiles \
      -destination 'platform=iOS Simulator,name=iPhone 17' \
      -showBuildSettings 2>/dev/null | \
      awk '/ BUILT_PRODUCTS_DIR = /{print $3}')/DelifyFiles.app"
xcrun simctl launch booted vn.delify.files
```

Or open `DelifyFiles.xcodeproj` in Xcode and run the `DelifyFiles` scheme.

## Screenshots (debug builds)

For QA, the Debug build accepts launch arguments (never compiled into
Release). `-delify-start-storages` selects the Máy chủ tab,
`-delify-show-picker` also opens the provider picker, and
`-delify-start-account` selects the Tài khoản tab. The account tab can be
prefilled with `-delify-account-server`, `-delify-account-email`,
`-delify-account-password`, and `-delify-account-register`.

The simulator end-to-end proof uses the debug-only automation flags
`-delify-qa-auto`, `-delify-qa-email <email>`, `-delify-qa-password <password>`
and `-delify-qa-vault <vault-passphrase>`. It registers or logs in, sets
up/unlocks the vault, and syncs the real Documents tree. These flags do nothing
in Release and there is no auto-sync path in production.

```sh
xcrun simctl io booted screenshot /tmp/ios_delify_files.png
xcrun simctl launch booted vn.delify.files -delify-show-picker
sleep 2
xcrun simctl io booted screenshot /tmp/ios_delify_storages.png

# Account login screen
xcrun simctl launch booted vn.delify.files -delify-start-account \
  -delify-account-email qa@example.com -delify-account-password 'account-pass'

# Register + vault setup + sync against a local server
xcrun simctl launch booted vn.delify.files -delify-start-account \
  -delify-account-server http://127.0.0.1:8787 \
  -delify-account-email qa@example.com -delify-account-password 'account-pass' \
  -delify-account-register \
  -delify-qa-auto -delify-qa-email qa@example.com \
  -delify-qa-password 'account-pass' -delify-qa-vault 'vault-pass-123'
sleep 15
xcrun simctl io booted screenshot /tmp/ios_account_sync.png
```

## Tests

```sh
cd ios
xcodebuild -project DelifyFiles.xcodeproj -scheme DelifyFiles \
  -destination 'platform=iOS Simulator,name=iPhone 17' test
```

37 tests: the original 13 (SigV4 vector, EncFile byte layout/multi-chunk/
cross-language fixture, 24 presets) plus `SyncApiClientTests` (URLProtocol
mock: auth, PKCE verifier, providers/me headers, ETag/404, If-Match/X-Vault-Salt,
409 revision, content-addressed objects), `VaultCryptoTests` (PBKDF2 vectors
including a Java/JCE Unicode vector, manifest round-trip, wrong passphrase,
documented JSON/nulls, PKCE S256 vector), and `VaultMergerTests` (the Kotlin
`VaultMergerTest` cases).

## Features

### Tệp (Files)
- Browses the app `Documents` directory (exposed in the iOS Files app through
  `UIFileSharingEnabled` / `LSSupportsOpeningDocumentsInPlace`).
- Import through `UIDocumentPicker` (copy into the current folder), create
  folder, rename, delete, share/export (`ShareLink`), Quick Look preview.
- Sizes and modification dates per item, image/video Quick Look thumbnails,
  free/total storage card.

### Tài khoản (Accounts) and vault sync
- Server URL (default `http://127.0.0.1:8787`), email/password login and
  registration, plus provider buttons for every provider returned by
  `GET /auth/providers` (Google, Outlook/Microsoft, Discord, Telegram).
- OAuth uses `ASWebAuthenticationSession` with PKCE S256 and
  `delifyfiles://auth/callback`; the JWT is stored in Keychain and removed on
  logout.
- Vault setup requires a passphrase of at least 8 characters and confirmation,
  with an explicit unrecoverable-data warning. Existing vaults unlock by
  authenticating the remote encrypted manifest. The passphrase is kept only in
  memory (`VaultSyncModel`), never in Keychain, UserDefaults or files, and is
  cleared on logout or process exit.
- Sync panel shows server revision, quota usage, last successful sync, live
  progress and errors, and a working “Đồng bộ ngay” button.
- Sync recursively maps `Documents` to `VaultNode` folders/files, encrypts
  changed files as EncFile blobs, uploads objects first, merges the pulled
  manifest with `VaultMerger` rules (id/newest `updatedAt`, tombstones win,
  folder tombstones cascade), downloads missing objects, decrypts them into
  `Documents`, removes tombstoned paths, and retries pull-merge-push up to
  three times on `409`. A second sync with no changes performs no object or
  manifest PUT (verified against the real server).
- Remote S3/WebDAV connections in the Máy chủ tab are **local-only and are not
  synced**. Only the Files tab `Documents` tree is uploaded to the vault.

### Máy chủ (Storages)
- Connections persisted as JSON in
  `Library/Application Support/connections.json` (see security note).
- Add/edit/delete, all 24 presets from `ProviderPresets.kt` (15 S3, 8 WebDAV,
  1 Telegram disabled). 23 presets ship brand logos converted from
  `app/src/main/res/drawable-nodpi` and `drawable/logo_*.xml`; the generic
  “WebDAV tùy chỉnh” preset uses a `DAV` text tile. Endpoints, regions and
  colors come from `ProviderPresets.kt`.
- Test connection with a per-step log (list + write + delete probe), same
  semantics as `RemoteClient.test` in Kotlin.

### Remote browser
- Prefix/folder listing with breadcrumbs and parent navigation, create folder,
  upload, download, delete.
- Upload toggle defaults to `connection.encryptUploads`; encrypted uploads ask
  for a passphrase, write a temporary `.enc` file, and upload that.
- Encrypted file names lose the `.enc` suffix in lists (`EncFile.displayName`).
- Preview images, video (AVPlayer), audio (custom player), and text. Other
  formats can be shared/opened with another app.
- Download saves into `Documents/Delify Files/<connection>/`.
- Passphrase prompts verify the first AES-GCM chunk before use. Passphrases are
  cached only in memory for the process lifetime; derived PBKDF2 keys are also
  cached in memory (`EncFile`).

## Security note

Connection JSON deliberately includes `secretKey` and WebDAV passwords in
plaintext, matching the Android app's local storage. The file is written with
`.completeUntilFirstUserAuthentication` data protection, but it is **not**
encrypted with Keychain. Do not use this build on a shared device. A future
iteration should move secrets to Keychain.

Account JWTs are stored in Keychain (`vn.delify.files.sync`). Vault sync is
zero-knowledge: the manifest is AES-256-GCM encrypted with a key derived from
the passphrase (PBKDF2 210,000 rounds), file bodies use EncFile (PBKDF2
150,000 rounds), and object ids are SHA-256 of ciphertext. `LocalSyncIndex` in
`Application Support/DelifySync/` stores node ids, paths and fingerprints so a
no-op sync can avoid re-encryption; it contains no passphrase or token. Losing
the vault passphrase makes server data unrecoverable, by design.

## Known gaps

- **OAuth live providers**: the OAuth/PKCE code path is implemented and the
  PKCE S256 vector is unit-tested, but a real provider flow needs
  `GOOGLE_CLIENT_ID`/`MICROSOFT_CLIENT_ID`/`DISCORD_CLIENT_ID`/
  `TELEGRAM_CLIENT_ID` and matching secrets plus redirect-URI registration.
  The repository does not ship provider credentials, so the Account tab shows
  the real “no providers configured” state unless the server is configured.
- **Telegram**: the Files/Máy chủ preset still has a lock badge because TDLib
  is not integrated. The separate Telegram **OAuth login** provider does appear
  when the server has Telegram OIDC credentials.
- **ZIP**: compress/extract is not implemented; ZIPFoundation is intentionally
  not linked.
- Local (Files tab) encryption/decryption is not exposed; EncFile is used for
  remote encrypted uploads/downloads/previews and vault objects.
- No background/resumable transfers, percentage upload progress, multi-select,
  copy/move, S3 versioning, or WebDAV Digest auth (Basic only).
- HTTP (non-TLS) endpoints are allowed through ATS because self-hosted
  MinIO/WebDAV servers often run on a LAN; HTTPS is still recommended.
- WebDAV listing has no pagination (Depth 1 inherently returns one level);
  S3 listings stop after 10 pages like the Android client.
- Video/audio preview downloads the whole file to a temporary cache first.
- Unit tests cover crypto/signing/presets/sync client/merger; UI and the real
  server flow are verified manually because no XCUITest target is included.
