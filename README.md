# DeFiles

File manager by [Delify Solutions](https://delify.vn) — local storage, ZIP, S3-compatible
object storage, WebDAV, and Telegram storage. End-to-end encryption for uploads.

Repo: <https://github.com/Delify-Solutions/vn.delify.files> (private)

## Layout

| Path | Contents |
|---|---|
| `app/` | Android app (Kotlin, Jetpack Compose, TDLib JNI) |
| `core/` | Shared JVM domain: S3 SigV4, WebDAV, chunked AES-GCM encryption, presets |
| `desktop/` | macOS / Windows app (Compose Desktop, reuses `core`) |
| `ios/` | iOS app (SwiftUI) |
| `cloudflare/` | Production backend on Workers + D1 + R2: sync, OAuth relay, premium, admin dashboard — live at `zipfile.delify.vn` |
| `.github/workflows/` | Android, desktop, and iOS CI |

## Requirements

- JDK 17+ (JDK 21 tested), Android SDK 34, NDK 26.1.10909125 for the Android app
- Xcode 26+ for iOS
- `local.properties` with `sdk.dir`; Telegram login additionally needs:

```properties
TELEGRAM_API_ID=123456
TELEGRAM_API_HASH=...
```

## Build

```bash
# Shared domain unit tests
./gradlew :core:test

# Android debug APK -> app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleDebug

# Desktop: run from source
./gradlew :desktop:run
# Desktop: macOS .dmg / Windows .msi
./gradlew :desktop:packageDmg     # macOS
gradlew.bat :desktop:packageMsi   # Windows (on Windows)

# Desktop: portable JAR (attached to releases with Windows Skiko natives)
./gradlew :desktop:packageUberJarForCurrentOS
```

iOS build instructions live in [`ios/README.md`](ios/README.md).

## Encryption format (`.enc`)

Byte-compatible on Android, desktop, and iOS.

| Field | Size |
|---|---|
| Magic `ZFENC001` | 8 bytes |
| Version (`1`) | 1 byte |
| Salt | 16 bytes |
| Nonce prefix | 8 bytes |
| Chunk size (big-endian, default 1 MiB) | 4 bytes |
| Reserved zeros | 3 bytes |
| AES-GCM chunks (16-byte tag each) | payload |

- Key: PBKDF2-HMAC-SHA256(passphrase, salt, 150000 iterations, 256 bits).
- Nonce: 8-byte prefix + big-endian `UInt32` chunk index.
- Suffix `.enc` is hidden in the UI; the passphrase is kept in memory only.

## Accounts and sync

DeFiles supports email/password and OAuth/OIDC logins (Google, Microsoft/Outlook,
Discord, Telegram). Two interchangeable backends implement the same HTTP contract:

- `cloudflare/` — recommended for production: Cloudflare Workers + D1 + R2, with the
  premium/ads admin dashboard. Deploy guide: [`cloudflare/README.md`](cloudflare/README.md).
- `server/` — self-hostable Ktor + SQLite, for on-prem or local development.

- The account identifies the user; the **vault passphrase** is separate and never
  leaves the device. The server stores only encrypted manifests and encrypted file
  blobs. If the passphrase is lost, the vault cannot be recovered.
- Full HTTP contract and threat model: [`docs/accounts-sync.md`](docs/accounts-sync.md).
- Provider setup (Google, Microsoft, Discord, Telegram): [`docs/oauth-setup.md`](docs/oauth-setup.md).
- Enable/disable a sign-in method in one deploy: [`docs/login-methods.md`](docs/login-methods.md).
- Server setup: [`server/README.md`](server/README.md). Without provider credentials,
  only email/password is enabled; `/auth/providers` reflects what is configured.

## Premium

Premium is decided server-side, never by the client:

| | Free | Premium |
|---|---|---|
| Storage | 50 MB | 2 GB |
| Devices | 2 | 10 |
| Sync across phone ↔ desktop ↔ web | — | ✓ |
| Web access, shared folders | — | ✓ |
| Ads | per remote config | hidden |

Admins manage products, prices, redeem codes, ad units and feature flags at
`https://zipfile.delify.vn/admin-ui`. Ads are configuration, not code: the app reads
`GET /config`, so placement changes ship without an app update.

## Security notes

- Connection credentials are stored locally in app-private storage
  (Android `SharedPreferences`, desktop/iOS JSON in the app config directory).
  They are not logged, but they are not encrypted at rest.
- Upload encryption passphrases are never persisted.

## Status

- Android `0.3.1`: local files, ZIP, S3, WebDAV, Telegram, encrypted uploads, media
  preview, accounts (email/password + Google/Microsoft/Discord/Telegram OAuth) and
  encrypted vault sync. APK: `DeFiles-0.3.1-debug.apk`.
- Desktop macOS/Windows: local files, ZIP, S3, WebDAV, encrypted remote files,
  accounts + encrypted vault sync (`.dmg` built; `.msi` via Windows CI).
  Telegram storage (Saved Messages) is available on **macOS Apple Silicon and Windows
  x64**: the app bundles TDLib 1.8.71 (`libtdjson`/`tdjson.dll` + OpenSSL, zlib) and calls
  it through JNA, so the login flow is phone → code → 2FA like the Android build. Windows
  needs the Microsoft Visual C++ 2015–2022 runtime (present on most machines; otherwise the
  login dialog reports the missing DLL). Listings page 100 messages at a time with a
  **Tải thêm** button instead of capping the view.
- iOS: local files, S3, WebDAV, encrypted remote files, accounts + encrypted vault
  sync; Telegram file storage and ZIP are not implemented yet. See `ios/README.md`.
