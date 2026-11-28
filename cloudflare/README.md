# Deploying DeFiles on Cloudflare Workers

The sync backend runs on Workers (API), D1 (metadata + revisions) and R2 (encrypted
blobs). It is the same HTTP contract as `server/` (Ktor), so all three apps work against
either backend without code changes.

Why Workers rather than Firebase: the manifest is up to 32 MiB of ciphertext, and
Firestore caps documents at 1 MiB, so everything would land in Cloud Storage anyway plus
per-read billing. D1 gives real SQL for revisions and R2 has no egress fee.

## 1. Prerequisites

```bash
npm install -g wrangler
wrangler login          # or: export CLOUDFLARE_API_TOKEN=...
```

## 1b. This deployment (already done)

| What | Value |
|---|---|
| API base URL | **`https://zipfile.delify.vn`** |
| Admin dashboard | `https://zipfile.delify.vn/admin-ui` |
| Fallback hostname | `https://defiles-api.21a120100061.workers.dev` |
| D1 | `defiles` — `a6e97b1c-c9f7-4ad5-992e-7baf516f220b` (APAC), all 4 migrations applied |
| R2 | `defiles-objects` |
| Secrets | `JWT_SECRET`, `ADMIN_TOKEN`, `PAYMENT_SECRET_KEY` (worker secrets, not in any file) |
| Custom domain | `zipfile.delify.vn` via `routes` + `custom_domain = true`; DNS + certificate created by Cloudflare |

Verified live on the custom domain: health, register/login, manifest push/pull with
`If-Match`, R2 object round-trip, `/account/plan`, admin stats, admin UI, SePay provider
creation with encrypted secrets. Verification rows were deleted afterwards.

Still needed, both require credentials only you can create:

1. **OAuth clients** — register `https://zipfile.delify.vn/auth/relay/callback` at each
   provider, then `wrangler secret put GOOGLE_CLIENT_ID` / `GOOGLE_CLIENT_SECRET` (and
   `MICROSOFT_*`, `DISCORD_*`, `TELEGRAM_*`) followed by `wrangler deploy`. Until then
   `/auth/providers` is empty and only email/password shows.
2. **A SePay receiver** — admin dashboard → *Cổng thanh toán*, then paste
   `https://zipfile.delify.vn/api/payments/sepay/webhook` and the generated key into
   SePay with **API Key** auth.

`ADMIN_TOKEN`, `JWT_SECRET` and `PAYMENT_SECRET_KEY` were generated to
`/tmp/cf-secrets.txt` on this machine; move them to a password manager and delete the file.

## 2. Create the resources

```bash
cd cloudflare
wrangler d1 create defiles            # copy database_id into wrangler.toml
wrangler r2 bucket create defiles-objects
```

Update `wrangler.toml`:

```toml
[[d1_databases]]
binding = "DB"
database_name = "defiles"
database_id = "<paste the id printed by wrangler d1 create>"

[vars]
PUBLIC_URL = "https://files-api.delify.vn"
```

`PUBLIC_URL` must be the final public HTTPS origin, because it is the OAuth relay
callback base (`<PUBLIC_URL>/auth/relay/callback`).

## 3. Apply the schema

```bash
wrangler d1 migrations apply defiles --remote
```

That creates `users`, `identities`, `devices`, `objects`, `entitlements`, `products`,
`config`, `redeem_codes`, `audit_log`, and seeds two premium products.

## 4. Set secrets

Never put these in `wrangler.toml`.

```bash
wrangler secret put JWT_SECRET          # openssl rand -hex 32
wrangler secret put ADMIN_TOKEN         # openssl rand -hex 24, used by the admin dashboard
wrangler secret put PAYMENT_SECRET_KEY  # openssl rand -base64 32 — encrypts payment credentials
```

Optional — configure only the providers you can register:

```bash
wrangler secret put GOOGLE_CLIENT_ID
wrangler secret put GOOGLE_CLIENT_SECRET
wrangler secret put MICROSOFT_CLIENT_ID
wrangler secret put MICROSOFT_CLIENT_SECRET
wrangler secret put DISCORD_CLIENT_ID
wrangler secret put DISCORD_CLIENT_SECRET
wrangler secret put TELEGRAM_CLIENT_ID
wrangler secret put TELEGRAM_CLIENT_SECRET
```

A provider appears in `GET /auth/providers` only when both id and secret exist.

### OAuth redirect URIs to register

| Provider | Redirect URI |
|---|---|
| Google | `https://files-api.delify.vn/auth/relay/callback` |
| Microsoft | same |
| Discord | same |
| Telegram (BotFather → Login Widget) | same |

Google does not accept custom schemes such as `delifyfiles://`, which is exactly why the
relay exists: the worker finishes the code exchange and bounces back to the app scheme.

## 4b. Payment gateways

Three receiving gateways are supported (ported from `derouter`):

| Kind | Collects | Verified by |
|---|---|---|
| `sepay` | VND via VietQR | webhook (`Authorization: Apikey <key>`) + optional v2 API polling |
| `web2m` | VND | polling its token-in-URL bank history |
| `binance` | USDT | polling Binance Pay history (HMAC-signed) |

