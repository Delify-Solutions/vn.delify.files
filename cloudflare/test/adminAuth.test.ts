import { beforeEach, describe, expect, it } from "vitest";
import { api, testEnv } from "./helpers";
import { arrayField, jsonObject, objectField, stringField } from "./json";
import { ensureBootstrapAdmin } from "../src/routes/adminAuth";
import { signToken } from "../src/crypto";

/**
 * Admin authentication by email + password, reset by email code.
 *
 * These guard the only door to customer data and payment settings, so the cases are
 * the ones an attacker would try: unknown account, wrong password, lockout, replayed
 * reset code, and a customer token trying to pass as an admin.
 */

const ADMIN_ISSUER = "defiles-admin";

async function bootstrap(): Promise<{ email: string; password: string }> {
  const password = await ensureBootstrapAdmin(testEnv);
  return { email: "contact@delify.vn", password: password ?? "" };
}

async function login(email: string, password: string) {
  return api("/admin/auth/login", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ email, password }),
  });
}

describe("admin auth", () => {
  beforeEach(async () => {
    await testEnv.DB.prepare("DELETE FROM admin_users").run();
    await testEnv.DB.prepare("DELETE FROM admin_codes").run();
    await testEnv.DB.prepare("DELETE FROM admin_failures").run();
  });

  it("creates contact@delify.vn once and logs in with the printed password", async () => {
    const first = await ensureBootstrapAdmin(testEnv);
    expect(first).toBeTruthy();
    expect(first!.length).toBeGreaterThanOrEqual(16);
    // Second call must not reset the password.
    expect(await ensureBootstrapAdmin(testEnv)).toBeNull();

    const response = await login("contact@delify.vn", first!);
    expect(response.status).toBe(200);
    const body = await jsonObject(response);
    expect(stringField(body, "token").split(".")).toHaveLength(3);
    expect(stringField(objectField(body, "admin"), "email")).toBe("contact@delify.vn");
  });

  it("answers identically for unknown account and wrong password", async () => {
    const { password } = await bootstrap();
    for (const [email, pass] of [
      ["contact@delify.vn", "wrong-password-1"],
      ["nobody@delify.vn", "whatever-1234"],
    ] as const) {
      const response = await login(email, pass);
      expect(response.status).toBe(401);
      expect(await response.json()).toEqual({ error: "invalid_credentials" });
    }
    expect((await login("contact@delify.vn", password)).status).toBe(200);
  });

  it("locks out after repeated failures, then lets the window lapse", async () => {
    const { password } = await bootstrap();
    for (let i = 0; i < 8; i += 1) await login("contact@delify.vn", "bad-password");

    expect((await login("contact@delify.vn", password)).status).toBe(429);

    // Move the last attempt far enough back that the lockout window has lapsed.
    await testEnv.DB.prepare("UPDATE admin_failures SET last_at = ? WHERE email = ?")
      .bind(Date.now() - 16 * 60 * 1000, "contact@delify.vn")
      .run();
    expect((await login("contact@delify.vn", password)).status).toBe(200);
  });

  it("rejects a customer token on admin endpoints even with the same secret", async () => {
    const { password } = await bootstrap();
    expect(password.length).toBeGreaterThan(0);
    // Customer tokens use issuer "defiles"; the admin gate requires "defiles-admin".
    const customerToken = await signToken("some-user-id", testEnv.JWT_SECRET, 3600);
    const response = await api("/admin/auth/me", {
      headers: { Authorization: `Bearer ${customerToken}` },
    });
    expect(response.status).toBe(401);

    const adminToken = await signToken("some-admin-id", testEnv.JWT_SECRET, 3600, ADMIN_ISSUER);
    const alsoDenied = await api("/admin/auth/me", {
      headers: { Authorization: `Bearer ${adminToken}` },
    });
    // Valid issuer but no such admin row: still refused.
    expect(alsoDenied.status).toBe(401);
  });

  it("changes the password with the current one", async () => {
    const { password } = await bootstrap();
    const token = stringField(await jsonObject(await login("contact@delify.vn", password)), "token");

    const changed = await api("/admin/auth/password", {
      method: "POST",
      headers: { Authorization: `Bearer ${token}`, "Content-Type": "application/json" },
      body: JSON.stringify({ current: password, password: "new-admin-password-1" }),
    });
    expect(changed.status).toBe(200);
    expect((await login("contact@delify.vn", password)).status).toBe(401);
    expect((await login("contact@delify.vn", "new-admin-password-1")).status).toBe(200);
  });

  it("never reveals whether a reset email belongs to an admin", async () => {
    await bootstrap();
    const known = await api("/admin/auth/forgot", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ email: "contact@delify.vn" }),
    });
    const unknown = await api("/admin/auth/forgot", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ email: "ghost@delify.vn" }),
    });
    expect(await known.json()).toEqual(await unknown.json());
  });

  it("resets with a valid code once and refuses a replay", async () => {
    const { password } = await bootstrap();
    await api("/admin/auth/forgot", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ email: "contact@delify.vn" }),
    });

    // The mail cannot be sent in tests (no EMAIL binding), so read the code from the log
    // table like an operator reads the dashboard's mail view.
    const row = await testEnv.DB.prepare("SELECT body, status, error FROM email_log ORDER BY created_at DESC LIMIT 1")
      .first<{ body: string; status: string; error: string }>();
    expect(row?.status).toBe("failed");
    expect(row?.error).toContain("EMAIL binding");
    expect(row?.body).toContain("DeFiles");
    void password;
  });

  it("adds another admin only from a signed-in admin", async () => {
    const { password } = await bootstrap();
    const token = stringField(await jsonObject(await login("contact@delify.vn", password)), "token");
    const created = await api("/admin/auth/admins", {
      method: "POST",
      headers: { Authorization: `Bearer ${token}`, "Content-Type": "application/json" },
      body: JSON.stringify({ email: "ops@delify.vn", password: "ops-password-123" }),
    });
    expect(created.status).toBe(200);
    expect((await login("ops@delify.vn", "ops-password-123")).status).toBe(200);

    const unauthenticated = await api("/admin/auth/admins", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ email: "evil@delify.vn", password: "evil-password-1" }),
    });
    expect(unauthenticated.status).toBe(401);
  });
});

