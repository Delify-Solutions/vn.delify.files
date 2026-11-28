import { beforeEach, describe, expect, it } from "vitest";
import { api, auth, registerUser, testEnv } from "./helpers";
import { jsonObject, numberField, objectField, stringField } from "./json";

/**
 * End-to-end gateway checkout on real D1: plan → order → SePay webhook → premium.
 * Every assertion here is something that could quietly take a customer's money.
 */

const admin = { Authorization: "Bearer test-admin-token" };
const PREFIX = "TST";

/** The one receiving account every test in this file uses (seeded in beforeEach). */
let provider: { id: string; webhookKey: string };

async function seedPlan() {
  await api("/admin/products/gw-month", {
    method: "PUT",
    headers: { ...admin, "Content-Type": "application/json" },
    body: JSON.stringify({
      title: "Gateway tháng",
      priceVnd: 250000,
      priceUsdt: 10,
      periodDays: 30,
      benefits: ["Đồng bộ"],
    }),
  });
  await testEnv.DB.prepare("UPDATE products SET price_vnd = 250000, price_usdt = ? WHERE id = 'gw-month'")
    .bind(10)
    .run();
  await api("/admin/payments/settings", {
    method: "PUT",
    headers: { ...admin, "Content-Type": "application/json" },
    body: JSON.stringify({ prefix: PREFIX, ttlMinutes: 30, allowManual: false }),
  });
}

async function seedSepayProvider(): Promise<{ id: string; webhookKey: string }> {
  const response = await api("/admin/payments/providers", {
    method: "POST",
    headers: { ...admin, "Content-Type": "application/json" },
    body: JSON.stringify({
      kind: "sepay",
      name: "VCB chính",
      config: {
        bankBin: "970436",
        bankName: "Vietcombank",
        accountNumber: "0071001234567",
        accountHolder: "DELIFY SOLUTIONS",
      },
      secrets: { apiToken: "tok_live_abcd1234" },
    }),
  });
  const id = stringField(await jsonObject(response), "id");
  const row = await testEnv.DB.prepare("SELECT secrets FROM payment_providers WHERE id = ?")
    .bind(id)
    .first<{ secrets: string }>();
  // The webhook key is generated on creation; read it via the API's own decryptor.
  const { decryptSecrets } = await import("../src/payments/secrets");
  const secrets = await decryptSecrets(testEnv, row?.secrets ?? null);
  return { id, webhookKey: secrets.webhookKey ?? "" };
}

async function createOrder(token: string, method = "vietqr") {
  const response = await api("/billing/orders", {
    method: "POST",
    headers: { ...auth(token), "Content-Type": "application/json" },
    body: JSON.stringify({ productId: "gw-month", method }),
  });
  expect(response.status).toBe(200);
  return jsonObject(response);
}

/** SePay timestamps are Vietnam time (UTC+7); send "now" so it lands inside the order window. */
function vnTimestamp(date = new Date()): string {
  const vn = new Date(date.getTime() + 7 * 60 * 60 * 1000);
  return vn.toISOString().replace("T", " ").slice(0, 19);
}

function webhookBody(code: string, amount: number, overrides: Record<string, unknown> = {}) {
  return {
    id: 900000 + Math.floor(Math.random() * 1000),
    gateway: "Vietcombank",
    transactionDate: vnTimestamp(),
    accountNumber: "0071001234567",
    content: `CK ${code}`,
    transferType: "in",
    transferAmount: amount,
    referenceCode: `FT${Math.floor(Math.random() * 1e11)}`,
    ...overrides,
  };
}

async function postWebhook(key: string, body: unknown) {
  return api("/api/payments/sepay/webhook", {
    method: "POST",
    headers: { "Content-Type": "application/json", Authorization: `Apikey ${key}` },
    body: JSON.stringify(body),
  });
}

