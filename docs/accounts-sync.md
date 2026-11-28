# Accounts, sync, and zero-knowledge encryption

DeFiles syncs an encrypted vault (folder tree + file blobs) between devices.
The sync server never receives the vault passphrase, plaintext file names, or plaintext bytes.

## Threat model / guarantees

- Login proves **who** you are. The vault passphrase proves **what you can read**.
- The server stores only ciphertext. Losing the passphrase means the vault cannot be
  decrypted by anyone — there is no recovery code and no server-side key escrow.
- Auth credentials (Google/Outlook/Discord/Telegram OIDC, email+password) are separate
  from the vault passphrase. Signing in does not decrypt anything.
- Transport must be HTTPS in production.

## Client key derivation

```
vaultKey   = PBKDF2-HMAC-SHA256(passphrase, vaultSalt, 210_000, 32 bytes)
manifest   = AES-256-GCM(vaultKey, manifestNonce, JSON)
object     = EncFile format (chunked AES-256-GCM) with a per-file random salt
```

`vaultSalt` is random on first setup and stored in the account metadata
(`GET /sync/state` returns it; it is not secret). Objects are content-addressed by
SHA-256 of the **ciphertext**, so object IDs do not reveal plaintext hashes.

Encrypted manifest JSON (plaintext before encryption):

```json
{
  "version": 1,
  "updatedAt": 1730000000000,
  "nodes": [
    {
      "id": "uuid",
      "parentId": "uuid-or-null",
      "name": "string",
      "kind": "folder|file",
      "size": 123,
      "mime": "image/jpeg",
      "objectId": "sha256-hex",
      "storage": "sync|s3|webdav|telegram|local",
      "encrypted": true,
      "createdAt": 0,
      "updatedAt": 0,
      "deletedAt": null
    }
  ]
}
```

Deleted nodes stay in the manifest as tombstones until a future compaction.

## HTTP API

Base URL is configured per client (`SYNC_BASE_URL`), default
`http://127.0.0.1:8787` for development.

All authenticated requests use `Authorization: Bearer <jwt>`.

### Auth

| Method | Path | Body | Result |
|---|---|---|---|
| POST | `/auth/register` | `{email,password,deviceName}` | `{token,user}` |
| POST | `/auth/login` | `{email,password,deviceName}` | `{token,user}` |
| GET | `/auth/providers` | – | `{providers:[{id,displayName,clientId,authorizationEndpoint,scopes,redirectUris,extraParams}]}` |
| POST | `/auth/oauth/{provider}` | `{code,codeVerifier,redirectUri,deviceName}` | `{token,user}` |
| GET | `/auth/me` | – | `{user}` |

`provider` is one of `google`, `microsoft`, `discord`, `telegram`.
A provider without configured client ID/secret is omitted from `/auth/providers`.

Client flow for every OAuth provider:

1. Generate `codeVerifier` (43–128 chars) and `codeChallenge=S256(verifier)`.
2. Open system browser:
   `authorizationEndpoint?response_type=code&client_id=...&redirect_uri=...&scope=...&state=...&code_challenge=...&code_challenge_method=S256`
3. Receive `code` on the registered redirect URI (`delifyfiles://auth/callback`, or
   `http://127.0.0.1:<port>/auth/callback` on desktop). Loopback redirects to
   `127.0.0.1`/`localhost` with path `/auth/callback` are allowed with any port.
4. POST the code + verifier to `/auth/oauth/{provider}`. The server exchanges the code,
   validates the ID token / userinfo, and returns a Delify JWT.

Telegram uses the same OIDC flow (`https://oauth.telegram.org/auth`). Create the
client in BotFather → Login Widget; register the redirect URIs there.

### OAuth relay (providers that reject app schemes)

Google (and others) only accept `https://` redirect URIs, so clients use a server-side
relay instead of direct PKCE. This does not change the zero-knowledge model: the relay
only mints the account JWT, never touches the vault passphrase.

| Step | Call |
|---|---|
| 1 | `POST /auth/relay/start` `{provider,deviceName,appRedirect,scope?}` → `{state,url}` |
| 2 | Open `url` in the system browser; provider redirects to `…/auth/relay/callback` |
| 3 | Server 302s to `appRedirect?code=<one-time>&state=<state>` |
| 4 | `POST /auth/relay/redeem` `{code}` → `{token,user}` |

Rules: `appRedirect` must be allowlisted (`delifyfiles://auth/callback` or a registered
URI); the one-time code is single use and expires in 2 minutes; pending links expire after
10 minutes; a forged or reused `state` cannot mint a token. The relay verifies the
provider ID token exactly as the direct flow does.

### Sync

| Method | Path | Headers | Result |
|---|---|---|---|
| GET | `/sync/state` | – | `{revision,vaultSalt,updatedAt,quotaBytes,usedBytes}` |
| GET | `/sync/manifest` | – | ciphertext bytes (octet-stream), `ETag: "<revision>"` |
| PUT | `/sync/manifest` | `If-Match: "<revision>"`, `X-Vault-Salt: <base64>` | `{revision}` |
| GET | `/sync/objects/{id}` | – | ciphertext bytes |
| PUT | `/sync/objects/{id}` | `Content-Type: application/octet-stream` | `{id,size}` |

- `id` must match `^[a-f0-9]{64}$` and equal `sha256(body)`; uploads are immutable.
- `PUT /sync/manifest` with a stale `If-Match` returns `409` with `{revision}` so the
  client can pull, merge, and retry. First push uses `If-Match: "0"`.
- `vaultSalt` is fixed for the account after the first push.
- Quota is enforced per account; exceeding it returns `413`.

## Server configuration

| Env | Required | Meaning |
|---|---|---|
| `SYNC_JWT_SECRET` | yes | HS256 secret, ≥32 chars |
| `SYNC_DATA_DIR` | yes | SQLite DB + object files |
| `SYNC_PUBLIC_URL` | prod | Public base URL |
| `SYNC_QUOTA_BYTES` | no | Default 2147483648 |
| `GOOGLE_CLIENT_ID` / `GOOGLE_CLIENT_SECRET` | no | Google OIDC |
| `MICROSOFT_CLIENT_ID` / `MICROSOFT_CLIENT_SECRET` / `MICROSOFT_TENANT` | no | Microsoft identity (default tenant `common`) |
| `DISCORD_CLIENT_ID` / `DISCORD_CLIENT_SECRET` | no | Discord OAuth2 |
| `TELEGRAM_CLIENT_ID` / `TELEGRAM_CLIENT_SECRET` | no | Telegram OIDC (BotFather) |
| `OAUTH_REDIRECT_URIS` | no | Comma-separated allowlist |

## Client integration order

1. Login screen (email/password + enabled providers).
2. Vault setup/unlock (passphrase; never sent to the server).
3. Pull manifest → decrypt → merge with local state → push with `If-Match`.
4. Upload changed file blobs first, then manifest.
