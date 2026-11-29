# Changelog

## 0.6.0

### Desktop

- The Files tab is the **drive list**: each connected storage (S3, WebDAV, Telegram) is a
  drive whose contents live at the provider. Opening a drive browses it remotely (upload,
  folder, preview, paging, index); the app never walks the machine's home directory.
  Local files are only touched when the user picks one to upload.
- Account screen defaults to `https://zipfile.delify.vn`; the hint no longer suggests a
  local server, and a session saved with `http://127.0.0.1:8787` by an older build is
  migrated to production on first load.

### Telegram on desktop (macOS)
- TDLib 1.8.71 ships inside the app (`libtdjson.dylib` + OpenSSL relinked to `@rpath`,
  extracted and loaded with JNA). Storage = Saved Messages, same as Android: phone →
  code → 2FA, session kept on disk, upload/download/delete via the shared `RemoteClient`.
- Windows x64 ships too: `tdjson.dll` + `libcrypto/libssl/libz` are extracted together and
  found via `SetDllDirectoryW`. Requires the MSVC 2015–2022 runtime.
- Saved Messages pages through **Tải thêm** (100 messages per request) instead of showing
  only the newest 100.
- Server metadata index (`/remote-index`, D1 `remote_index`): listings sync as metadata only
  (key, name, size, message id, optional sha256) so another signed-in device paints the
  library before Telegram answers; deletions are tombstones and pulls are cursor-based
  (`?since=`). Migration `0008_remote_index.sql` applied to production.
- The last listing of a paged backend is cached locally (`<config>/cache/remote-*.json`):
  the screen paints it immediately and refreshes page 1 in the background; a manual
  refresh or an upload/delete drops the cache so deletions are not hidden.

### Accounts

- Desktop OAuth works against production: the relay now accepts an ephemeral loopback
  redirect (`http://127.0.0.1:<port>/auth/callback`, RFC 8252) in addition to
  `delifyfiles://auth/callback`, and still rejects non-loopback hosts, privileged ports
  and foreign paths.
- Admin dashboard OAuth provider management (Google/Microsoft/Discord/Telegram) with
  encrypted client secrets.

### Ads

- Self-serve campaigns: image creatives stored in R2, click-through URLs, weighted
  rotation per placement, third-party network tags, impression/click counters and a
  daily rollup with an admin stats endpoint.
- Admin page **Quảng cáo & tính năng** is a real editor now: campaign table with
  impressions/clicks/CTR, create/edit modal with R2 image upload, schedule, weight and
  on/off switch, plus the feature flags as switches instead of JSON textareas.

## 0.5.3

- Custom domain **`https://zipfile.delify.vn`** attached to the worker (DNS record +
  certificate provisioned by Cloudflare); `PUBLIC_URL` now uses it, so OAuth relay and
  payment URLs point at the domain.
- Cloudflare MCP server registered in `.mcp.json`; wrangler authenticated.
- README documents the live deployment, the remaining OAuth/payment credentials, and the
  secrets handling.

## 0.5.2

### Deployed to Cloudflare

- Live worker: `https://defiles-api.21a120100061.workers.dev` with D1 (`defiles`, APAC)
  and R2 (`defiles-objects`); schema + seeds applied to the remote database.
- `JWT_SECRET`, `ADMIN_TOKEN`, `PAYMENT_SECRET_KEY` stored as worker secrets (never in
  `wrangler.toml`).
- Fixed a production-only failure: Workers' WebCrypto rejects PBKDF2 above 100,000
  iterations, so password hashing now uses 100k and records the count in the hash for
  future upgrades.
- Verified on the deployed URL: register/login, JWT, manifest `If-Match` push/pull,
  R2 object round-trip, plan/quota, admin stats, admin UI, SePay provider with encrypted
  secrets.

## 0.5.1

### Payment gateways (ported from derouter)

- SePay (VietQR webhook + v2 polling), web2m (bank history polling) and Binance Pay
  (USDT) replace the manual "send an admin a reference" flow.
- Orders carry a memo code (`DF` + 8 unambiguous chars, checked against the bank's
  punctuation stripping) and an exact amount; Vietnamese 4-digit repayment habits are
  handled by the same code path.
- Reconciliation is idempotent and total: a transfer is stored once (bank reference,
  not the provider's two different ids), an order is approved once, and anything
  unmatched is kept as `needs_review` with a reason instead of being dropped.
- VND must be exact; USDT accepts overpayment, never underpayment. Money that reached a
  different account cannot approve an order.
- Provider credentials are AES-GCM encrypted at rest and never echoed (API returns
  "đã lưu (…abcd)").
- Admin dashboard: add gateways, review/assign/dismiss unreconciled transactions.
- 55 tests on real D1 (18 for money/code/normaliser rules, 12 end-to-end checkout paths).

## 0.5.0

### Backend on Cloudflare

- New `cloudflare/` backend: Workers + D1 + R2 implementing the same API as `server/`
  (auth, encrypted sync, content-addressed objects, OAuth relay), 25 tests.
- Server-side OAuth relay so Google sign-in works: providers only accept HTTPS
  redirects, so the worker finishes the exchange and hands the app a one-time code.
- Premium: free 50 MB / 2 devices vs premium 2 GB / 10 devices, cross-device sync, web
  access and shared folders gated by `users.plan` read on every request.
- Admin dashboard (`/admin-ui`): products and prices, redeem codes for bank-transfer
  payments, ad unit config, feature flags, manual plan grants, order list, stats.
- Worker cron downgrades lapsed plans. CI runs typecheck + tests, then deploys from main.

### Apps

- Android 0.4.0: premium status card with plan limits and upgrade offer; remote config
  client; vault state is now scoped per account so switching logins cannot surface
  another account's manifest.
- Core: `plan()`, `remoteConfig()`, `startRelayOAuth()`, `redeemRelay()`.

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
