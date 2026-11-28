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

export function providerFor(env: Env, id: string): ProviderDef | null {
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
  const found = all.find((p) => p.id === id.toLowerCase()) ?? null;
  if (!found || !found.clientId || !found.clientSecret) return null;
  return found;
}

export function relayCallbackUri(env: Env): string {
  return `${String(env.PUBLIC_URL ?? "").replace(/\/$/, "")}/auth/relay/callback`;
}

export function isAllowedAppRedirect(uri: string): boolean {
  return uri === "delifyfiles://auth/callback";
}

export function assertRedirect(uri: string): void {
  if (!isAllowedAppRedirect(uri)) throw new HTTPException(400, { message: "invalid_redirect_uri" });
}

export { PENDING_TTL_MS, REDEEM_TTL_MS };