ACB is intentionally not ported: it signs in with an unofficial copy of the banking
app's API, which breaks without warning and impersonates the bank's client.

### SePay webhook

1. Open the admin dashboard → **Cổng thanh toán** → add a `sepay` provider with the
   bank BIN, account number and holder. A webhook key is generated and stored
   encrypted; the API only ever returns `đã lưu (…abcd)`.
2. In SePay, set the webhook URL to
   `https://<your-worker>/api/payments/sepay/webhook` and choose **API Key**
   authentication, pasting the provider's key.
3. Optional but recommended: also save the SePay **API token** so the poller catches
   transfers whose webhook was missed.

### How an order is paid

1. `POST /billing/orders {productId, method}` → pending order with a memo code
   (`DF` + 8 chars, no `0/O/1/I/L`) and an exact amount.
2. The customer transfers that exact amount with the code as the memo (or the VietQR
   image is scanned, which fills both in).
3. SePay webhook → reconciliation matches the code, checks the receiving account, the
   currency, the window and the amount, then flips the order to paid and extends
   premium. The answer is always `{success:true}` so SePay never retries forever.
4. Anything that does not match is kept as `needs_review` with one reason
   (`no_code`, `order_not_found`, `wrong_provider`, `order_expired`,
   `order_not_pending`, `amount_mismatch`, `underpaid`) and appears in the admin
   **Giao dịch cần kiểm tra** table, where a human can assign it or dismiss it.

Money rules: **VND must be exact**; USDT accepts overpayment but never underpayment.
Plans are extended from the current expiry, so paying twice for the same order cannot
happen (the order leaves `pending` on the first approval).

## 5. Deploy

```bash
wrangler deploy
curl https://files-api.delify.vn/health      # {"status":"ok"}
```

Keep the cron that expires lapsed plans enabled (already in `wrangler.toml` as
`[triggers]` + the `scheduled` handler):

```toml
[triggers]
crons = ["17 3 * * *"]
```

## 6. Admin dashboard

`https://zipfile.delify.vn/admin-ui` — sign in with the admin **email + password**
(bootstrap account `contact@delify.vn`; `ADMIN_TOKEN` still works for scripts and for
`POST /admin/auth/bootstrap`).

Built on the **Vuexy** HTML admin template. Only the assets the dashboard needs are
vendored into `cloudflare/public/vuexy/` (~5.5 MB: core CSS, demo CSS, Bootstrap, menu,
perfect-scrollbar, hammer, i18n, Tabler icon CSS); the template source tree is not
committed.

It manages:

- **Premium products** — title, price (VND), period, benefits list.
- **Redeem codes** — issue batches after confirming a bank transfer; the buyer redeems in
  the app and the account is upgraded server-side.
- **Ads / feature flags** — `ads.home_banner`, `ads.file_list`, `features` as JSON. Apps
  read `GET /config`, so placement can change without shipping an update.
- **Manual plan grants** — by email or user id.
- **Orders** — references created by `POST /billing/orders`.

## 7. Premium model

| | Free | Premium |
|---|---|---|
| Storage | 50 MB | 2 GB |
| Devices | 2 | 10 |
| Cross-device sync (phone ↔ desktop ↔ web) | — | ✓ |
| Web access | — | ✓ |
| Shared folders | — | ✓ |
| Ads | shown per remote config | hidden |

Entitlement is decided by the worker from `users.plan` / `plan_expires_at` on every
request, so a modified client cannot unlock premium locally. The vault passphrase is never
involved: premium unlocks *sync transport*, not decryption.

### Payment path for the first release

1. App calls `POST /billing/orders` → gets a reference such as `DF1A2B3C4D`.
2. User transfers the amount with that reference as the memo.
3. You confirm the transfer and click **Tạo mã** in the dashboard.
4. User enters the code in the app (`POST /billing/redeem`) → premium starts immediately.

Swapping in a gateway later means a webhook that issues the same redeem codes; clients do
not change.

## 8. Local development

```bash
cd cloudflare
npm install
wrangler d1 migrations apply defiles --local
echo 'JWT_SECRET=local-dev-secret-change-me-0123456789abcdef' > .dev.vars
echo 'ADMIN_TOKEN=local-admin-token' >> .dev.vars
npx wrangler dev --local --port 8791
npm test            # 25 tests against real D1/R2 bindings
npm run typecheck
```

Point the apps at `http://<host>:8791` (Android emulator: `http://10.0.2.2:8791`).

## 9. Costs to watch

- **D1** bills rows read/written; revisions are a single-row update, so sync is cheap.
- **R2** charges storage only (no egress); a 2 GB premium quota maps directly to cost.
- **Workers** free tier covers early traffic; each sync is a handful of requests.

## 10. Notes and limits

- Relay state lives in D1 (survives restarts, works across isolates). Pending links expire
  after 10 minutes, one-time codes after 2 minutes, and each code is single use.
- Objects are content-addressed (`sha256` of ciphertext) and scoped per account, so one
  account can never read another's blob even with a guessed id.
- The vault salt is immutable after the first manifest push; a mismatch returns `409`.
- The worker never logs tokens, passwords, manifest bodies, or object bytes.
