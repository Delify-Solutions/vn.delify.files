# OAuth provider setup

> Quick enable/disable checklist: [`login-methods.md`](login-methods.md).

All providers use Authorization Code + PKCE (S256) and are exchanged server-side.
Configure only the providers you want; `/auth/providers` hides the rest and the
login screen only renders enabled providers.

Redirect URIs used by the clients:

| Platform | Redirect URI |
|---|---|
| Android / iOS | `delifyfiles://auth/callback` |
| Desktop / CLI | `http://127.0.0.1:<port>/auth/callback` (ephemeral port) |
| Web/dev fallback | `http://127.0.0.1:8787/auth/callback` |

Register the **HTTPS relay callback** as the primary redirect URI:

```
https://<your-sync-host>/auth/relay/callback
```

Google (and some others) refuse custom schemes such as `delifyfiles://`, so the app asks
the sync server to run the code exchange and then hands the app a one-time code on
`delifyfiles://auth/callback`. That is why `SYNC_PUBLIC_URL` must be the public HTTPS URL
of the server, and why the provider console needs the relay path, not the app scheme.
Loopback redirects are accepted by the DeFiles server for any port on
`127.0.0.1`/`localhost` with path `/auth/callback`.

## Google

1. <https://console.cloud.google.com/apis/credentials> → Create credentials → OAuth client ID.
2. Type: **Web application** (server exchanges the code, so a web client is correct).
3. Authorized redirect URIs: `delifyfiles://auth/callback` if accepted, otherwise the
   HTTPS callback you deploy (e.g. `https://delify.vn/auth/callback`).
4. Env: `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET`.

Scopes: `openid email profile`.

## Microsoft / Outlook

1. <https://entra.microsoft.com> → App registrations → New registration.
2. Supported account types: multitenant (personal Microsoft accounts + work/school).
3. Redirect URI: **Web** → `https://<your-sync-host>/auth/relay/callback`; add
   `http://127.0.0.1:8787/auth/relay/callback` for local testing.
4. Certificates & secrets → New client secret.
5. Env: `MICROSOFT_CLIENT_ID`, `MICROSOFT_CLIENT_SECRET`,
   optional `MICROSOFT_TENANT` (default `common`).

Scopes: `openid email profile`.

## Discord

1. <https://discord.com/developers/applications> → New Application → OAuth2.
2. Add redirect: `https://<your-sync-host>/auth/relay/callback`.
3. Copy Client ID and Client Secret.
4. Env: `DISCORD_CLIENT_ID`, `DISCORD_CLIENT_SECRET`.

Scopes: `identify email`.

## Telegram (OIDC)

1. Create a bot with [@BotFather](https://t.me/botfather).
2. BotFather → your bot → **Login Widget** → add Allowed URLs including
   `https://<your-sync-host>/auth/relay/callback`.
3. BotFather shows the **Client ID** and **Client Secret** for the Login Widget.
4. Env: `TELEGRAM_CLIENT_ID`, `TELEGRAM_CLIENT_SECRET`.

Scopes: `openid profile`. Token exchange uses HTTP Basic with
`base64(client_id:client_secret)`; ID tokens are verified against
`https://oauth.telegram.org/.well-known/jwks.json`.

## Server

```bash
export SYNC_JWT_SECRET="$(openssl rand -base64 48)"
export SYNC_DATA_DIR="$HOME/.delify-files-sync"
export SYNC_PUBLIC_URL="https://sync.delify.vn"
./gradlew :server:run
```

Provider credentials are server-side only. Mobile/desktop clients receive the public
client ID and authorization endpoint from `GET /auth/providers`; they never hold a
client secret.

## Account linking

A provider identity is linked to an existing account only when the provider reports a
**verified** email that matches. Otherwise a separate account is created. There is no
way to attach a vault passphrase to a different account after the vault exists.
