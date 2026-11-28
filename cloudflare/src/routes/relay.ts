import { HTTPException } from "hono/http-exception";
import { randomToken, sha256Base64Url, signToken, verifyToken } from "../crypto";
import { intEnv, nowMs, type Env, type UserRow } from "../types";
import { userDto, type App } from "../session";
import { readJson, str } from "../http";
import {
  PENDING_TTL_MS,
  REDEEM_TTL_MS,
  assertRedirect,
  providerFor,
  relayCallbackUri,
  storedProviders,
  type ProviderDef,
} from "./relay-providers";
import { decryptSecrets } from "../payments/secrets";

/**
 * Server-side OAuth relay.
 *
 * Google only accepts `https://` redirect URIs, so the app cannot receive the code
 * directly. The relay completes PKCE + code exchange and hands the app a one-time code.
 * The zero-knowledge property is untouched: this only mints the account JWT.
 */
export function registerRelayRoutes(app: App) {
  app.post("/auth/relay/start", async (c) => {
    const body = await readJson(c.req.raw);
    const id = str(body, "provider").toLowerCase();
    const stored = await storedProviders(c.env, (value) => decryptSecrets(c.env, value));
    const provider = providerFor(c.env, id, stored.get(id) ?? null);
    if (!provider) throw new HTTPException(404, { message: "provider_not_configured" });
    const appRedirect = str(body, "appRedirect");
    assertRedirect(appRedirect);

    const state = randomToken();
    const verifier = randomToken();
    const challenge = await sha256Base64Url(verifier);
    const requestedScope = str(body, "scope").trim();
    const scope = requestedScope || provider.scopes.join(" ");
    const now = nowMs();

    await c.env.DB.prepare(
      `INSERT INTO config (key, value, updated_at) VALUES (?, ?, ?)`,
    )
      .bind(
        `relay:${state}`,
        JSON.stringify({
          provider: provider.id,
          verifier,
          deviceName: str(body, "deviceName", "DeFiles").slice(0, 100),
          appRedirect,
          scope,
          expiresAt: now + PENDING_TTL_MS,
        }),
        now,
      )
      .run();

    const url = new URL(provider.authorize);
    url.searchParams.set("response_type", "code");
    url.searchParams.set("client_id", provider.clientId ?? "");
    url.searchParams.set("redirect_uri", relayCallbackUri(c.env));
    url.searchParams.set("scope", scope);
    url.searchParams.set("state", state);
    url.searchParams.set("code_challenge", challenge);
    url.searchParams.set("code_challenge_method", "S256");
    for (const [key, value] of Object.entries(provider.extra ?? {})) url.searchParams.set(key, value);

    return c.json({ state, url: url.toString() });
  });

  app.get("/auth/relay/callback", async (c) => {
    const state = c.req.query("state") ?? "";
    const code = c.req.query("code") ?? "";
    const error = c.req.query("error");
    const link = state ? await takePending(c.env, state) : null;

    if (!link) return page("Phiên đăng nhập đã hết hạn", "Hãy quay lại ứng dụng DeFiles và thử lại.", 410);
    if (error || !code) return page("Đăng nhập bị huỷ", "Hãy quay lại ứng dụng DeFiles và thử lại.", 400);

    const stored = await storedProviders(c.env, (value) => decryptSecrets(c.env, value));
    const provider = providerFor(c.env, link.provider, stored.get(link.provider) ?? null);
    if (!provider) return page("Không đăng nhập được", "Nhà cung cấp chưa được cấu hình.", 401);

    try {
      const identity = await exchange(provider, c.env, code, link.verifier);
      const user = await upsertUser(c.env, identity);
      const token = await signToken(user.id, c.env.JWT_SECRET, intEnv(c.env.TOKEN_TTL_SECONDS, 2592000));
      const oneTime = randomToken();
      await c.env.DB.prepare("INSERT INTO config (key, value, updated_at) VALUES (?, ?, ?)")
        .bind(
          `redeem:${oneTime}`,
          JSON.stringify({ token, expiresAt: nowMs() + REDEEM_TTL_MS }),
          nowMs(),
        )
        .run();
      const location = new URL(link.appRedirect);
      location.searchParams.set("code", oneTime);
      location.searchParams.set("state", state);
      return c.redirect(location.toString(), 302);
    } catch (e) {
      console.warn("relay exchange failed", e instanceof Error ? e.message : "unknown");
      return page("Không đăng nhập được", "Hãy quay lại ứng dụng DeFiles và thử lại.", 401);
    }
  });

  app.post("/auth/relay/redeem", async (c) => {
    const body = await readJson(c.req.raw);
    const code = str(body, "code");
    if (!code) throw new HTTPException(401, { message: "relay_code_invalid" });
    const row = await c.env.DB.prepare("SELECT value FROM config WHERE key = ?").bind(`redeem:${code}`).first<{
      value: string;
    }>();
    await c.env.DB.prepare("DELETE FROM config WHERE key = ?").bind(`redeem:${code}`).run();
    if (!row) throw new HTTPException(401, { message: "relay_code_invalid" });
    const stored = JSON.parse(row.value) as { token: string; expiresAt: number };
    if (stored.expiresAt < nowMs()) throw new HTTPException(401, { message: "relay_code_expired" });
    const userId = await verifyToken(stored.token, c.env.JWT_SECRET);
    if (!userId) throw new HTTPException(401, { message: "relay_code_invalid" });
    const user: UserRow | null = await c.env.DB.prepare("SELECT * FROM users WHERE id = ?").bind(userId).first<UserRow>();
    if (!user) throw new HTTPException(401, { message: "relay_code_invalid" });
    return c.json({ token: stored.token, user: userDto(user, c.env) });
  });

  app.get("/auth/relay/finish", (c) =>
    page("Đăng nhập thành công", "Quay lại ứng dụng DeFiles để tiếp tục.", 200),
  );
}

