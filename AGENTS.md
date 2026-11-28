# AGENTS.md

Working notes for AI agents and humans editing this repo. Read this before changing code.

## Layout

| Path | What lives there | Language |
|---|---|---|
| `cloudflare/` | **Production backend**: sync API, OAuth relay, payments, admin dashboard | TypeScript (Workers) |
| `core/` | Shared JVM domain: SigV4, S3, WebDAV, EncFile, vault crypto, sync client | Kotlin/JVM |
| `app/` | Android app (Compose, TDLib JNI) | Kotlin |
| `desktop/` | macOS/Windows/Linux app (Compose Desktop) | Kotlin |
| `ios/` | iOS app | Swift/SwiftUI |
| `server/` | Self-hostable Ktor + SQLite backend (same HTTP contract as `cloudflare/`) | Kotlin |
| `docs/` | API contract, OAuth setup | Markdown |

Rule of thumb: protocol or crypto logic belongs in `core/` so Android, desktop and the
Ktor server share one implementation. `cloudflare/` and `ios/` reimplement it in their own
language and must stay byte-compatible (see `docs/accounts-sync.md`).

## Commands

```bash
# Shared domain + Android + desktop tests
JAVA_HOME=/opt/homebrew/opt/openjdk@21 ./gradlew --no-daemon :core:test :server:test \
  :app:testDebugUnitTest :desktop:test

# Desktop packages: each machine declares its own formats (Compose rejects foreign ones)
./gradlew :desktop:packageDmg   -PdesktopTargets=Dmg        # macOS
./gradlew :desktop:packageMsi   -PdesktopTargets=Msi        # Windows
./gradlew :desktop:packageAppImage -PdesktopTargets=AppImage # Linux

# Worker
cd cloudflare && npm run typecheck && npm test
npx wrangler dev --local --port 8791     # local D1+R2
npx wrangler deploy                      # needs `npx wrangler login`

# iOS
cd ios && xcodegen generate
xcodebuild -project DelifyFiles.xcodeproj -scheme DelifyFiles \
  -destination 'platform=iOS Simulator,name=iPhone 17' test
```

## Invariants — break these and users lose data

1. **The vault passphrase never leaves the device.** No API accepts it. Losing it means
   the synced data is unrecoverable; never add a recovery path.
2. **VND amounts are exact.** `249.999đ` against a `250.000đ` order is a mismatch, not a
   round. USDT may be overpaid, never underpaid (`cloudflare/src/payments/amounts.ts`).
3. **A payment is stored once and approves an order once.** Dedup on the bank reference,
   not the provider id; the approval `UPDATE` is conditional on `status = 'pending'`.
   Anything unmatched is kept as `needs_review` with a reason — never dropped.
4. **Admin auth is a different issuer.** `defiles-admin` vs customer `defiles`, so a
   customer JWT can never pass an admin check, even with the same secret.
5. **Secrets are encrypted at rest and never echoed.** Provider credentials use
   `PAYMENT_SECRET_KEY` (AES-GCM); the API returns `đã lưu (…abcd)` only.
6. **Vault state is scoped per account.** Switching logins must not surface another
   account's cached manifest (`AccountStore.forgetVault`).
7. **Server decides entitlement.** `users.plan` / `plan_expires_at` are read on every
   request; a modified client must not unlock premium locally.

## Environment quirks (learned the hard way)

- Workers' WebCrypto **rejects PBKDF2 above 100 000 iterations**. Password hashing uses
  100k and records the count inside the hash; vault PBKDF2 (210k) runs only on clients.
- D1 is SQLite with no `RETURNING`-heavy patterns; `meta.changed_db` tells you whether an
  `UPDATE` matched. Always use it instead of assuming success.
- Compose Desktop `targetFormats` refuses formats from another OS — hence
  `-PdesktopTargets`.
- The Android build needs `sdk.dir` in `local.properties`; inside Docker, mount the SDK
  and strip that line instead.
- Email Routing returns `email sending not authorized for subdomain` until the zone has
  Email Routing enabled and the sender verified — the error is logged in `email_log`.

## Style

- Kotlin: `object` singletons for stores, `StateFlow` for UI state, blocking IO on
  `Dispatchers.IO`. No new abstractions without a second caller.
- TypeScript: Hono routes read bodies through `readJson`/`str` helpers (no `any`), money
  as integers, and HTTP errors via `HTTPException`.
- Swift: one model type per file under `Models/`, `@MainActor` for view models.
- Comments explain *why* (a measurement, a provider quirk, a user-visible rule), never
  what the next line does.

## Tests

Tests assert user-visible behaviour, not wiring:

- `cloudflare/test/payments.test.ts` — money/code/normaliser rules (18)
- `cloudflare/test/gateway.test.ts` — end-to-end checkout on real D1 (12)
- `cloudflare/test/adminAuth.test.ts` — admin login, lockout, reset, token isolation (10)
- `core/src/test/...` — SigV4 vector, EncFile round-trip, vault merge, remote config (33)
- `server/src/test/...` — Google vault continuity and OAuth relay against a stubbed IdP

Do not add a test that only proves a function was called. Add one only when a plausible
user-visible bug would otherwise slip through.

## Release

`.github/workflows/release.yml` builds every platform on a `v*` tag. Signing is optional
per platform: Android via `ANDROID_KEYSTORE_BASE64`, macOS via `MAC_CERT_P12_BASE64` +
notarisation, iOS via `IOS_CERT_P12_BASE64` + `IOS_PROFILE_BASE64` + `APPLE_TEAM_ID`.
Missing secrets degrade to an unsigned/debug artifact rather than failing the release.
