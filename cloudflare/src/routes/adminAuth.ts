import { HTTPException } from "hono/http-exception";
import { hashPassword, randomToken, sha256Hex, signToken, toBase64Url, timingSafeEqual, verifyPassword, verifyToken } from "../crypto";
import { nowMs, type Env } from "../types";
import { readJson, str } from "../http";
import { audit, requireAdmin, type App } from "../session";
import { resetMail, sendMail } from "../mail";

/**
 * Admin authentication by email + password.
 *
 * Separate from customer accounts on purpose: an admin has no vault, and a customer
 * cannot become an admin by editing their own row. The bootstrap account is
 * `contact@delify.vn`, created with a generated password the first time the worker
 * seeds it (printed once to the log so it can be copied, never stored in a file).
 *
 * Sessions are the existing HS256 JWT with `iss = "defiles-admin"`, so a customer token
 * can never verify as an admin token even if the same secret signs both.
 */

const ADMIN_ISSUER = "defiles-admin";
const SESSION_TTL_SECONDS = 12 * 60 * 60;
const RESET_TTL_MINUTES = 15;
const MAX_FAILURES = 8;
const LOCKOUT_MS = 15 * 60 * 1000;

interface AdminRow {
  id: string;
  email: string;
  password_hash: string;
  created_at: number;
  last_login_at: number | null;
}

/** Creates `contact@delify.vn` once. Returns the generated password on first run. */
export async function ensureBootstrapAdmin(env: Env): Promise<string | null> {
  const email = (env.BOOTSTRAP_ADMIN_EMAIL || "contact@delify.vn").toLowerCase();
  const existing = await env.DB.prepare("SELECT id FROM admin_users WHERE email = ?").bind(email).first();
  if (existing) return null;

  const password = randomToken(18).replace(/[-_]/g, "").slice(0, 20);
  const id = crypto.randomUUID();
  await env.DB.prepare(
    "INSERT INTO admin_users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)",
  )
    .bind(id, email, await hashPassword(password), nowMs())
    .run();
  return password;
}

/** Verifies an admin JWT. Distinguishes admin tokens from customer tokens by issuer. */
export async function requireAdminUser(env: Env, header: string | null): Promise<AdminRow> {
  if (!header) throw new HTTPException(401, { message: "admin_required" });
  const token = header.replace(/^Bearer\s+/i, "");
  const id = await verifyToken(token, env.JWT_SECRET, ADMIN_ISSUER);
  if (!id) throw new HTTPException(401, { message: "admin_required" });
  const row = await env.DB.prepare("SELECT * FROM admin_users WHERE id = ?").bind(id).first<AdminRow>();
  if (!row) throw new HTTPException(401, { message: "admin_required" });
  return row;
}

