import { HTTPException } from "hono/http-exception";
import { randomToken } from "../crypto";
import { intEnv, nowMs, type ProductRow, type UserRow } from "../types";
import { audit, isPremium, quotaFor, requireAdmin, requireUser, userDto, type App } from "../session";
import { num, readJson, safeId, str } from "../http";

/**
 * Premium billing without a payment gateway dependency.
 *
 * Flow: the app lists products → the user pays out-of-band (bank transfer / wallet) with
 * the order reference → an admin issues a redeem code → the app redeems it and the account
 * is upgraded server-side. This keeps the first release deployable today; a gateway can
 * later issue the same codes from a webhook without touching clients.
 */
export function registerBillingRoutes(app: App) {
  app.get("/billing/products", async (c) => {
    const rows = await c.env.DB.prepare(
      "SELECT * FROM products WHERE active = 1 ORDER BY sort_order ASC, price_vnd ASC",
    ).all<ProductRow>();
    return c.json({
      products: rows.results.map((p) => ({
        id: p.id,
        title: p.title,
        description: p.description,
        priceVnd: p.price_vnd,
        periodDays: p.period_days,
        benefits: JSON.parse(p.benefits) as string[],
      })),
    });
  });

  app.post("/billing/orders", async (c) => {
    const user = await requireUser(c.env, c.req.header("Authorization") ?? null);
    const body = await readJson(c.req.raw);
    const product = await c.env.DB.prepare("SELECT * FROM products WHERE id = ? AND active = 1")
      .bind(str(body, "productId"))
      .first<ProductRow>();
    if (!product) throw new HTTPException(404, { message: "product_not_found" });

    const reference = `DF${Date.now().toString(36).toUpperCase()}${randomToken(3).slice(0, 4).toUpperCase()}`;
    await c.env.DB.prepare("INSERT INTO config (key, value, updated_at) VALUES (?, ?, ?)")
      .bind(
        `order:${reference}`,
        JSON.stringify({
          userId: user.id,
          productId: product.id,
          amountVnd: product.price_vnd,
          createdAt: nowMs(),
          status: "pending",
        }),
        nowMs(),
      )
      .run();
    await audit(c.env, user.id, "order.created", reference, product.id);
    return c.json({
      reference,
      productId: product.id,
      amountVnd: product.price_vnd,
      instructions:
        "Chuyển khoản đúng số tiền với nội dung là mã đơn, rồi gửi mã đơn cho bộ phận hỗ trợ để nhận mã kích hoạt.",
    });
  });

  app.post("/billing/redeem", async (c) => {
    const user = await requireUser(c.env, c.req.header("Authorization") ?? null);
    const body = await readJson(c.req.raw);
    const code = str(body, "code").trim().toUpperCase();
    if (!code) throw new HTTPException(400, { message: "code_required" });

    const row = await c.env.DB.prepare("SELECT * FROM redeem_codes WHERE code = ?").bind(code).first<{
      code: string;
      product_id: string;
      redeemed_by: string | null;
    }>();
    if (!row || row.redeemed_by) throw new HTTPException(400, { message: "code_invalid" });

    const product = await c.env.DB.prepare("SELECT * FROM products WHERE id = ?")
      .bind(row.product_id)
      .first<ProductRow>();
    if (!product) throw new HTTPException(400, { message: "code_invalid" });

    const now = nowMs();
    const base = isPremium(user) && user.plan_expires_at ? user.plan_expires_at : now;
    const expiresAt = base + product.period_days * 24 * 60 * 60 * 1000;
    await c.env.DB.batch([
      c.env.DB.prepare("UPDATE redeem_codes SET redeemed_by = ?, redeemed_at = ? WHERE code = ?").bind(
        user.id,
        now,
        code,
      ),
      c.env.DB.prepare(
        "UPDATE users SET plan = 'premium', plan_expires_at = ?, quota_bytes = ?, updated_at = ? WHERE id = ?",
      ).bind(expiresAt, intEnv(c.env.PREMIUM_QUOTA_BYTES, 2 * 1024 * 1024 * 1024), now, user.id),
    ]);
    const updated: UserRow = (await c.env.DB.prepare("SELECT * FROM users WHERE id = ?")
      .bind(user.id)
      .first<UserRow>()) as UserRow;
    await audit(c.env, user.id, "plan.redeemed", code, product.id);
    return c.json({ plan: "premium", expiresAt, user: userDto(updated, c.env) });
  });

  app.get("/billing/status", async (c) => {
    const user = await requireUser(c.env, c.req.header("Authorization") ?? null);
    return c.json({
      plan: isPremium(user) ? "premium" : "free",
      expiresAt: user.plan_expires_at,
      quotaBytes: quotaFor(c.env, user),
      usedBytes: user.used_bytes,
    });
  });

  // ------------------------------------------------------------------ admin

  app.post("/admin/redeem-codes", async (c) => {
    const actor = requireAdmin(c.env, c.req.header("Authorization") ?? null);
    const body = await readJson(c.req.raw);
    const productId = str(body, "productId");
    const product = await c.env.DB.prepare("SELECT id FROM products WHERE id = ?").bind(productId).first();
    if (!product) throw new HTTPException(404, { message: "product_not_found" });
    const count = Math.min(Math.max(num(body, "count", 1), 1), 100);
    const prefix = (str(body, "prefix", "DF")).toUpperCase().replace(/[^A-Z0-9]/g, "").slice(0, 6) || "DF";
    const now = nowMs();
    const codes: string[] = [];
    for (let i = 0; i < count; i++) {
      const code = `${prefix}-${randomToken(9).replaceAll("-", "").replaceAll("_", "").slice(0, 12).toUpperCase()}`;
      await c.env.DB.prepare(
        "INSERT INTO redeem_codes (code, product_id, created_at) VALUES (?, ?, ?)",
      )
        .bind(code, productId, now)
        .run();
      codes.push(code);
    }
    await audit(c.env, actor, "codes.issued", productId, `${count} codes`);
    return c.json({ codes });
  });

  app.get("/admin/orders", async (c) => {
    requireAdmin(c.env, c.req.header("Authorization") ?? null);
    const rows = await c.env.DB.prepare(
      "SELECT key, value, updated_at FROM config WHERE key LIKE 'order:%' ORDER BY updated_at DESC LIMIT 200",
    ).all<{ key: string; value: string; updated_at: number }>();
    return c.json({
      orders: rows.results.map((r) => {
        const value = JSON.parse(r.value) as Record<string, unknown>;
        return { reference: r.key.replace("order:", ""), ...value, updatedAt: r.updated_at };
      }),
    });
  });

  /** Resolves an email or id to a user id so the admin panel can act on either. */
  app.get("/admin/lookup", async (c) => {
    requireAdmin(c.env, c.req.header("Authorization") ?? null);
    const query = (c.req.query("q") ?? "").trim().toLowerCase();
    if (!query) return c.json({ id: null });
    const row = await c.env.DB.prepare("SELECT id FROM users WHERE id = ? OR email = ?")
      .bind(query, query)
      .first<{ id: string }>();
    return c.json({ id: row?.id ?? null });
  });

  app.post("/admin/users/:id/plan", async (c) => {
    const actor = requireAdmin(c.env, c.req.header("Authorization") ?? null);
    const id = safeId(c.req.param("id"));
    const body = await readJson(c.req.raw);
    const plan = str(body, "plan") === "premium" ? "premium" : "free";
    const days = Math.max(num(body, "days", 30), 1);
    const now = nowMs();
    const expiresAt = plan === "premium" ? now + days * 24 * 60 * 60 * 1000 : null;
    const quota =
      plan === "premium"
        ? intEnv(c.env.PREMIUM_QUOTA_BYTES, 2 * 1024 * 1024 * 1024)
        : intEnv(c.env.FREE_QUOTA_BYTES, 50 * 1024 * 1024);
    await c.env.DB.prepare("UPDATE users SET plan = ?, plan_expires_at = ?, quota_bytes = ?, updated_at = ? WHERE id = ?")
      .bind(plan, expiresAt, quota, now, id)
      .run();
    await audit(c.env, actor, "user.plan", id, `${plan} ${plan === "premium" ? days : 0}d`);
    return c.json({ id, plan, expiresAt, quotaBytes: quota });
  });
}