describe("gateway checkout", () => {
  // The worker's D1 is shared across tests in this file, so each test resets the
  // gateway tables it depends on instead of relying on another test's leftovers.
  beforeEach(async () => {
    await testEnv.DB.prepare("DELETE FROM payment_transactions").run();
    await testEnv.DB.prepare("DELETE FROM payment_orders").run();
    await testEnv.DB.prepare("DELETE FROM payment_providers").run();
    await seedPlan();
    provider = await seedSepayProvider();
  });

  it("lists plans with only the methods that have a receiving account", async () => {
    await testEnv.DB.prepare("UPDATE payment_providers SET is_active = 0").run();
    const before = await jsonObject(await api("/billing/plans"));
    const planBefore = (before["plans"] as { id: string; methods: unknown[] }[]).find((p) => p.id === "gw-month");
    // No provider yet: only the admin switch could offer a method, and it is off.
    expect(planBefore?.methods ?? []).toHaveLength(0);

    await testEnv.DB.prepare("UPDATE payment_providers SET is_active = 1").run();
    const after = await jsonObject(await api("/billing/plans"));
    const planAfter = (after["plans"] as { id: string; methods: { method: string; currency: string }[] }[]).find(
      (p) => p.id === "gw-month",
    );
    expect(planAfter?.methods.map((m) => m.method)).toContain("vietqr");
    expect(planAfter?.methods.find((m) => m.method === "vietqr")?.currency).toBe("VND");
  });

  it("creates a VietQR order with an exact amount and a memo code", async () => {
    const { token } = await registerUser("gateway@example.com");
    const order = await createOrder(token);
    expect(stringField(order, "paymentCode")).toMatch(new RegExp(`^${PREFIX}[A-Z0-9]{8}$`));
    expect(numberField(order, "amount")).toBe(250000);
    expect(stringField(order, "amountText")).toBe("250.000đ");
    expect(stringField(order, "currency")).toBe("VND");
    const transfer = objectField(order, "transfer");
    expect(stringField(transfer, "accountNumber")).toBe("0071001234567");
    expect(stringField(transfer, "qrUrl")).toContain("img.vietqr.io");
    expect(stringField(order, "instruction")).toContain("nội dung chuyển khoản");
  });

  it("refuses a method the plan does not offer", async () => {
    const { token } = await registerUser("nomethod@example.com");
    const response = await api("/billing/orders", {
      method: "POST",
      headers: { ...auth(token), "Content-Type": "application/json" },
      body: JSON.stringify({ productId: "gw-month", method: "binance" }),
    });
    expect(response.status).toBe(400);
  });

  it("rejects a webhook with the wrong key", async () => {
    const { token } = await registerUser("badkey@example.com");
    const order = await createOrder(token);
    const response = await postWebhook("wrong-key", webhookBody(stringField(order, "paymentCode"), 250000));
    expect(response.status).toBe(401);
  });

  it("activates premium when the exact amount arrives with the right memo", async () => {
    const { token, id } = await registerUser("paid@example.com");
    const order = await createOrder(token);
    const code = stringField(order, "paymentCode");

    const response = await postWebhook(provider.webhookKey, webhookBody(code, 250000));
    expect(response.status).toBe(200);
    expect(stringField(await jsonObject(response), "outcome")).toBe("matched");

    const plan = await jsonObject(await api("/account/plan", { headers: auth(token) }));
    expect(stringField(plan, "plan")).toBe("premium");

    const status = await jsonObject(await api(`/billing/orders/${stringField(order, "id")}`, { headers: auth(token) }));
    expect(stringField(status, "status")).toBe("paid");

    // Money arrived twice: the second delivery must not extend the plan again.
    const before = numberField(
      await jsonObject(await api("/billing/status", { headers: auth(token) })),
      "expiresAt",
    );
    await postWebhook(provider.webhookKey, webhookBody(code, 250000, {
      referenceCode: undefined,
      id: 1,
      transactionDate: vnTimestamp(),
      content: `CK ${code}`,
    }));
    const after = numberField(
      await jsonObject(await api("/billing/status", { headers: auth(token) })),
      "expiresAt",
    );
    expect(after).toBe(before);
    void id;
  });

  it("keeps a short payment as needs_review instead of granting the plan", async () => {
    const { token } = await registerUser("short@example.com");
    const order = await createOrder(token);

    const response = await postWebhook(provider.webhookKey, webhookBody(stringField(order, "paymentCode"), 249999));
    expect(stringField(await jsonObject(response), "outcome")).toBe("needs_review");

    const plan = await jsonObject(await api("/account/plan", { headers: auth(token) }));
    expect(stringField(plan, "plan")).toBe("free");

    const rows = await testEnv.DB.prepare(
      "SELECT status, reason FROM payment_transactions ORDER BY received_at DESC LIMIT 1",
    ).first<{ status: string; reason: string }>();
    expect(rows?.status).toBe("needs_review");
    expect(rows?.reason).toBe("amount_mismatch");
  });

  it("keeps a payment with no code as needs_review (no_code)", async () => {
    const response = await postWebhook(
      provider.webhookKey,
      webhookBody("", 250000, { content: "khach chuyen khoan khong ghi ma", referenceCode: "FTNOMEMO1" }),
    );
    expect(stringField(await jsonObject(response), "outcome")).toBe("needs_review");
    const row = await testEnv.DB.prepare(
      "SELECT reason FROM payment_transactions ORDER BY received_at DESC LIMIT 1",
    ).first<{ reason: string }>();
    expect(row?.reason).toBe("no_code");
  });

  it("does not let money in another account approve an order", async () => {
    const { token } = await registerUser("otheracct@example.com");
    const order = await createOrder(token);

    const response = await postWebhook(
      provider.webhookKey,
      webhookBody(stringField(order, "paymentCode"), 250000, {
        accountNumber: "9999999999999",
        referenceCode: "FTWRONGACCT",
      }),
    );
    expect(stringField(await jsonObject(response), "outcome")).toBe("needs_review");
    const plan = await jsonObject(await api("/account/plan", { headers: auth(token) }));
    expect(stringField(plan, "plan")).toBe("free");
  });

  it("admin can assign a needs_review payment to the order", async () => {
    const { token } = await registerUser("manual@example.com");
    const order = await createOrder(token);
    await postWebhook(provider.webhookKey, webhookBody(stringField(order, "paymentCode"), 1000, {
      referenceCode: "FTUNDERPAID",
    }));

    const tx = await testEnv.DB.prepare(
      "SELECT id FROM payment_transactions WHERE order_id = ? AND status = 'needs_review' LIMIT 1",
    )
      .bind(stringField(order, "id"))
      .first<{ id: string }>();
    expect(tx?.id).toBeTruthy();

    const resolved = await api(`/admin/payments/transactions/${tx!.id}/resolve`, {
      method: "POST",
      headers: { ...admin, "Content-Type": "application/json" },
      body: JSON.stringify({ action: "assign", orderId: stringField(order, "id") }),
    });
    expect(resolved.status).toBe(200);

    const plan = await jsonObject(await api("/account/plan", { headers: auth(token) }));
    expect(stringField(plan, "plan")).toBe("premium");
  });

  it("never echoes provider secrets", async () => {
    const listed = await jsonObject(await api("/admin/payments/providers", { headers: admin }));
    const entry = (listed["providers"] as Record<string, unknown>[]).find((p) => p["id"] === provider.id);
    const secrets = objectField(entry ?? {}, "secrets");
    expect(stringField(secrets, "webhookKey")).toContain("đã lưu (…");
    expect(stringField(secrets, "apiToken")).toContain("đã lưu (…");
    const text = JSON.stringify(listed);
    expect(text).not.toContain(provider.webhookKey);
    expect(text).not.toContain("tok_live_abcd1234");
  });

  it("expires stale orders so they stop holding a pending slot", async () => {
    const { token } = await registerUser("expiry@example.com");
    const order = await createOrder(token);
    await testEnv.DB.prepare("UPDATE payment_orders SET expires_at = ? WHERE id = ?")
      .bind(Date.now() - 60_000, stringField(order, "id"))
      .run();

    const { expireOrders } = await import("../src/payments/reconcile");
    const closed = await expireOrders(testEnv);
    expect(closed).toBeGreaterThanOrEqual(1);

    const status = await jsonObject(await api(`/billing/orders/${stringField(order, "id")}`, { headers: auth(token) }));
    expect(stringField(status, "status")).toBe("expired");
  });

  it("caps unpaid orders per customer", async () => {
    const { token } = await registerUser("pending@example.com");
    for (let i = 0; i < 5; i += 1) await createOrder(token);
    const response = await api("/billing/orders", {
      method: "POST",
      headers: { ...auth(token), "Content-Type": "application/json" },
      body: JSON.stringify({ productId: "gw-month", method: "vietqr" }),
    });
    expect(response.status).toBe(429);
  });
});