interface PendingLink {
  provider: string;
  verifier: string;
  deviceName: string;
  appRedirect: string;
  scope: string;
  expiresAt: number;
}

async function takePending(env: Env, state: string): Promise<PendingLink | null> {
  const row = await env.DB.prepare("SELECT value FROM config WHERE key = ?").bind(`relay:${state}`).first<{
    value: string;
  }>();
  await env.DB.prepare("DELETE FROM config WHERE key = ?").bind(`relay:${state}`).run();
  if (!row) return null;
  const link = JSON.parse(row.value) as PendingLink;
  if (link.expiresAt < nowMs()) return null;
  return link;
}

interface Identity {
  provider: string;
  providerUserId: string;
  email: string | null;
  emailVerified: boolean;
  displayName: string | null;
}

async function exchange(
  provider: ProviderDef,
  env: Env,
  code: string,
  verifier: string,
): Promise<Identity> {
  const form = new URLSearchParams({
    grant_type: "authorization_code",
    code,
    redirect_uri: relayCallbackUri(env),
    code_verifier: verifier,
  });
  const headers: Record<string, string> = { "Content-Type": "application/x-www-form-urlencoded" };
  if (provider.basicAuth) {
    headers.Authorization = `Basic ${btoa(`${provider.clientId}:${provider.clientSecret}`)}`;
  } else {
    form.set("client_id", provider.clientId ?? "");
    form.set("client_secret", provider.clientSecret ?? "");
  }
  const response = await fetch(provider.token, { method: "POST", headers, body: form });
  if (!response.ok) throw new Error(`token endpoint ${response.status}`);
  const tokens = (await response.json()) as { id_token?: string; access_token?: string };

  if (provider.id === "discord") {
    const profileResponse = await fetch("https://discord.com/api/users/@me", {
      headers: { Authorization: `Bearer ${tokens.access_token ?? ""}` },
    });
    if (!profileResponse.ok) throw new Error("discord profile failed");
    const profile = (await profileResponse.json()) as {
      id: string;
      username?: string;
      global_name?: string;
      email?: string;
      verified?: boolean;
    };
    return {
      provider: "discord",
      providerUserId: profile.id,
      email: profile.email ?? null,
      emailVerified: profile.verified === true,
      displayName: profile.global_name ?? profile.username ?? profile.email ?? null,
    };
  }

  if (!tokens.id_token) throw new Error("missing id_token");
  const claims = await verifyIdToken(provider, tokens.id_token);
  const verified =
    provider.id === "microsoft" ? (claims.email_verified ?? Boolean(claims.email)) : claims.email_verified === true;
  return {
    provider: provider.id,
    providerUserId: String(claims.sub ?? ""),
    email: typeof claims.email === "string" ? claims.email : null,
    emailVerified: verified === true,
    displayName:
      (typeof claims.name === "string" && claims.name) ||
      (typeof claims.preferred_username === "string" && claims.preferred_username) ||
      null,
  };
}

interface IdTokenClaims {
  sub?: string;
  email?: string;
  email_verified?: boolean;
  name?: string;
  preferred_username?: string;
  iss?: string;
  aud?: string;
  exp?: number;
}

