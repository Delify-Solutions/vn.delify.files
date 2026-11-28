import { HTTPException } from "hono/http-exception";
import { nowMs, type Env, type ProductRow } from "../types";
import { audit, requireAdmin, requireUser, type App } from "../session";
import { readJson, safeId, str } from "../http";
import {
  METHOD_LABELS,
  createOrder,
  offeredMethods,
  paymentSettings,
  vietQrUrl,
  MAX_PENDING_ORDERS,
} from "../payments/checkout";
import { formatUsdt, formatVnd } from "../payments/amounts";
import { normalizeFor, type PaymentKind } from "../payments/providers";
import { ingestTransaction, resolveTransaction } from "../payments/reconcile";
import { decryptSecrets, encryptSecrets, newWebhookKey } from "../payments/secrets";

/**
 * Customer-facing gateway checkout.
 *
 * Ported from derouter `/api/account/orders`. Replaces the earlier "ask an admin for
 * a code" flow: the order page shows the exact amount and memo, and the payment
 * arrives either by SePay webhook or by polling, then activates the plan.
 */
export function registerCheckoutRoutes(app: App) {
  /** Which plans exist, with the methods each one can be paid by right now. */
  app.get("/billing/plans", async (c) => {
    const rows = await c.env.DB.prepare(
      "SELECT * FROM products WHERE active = 1 ORDER BY sort_order ASC, price_vnd ASC",
    ).all<ProductRow>();
    const plans = [];
    for (const product of rows.results) {
      plans.push({
        id: product.id,
        title: product.title,
        description: product.description,
        priceVnd: product.price_vnd,
        priceUsdt: product.price_usdt,
        periodDays: product.period_days,
        benefits: JSON.parse(product.benefits) as string[],
        methods: (await offeredMethods(c.env, product)).map((m) => ({
          method: m.method,
          label: m.label,
          currency: m.currency,
          amount: m.amount,
        })),
      });
    }
    return c.json({ plans, maxPendingOrders: MAX_PENDING_ORDERS });
  });

  /** Creates a pending order and returns everything the order page needs. */
  app.post("/billing/orders", async (c) => {
    const user = await requireUser(c.env, c.req.header("Authorization") ?? null);
    const body = await readJson(c.req.raw);
    const productId = str(body, "productId") || str(body, "planId");
    const method = str(body, "method", "vietqr");
    const product = await c.env.DB.prepare("SELECT * FROM products WHERE id = ? AND active = 1")
      .bind(productId)
      .first<ProductRow>();
    if (!product) throw new HTTPException(404, { message: "product_not_found" });

    const order = await createOrder(c.env, { userId: user.id, product, method });
    const settings = await paymentSettings(c.env);

    const transfer =
      method === "vietqr" && order.providerConfig
        ? {
            bankBin: String(order.providerConfig["bankBin"] ?? ""),
            bankName: String(order.providerConfig["bankName"] ?? ""),
            accountNumber: String(order.providerConfig["accountNumber"] ?? ""),
            accountHolder: String(order.providerConfig["accountHolder"] ?? ""),
            qrUrl: vietQrUrl({
              bankBin: String(order.providerConfig["bankBin"] ?? ""),
              accountNumber: String(order.providerConfig["accountNumber"] ?? ""),
              accountHolder: String(order.providerConfig["accountHolder"] ?? ""),
              amount: order.amount,
              content: order.paymentCode,
            }),
          }
        : method === "binance"
          ? {
              uid: String(order.providerConfig["uid"] ?? ""),
              accountName: String(order.providerConfig["accountName"] ?? ""),
              qrUrl: String(order.providerConfig["qrUrl"] ?? "") || null,
            }
          : null;

    return c.json({
      id: order.id,
      paymentCode: order.paymentCode,
      method: order.method,
      methodLabel: METHOD_LABELS[order.method] ?? order.method,
      currency: order.currency,
      amount: order.amount,
      amountText: order.currency === "VND" ? formatVnd(order.amount) : `${formatUsdt(order.amount)} USDT`,
      expiresAt: order.expiresAt,
      ttlMinutes: settings.ttlMinutes,
      providerName: order.providerName,
      transfer,
      instruction:
        method === "vietqr"
          ? "Nhập đúng nội dung chuyển khoản, nếu sai hệ thống không tự kích hoạt được"
          : method === "binance"
            ? "Ghi mã vào ô Note khi chuyển Binance Pay"
            : "Chuyển khoản rồi gửi mã đơn cho hỗ trợ để được kích hoạt",
    });
  });

  /** Order status; the page polls this every 5 seconds while pending. */
  app.get("/billing/orders/:id", async (c) => {
    const user = await requireUser(c.env, c.req.header("Authorization") ?? null);
    const row = await c.env.DB.prepare("SELECT * FROM payment_orders WHERE id = ? AND user_id = ?")
      .bind(c.req.param("id"), user.id)
      .first<{
        id: string;
        status: string;
        payment_code: string;
        pay_currency: string;
        pay_amount: number;
        expires_at: number;
        created_at: number;
        paid_at: number | null;
      }>();
    if (!row) throw new HTTPException(404, { message: "order_not_found" });
    return c.json({
      id: row.id,
      status: row.status,
      paymentCode: row.payment_code,
      currency: row.pay_currency,
      amount: row.pay_amount,
      amountText: row.pay_currency === "VND" ? formatVnd(row.pay_amount) : `${formatUsdt(row.pay_amount)} USDT`,
      expiresAt: row.expires_at,
      createdAt: row.created_at,
      paidAt: row.paid_at,
    });
  });

  /** The customer cancels their own pending order. */
  app.post("/billing/orders/:id/cancel", async (c) => {
    const user = await requireUser(c.env, c.req.header("Authorization") ?? null);
    const result = await c.env.DB.prepare(
      "UPDATE payment_orders SET status = 'cancelled' WHERE id = ? AND user_id = ? AND status = 'pending'",
    )
      .bind(c.req.param("id"), user.id)
      .run();
    if (!result.meta.changed_db) throw new HTTPException(400, { message: "order_not_cancellable" });
    return c.json({ ok: true });
  });

  // ------------------------------------------------------------- admin: gateways

  // ------------------------------------------------------- admin: OAuth clients

  /** Lists every provider with whether it is usable, without echoing secrets. */
  app.get("/admin/oauth/providers", async (c) => {
    await requireAdmin(c.env, c.req.header("Authorization") ?? null);
    const rows = await c.env.DB.prepare(
      "SELECT id, client_id, client_secret, is_active, updated_at FROM oauth_providers",
    ).all<{ id: string; client_id: string; client_secret: string; is_active: number; updated_at: number }>();
    const byId = new Map(rows.results.map((r) => [r.id, r]));

    const catalogue = [
      { id: "google", name: "Google", env: ["GOOGLE_CLIENT_ID", "GOOGLE_CLIENT_SECRET"] },
      { id: "microsoft", name: "Microsoft / Outlook", env: ["MICROSOFT_CLIENT_ID", "MICROSOFT_CLIENT_SECRET"] },
      { id: "discord", name: "Discord", env: ["DISCORD_CLIENT_ID", "DISCORD_CLIENT_SECRET"] },
      { id: "telegram", name: "Telegram", env: ["TELEGRAM_CLIENT_ID", "TELEGRAM_CLIENT_SECRET"] },
    ];

    const providers = [];
    for (const entry of catalogue) {
      const row = byId.get(entry.id);
      let dashboardSecretSet = false;
      if (row) {
        try {
          const secrets = await decryptSecrets(c.env, row.client_secret);
          dashboardSecretSet = Boolean(secrets.clientSecret);
        } catch {
          dashboardSecretSet = false;
        }
      }
      const envSet = entry.env.every((name) => Boolean((c.env as unknown as Record<string, unknown>)[name]));
      providers.push({
        id: entry.id,
        name: entry.name,
        source: row ? "dashboard" : envSet ? "environment" : "none",
        clientId: row?.client_id ?? "",
        secretSet: row ? dashboardSecretSet : envSet,
        isActive: row ? row.is_active === 1 : envSet,
        updatedAt: row?.updated_at ?? null,
        envVars: entry.env,
        callbackUrl: `${String(c.env.PUBLIC_URL ?? "").replace(/\/$/, "")}/auth/relay/callback`,
      });
    }
    return c.json({ providers });
  });

  /** Saves (or replaces) one provider's client. Secret is encrypted, never returned. */
  app.put("/admin/oauth/providers/:id", async (c) => {
    const actor = await requireAdmin(c.env, c.req.header("Authorization") ?? null);
    const id = safeId(c.req.param("id"));
    if (!["google", "microsoft", "discord", "telegram"].includes(id)) {
      throw new HTTPException(400, { message: "unknown_provider" });
    }
    const body = await readJson(c.req.raw);
    const clientId = str(body, "clientId").trim();
    const clientSecret = str(body, "clientSecret").trim();
    if (!clientId || !clientSecret) throw new HTTPException(400, { message: "credentials_required" });

    const encrypted = await encryptSecrets(c.env, { clientSecret });
    await c.env.DB.prepare(
      `INSERT INTO oauth_providers (id, client_id, client_secret, is_active, updated_at)
       VALUES (?, ?, ?, 1, ?)
       ON CONFLICT(id) DO UPDATE SET
         client_id = excluded.client_id, client_secret = excluded.client_secret,
         is_active = 1, updated_at = excluded.updated_at`,
    )
      .bind(id, clientId, encrypted, nowMs())
      .run();
    await audit(c.env, actor, "oauth.save", id);
    return c.json({ ok: true, id });
  });

  /** Enables or disables a provider without deleting the saved client. */
  app.post("/admin/oauth/providers/:id/active", async (c) => {
    const actor = await requireAdmin(c.env, c.req.header("Authorization") ?? null);
    const id = safeId(c.req.param("id"));
    const body = await readJson(c.req.raw);
    const active = body["active"] !== false;
    const result = await c.env.DB.prepare("UPDATE oauth_providers SET is_active = ?, updated_at = ? WHERE id = ?")
      .bind(active ? 1 : 0, nowMs(), id)
      .run();
    if (!result.meta.changed_db) throw new HTTPException(404, { message: "provider_not_saved" });
    await audit(c.env, actor, "oauth.active", id, String(active));
    return c.json({ ok: true, active });
  });

  app.delete("/admin/oauth/providers/:id", async (c) => {
    const actor = await requireAdmin(c.env, c.req.header("Authorization") ?? null);
    const id = safeId(c.req.param("id"));
    await c.env.DB.prepare("DELETE FROM oauth_providers WHERE id = ?").bind(id).run();
    await audit(c.env, actor, "oauth.delete", id);
    return c.json({ ok: true });
  });

  /** Payment settings: memo prefix, order TTL, manual orders switch. */
  app.get("/admin/payments/settings", async (c) => {
    await await requireAdmin(c.env, c.req.header("Authorization") ?? null);
    return c.json(await paymentSettings(c.env));
  });

  app.put("/admin/payments/settings", async (c) => {
    const actor = await await requireAdmin(c.env, c.req.header("Authorization") ?? null);
    const body = await readJson(c.req.raw);
    const updates: [string, string][] = [];
    const prefix = str(body, "prefix");
    if (prefix) {
      if (!/^[A-Za-z]{2,6}$/.test(prefix)) {
        throw new HTTPException(400, { message: "invalid_prefix" });
      }
      updates.push(["pay:prefix", prefix.toUpperCase()]);
    }
    if (body["ttlMinutes"] !== undefined) {
      const ttl = Number(body["ttlMinutes"]);
      if (!Number.isFinite(ttl) || ttl < 10 || ttl > 1440) {
        throw new HTTPException(400, { message: "invalid_ttl" });
      }
      updates.push(["pay:ttlMinutes", String(Math.floor(ttl))]);
    }
    if (body["allowManual"] !== undefined) {
      updates.push(["pay:allowManual", body["allowManual"] === false ? "0" : "1"]);
    }
    for (const [key, value] of updates) {
      await c.env.DB.prepare(
        "INSERT INTO config (key, value, updated_at) VALUES (?, ?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at",
      )
        .bind(key, value, nowMs())
        .run();
    }
    await audit(c.env, actor, "payment.settings", null, JSON.stringify(Object.fromEntries(updates)));
    return c.json(await paymentSettings(c.env));
  });

  app.get("/admin/payments/providers", async (c) => {
    await await requireAdmin(c.env, c.req.header("Authorization") ?? null);
    const rows = await c.env.DB.prepare(
      "SELECT * FROM payment_providers ORDER BY sort_order ASC, created_at ASC",
    ).all<{ id: string; kind: string; name: string; config: string; secrets: string; is_active: number }>();
    const providers = [];
    for (const row of rows.results) {
      const secrets = await decryptSecrets(c.env, row.secrets).catch(() => ({}));
      providers.push({
        id: row.id,
        kind: row.kind,
        name: row.name,
        config: JSON.parse(row.config) as Record<string, unknown>,
        isActive: row.is_active === 1,
        // Secrets are never echoed: only whether each is set and its last 4 chars.
        secrets: Object.fromEntries(
          Object.entries(secrets).map(([name, value]) => [
            name,
            value ? `đã lưu (…${value.slice(-4)})` : null,
          ]),
        ),
      });
    }
    return c.json({ providers });
  });

  app.post("/admin/payments/providers", async (c) => {
    const actor = await await requireAdmin(c.env, c.req.header("Authorization") ?? null);
    const body = await readJson(c.req.raw);
    const kind = str(body, "kind");
    if (!["sepay", "web2m", "binance"].includes(kind)) {
      throw new HTTPException(400, { message: "invalid_kind" });
    }
    const rawConfig = body["config"];
    const config =
      rawConfig && typeof rawConfig === "object" && !Array.isArray(rawConfig)
        ? (rawConfig as Record<string, unknown>)
        : {};
    const rawSecrets = body["secrets"];
    const secretsInput: Record<string, string> = {};
    if (rawSecrets && typeof rawSecrets === "object" && !Array.isArray(rawSecrets)) {
      for (const [name, value] of Object.entries(rawSecrets as Record<string, unknown>)) {
        if (typeof value === "string" && value) secretsInput[name] = value;
      }
    }
    if (kind === "sepay" && !secretsInput.webhookKey) secretsInput.webhookKey = newWebhookKey();

    const id = crypto.randomUUID();
    const now = nowMs();
    await c.env.DB.prepare(
      `INSERT INTO payment_providers
         (id, kind, name, config, secrets, is_active, sort_order, poll_interval_seconds, created_at, updated_at)
       VALUES (?, ?, ?, ?, ?, 1, 0, 60, ?, ?)`,
    )
      .bind(
        id,
        kind,
        str(body, "name", kind),
        JSON.stringify(config),
        await encryptSecrets(c.env, secretsInput),
        now,
        now,
      )
      .run();
    await audit(c.env, actor, "provider.create", id, kind);
    return c.json({ id });
  });

  app.get("/admin/payments/transactions", async (c) => {
    await await requireAdmin(c.env, c.req.header("Authorization") ?? null);
    const status = c.req.query("status");
    const rows = await envQuery(
      c.env,
      `SELECT t.*, o.user_id AS order_user FROM payment_transactions t
        LEFT JOIN payment_orders o ON o.id = t.order_id
        ${status ? "WHERE t.status = ?" : ""}
        ORDER BY t.received_at DESC LIMIT 100`,
      status ? [status] : [],
    );
    return c.json({
      transactions: rows.map((row) => ({
        id: row["id"],
        providerId: row["provider_id"],
        kind: row["kind"],
        amount: row["amount"],
        currency: row["currency"],
        content: row["content"],
        status: row["status"],
        reason: row["reason"],
        orderId: row["order_id"],
        receivedAt: row["received_at"],
      })),
    });
  });

  app.post("/admin/payments/transactions/:id/resolve", async (c) => {
    const actor = await await requireAdmin(c.env, c.req.header("Authorization") ?? null);
    const body = await readJson(c.req.raw);
    const action = str(body, "action", "assign") === "dismiss" ? "dismiss" : "assign";
    const result = await resolveTransaction(c.env, {
      transactionId: c.req.param("id"),
      action,
      orderId: str(body, "orderId") || null,
      actor,
      note: str(body, "note"),
    });
    if (!result.ok) throw new HTTPException(400, { message: result.error ?? "not_resolved" });
    return c.json({ ok: true });
  });

  /**
   * Dry run: fetch recent provider transactions and report what reconciliation
   * WOULD decide, without storing a row or touching an order.
   */
  app.post("/admin/payments/providers/:id/test", async (c) => {
    await await requireAdmin(c.env, c.req.header("Authorization") ?? null);
    const provider = await c.env.DB.prepare("SELECT * FROM payment_providers WHERE id = ?")
      .bind(c.req.param("id"))
      .first<{ id: string; kind: string; config: string; secrets: string }>();
    if (!provider) throw new HTTPException(404, { message: "provider_not_found" });

    const settings = await c.env.DB.prepare("SELECT value FROM config WHERE key = 'pay:prefix'").first<{
      value: string;
    }>();
    const prefix = settings?.value ?? "DF";

    // Only SePay exposes a documented read API; the others report what the poller
    // would do with an empty fetch instead of pretending to be verified.
    if (provider.kind !== "sepay") {
      return c.json({
        supported: false,
        message:
          "Chỉ SePay có API đọc giao dịch. Provider này được xác thực bằng webhook (SePay) hoặc sẽ được poller kiểm tra.",
      });
    }
    const secrets = await decryptSecrets(c.env, provider.secrets);
    if (!secrets.apiToken) {
      return c.json({
        supported: true,
        transactions: [],
        message: "Chưa cấu hình API token; chỉ webhook hoạt động. Thêm token để chạy thử.",
      });
    }

    const response = await fetch("https://userapi.sepay.vn/v2/transactions?limit=20", {
      headers: { Authorization: `Bearer ${secrets.apiToken}` },
    });
    if (!response.ok) {
      return c.json({ supported: true, transactions: [], message: `SePay trả về HTTP ${response.status}` });
    }
    const payload: unknown = await response.json();
    const raw = Array.isArray(payload)
      ? payload
      : ((payload as { transactions?: unknown[] } | null)?.transactions ?? []);
    const transactions: unknown[] = [];
    for (const item of raw.slice(0, 20)) {
      const tx = normalizeFor("sepay", item as Record<string, unknown>);
      if (!tx) continue;
      const decision = await ingestTransaction(c.env, {
        providerId: provider.id,
        kind: provider.kind,
        tx,
        via: "poll",
        prefix,
        dryRun: true,
      });
      transactions.push({
        amount: tx.amount,
        currency: tx.currency,
        content: tx.content,
        outcome: decision.outcome,
        reason: decision.reason ?? null,
        orderId: decision.orderId ?? null,
      });
    }
    return c.json({ supported: true, transactions });
  });
}

/** Small helper so admin queries can take optional filters. */
async function envQuery(env: Env, sql: string, params: unknown[]): Promise<Record<string, unknown>[]> {
  let statement = env.DB.prepare(sql);
  if (params.length > 0) statement = statement.bind(...params);
  const rows = await statement.all<Record<string, unknown>>();
  return rows.results;
}

export type { PaymentKind };