export function registerAdminAuthRoutes(app: App) {
  /**
   * Seeds the bootstrap admin. Requires the legacy `ADMIN_TOKEN`, so the password comes
   * back to whoever already holds the deployment secret — no "you had to be tailing the
   * log at the right second" trap. The account is created only once; calling again is a
   * no-op, so a leaked response cannot reroll it.
   */
  app.post("/admin/auth/bootstrap", async (c) => {
    await requireAdmin(c.env, c.req.header("Authorization") ?? null);
    const password = await ensureBootstrapAdmin(c.env);
    const email = c.env.BOOTSTRAP_ADMIN_EMAIL || "contact@delify.vn";
    if (!password) return c.json({ created: false, email, note: "Tài khoản quản trị đã tồn tại." });
    await audit(c.env, "bootstrap", "admin.bootstrap", email);
    return c.json({
      created: true,
      email,
      password,
      note: "Đây là lần duy nhất mật khẩu hiện ra. Đăng nhập rồi đổi ngay.",
    });
  });

  app.post("/admin/auth/login", async (c) => {
    const body = await readJson(c.req.raw);
    const email = str(body, "email").trim().toLowerCase();
    const password = str(body, "password");
    if (!email || !password) throw new HTTPException(400, { message: "credentials_required" });

    const failures = await c.env.DB.prepare("SELECT * FROM admin_failures WHERE email = ?")
      .bind(email)
      .first<{ email: string; count: number; first_at: number; last_at: number }>();
    if (failures && failures.count >= MAX_FAILURES && nowMs() - failures.last_at < LOCKOUT_MS) {
      throw new HTTPException(429, { message: "too_many_attempts" });
    }

    const admin = await c.env.DB.prepare("SELECT * FROM admin_users WHERE email = ?")
      .bind(email)
      .first<AdminRow>();
    const ok = admin ? await verifyPassword(password, admin.password_hash) : false;
    if (!admin || !ok) {
      await recordFailure(c.env, email);
      // Same answer for unknown account and wrong password.
      throw new HTTPException(401, { message: "invalid_credentials" });
    }

    await c.env.DB.prepare("DELETE FROM admin_failures WHERE email = ?").bind(email).run();
    await c.env.DB.prepare("UPDATE admin_users SET last_login_at = ? WHERE id = ?").bind(nowMs(), admin.id).run();
    const token = await signToken(admin.id, c.env.JWT_SECRET, SESSION_TTL_SECONDS, ADMIN_ISSUER);
    await audit(c.env, `admin:${admin.email}`, "admin.login", admin.id);
    return c.json({ token, admin: { id: admin.id, email: admin.email } });
  });

  /** Who am I — lets the dashboard restore a session without a second login. */
  app.get("/admin/auth/me", async (c) => {
    const admin = await requireAdminUser(c.env, c.req.header("Authorization") ?? null);
    return c.json({ admin: { id: admin.id, email: admin.email, lastLoginAt: admin.last_login_at } });
  });

  /** Requests a reset code by email. Always the same answer, so it cannot enumerate admins. */
  app.post("/admin/auth/forgot", async (c) => {
    const body = await readJson(c.req.raw);
    const email = str(body, "email").trim().toLowerCase();
    const generic = { ok: true, message: "Nếu email là tài khoản quản trị, mã đặt lại đã được gửi." };
    if (!email) return c.json(generic);

    const admin = await c.env.DB.prepare("SELECT * FROM admin_users WHERE email = ?")
      .bind(email)
      .first<AdminRow>();
    if (!admin) return c.json(generic);

    const code = String(Math.floor(100000 + Math.random() * 900000));
    const codeHash = await sha256Hex(new TextEncoder().encode(`${admin.id}:${code}`));
    await c.env.DB.prepare(
      "INSERT INTO admin_codes (id, admin_id, code_hash, purpose, expires_at, created_at) VALUES (?, ?, ?, 'reset', ?, ?)",
    )
      .bind(crypto.randomUUID(), admin.id, codeHash, nowMs() + RESET_TTL_MINUTES * 60_000, nowMs())
      .run();

    const mail = resetMail(code, RESET_TTL_MINUTES);
    const result = await sendMail(c.env, { to: admin.email, ...mail });
    if (!result.sent) {
      // Do not leak the failure to an anonymous caller, but make it visible in the log
      // table so the operator can see why no mail arrived.
      console.warn("[admin] reset mail failed:", result.error);
    }
    return c.json(generic);
  });

  app.post("/admin/auth/reset", async (c) => {
    const body = await readJson(c.req.raw);
    const email = str(body, "email").trim().toLowerCase();
    const code = str(body, "code").trim();
    const password = str(body, "password");
    if (password.length < 10) throw new HTTPException(400, { message: "password_too_short" });

    const admin = await c.env.DB.prepare("SELECT * FROM admin_users WHERE email = ?")
      .bind(email)
      .first<AdminRow>();
    if (!admin) throw new HTTPException(400, { message: "code_invalid" });

    const codeHash = await sha256Hex(new TextEncoder().encode(`${admin.id}:${code}`));
    const row = await c.env.DB.prepare(
      "SELECT * FROM admin_codes WHERE admin_id = ? AND purpose = 'reset' AND used_at IS NULL AND expires_at > ? ORDER BY created_at DESC LIMIT 1",
    )
      .bind(admin.id, nowMs())
      .first<{ id: string; code_hash: string }>();
    if (!row || !timingSafeEqual(codeHash, row.code_hash)) {
      throw new HTTPException(400, { message: "code_invalid" });
    }

    await c.env.DB.batch([
      c.env.DB.prepare("UPDATE admin_users SET password_hash = ? WHERE id = ?").bind(
        await hashPassword(password),
        admin.id,
      ),
      c.env.DB.prepare("UPDATE admin_codes SET used_at = ? WHERE id = ?").bind(nowMs(), row.id),
      c.env.DB.prepare("DELETE FROM admin_failures WHERE email = ?").bind(email),
    ]);
    await audit(c.env, `admin:${email}`, "admin.password_reset", admin.id);
    return c.json({ ok: true });
  });

  app.post("/admin/auth/password", async (c) => {
    const admin = await requireAdminUser(c.env, c.req.header("Authorization") ?? null);
    const body = await readJson(c.req.raw);
    const current = str(body, "current");
    const next = str(body, "password");
    if (next.length < 10) throw new HTTPException(400, { message: "password_too_short" });
    if (!(await verifyPassword(current, admin.password_hash))) {
      throw new HTTPException(401, { message: "invalid_credentials" });
    }
    await c.env.DB.prepare("UPDATE admin_users SET password_hash = ? WHERE id = ?")
      .bind(await hashPassword(next), admin.id)
      .run();
    await audit(c.env, `admin:${admin.email}`, "admin.password_change", admin.id);
    return c.json({ ok: true });
  });

  /** Recent mail, so "I never got the code" is answerable from the dashboard. */
  app.get("/admin/mail", async (c) => {
    await requireAdmin(c.env, c.req.header("Authorization") ?? null);
    const rows = await c.env.DB.prepare(
      "SELECT id, direction, from_addr, to_addr, subject, status, error, created_at FROM email_log ORDER BY created_at DESC LIMIT 100",
    ).all<Record<string, unknown>>();
    return c.json({ mail: rows.results });
  });

  /** Admins list (no password material). */
  app.get("/admin/auth/admins", async (c) => {
    await requireAdminUser(c.env, c.req.header("Authorization") ?? null);
    const rows = await c.env.DB.prepare(
      "SELECT id, email, created_at, last_login_at FROM admin_users ORDER BY created_at ASC",
    ).all<Record<string, unknown>>();
    return c.json({ admins: rows.results });
  });

  /** Adds another admin. Requires an existing admin session. */
  app.post("/admin/auth/admins", async (c) => {
    const actor = await requireAdminUser(c.env, c.req.header("Authorization") ?? null);
    const body = await readJson(c.req.raw);
    const email = str(body, "email").trim().toLowerCase();
    const password = str(body, "password");
    if (!email.includes("@")) throw new HTTPException(400, { message: "invalid_email" });
    if (password.length < 10) throw new HTTPException(400, { message: "password_too_short" });
    const existing = await c.env.DB.prepare("SELECT id FROM admin_users WHERE email = ?").bind(email).first();
    if (existing) throw new HTTPException(409, { message: "admin_exists" });
    await c.env.DB.prepare("INSERT INTO admin_users (id, email, password_hash, created_at) VALUES (?, ?, ?, ?)")
      .bind(crypto.randomUUID(), email, await hashPassword(password), nowMs())
      .run();
    await audit(c.env, `admin:${actor.email}`, "admin.create", email);
    return c.json({ ok: true, email });
  });
}

async function recordFailure(env: Env, email: string): Promise<void> {
  const now = nowMs();
  const row = await env.DB.prepare("SELECT * FROM admin_failures WHERE email = ?")
    .bind(email)
    .first<{ count: number; first_at: number; last_at: number }>();
  if (!row) {
    await env.DB.prepare("INSERT INTO admin_failures (email, count, first_at, last_at) VALUES (?, 1, ?, ?)")
      .bind(email, now, now)
      .run();
    return;
  }
  // The window resets once it lapses, so a legitimate admin is not locked out forever.
  const resetWindow = now - row.last_at > LOCKOUT_MS;
  await env.DB.prepare("UPDATE admin_failures SET count = ?, first_at = ?, last_at = ? WHERE email = ?")
    .bind(resetWindow ? 1 : row.count + 1, resetWindow ? now : row.first_at, now, email)
    .run();
}

export { toBase64Url };
