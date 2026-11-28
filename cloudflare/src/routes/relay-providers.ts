import { HTTPException } from "hono/http-exception";
import type { Env } from "../types";

/**
 * OAuth relay for providers that reject custom redirect schemes (Google).
 *
 * State is kept in D1 rather than memory so the flow survives Worker restarts and works
 * across isolates. Pending links live 10 minutes, one-time codes 2 minutes.
 */

const PENDING_TTL_MS = 10 * 60 * 1000;
const REDEEM_TTL_MS = 2 * 60 * 1000;

export interface ProviderDef {
  id: string;
  authorize: string;
  token: string;
  scopes: string[];
  issuer: string;
  jwks: string;
  clientId?: string;
  clientSecret?: string;
  basicAuth?: boolean;
  extra?: Record<string, string>;
}

/** The built-in endpoints and scopes for every provider we know how to talk to. */
export function providerTemplate(env: Env, id: string): ProviderDef | null {
  const tenant = env.MICROSOFT_TENANT ?? "common";
  const all: ProviderDef[] = [
    {
      id: "google",
      authorize: "https://accounts.google.com/o/oauth2/v2/auth",
      token: "https://oauth2.googleapis.com/token",
      scopes: ["openid", "email", "profile"],
      issuer: "https://accounts.google.com",
      jwks: "https://www.googleapis.com/oauth2/v3/certs",
      clientId: env.GOOGLE_CLIENT_ID,
      clientSecret: env.GOOGLE_CLIENT_SECRET,
      extra: { prompt: "select_account" },
    },
    {
      id: "microsoft",
      authorize: `https://login.microsoftonline.com/${tenant}/oauth2/v2.0/authorize`,
      token: `https://login.microsoftonline.com/${tenant}/oauth2/v2.0/token`,
      scopes: ["openid", "email", "profile"],
      issuer: tenant === "common" ? "https://login.microsoftonline.com/common/v2.0" : `https://login.microsoftonline.com/${tenant}/v2.0`,
      jwks: `https://login.microsoftonline.com/${tenant}/discovery/v2.0/keys`,
      clientId: env.MICROSOFT_CLIENT_ID,
      clientSecret: env.MICROSOFT_CLIENT_SECRET,
    },
    {
      id: "discord",
      authorize: "https://discord.com/api/oauth2/authorize",
      token: "https://discord.com/api/oauth2/token",
      scopes: ["identify", "email"],
      issuer: "",
      jwks: "",
      clientId: env.DISCORD_CLIENT_ID,
      clientSecret: env.DISCORD_CLIENT_SECRET,
    },
    {
      id: "telegram",
      authorize: "https://oauth.telegram.org/auth",
      token: "https://oauth.telegram.org/token",
      scopes: ["openid", "profile"],
      issuer: "https://oauth.telegram.org",
      jwks: "https://oauth.telegram.org/.well-known/jwks.json",
      clientId: env.TELEGRAM_CLIENT_ID,
      clientSecret: env.TELEGRAM_CLIENT_SECRET,
      basicAuth: true,
    },
  ];
  return all.find((p) => p.id === id.toLowerCase()) ?? null;
}

/**
 * A provider is usable only when both halves of a client credential exist. The
 * dashboard (D1, encrypted) wins over the environment so an operator can rotate or
 * enable a provider without a deploy.
 */
export function providerFor(
  env: Env,
  id: string,
  stored?: { clientId: string; clientSecret: string } | null,
): ProviderDef | null {
  const template = providerTemplate(env, id);
  if (!template) return null;
  const clientId = (stored?.clientId || template.clientId || "").trim();
  const clientSecret = (stored?.clientSecret || template.clientSecret || "").trim();
  if (!clientId || !clientSecret) return null;
  return { ...template, clientId, clientSecret };
}

/** Loads every dashboard-configured client, decrypting its secret. */
export async function storedProviders(
  env: Env,
  decrypt: (value: string) => Promise<Record<string, string>>,
): Promise<Map<string, { clientId: string; clientSecret: string }>> {
  const rows = await env.DB.prepare(
    "SELECT id, client_id, client_secret, is_active FROM oauth_providers",
  ).all<{ id: string; client_id: string; client_secret: string; is_active: number }>();
  const out = new Map<string, { clientId: string; clientSecret: string }>();
  for (const row of rows.results) {
    if (row.is_active !== 1) continue;
    try {
      const secrets = await decrypt(row.client_secret);
      const clientSecret = secrets.clientSecret ?? "";
      if (clientSecret) out.set(row.id, { clientId: row.client_id, clientSecret });
    } catch {
      // A row whose key no longer decrypts must not disable the env-configured ones.
    }
  }
  return out;
}

export function relayCallbackUri(env: Env): string {
  return `${String(env.PUBLIC_URL ?? "").replace(/\/$/, "")}/auth/relay/callback`;
}

/** Native apps may use either the custom scheme or an ephemeral loopback listener (RFC 8252). */
const LOOPBACK_REDIRECT = /^http:\/\/(127\.0\.0\.1|localhost|\[::1\]):(\d{2,5})\/auth\/callback$/;

export function isAllowedAppRedirect(uri: string): boolean {
  if (uri === "delifyfiles://auth/callback") return true;
  const match = LOOPBACK_REDIRECT.exec(uri);
  if (!match) return false;
  const port = Number(match[2]);
  return port >= 1024 && port <= 65535;
}

export function assertRedirect(uri: string): void {
  if (!isAllowedAppRedirect(uri)) throw new HTTPException(400, { message: "invalid_redirect_uri" });
}

export { PENDING_TTL_MS, REDEEM_TTL_MS };
