import { HTTPException } from "hono/http-exception";
import { nowMs } from "../types";
import { audit, requireAdmin, type App } from "../session";
import { bool, num, readJson, safeId, str, strArray } from "../http";

/**
 * Remote configuration: ad units and app-wide flags, editable from the admin panel so the
 * app can change placement or turn ads off for premium without shipping an update.
 *
 * Shapes:
 *  - `ads.home_banner`: { enabled, unitId, format, frequency }
 *  - `ads.file_list`:   { enabled, unitId, format: "native"|"banner", every }
 *  - `features`:        { webApp: boolean, sharedFolders: boolean, minPremiumDays: number }
 */
const DEFAULTS: Record<string, unknown> = {
  "ads.home_banner": { enabled: false, unitId: "", format: "banner", frequency: 1 },
  "ads.file_list": { enabled: false, unitId: "", format: "native", every: 8 },
  features: { webApp: true, sharedFolders: true, minPremiumDays: 30 },
};

export function registerConfigRoutes(app: App) {
  /** Public: what the client needs to render ads and lock/unlock premium features. */
  app.get("/config", async (c) => {
    const rows = await c.env.DB.prepare("SELECT key, value FROM config WHERE key LIKE 'app:%'").all<{
      key: string;
      value: string;
    }>();
    const stored = new Map(rows.results.map((r) => [r.key.replace(/^app:/, ""), safeParse(r.value)]));
    const merged: Record<string, unknown> = { ...DEFAULTS };
    for (const [key, value] of stored) merged[key] = value;
    return c.json({ config: merged, version: 1 });
  });

  // ---------------------------------------------------------------- admin

  app.get("/admin/config", async (c) => {
    await await requireAdmin(c.env, c.req.header("Authorization") ?? null);
    const rows = await c.env.DB.prepare("SELECT key, value, updated_at FROM config WHERE key LIKE 'app:%' ORDER BY key").all<{
      key: string;
      value: string;
      updated_at: number;
    }>();
    return c.json({
      config: rows.results.map((r) => ({
        key: r.key.replace(/^app:/, ""),
        value: safeParse(r.value),
        updatedAt: r.updated_at,
      })),
    });
  });

  app.put("/admin/config/:key", async (c) => {
    const actor = await await requireAdmin(c.env, c.req.header("Authorization") ?? null);
    const key = c.req.param("key").replace(/[^a-z0-9_.-]/gi, "");
    if (!key) throw new HTTPException(400, { message: "invalid_key" });
    const body = await readJson(c.req.raw);
    const value = body["value"];
    if (value === undefined) throw new HTTPException(400, { message: "value_required" });
    await c.env.DB.prepare(
      "INSERT INTO config (key, value, updated_at) VALUES (?, ?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at",
    )
      .bind(`app:${key}`, JSON.stringify(value), nowMs())
      .run();
    await audit(c.env, actor, "config.update", key);
    return c.json({ key, value });
  });

  app.delete("/admin/config/:key", async (c) => {
    const actor = await await requireAdmin(c.env, c.req.header("Authorization") ?? null);
    const key = c.req.param("key").replace(/[^a-z0-9_.-]/gi, "");
    await c.env.DB.prepare("DELETE FROM config WHERE key = ?").bind(`app:${key}`).run();
    await audit(c.env, actor, "config.delete", key);
    return c.json({ ok: true });
  });

  // ------------------------------------------------------- products / ads

  app.get("/admin/products", async (c) => {
    await await requireAdmin(c.env, c.req.header("Authorization") ?? null);
    const rows = await c.env.DB.prepare("SELECT * FROM products ORDER BY sort_order ASC, price_vnd ASC").all();
    return c.json({ products: rows.results });
  });

  app.put("/admin/products/:id", async (c) => {
    const actor = await await requireAdmin(c.env, c.req.header("Authorization") ?? null);
    const id = safeId(c.req.param("id"));
    const body = await readJson(c.req.raw);
    if (!id) throw new HTTPException(400, { message: "invalid_id" });
    const now = nowMs();
    await c.env.DB.prepare(
      `INSERT INTO products (id, title, description, price_vnd, period_days, benefits, active, sort_order, updated_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
       ON CONFLICT(id) DO UPDATE SET
         title = excluded.title, description = excluded.description, price_vnd = excluded.price_vnd,
         period_days = excluded.period_days, benefits = excluded.benefits, active = excluded.active,
         sort_order = excluded.sort_order, updated_at = excluded.updated_at`,
    )
      .bind(
        id,
        str(body, "title", "Premium").slice(0, 120),
        str(body, "description").slice(0, 600),
        Math.max(num(body, "priceVnd", 0), 0),
        Math.max(num(body, "periodDays", 30), 1),
        JSON.stringify(strArray(body, "benefits")),
        bool(body, "active", true) ? 1 : 0,
        num(body, "sortOrder", 0),
        now,
      )
      .run();
    await audit(c.env, actor, "product.upsert", id);
    return c.json({ id });
  });

  app.get("/admin/stats", async (c) => {
    await await requireAdmin(c.env, c.req.header("Authorization") ?? null);
    const users = await c.env.DB.prepare(
      "SELECT COUNT(*) AS total, SUM(CASE WHEN plan = 'premium' THEN 1 ELSE 0 END) AS premium FROM users",
    ).first<{ total: number; premium: number }>();
    const storage = await c.env.DB.prepare("SELECT COALESCE(SUM(used_bytes), 0) AS bytes FROM users").first<{
      bytes: number;
    }>();
    const orders = await c.env.DB.prepare("SELECT COUNT(*) AS total FROM config WHERE key LIKE 'order:%'").first<{
      total: number;
    }>();
    return c.json({
      users: users?.total ?? 0,
      premiumUsers: users?.premium ?? 0,
      storageBytes: storage?.bytes ?? 0,
      orders: orders?.total ?? 0,
    });
  });
}

function safeParse(value: string): unknown {
  try {
    return JSON.parse(value);
  } catch {
    return value;
  }
}