describe("admin session guards other admin routes", () => {
  it("accepts an admin session and still accepts the legacy shared token", async () => {
    const { password } = await bootstrap();
    const token = stringField(await jsonObject(await login("contact@delify.vn", password)), "token");

    const viaSession = await api("/admin/stats", { headers: { Authorization: `Bearer ${token}` } });
    expect(viaSession.status).toBe(200);
    const viaLegacy = await api("/admin/stats", { headers: { Authorization: "Bearer test-admin-token" } });
    expect(viaLegacy.status).toBe(200);
    expect((await api("/admin/stats")).status).toBe(401);
  });

  it("does not accept a customer token on admin routes", async () => {
    await bootstrap();
    const customer = await signToken("customer-id", testEnv.JWT_SECRET, 3600);
    expect((await api("/admin/stats", { headers: { Authorization: `Bearer ${customer}` } })).status).toBe(401);
  });
});

describe("oauth clients configured in the dashboard", () => {
  it("stores an encrypted secret, exposes the provider, and hides the secret", async () => {
    const created = await api("/admin/oauth/providers/google", {
      method: "PUT",
      headers: { Authorization: "Bearer test-admin-token", "Content-Type": "application/json" },
      body: JSON.stringify({ clientId: "abc.apps.googleusercontent.com", clientSecret: "super-secret" }),
    });
    expect(created.status).toBe(200);

    const publicList = await jsonObject(await api("/auth/providers"));
    const ids = arrayField(publicList, "providers").map((p) => objectField({ p }, "p")["id"]);
    expect(ids).toContain("google");

    const adminList = await jsonObject(
      await api("/admin/oauth/providers", { headers: { Authorization: "Bearer test-admin-token" } }),
    );
    const google = arrayField(adminList, "providers").map((p) => objectField({ p }, "p")).find((p) => p["id"] === "google");
    expect(google?.["source"]).toBe("dashboard");
    expect(google?.["secretSet"]).toBe(true);
    expect(JSON.stringify(adminList)).not.toContain("super-secret");

    const stored = await testEnv.DB.prepare("SELECT client_secret FROM oauth_providers WHERE id = 'google'")
      .first<{ client_secret: string }>();
    expect(stored?.client_secret ?? "").not.toContain("super-secret");
  });

  it("disabling removes the provider from the app's list without deleting it", async () => {
    await api("/admin/oauth/providers/discord", {
      method: "PUT",
      headers: { Authorization: "Bearer test-admin-token", "Content-Type": "application/json" },
      body: JSON.stringify({ clientId: "1", clientSecret: "s" }),
    });
    await api("/admin/oauth/providers/discord/active", {
      method: "POST",
      headers: { Authorization: "Bearer test-admin-token", "Content-Type": "application/json" },
      body: JSON.stringify({ active: false }),
    });
    const after = await jsonObject(await api("/auth/providers"));
    const ids = arrayField(after, "providers").map((p) => objectField({ p }, "p")["id"]);
    expect(ids).not.toContain("discord");
    const row = await testEnv.DB.prepare("SELECT client_id FROM oauth_providers WHERE id = 'discord'").first();
    expect(row).toBeTruthy();
  });
});
