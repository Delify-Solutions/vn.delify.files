import { describe, expect, it } from "vitest";
import { api, auth, registerUser, testEnv } from "./helpers";

describe("auth", () => {
  it("registers, returns a token, and exposes the free plan", async () => {
    const response = await api("/auth/register", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ email: "New@Example.com", password: "password-123", deviceName: "pixel" }),
    });
    expect(response.status).toBe(200);
    const body = (await response.json()) as {
      token: string;
      user: { email: string; plan: string; quotaBytes: number };
    };
    expect(body.user.email).toBe("new@example.com");
    expect(body.user.plan).toBe("free");
    expect(body.user.quotaBytes).toBe(1024);

    const me = await api("/auth/me", { headers: auth(body.token) });
    expect(me.status).toBe(200);
  });

  it("rejects duplicate emails and bad passwords", async () => {
    await registerUser("dup@example.com");
    const duplicate = await api("/auth/register", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ email: "dup@example.com", password: "password-123" }),
    });
    expect(duplicate.status).toBe(409);

    const short = await api("/auth/register", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ email: "short@example.com", password: "abc" }),
    });
    expect(short.status).toBe(400);
  });

  it("fails login with a wrong password and unknown account identically", async () => {
    await registerUser("login@example.com", "right-password");
    for (const body of [
      { email: "login@example.com", password: "wrong-password" },
      { email: "missing@example.com", password: "whatever-1" },
    ]) {
      const response = await api("/auth/login", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(body),
      });
      expect(response.status).toBe(401);
      expect(await response.json()).toEqual({ error: "invalid_credentials" });
    }
  });

  it("hides OAuth providers that have no credentials", async () => {
    const response = await api("/auth/providers");
    const body = (await response.json()) as { providers: unknown[] };
    expect(body.providers).toEqual([]);
  });

  it("rejects requests without a valid token", async () => {
    expect((await api("/sync/state")).status).toBe(401);
    expect((await api("/sync/state", { headers: auth("nope") })).status).toBe(401);
  });

  it("records devices for the account", async () => {
    const { token, id } = await registerUser("devices@example.com");
    await api("/auth/login", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ email: "devices@example.com", password: "correct horse battery", deviceName: "laptop" }),
    });
    const response = await api("/account/devices", { headers: auth(token) });
    const body = (await response.json()) as { devices: { name: string }[] };
    expect(body.devices.map((d) => d.name)).toContain("laptop");
    const row = await testEnv.DB.prepare("SELECT COUNT(*) AS n FROM devices WHERE user_id = ?").bind(id).first<{
      n: number;
    }>();
    expect(row?.n).toBeGreaterThanOrEqual(2);
  });
});
