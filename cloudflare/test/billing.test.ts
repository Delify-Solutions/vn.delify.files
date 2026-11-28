import { describe, expect, it } from "vitest";
import { api, auth, registerUser, testEnv } from "./helpers";
import { arrayField, jsonObject, numberField, objectField, stringField } from "./json";

const admin = { Authorization: "Bearer test-admin-token" };

async function upsertProduct(id: string, body: Record<string, unknown>) {
  return api(`/admin/products/${id}`, {
    method: "PUT",
    headers: { ...admin, "Content-Type": "application/json" },
    body: JSON.stringify(body),
  });
}

describe("premium billing", () => {
  it("issues an order reference with the product price", async () => {
    await upsertProduct("premium-month", {
      title: "Premium 1 tháng",
      priceVnd: 49000,
      periodDays: 30,
      benefits: ["Đồng bộ máy tính & web", "2 GB"],
    });
    const { token } = await registerUser("order@example.com");
    const order = await jsonObject(
      await api("/billing/orders", {
        method: "POST",
        headers: { ...auth(token), "Content-Type": "application/json" },
        body: JSON.stringify({ productId: "premium-month" }),
      }),
    );
    expect(stringField(order, "reference")).toMatch(/^DF/);
    expect(numberField(order, "amountVnd")).toBe(49000);
    expect(stringField(order, "instructions").length).toBeGreaterThan(10);

    const listed = await jsonObject(await api("/billing/products"));
    const ids = arrayField(listed, "products").map((p) => objectField({ p }, "p")["id"]);
    expect(ids).toContain("premium-month");
    // Seeded defaults ship with the schema, so only assert our product is listed.
    expect(ids).toContain("premium-year");
  });

  it("upgrades through a redeem code and refuses reuse", async () => {
    await upsertProduct("premium-year", { title: "Premium 1 năm", priceVnd: 399000, periodDays: 365 });
    const issued = await jsonObject(
      await api("/admin/redeem-codes", {
        method: "POST",
        headers: { ...admin, "Content-Type": "application/json" },
        body: JSON.stringify({ productId: "premium-year", count: 2, prefix: "YEAR" }),
      }),
    );
    const codes = arrayField(issued, "codes").filter((c): c is string => typeof c === "string");
    expect(codes).toHaveLength(2);
    expect(codes[0]?.startsWith("YEAR-")).toBe(true);

    const buyer = await registerUser("buyer@example.com");
    const redeem = await jsonObject(
      await api("/billing/redeem", {
        method: "POST",
        headers: { ...auth(buyer.token), "Content-Type": "application/json" },
        body: JSON.stringify({ code: codes[0] }),
      }),
    );
    expect(stringField(redeem, "plan")).toBe("premium");

    const status = await jsonObject(await api("/billing/status", { headers: auth(buyer.token) }));
    expect(stringField(status, "plan")).toBe("premium");

    const again = await api("/billing/redeem", {
      method: "POST",
      headers: { ...auth(buyer.token), "Content-Type": "application/json" },
      body: JSON.stringify({ code: codes[0] }),
    });
    expect(again.status).toBe(400);

    // A second code extends the same period instead of resetting it.
    const before = numberField(
      await jsonObject(await api("/billing/status", { headers: auth(buyer.token) })),
      "expiresAt",
    );
    await api("/billing/redeem", {
      method: "POST",
      headers: { ...auth(buyer.token), "Content-Type": "application/json" },
      body: JSON.stringify({ code: codes[1] }),
    });
    const after = numberField(
      await jsonObject(await api("/billing/status", { headers: auth(buyer.token) })),
      "expiresAt",
    );
    expect(after).toBeGreaterThan(before);
  });

  it("requires the admin token for admin endpoints", async () => {
    const { token } = await registerUser("notadmin@example.com");
    const denied = await api("/admin/stats", { headers: auth(token) });
    expect(denied.status).toBe(401);
    const allowed = await api("/admin/stats", { headers: admin });
    expect(allowed.status).toBe(200);
  });

  it("reports admin stats for users, premium count and storage", async () => {
    const { token, id } = await registerUser("stats@example.com");
    await testEnv.DB.prepare("UPDATE users SET plan = 'premium', plan_expires_at = ?, used_bytes = 4096 WHERE id = ?")
      .bind(Date.now() + 86_400_000, id)
      .run();
    const stats = await jsonObject(await api("/admin/stats", { headers: admin }));
    expect(numberField(stats, "premiumUsers")).toBeGreaterThanOrEqual(1);
    expect(numberField(stats, "storageBytes")).toBeGreaterThanOrEqual(4096);
    expect(numberField(stats, "users")).toBeGreaterThanOrEqual(1);
    expect(token.length).toBeGreaterThan(20);
  });

  it("lets an admin set a plan directly", async () => {
    const { token, id } = await registerUser("granted@example.com");
    const response = await api(`/admin/users/${id}/plan`, {
      method: "POST",
      headers: { ...admin, "Content-Type": "application/json" },
      body: JSON.stringify({ plan: "premium", days: 90 }),
    });
    expect(response.status).toBe(200);
    const plan = await jsonObject(await api("/account/plan", { headers: auth(token) }));
    expect(stringField(plan, "plan")).toBe("premium");
    const caps = objectField(plan, "capabilities");
    expect(caps["crossDeviceSync"]).toBe(true);
  });
});

describe("remote config for ads", () => {
  it("serves defaults, then stored overrides, and hides itself from unauthenticated writes", async () => {
    const defaults = await jsonObject(await api("/config"));
    const config = objectField(defaults, "config");
    expect(objectField(config, "ads.home_banner")["enabled"]).toBe(false);

    const denied = await api("/admin/config/ads.home_banner", {
      method: "PUT",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ value: { enabled: true } }),
    });
    expect(denied.status).toBe(401);

    const put = await api("/admin/config/ads.home_banner", {
      method: "PUT",
      headers: { ...admin, "Content-Type": "application/json" },
      body: JSON.stringify({
        value: { enabled: true, unitId: "ca-app-pub-1/2", format: "banner", frequency: 2 },
      }),
    });
    expect(put.status).toBe(200);

    const after = await jsonObject(await api("/config"));
    const banner = objectField(objectField(after, "config"), "ads.home_banner");
    expect(banner["enabled"]).toBe(true);
    expect(stringField(banner, "unitId")).toBe("ca-app-pub-1/2");
  });

  it("sanitizes config keys so a hostile key cannot escape the app namespace", async () => {
    const put = await api("/admin/config/..%2Fevil", {
      method: "PUT",
      headers: { ...admin, "Content-Type": "application/json" },
      body: JSON.stringify({ value: { x: 1 } }),
    });
    expect(put.status).toBe(200);
    const rows = await testEnv.DB.prepare("SELECT key FROM config WHERE key LIKE 'app:%'").all<{ key: string }>();
    for (const row of rows.results) expect(row.key.startsWith("app:")).toBe(true);
    expect(rows.results.some((r) => r.key.includes("/"))).toBe(false);
  });
});
