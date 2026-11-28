import { describe, expect, it } from "vitest";
import { api, registerUser, testEnv } from "./helpers";
import { randomToken, signToken } from "../src/crypto";
import { isAllowedAppRedirect } from "../src/routes/relay-providers";
import { jsonObject, objectField, stringField } from "./json";

/**
 * Relay behaviour that does not need a live Google tenant: everything up to the provider
 * redirect, plus every way a forged callback must fail. The token exchange itself is
 * covered by the Ktor server tests (`OAuthRelayTest`), which stub the provider.
 */
describe("relay redirect allowlist", () => {
  it("accepts the custom scheme and an ephemeral loopback listener", () => {
    for (const uri of [
      "delifyfiles://auth/callback",
      "http://127.0.0.1:51234/auth/callback",
      "http://localhost:8080/auth/callback",
      "http://[::1]:49152/auth/callback",
    ]) {
      expect(isAllowedAppRedirect(uri)).toBe(true);
    }
  });

  it("rejects non-loopback hosts, wrong paths, and privileged ports", () => {
    for (const uri of [
      "http://127.0.0.1:8787/steal",
      "http://evil.example:8080/auth/callback",
      "http://127.0.0.1:80/auth/callback",
      "https://127.0.0.1:8443/auth/callback",
      "http://127.0.0.1:99999/auth/callback",
      "delifyfiles://other/callback",
    ]) {
      expect(isAllowedAppRedirect(uri)).toBe(false);
    }
  });
});

describe("oauth relay", () => {
  it("hides providers that have no credentials", async () => {
    const response = await api("/auth/relay/start", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ provider: "google", appRedirect: "delifyfiles://auth/callback" }),
    });
    expect(response.status).toBe(404);
  });

  it("rejects expired or unknown states without minting a token", async () => {
    const response = await api("/auth/relay/callback?state=forged&code=abc", { redirect: "manual" });
    expect(response.status).toBe(410);
    expect(await response.text()).toContain("hết hạn");
  });

  it("rejects an unknown redeem code", async () => {
    const response = await api("/auth/relay/redeem", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ code: "not-a-real-code" }),
    });
    expect(response.status).toBe(401);
  });

  it("refuses to redeem the same code twice", async () => {
    const { id } = await registerUser("relay@example.com");
    expect(id.length).toBeGreaterThan(10);

    // Seed a one-time code the way the callback does, then redeem it twice.
    const code = randomToken();
    const token = await signToken(id, testEnv.JWT_SECRET, 3600);
    await testEnv.DB.prepare("INSERT INTO config (key, value, updated_at) VALUES (?, ?, ?)")
      .bind(`redeem:${code}`, JSON.stringify({ token, expiresAt: Date.now() + 120_000 }), Date.now())
      .run();

    const first = await api("/auth/relay/redeem", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ code }),
    });
    expect(first.status).toBe(200);
    const body = await jsonObject(first);
    expect(stringField(body, "token")).toBe(token);
    expect(stringField(objectField(body, "user"), "email")).toBe("relay@example.com");

    const second = await api("/auth/relay/redeem", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ code }),
    });
    expect(second.status).toBe(401);
  });

  it("drops expired one-time codes", async () => {
    const { id } = await registerUser("expired@example.com");
    const code = randomToken();
    const token = await signToken(id, testEnv.JWT_SECRET, 3600);
    await testEnv.DB.prepare("INSERT INTO config (key, value, updated_at) VALUES (?, ?, ?)")
      .bind(`redeem:${code}`, JSON.stringify({ token, expiresAt: Date.now() - 1000 }), Date.now())
      .run();
    const response = await api("/auth/relay/redeem", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ code }),
    });
    expect(response.status).toBe(401);
  });
});
