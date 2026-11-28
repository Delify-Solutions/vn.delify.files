import { HTTPException } from "hono/http-exception";
import { hashPassword, signToken, verifyPassword } from "../crypto";
import { intEnv, isValidEmail, isValidPassword, normalizeEmail, nowMs, type Env, type UserRow } from "../types";
import { loadUser, requireUser, userDto, type App } from "../session";
import { readJson, str } from "../http";
import { storedProviders } from "./relay-providers";
import { decryptSecrets } from "../payments/secrets";

export function registerAuthRoutes(app: App) {
  app.post("/auth/register", async (c) => {
    const body = await readJson(c.req.raw);
    const email = normalizeEmail(str(body, "email"));
    const password = str(body, "password");
    if (!isValidEmail(email)) throw new HTTPException(400, { message: "invalid_email" });
    if (!isValidPassword(password)) throw new HTTPException(400, { message: "invalid_password" });

    const existing = await c.env.DB.prepare("SELECT id FROM users WHERE email = ?").bind(email).first();
    if (existing) throw new HTTPException(409, { message: "email_already_registered" });

    const id = crypto.randomUUID();
    const now = nowMs();
    await c.env.DB.prepare(
      `INSERT INTO users (id, email, password_hash, display_name, created_at, updated_at, plan, quota_bytes)
       VALUES (?, ?, ?, NULL, ?, ?, 'free', ?)`,
    )
      .bind(id, email, await hashPassword(password), now, now, intEnv(c.env.FREE_QUOTA_BYTES, 50 * 1024 * 1024))
      .run();
    const user = await loadUser(c.env, id);
    if (!user) throw new HTTPException(500, { message: "internal_error" });
    await recordDevice(c.env, id, str(body, "deviceName") || null);
    const token = await signToken(id, c.env.JWT_SECRET, intEnv(c.env.TOKEN_TTL_SECONDS, 2592000));
    return c.json({ token, user: userDto(user, c.env) });
  });

  app.post("/auth/login", async (c) => {
    const body = await readJson(c.req.raw);
    const email = normalizeEmail(str(body, "email"));
    const password = str(body, "password");
    const user = email
      ? await c.env.DB.prepare("SELECT * FROM users WHERE email = ?").bind(email).first<UserRow>()
      : null;
    const ok = await verifyPassword(password, user?.password_hash ?? null);
    if (!user || !ok) throw new HTTPException(401, { message: "invalid_credentials" });
    await recordDevice(c.env, user.id, str(body, "deviceName") || null);
    const token = await signToken(user.id, c.env.JWT_SECRET, intEnv(c.env.TOKEN_TTL_SECONDS, 2592000));
    return c.json({ token, user: userDto(user, c.env) });
  });

  app.get("/auth/me", async (c) => {
    const user = await requireUser(c.env, c.req.header("Authorization") ?? null);
    return c.json({ user: userDto(user, c.env) });
  });

  registerProviders(app);
}

async function recordDevice(env: Env, userId: string, name: string | null) {
  const label = (name ?? "").trim().slice(0, 200) || "Unknown device";
  await env.DB.prepare("INSERT INTO devices (user_id, name, platform, last_seen_at) VALUES (?, ?, NULL, ?)")
    .bind(userId, label, nowMs())
    .run();
}

interface ProviderSpec {
  id: string;
  displayName: string;
  authorize: string;
  token: string;
  scopes: string[];
  issuer: string;
  jwks: string;
  clientId?: string;
  clientSecret?: string;
  extra?: Record<string, string>;
}

function providers(env: Env, stored: Map<string, { clientId: string; clientSecret: string }> = new Map()): ProviderSpec[] {
  const all: ProviderSpec[] = [
    {
      id: "google",
      displayName: "Google",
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
      displayName: "Microsoft",
      authorize: `https://login.microsoftonline.com/${env.MICROSOFT_TENANT ?? "common"}/oauth2/v2.0/authorize`,
      token: `https://login.microsoftonline.com/${env.MICROSOFT_TENANT ?? "common"}/oauth2/v2.0/token`,
      scopes: ["openid", "email", "profile"],
      issuer: env.MICROSOFT_TENANT && env.MICROSOFT_TENANT !== "common"
        ? `https://login.microsoftonline.com/${env.MICROSOFT_TENANT}/v2.0`
        : "https://login.microsoftonline.com/common/v2.0",
      jwks: `https://login.microsoftonline.com/${env.MICROSOFT_TENANT ?? "common"}/discovery/v2.0/keys`,
      clientId: env.MICROSOFT_CLIENT_ID,
      clientSecret: env.MICROSOFT_CLIENT_SECRET,
    },
    {
      id: "discord",
      displayName: "Discord",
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
      displayName: "Telegram",
      authorize: "https://oauth.telegram.org/auth",
      token: "https://oauth.telegram.org/token",
      scopes: ["openid", "profile"],
      issuer: "https://oauth.telegram.org",
      jwks: "https://oauth.telegram.org/.well-known/jwks.json",
      clientId: env.TELEGRAM_CLIENT_ID,
      clientSecret: env.TELEGRAM_CLIENT_SECRET,
    },
  ];
  return all
    .map((p) => {
      const fromDashboard = stored.get(p.id);
      if (!fromDashboard) return p;
      return { ...p, clientId: fromDashboard.clientId, clientSecret: fromDashboard.clientSecret };
    })
    .filter((p) => p.clientId && p.clientSecret);
}

function registerProviders(app: App) {
  /**
   * What the sign-in screen may show. Merges the environment-configured providers with
   * the ones enabled in the dashboard, so exactly the working methods appear.
   */
  app.get("/auth/providers", async (c) => {
    const stored = await storedProviders(c.env, (value) => decryptSecrets(c.env, value));
    return c.json({
      providers: providers(c.env, stored).map((p) => ({
        id: p.id,
        displayName: p.displayName,
        clientId: p.clientId ?? "",
        authorizationEndpoint: p.authorize,
        scopes: p.scopes,
        redirectUris: ["delifyfiles://auth/callback"],
        extraParams: p.extra ?? {},
      })),
    });
  });
}
