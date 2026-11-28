import { Hono } from "hono";
import { HTTPException } from "hono/http-exception";
import { verifyToken } from "./crypto";
import { intEnv, nowMs, type Env, type UserRow } from "./types";

export interface Vars {
  userId?: string;
  user?: UserRow;
}

export type App = Hono<{ Bindings: Env; Variables: Vars }>;

export async function loadUser(env: Env, userId: string): Promise<UserRow | null> {
  return env.DB.prepare("SELECT * FROM users WHERE id = ?").bind(userId).first<UserRow>();
}

/**
 * Resolves the bearer token to a user. Plan and quota come from the database on every
 * request so a modified client cannot claim entitlement it was never granted.
 */
export async function requireUser(env: Env, header: string | null): Promise<UserRow> {
  if (!header) throw new HTTPException(401, { message: "Authentication required" });
  const token = header.replace(/^Bearer\s+/i, "");
  const userId = await verifyToken(token, env.JWT_SECRET);
  if (!userId) throw new HTTPException(401, { message: "Invalid or expired token" });
  const user = await loadUser(env, userId);
  if (!user) throw new HTTPException(401, { message: "Account not found" });
  return user;
}

/**
 * Authorizes the admin API. Accepts either a signed-in admin session (`iss =
 * defiles-admin`) or the legacy `ADMIN_TOKEN` secret, so existing automations keep
 * working while the dashboard uses per-person logins.
 */
export async function requireAdmin(env: Env, header: string | null): Promise<string> {
  const provided = (header ?? "").replace(/^Bearer\s+/i, "");
  if (!provided) throw new HTTPException(401, { message: "admin_required" });

  // 1. A signed-in admin session. Issuer check keeps customer tokens out.
  const adminId = await verifyToken(provided, env.JWT_SECRET, "defiles-admin");
  if (adminId) {
    const row = await env.DB.prepare("SELECT email FROM admin_users WHERE id = ?")
      .bind(adminId)
      .first<{ email: string }>();
    if (row) return row.email;
  }

  // 2. The legacy shared token, for scripts and CI.
  if (env.ADMIN_TOKEN && provided.length === env.ADMIN_TOKEN.length) {
    let diff = 0;
    for (let i = 0; i < provided.length; i++) diff |= provided.charCodeAt(i) ^ env.ADMIN_TOKEN.charCodeAt(i);
    if (diff === 0) return "admin";
  }
  throw new HTTPException(401, { message: "admin_required" });
}

export function isPremium(user: UserRow, now = nowMs()): boolean {
  return user.plan === "premium" && (user.plan_expires_at === null || user.plan_expires_at > now);
}

export function quotaFor(env: Env, user: UserRow): number {
  return isPremium(user)
    ? intEnv(env.PREMIUM_QUOTA_BYTES, 2 * 1024 * 1024 * 1024)
    : intEnv(env.FREE_QUOTA_BYTES, 50 * 1024 * 1024);
}

export function userDto(user: UserRow, env: Env) {
  return {
    id: user.id,
    email: user.email,
    displayName: user.display_name,
    createdAt: user.created_at,
    plan: isPremium(user) ? "premium" : "free",
    planExpiresAt: user.plan_expires_at,
    quotaBytes: quotaFor(env, user),
    usedBytes: user.used_bytes,
  };
}

export async function audit(
  env: Env,
  actor: string,
  action: string,
  target: string | null,
  detail?: string,
): Promise<void> {
  await env.DB.prepare(
    "INSERT INTO audit_log (actor, action, target, detail, created_at) VALUES (?, ?, ?, ?, ?)",
  )
    .bind(actor, action, target, detail ?? null, nowMs())
    .run();
}
