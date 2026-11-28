# CLAUDE.md

Project guide for Claude (and any assistant) working in `vn.delify.files`.

## What this is

**DeFiles** by Delify Solutions (delify.vn): a file manager with S3, WebDAV and Telegram
storage, plus an end-to-end encrypted sync vault shared across Android, iOS, macOS,
Windows and Linux. Production backend runs on Cloudflare Workers at
`https://zipfile.delify.vn`; a self-hostable Ktor + SQLite server implements the same API.

## Fast orientation

```
cloudflare/src/          worker: index.ts (routes), session.ts (auth), payments/, mail.ts
core/src/main/kotlin/    shared JVM: crypto/EncFile, data/remote/{S3,WebDav,SigV4}, sync/
app/src/main/java/       Android UI + account/account sync orchestration
desktop/src/main/kotlin/ Compose Desktop app
ios/DelifyFiles/         SwiftUI app
server/src/main/kotlin/  Ktor equivalent of cloudflare/
docs/accounts-sync.md    the HTTP contract (read before touching sync)
```

## Non-negotiables

- **Never persist or transmit the vault passphrase.** It exists only in memory. There is
  deliberately no reset, no escrow, no recovery code.
- **Money is integer.** VND exact; USDT may be overpaid, never underpaid. Never use a
  float for an amount, a rate conversion or a balance.
- **Reconciliation is idempotent.** A transfer is stored once (bank reference), an order
  is approved once (conditional `UPDATE`), unmatched money lands in `needs_review` with a
  reason instead of vanishing.
- **Entitlement comes from the server** (`users.plan`, `plan_expires_at`) on every
  request. Client-side premium flags are display only.
- **Admin sessions use a different JWT issuer** (`defiles-admin`) so a customer token can
  never reach admin routes.

## Things that will bite you

| Symptom | Cause |
|---|---|
| `Pbkdf2 failed: iteration counts above 100000` | Workers WebCrypto cap. Client vault KDF (210k) must stay client-side. |
| `SDK location not found` in Docker | `local.properties` has an `sdk.dir` for the host; mount the SDK and strip the line. |
| `Unexpected target format for MacOS: AppImage` | Compose rejects cross-OS formats; pass `-PdesktopTargets=Dmg|Msi|AppImage`. |
| `email sending not authorized for subdomain` | Zone needs Email Routing enabled + sender verified; failure is recorded in `email_log`. |
| Admin login 429 | 8 failed attempts lock the email for 15 minutes (`admin_failures`). |
| Payment stuck in `needs_review` | Read `reason`; `amount_mismatch` is usually a wrong amount, `no_code` a missing memo. |

## Workflow

1. Read `docs/accounts-sync.md` before changing anything that syncs.
2. Shared logic goes in `core/` (Kotlin); mirror it in `cloudflare/src/` and
   `ios/DelifyFiles/` only where those runtimes cannot use the JVM code.
3. Verify with the narrowest suite:
   - worker: `cd cloudflare && npm run typecheck && npm test`
   - JVM: `./gradlew :core:test :server:test`
   - app/desktop: `./gradlew :app:testDebugUnitTest :desktop:test`
   - iOS: `cd ios && xcodebuild ... test`
4. Deploy: `cd cloudflare && npx wrangler deploy` (worker) or push a `v*` tag (release).

## Current state

- Worker live at `zipfile.delify.vn`; D1 `defiles`, R2 `defiles-objects`; secrets
  `JWT_SECRET`, `ADMIN_TOKEN`, `PAYMENT_SECRET_KEY` set as worker secrets.
- Admin login: email + password, bootstrap `contact@delify.vn`, reset by email code.
  `ADMIN_TOKEN` still works for scripts and for `POST /admin/auth/bootstrap`.
- Payment gateways ported from `derouter`: SePay (VietQR/webhook), web2m, Binance Pay.
- OAuth providers are code-complete but disabled until client ids are added
  (`GOOGLE_CLIENT_ID`/`SECRET` etc.); `/auth/providers` drives which buttons appear.
- Known gaps: no web client yet (the premium table promises web access), ACB gateway
  deliberately not ported, Telegram file storage missing on iOS and desktop.

See `AGENTS.md` for the same rules in a terse, checklist form.
