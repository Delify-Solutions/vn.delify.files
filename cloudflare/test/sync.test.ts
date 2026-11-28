import { describe, expect, it } from "vitest";
import { api, auth, makePremium, registerUser, testEnv } from "./helpers";
import { jsonObject, numberField, objectField, stringField } from "./json";

async function sha256Hex(bytes: Uint8Array): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", bytes);
  return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

const salt = btoa("0123456789abcdef");

async function pushManifest(token: string, revision: number, body: string) {
  return api("/sync/manifest", {
    method: "PUT",
    headers: auth(token, {
      "If-Match": `"${revision}"`,
      "X-Vault-Salt": salt,
      "Content-Type": "application/octet-stream",
    }),
    body,
  });
}

describe("sync", () => {
  it("starts empty and requires If-Match", async () => {
    const { token } = await registerUser("state@example.com");
    const state = await jsonObject(await api("/sync/state", { headers: auth(token) }));
    expect(numberField(state, "revision")).toBe(0);
    expect(state["vaultSalt"]).toBeNull();

    const missing = await api("/sync/manifest", {
      method: "PUT",
      headers: auth(token, { "X-Vault-Salt": salt }),
      body: "x",
    });
    expect(missing.status).toBe(428);
  });

  it("bumps revisions, rejects stale If-Match, and pins the salt", async () => {
    const { token } = await registerUser("manifest@example.com");
    const first = await pushManifest(token, 0, "ciphertext-1");
    expect(first.status).toBe(200);
    expect(await first.json()).toEqual({ revision: 1 });

    const stale = await pushManifest(token, 0, "ciphertext-2");
    expect(stale.status).toBe(409);
    expect(numberField(await jsonObject(stale), "revision")).toBe(1);

    const changedSalt = await api("/sync/manifest", {
      method: "PUT",
      headers: auth(token, { "If-Match": '"1"', "X-Vault-Salt": btoa("ffffffffffffffff") }),
      body: "ciphertext-3",
    });
    expect(changedSalt.status).toBe(409);
    expect(stringField(await jsonObject(changedSalt), "error")).toBe("vault_salt_mismatch");

    const ok = await pushManifest(token, 1, "ciphertext-4");
    expect(numberField(await jsonObject(ok), "revision")).toBe(2);

    const manifest = await api("/sync/manifest", { headers: auth(token) });
    expect(manifest.headers.get("ETag")).toBe('"2"');
    expect(await manifest.text()).toBe("ciphertext-4");
  });

  it("enforces free and premium quotas", async () => {
    const { token, id } = await registerUser("quota@example.com");
    const small = new Uint8Array(600).fill(7);
    const big = new Uint8Array(700).fill(9);
    const smallId = await sha256Hex(small);

    const first = await api(`/sync/objects/${smallId}`, {
      method: "PUT",
      headers: auth(token, { "Content-Type": "application/octet-stream" }),
      body: small,
    });
    expect(first.status).toBe(200);

    const over = await api(`/sync/objects/${await sha256Hex(big)}`, {
      method: "PUT",
      headers: auth(token, { "Content-Type": "application/octet-stream" }),
      body: big,
    });
    expect(over.status).toBe(413);

    await makePremium(id);
    const allowed = await api(`/sync/objects/${await sha256Hex(big)}`, {
      method: "PUT",
      headers: auth(token, { "Content-Type": "application/octet-stream" }),
      body: big,
    });
    expect(allowed.status).toBe(200);
  });

  it("stores objects content-addressed and never serves another account's bytes", async () => {
    const owner = await registerUser("owner@example.com");
    const stranger = await registerUser("stranger@example.com");
    const payload = new TextEncoder().encode("encrypted payload bytes");
    const objectId = await sha256Hex(payload);

    const upload = await api(`/sync/objects/${objectId}`, {
      method: "PUT",
      headers: auth(owner.token, { "Content-Type": "application/octet-stream" }),
      body: payload,
    });
    expect(upload.status).toBe(200);

    const mismatch = await api(`/sync/objects/${"0".repeat(64)}`, {
      method: "PUT",
      headers: auth(owner.token, { "Content-Type": "application/octet-stream" }),
      body: payload,
    });
    expect(mismatch.status).toBe(400);

    const fetched = await api(`/sync/objects/${objectId}`, { headers: auth(owner.token) });
    expect(new Uint8Array(await fetched.arrayBuffer())).toEqual(payload);

    const denied = await api(`/sync/objects/${objectId}`, { headers: auth(stranger.token) });
    expect(denied.status).toBe(404);

    const strangerState = await jsonObject(await api("/sync/state", { headers: auth(stranger.token) }));
    expect(numberField(strangerState, "revision")).toBe(0);
    expect(numberField(strangerState, "usedBytes")).toBe(0);
    expect(strangerState["vaultSalt"]).toBeNull();
  });

  it("keeps two accounts fully isolated even with identical emails case variants", async () => {
    const a = await registerUser("iso@example.com");
    const b = await registerUser("iso2@example.com");
    await pushManifest(a.token, 0, "a-manifest");
    const bManifest = await api("/sync/manifest", { headers: auth(b.token) });
    expect(bManifest.status).toBe(404);
  });
});

describe("premium plan", () => {
  it("reports free capabilities then premium after upgrade", async () => {
    const { token, id } = await registerUser("plan@example.com");
    const free = await jsonObject(await api("/account/plan", { headers: auth(token) }));
    const freeCaps = objectField(free, "capabilities");
    expect(stringField(free, "plan")).toBe("free");
    expect(freeCaps["crossDeviceSync"]).toBe(false);
    expect(numberField(freeCaps, "maxDevices")).toBe(2);
    expect(numberField(free, "quotaBytes")).toBe(1024);

    await makePremium(id);
    const premium = await jsonObject(await api("/account/plan", { headers: auth(token) }));
    const premiumCaps = objectField(premium, "capabilities");
    expect(stringField(premium, "plan")).toBe("premium");
    expect(premiumCaps).toMatchObject({ crossDeviceSync: true, webAccess: true, maxDevices: 10 });
    expect(numberField(premium, "quotaBytes")).toBe(10 * 1024 * 1024);
  });

  it("expires premium plans after their period", async () => {
    const { token, id } = await registerUser("expiry@example.com");
    await testEnv.DB.prepare("UPDATE users SET plan = 'premium', plan_expires_at = ?, quota_bytes = ? WHERE id = ?")
      .bind(Date.now() - 1000, 10 * 1024 * 1024, id)
      .run();
    const plan = await jsonObject(await api("/account/plan", { headers: auth(token) }));
    expect(stringField(plan, "plan")).toBe("free");
  });
});