async function verifyIdToken(provider: ProviderDef, idToken: string): Promise<IdTokenClaims> {
  const parts = idToken.split(".");
  if (parts.length !== 3) throw new Error("malformed id_token");
  const [headerPart, payloadPart, signaturePart] = parts as [string, string, string];
  const header = JSON.parse(atob(headerPart.replaceAll("-", "+").replaceAll("_", "/"))) as {
    kid?: string;
    alg?: string;
  };
  const payload = JSON.parse(atob(payloadPart.replaceAll("-", "+").replaceAll("_", "/"))) as IdTokenClaims;

  if (payload.iss !== provider.issuer) throw new Error("issuer mismatch");
  const audiences = Array.isArray(payload.aud) ? payload.aud : [payload.aud];
  if (!audiences.includes(provider.clientId)) throw new Error("audience mismatch");
  if (!payload.exp || payload.exp * 1000 < nowMs() - 60_000) throw new Error("token expired");

  const jwksResponse = await fetch(provider.jwks, { cf: { cacheTtl: 3600 } } as RequestInit);
  if (!jwksResponse.ok) throw new Error("jwks fetch failed");
  const jwks = (await jwksResponse.json()) as { keys: JsonWebKey[] };
  const jwk = jwks.keys.find((k) => (k as JsonWebKey & { kid?: string }).kid === header.kid) ?? jwks.keys[0];
  if (!jwk) throw new Error("no matching jwk");

  const algorithm = header.alg === "ES256" ? { name: "ECDSA", namedCurve: "P-256", hash: "SHA-256" } : { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" };
  const key = await crypto.subtle.importKey("jwk", jwk, algorithm, false, ["verify"]);
  const signature =
    header.alg === "ES256"
      ? rawEcdsaSignature(signaturePart)
      : Uint8Array.from(atob(signaturePart.replaceAll("-", "+").replaceAll("_", "/")), (ch) => ch.charCodeAt(0));
  const valid = await crypto.subtle.verify(
    algorithm,
    key,
    signature,
    new TextEncoder().encode(`${headerPart}.${payloadPart}`),
  );
  if (!valid) throw new Error("signature invalid");
  return payload;
}

/** JWT ES256 signatures are raw r||s; Web Crypto expects the same for P-256. */
function rawEcdsaSignature(part: string): Uint8Array {
  const padded = part.replaceAll("-", "+").replaceAll("_", "/");
  const binary = atob(padded + "=".repeat((4 - (padded.length % 4)) % 4));
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
  return bytes;
}

async function upsertUser(env: Env, identity: Identity): Promise<UserRow> {
  const existingIdentity = await env.DB.prepare(
    "SELECT user_id FROM identities WHERE provider = ? AND provider_user_id = ?",
  )
    .bind(identity.provider, identity.providerUserId)
    .first<{ user_id: string }>();
  if (existingIdentity) {
    const user = await env.DB.prepare("SELECT * FROM users WHERE id = ?")
      .bind(existingIdentity.user_id)
      .first<UserRow>();
    if (user) return user;
  }

  const now = nowMs();
  const email = identity.emailVerified && identity.email ? identity.email.trim().toLowerCase() : null;
  if (email) {
    const linked = await env.DB.prepare("SELECT * FROM users WHERE email = ?").bind(email).first<UserRow>();
    if (linked) {
      await env.DB.prepare(
        "INSERT OR REPLACE INTO identities (provider, provider_user_id, user_id, email, created_at) VALUES (?, ?, ?, ?, ?)",
      )
        .bind(identity.provider, identity.providerUserId, linked.id, email, now)
        .run();
      if (!linked.display_name && identity.displayName) {
        await env.DB.prepare("UPDATE users SET display_name = ? WHERE id = ?")
          .bind(identity.displayName.slice(0, 200), linked.id)
          .run();
      }
      return linked;
    }
  }

  const id = crypto.randomUUID();
  const finalEmail = email ?? `${identity.provider}-${identity.providerUserId}@oauth.defiles.invalid`;
  await env.DB.prepare(
    `INSERT INTO users (id, email, password_hash, display_name, created_at, updated_at, plan, quota_bytes)
     VALUES (?, ?, NULL, ?, ?, ?, 'free', ?)`,
  )
    .bind(
      id,
      finalEmail,
      identity.displayName?.slice(0, 200) ?? null,
      now,
      now,
      intEnv(env.FREE_QUOTA_BYTES, 50 * 1024 * 1024),
    )
    .run();
  await env.DB.prepare(
    "INSERT INTO identities (provider, provider_user_id, user_id, email, created_at) VALUES (?, ?, ?, ?, ?)",
  )
    .bind(identity.provider, identity.providerUserId, id, email, now)
    .run();
  const created = await env.DB.prepare("SELECT * FROM users WHERE id = ?").bind(id).first<UserRow>();
  if (!created) throw new HTTPException(500, { message: "internal_error" });
  return created;
}

function page(title: string, body: string, status: number): Response {
  const html = `<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>${title}</title><body style="font-family:system-ui;padding:28px;line-height:1.5">
<h2 style="margin:0 0 8px">${title}</h2><p style="margin:0;color:#666">${body}</p>`;
  return new Response(html, { status, headers: { "Content-Type": "text/html; charset=utf-8" } });
}
