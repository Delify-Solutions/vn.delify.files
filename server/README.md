# DeFiles sync server

Self-hostable authentication and encrypted-vault sync service for DeFiles.
The server stores only ciphertext: it never sees the vault passphrase, plaintext file
names, or plaintext bytes. It implements the contract in
[`../docs/accounts-sync.md`](../docs/accounts-sync.md).

## Requirements

- JDK 21
- Gradle 8.7 (use the repository's `./gradlew`)
- A writable data directory

## Configuration

Configuration is read from the environment. `SYNC_JWT_SECRET` and `SYNC_DATA_DIR`
are required; the process refuses to start if `SYNC_JWT_SECRET` is missing or
shorter than 32 characters.

| Env | Required | Default | Meaning |
|---|---|---|---|
| `SYNC_JWT_SECRET` | yes | – | HS256 secret, at least 32 characters. Use a random value. |
| `SYNC_DATA_DIR` | yes | – | Directory for `delify.db`, `objects/` and `tmp/`. |
| `PORT` | no | `8787` | HTTP listen port. |
| `SYNC_HOST` | no | `0.0.0.0` | HTTP listen address. |
| `SYNC_PUBLIC_URL` | prod | – | Public base URL behind your TLS reverse proxy. |
| `SYNC_QUOTA_BYTES` | no | `2147483648` (2 GiB) | Per-account quota. |
| `OAUTH_REDIRECT_URIS` | no | `delifyfiles://auth/callback,http://127.0.0.1:8787/auth/callback` | Comma-separated static redirect allowlist. |
| `GOOGLE_CLIENT_ID` / `GOOGLE_CLIENT_SECRET` | no | – | Google OIDC. |
| `MICROSOFT_CLIENT_ID` / `MICROSOFT_CLIENT_SECRET` | no | – | Microsoft identity platform OIDC. |
| `MICROSOFT_TENANT` | no | `common` | Microsoft tenant (`common`, `organizations`, `consumers`, tenant id/domain). |
| `DISCORD_CLIENT_ID` / `DISCORD_CLIENT_SECRET` | no | – | Discord OAuth2. |
| `TELEGRAM_CLIENT_ID` / `TELEGRAM_CLIENT_SECRET` | no | – | Telegram OIDC client (BotFather → Login Widget). |

See [`.env.example`](.env.example) for a copy-paste template. Provider credentials
are only considered configured when both the client ID and secret are non-empty.
Out of the box **all four providers are disabled**; configure the corresponding
`*_CLIENT_ID` and `*_CLIENT_SECRET` variables to enable one.
Unconfigured providers are omitted from `GET /auth/providers` and reject
`POST /auth/oauth/{provider}` with `404`.

### OAuth setup notes

- **Google** – create a Web application OAuth client. Redirect URIs must include
  `delifyfiles://auth/callback` and/or the loopback callback used by the client.
  Scopes: `openid email profile`. ID tokens are verified against Google JWKS
  (`iss`, `aud`, `exp`, RSA signature).
- **Microsoft** – register an app in Entra ID. Scopes: `openid email profile`.
  ID tokens are verified against
  `https://login.microsoftonline.com/{tenant}/discovery/v2.0/keys`. Works with
  `common` (multi-tenant) or a specific tenant. `MICROSOFT_TENANT` is validated to
  contain only letters, digits, `.`, `_` and `-`.
- **Discord** – create an OAuth2 app with scopes `identify email`. The server calls
  `GET https://discord.com/api/users/@me` with the access token.
- **Telegram** – create a client in BotFather → Login Widget. The server uses
  `https://oauth.telegram.org/auth` with scopes `openid profile`, exchanges the
  code at `https://oauth.telegram.org/token` using HTTP Basic
  `client_id:client_secret`, and validates the ID token issuer
  `https://oauth.telegram.org`.

### Redirect URI policy

The static allowlist is authoritative for custom schemes such as
`delifyfiles://auth/callback`. In addition, desktop and CLI clients may start an
ephemeral loopback listener, so the server always accepts:

```
http://127.0.0.1:<any-port>/auth/callback
http://localhost:<any-port>/auth/callback
```

Only `http`, only the exact hosts `127.0.0.1` and `localhost`, only path
`/auth/callback`, and no query, fragment, or userinfo. Other hosts and schemes must
be listed in `OAUTH_REDIRECT_URIS`.

## Run locally

```bash
export SYNC_JWT_SECRET="$(openssl rand -hex 32)"
export SYNC_DATA_DIR="$PWD/.data"
JAVA_HOME=/opt/homebrew/opt/openjdk@21 ./gradlew --no-daemon :server:run
```

Or build a distribution:

```bash
JAVA_HOME=/opt/homebrew/opt/openjdk@21 ./gradlew --no-daemon :server:installDist
SYNC_JWT_SECRET=... SYNC_DATA_DIR=... server/build/install/server/bin/server
```

The server creates `SYNC_DATA_DIR`, `SYNC_DATA_DIR/objects`, and
`SYNC_DATA_DIR/tmp` on startup. SQLite uses WAL mode. Blobs live at
`objects/<first-two-hex>/<sha256>` and are written via a temp file plus atomic move.

## Docker

Build from the repository root (the server module relies on the root Gradle
configuration):

```bash
docker build -f server/Dockerfile -t delify-files-server .
docker run --rm -p 8787:8787 \
  -e SYNC_JWT_SECRET="$(openssl rand -hex 32)" \
  -v delify-data:/data \
  delify-files-server
```

The image runs as a non-root user, listens on `8787`, and stores data in `/data`.
Put it behind an HTTPS reverse proxy in production; the server speaks plain HTTP.

## API

All authenticated requests use `Authorization: Bearer <jwt>`. JWTs are HS256,
valid for 30 days, with `sub` set to the user id.

### Auth

| Method | Path | Body | Result |
|---|---|---|---|
| POST | `/auth/register` | `{email,password,deviceName}` | `{token,user}` |
| POST | `/auth/login` | `{email,password,deviceName}` | `{token,user}` |
| GET | `/auth/providers` | – | `{providers:[...]}` |
| POST | `/auth/oauth/{provider}` | `{code,codeVerifier,redirectUri,deviceName}` | `{token,user}` |
| GET | `/auth/me` | – | `{user}` |

Emails are trimmed and lower-cased. Passwords are hashed with BCrypt cost 12 and
must be at least 8 characters. Login failures always return the same generic
`401 {"error":"invalid_credentials"}`. OAuth identities are keyed by
`(provider, provider_user_id)`; an identity is linked to an existing account only
when the provider reports the email as verified and it matches. Otherwise a new
account is created (with a reserved `@oauth.delify.invalid` address when the
provider exposes no verified email).

### OAuth relay (Google and other custom-scheme-hostile providers)

Google only accepts `https://` redirect URIs, so the app cannot receive the authorization
code directly. The relay does the exchange server-side:

| Method | Path | Purpose |
|---|---|---|
| POST | `/auth/relay/start` | `{provider,deviceName,appRedirect,scope?}` → `{state,url}`; register `…/auth/relay/callback` in the provider console |
| GET | `/auth/relay/callback` | Provider redirect; exchanges the code, then 302s to `appRedirect?code=<one-time>&state=<state>` |
| POST | `/auth/relay/redeem` | `{code}` → `{token}`; the one-time code is valid for 2 minutes and single use |

The relay owns its own PKCE pair, so the app never contacts the provider. Pending links
expire after 10 minutes. The relay keeps state in memory: a multi-instance deployment
needs sticky routing or a shared store.

`SYNC_PUBLIC_URL` must be the public HTTPS base URL, otherwise the relay callback URI
points at localhost and providers will reject it.

### Sync

| Method | Path | Headers | Result |
|---|---|---|---|
| GET | `/sync/state` | – | `{revision,vaultSalt,updatedAt,quotaBytes,usedBytes}` |
| GET | `/sync/manifest` | – | ciphertext bytes, `ETag: "<revision>"` |
| PUT | `/sync/manifest` | `If-Match: "<revision>"`, `X-Vault-Salt: <base64>` | `{revision}` |
| GET | `/sync/objects/{id}` | – | ciphertext bytes |
| PUT | `/sync/objects/{id}` | `Content-Type: application/octet-stream` | `{id,size}` |

- Object ids must be 64 lowercase hex characters and equal `sha256(body)`.
- Manifest pushes use optimistic concurrency. A stale `If-Match` returns
  `409 {"revision":<current>}`. The first push uses `If-Match: "0"`.
- `vaultSalt` becomes immutable after the first successful push. A different salt
  returns `409 {"error":"vault_salt_mismatch","revision":<current>}`.
- The manifest body is limited to 32 MiB, JSON request bodies to 64 KiB, and object
  uploads are bounded by the account quota. Quota failures return `413`.
- `GET /sync/manifest` returns `404` until the first push.
- `GET /health` returns `{"status":"ok"}` for load balancer checks.

## Security notes

- Tokens, passwords, client secrets, and manifest/object bodies are never logged.
  Call logging records only method, path, and status.
- Only ciphertext is stored. `vaultSalt` is public metadata, not a secret.
- The server does not recover vault passphrases and performs no key escrow.
- Run behind HTTPS. Terminate TLS at a reverse proxy and forward to `127.0.0.1`.
- OAuth ID tokens are validated with the provider's JWKS (RSA signature, `iss`,
  `aud`, `exp`); Discord uses a bearer call to `/users/@me`.
- Object access is scoped per account even though blobs are content-addressed.

## Tests

```bash
JAVA_HOME=/opt/homebrew/opt/openjdk@21 ./gradlew --no-daemon :server:test
```

The suite covers registration/login, generic bad-password responses, required
authentication, default sync state, manifest revision conflicts and immutable salt,
object hash verification, quota enforcement, account-scoped object access, provider
omission when unconfigured, provider listing without secrets, and the redirect URI
allowlist (including ephemeral loopback callbacks).
