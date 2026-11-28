import { HTTPException } from "hono/http-exception";
import { nowMs, type Env } from "../types";
import { audit, requireAdmin, type App } from "../session";
import { bool, num, readJson, safeId, str } from "../http";

/**
 * Advertising.
 *
 * Two kinds of campaign live in the same table because the client treats a slot the
 * same way — it asks for one, gets a creative, and reports what happened:
 *
 *  - `image`: we host the creative in R2 and serve `/ads/img/<key>`; the click goes
 *    through `/ads/click/<id>` so a click can be counted and pointed at any URL.
 *  - `network`: a Google AdSense/AdMob unit or a Shopee affiliate link. We do not host
 *    anything; the client renders the network tag and still reports the impression so
 *    the dashboard shows which slot fired.
 *
 * Weight decides rotation when a slot has several live campaigns. Impressions and
 * clicks are incremented atomically in SQL, and rolled into `ad_daily` so the trend
 * survives a long history without scanning events.
 */

export const PLACEMENTS = ["home_banner", "file_list", "settings", "pre_unlock"] as const;
export const NETWORKS = ["google", "shopee", "custom"] as const;

interface CampaignRow {
  id: string;
  placement: string;
  kind: string;
  network: string | null;
  unit_id: string | null;
  title: string;
  body: string;
  image_key: string | null;
  click_url: string | null;
  weight: number;
  is_active: number;
  starts_at: number | null;
  ends_at: number | null;
  impressions: number;
  clicks: number;
  created_at: number;
  updated_at: number;
}

/** Live right now: active and inside its schedule window. */
function liveClause(now: number): { sql: string; params: number[] } {
  return {
    sql: "is_active = 1 AND (starts_at IS NULL OR starts_at <= ?) AND (ends_at IS NULL OR ends_at > ?)",
    params: [now, now],
  };
}

function dto(row: CampaignRow): Record<string, unknown> {
  return {
    id: row.id,
    placement: row.placement,
    kind: row.kind,
    network: row.network,
    unitId: row.unit_id,
    title: row.title,
    body: row.body,
    imageUrl: row.image_key ? `/ads/img/${row.image_key}` : null,
    clickUrl: row.click_url,
    weight: row.weight,
    isActive: row.is_active === 1,
    startsAt: row.starts_at,
    endsAt: row.ends_at,
    impressions: row.impressions,
    clicks: row.clicks,
    ctr: row.impressions > 0 ? Math.round((row.clicks / row.impressions) * 10_000) / 100 : 0,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  };
}

export function todayKey(now = nowMs()): string {
  return new Date(now).toISOString().slice(0, 10);
}

/**
 * Picks one live campaign for a slot.
 *
 * Weighted rotation rather than "first row": an admin who sets weights 70/30 expects
 * that ratio, and a slot with one campaign must not be starved by arithmetic.
 */
export function pickByWeight<T extends { weight: number }>(rows: T[], roll: number): T | null {
  if (rows.length === 0) return null;
  const total = rows.reduce((sum, row) => sum + Math.max(row.weight, 0), 0);
  if (total <= 0) return rows[0] ?? null;
  let cursor = roll % total;
  for (const row of rows) {
    cursor -= Math.max(row.weight, 0);
    if (cursor < 0) return row;
  }
  return rows[rows.length - 1] ?? null;
}

export function registerAdRoutes(app: App) {
  /**
   * What the app renders for a slot. Unauthenticated on purpose: ads must not require a
   * login, and the response carries no user data.
   */
  app.get("/ads/slot/:placement", async (c) => {
    const placement = safeId(c.req.param("placement"));
    if (!PLACEMENTS.includes(placement as (typeof PLACEMENTS)[number])) {
      throw new HTTPException(400, { message: "unknown_placement" });
    }
    const now = nowMs();
    const live = liveClause(now);
    const rows = await c.env.DB.prepare(
      `SELECT * FROM ad_campaigns WHERE placement = ? AND ${live.sql} ORDER BY id`,
    )
      .bind(placement, ...live.params)
      .all<CampaignRow>();

    const chosen = pickByWeight(rows.results, Math.floor(Math.random() * 1_000_000));
    if (!chosen) return c.json({ campaign: null });

    await countImpression(c.env, chosen.id, now);
    // Report the post-increment counter: the row was read before this impression.
    return c.json({ campaign: dto({ ...chosen, impressions: chosen.impressions + 1 }) });
  });

  /** Click-through redirect. Counted, then 302 to the advertiser's URL. */
  app.get("/ads/click/:id", async (c) => {
    const id = safeId(c.req.param("id"));
    const row = await c.env.DB.prepare("SELECT id, click_url FROM ad_campaigns WHERE id = ?")
      .bind(id)
      .first<{ id: string; click_url: string | null }>();
    if (!row) throw new HTTPException(404, { message: "campaign_not_found" });
    await countClick(c.env, id, nowMs());
    const target = row.click_url;
    if (!target) return c.json({ ok: true });
    return c.redirect(target, 302);
  });

  /**
   * Serves an uploaded creative straight out of R2.
   *
   * The key contains a dot (`<id>-<ts>.png`), so it is validated by an explicit
   * pattern rather than `safeId`, which strips everything outside `[A-Za-z0-9_-]`.
   */
  app.get("/ads/img/:key", async (c) => {
    const name = c.req.param("key");
    if (!/^[A-Za-z0-9_-]{1,80}\.(png|jpg|jpeg|webp|gif)$/.test(name)) {
      throw new HTTPException(400, { message: "invalid_image_key" });
    }
    const key = `ads/${name}`;
    const object = await c.env.OBJECTS.get(key);
    if (!object) throw new HTTPException(404, { message: "image_not_found" });
    return new Response(object.body, {
      headers: {
        "Content-Type": object.httpMetadata?.contentType ?? "image/png",
        "Cache-Control": "public, max-age=86400",
        ETag: object.httpEtag,
      },
    });
  });

  // ------------------------------------------------------------------ admin

  app.get("/admin/ads", async (c) => {
    await requireAdmin(c.env, c.req.header("Authorization") ?? null);
    const rows = await c.env.DB.prepare("SELECT * FROM ad_campaigns ORDER BY created_at DESC")
      .all<CampaignRow>();
    return c.json({ campaigns: rows.results.map(dto), placements: PLACEMENTS, networks: NETWORKS });
  });

  /**
   * Creates or updates a campaign. An image campaign must carry a creative: either an
   * `imageBase64` in the same request (small creatives) or a key uploaded beforehand
   * with `PUT /admin/ads/image`.
   */
  app.put("/admin/ads/:id", async (c) => {
    const actor = await requireAdmin(c.env, c.req.header("Authorization") ?? null);
    const id = safeId(c.req.param("id"));
    if (!id) throw new HTTPException(400, { message: "invalid_id" });

    const body = await readJson(c.req.raw);
    const placement = str(body, "placement", "home_banner");
    if (!PLACEMENTS.includes(placement as (typeof PLACEMENTS)[number])) {
      throw new HTTPException(400, { message: "unknown_placement" });
    }
    const kind = str(body, "kind", "image") === "network" ? "network" : "image";
    const network = kind === "network" ? str(body, "network", "custom") : null;
    if (kind === "network" && !NETWORKS.includes((network ?? "") as (typeof NETWORKS)[number])) {
      throw new HTTPException(400, { message: "unknown_network" });
    }

    let imageKey = str(body, "imageKey") || null;
    const inline = str(body, "imageBase64");
    if (inline) {
      imageKey = await storeCreative(c.env, id, inline, str(body, "imageType", "image/png"));
    }
    if (kind === "image" && !imageKey) throw new HTTPException(400, { message: "creative_required" });
    if (kind === "network" && !str(body, "unitId")) {
      throw new HTTPException(400, { message: "unit_id_required" });
    }

    const now = nowMs();
    await c.env.DB.prepare(
      `INSERT INTO ad_campaigns
         (id, placement, kind, network, unit_id, title, body, image_key, click_url, weight,
          is_active, starts_at, ends_at, created_at, updated_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
       ON CONFLICT(id) DO UPDATE SET
         placement = excluded.placement, kind = excluded.kind, network = excluded.network,
         unit_id = excluded.unit_id, title = excluded.title, body = excluded.body,
         image_key = excluded.image_key, click_url = excluded.click_url,
         weight = excluded.weight, is_active = excluded.is_active,
         starts_at = excluded.starts_at, ends_at = excluded.ends_at,
         updated_at = excluded.updated_at`,
    )
      .bind(
        id,
        placement,
        kind,
        network,
        str(body, "unitId") || null,
        str(body, "title").slice(0, 120),
        str(body, "body").slice(0, 400),
        imageKey,
        str(body, "clickUrl") || null,
        Math.max(num(body, "weight", 100), 0),
        bool(body, "isActive", true) ? 1 : 0,
        body["startsAt"] === undefined ? null : num(body, "startsAt", now),
        body["endsAt"] === undefined ? null : num(body, "endsAt", 0),
        now,
        now,
      )
      .run();
    await audit(c.env, actor, "ad.save", id, placement);
    const row = await c.env.DB.prepare("SELECT * FROM ad_campaigns WHERE id = ?").bind(id).first<CampaignRow>();
    return c.json({ campaign: row ? dto(row) : null });
  });

  app.post("/admin/ads/:id/active", async (c) => {
    const actor = await requireAdmin(c.env, c.req.header("Authorization") ?? null);
    const id = safeId(c.req.param("id"));
    const body = await readJson(c.req.raw);
    const active = body["active"] !== false;
    const result = await c.env.DB.prepare("UPDATE ad_campaigns SET is_active = ?, updated_at = ? WHERE id = ?")
      .bind(active ? 1 : 0, nowMs(), id)
      .run();
    if (!result.meta.changed_db) throw new HTTPException(404, { message: "campaign_not_found" });
    await audit(c.env, actor, "ad.active", id, String(active));
    return c.json({ ok: true, active });
  });

  app.delete("/admin/ads/:id", async (c) => {
    const actor = await requireAdmin(c.env, c.req.header("Authorization") ?? null);
    const id = safeId(c.req.param("id"));
    const row = await c.env.DB.prepare("SELECT image_key FROM ad_campaigns WHERE id = ?")
      .bind(id)
      .first<{ image_key: string | null }>();
    if (row?.image_key) await c.env.OBJECTS.delete(`ads/${row.image_key}`).catch(() => undefined);
    await c.env.DB.prepare("DELETE FROM ad_campaigns WHERE id = ?").bind(id).run();
    await c.env.DB.prepare("DELETE FROM ad_daily WHERE campaign_id = ?").bind(id).run();
    await audit(c.env, actor, "ad.delete", id);
    return c.json({ ok: true });
  });

  /** Daily trend for the dashboard, newest first. */
  app.get("/admin/ads/stats", async (c) => {
    await requireAdmin(c.env, c.req.header("Authorization") ?? null);
    const rows = await c.env.DB.prepare(
      "SELECT * FROM ad_daily ORDER BY day DESC, campaign_id LIMIT 400",
    ).all<{ campaign_id: string; day: string; impressions: number; clicks: number }>();
    const totals = await c.env.DB.prepare(
      "SELECT COALESCE(SUM(impressions),0) AS impressions, COALESCE(SUM(clicks),0) AS clicks FROM ad_campaigns",
    ).first<{ impressions: number; clicks: number }>();
    return c.json({ daily: rows.results, totals });
  });
}

/** Uploads a creative into R2 under `ads/<id>-<timestamp>.<ext>`. */
export async function storeCreative(env: Env, id: string, base64: string, contentType: string): Promise<string> {
  const clean = base64.includes(",") ? base64.slice(base64.indexOf(",") + 1) : base64;
  const binary = Uint8Array.from(atob(clean), (ch) => ch.charCodeAt(0));
  if (binary.byteLength === 0) throw new HTTPException(400, { message: "empty_image" });
  // 2 MiB covers a 1200x628 banner at good quality; anything larger is a mistake.
  if (binary.byteLength > 2 * 1024 * 1024) throw new HTTPException(413, { message: "image_too_large" });
  if (!/^image\/(png|jpeg|webp|gif)$/.test(contentType)) {
    throw new HTTPException(400, { message: "unsupported_image_type" });
  }

  const ext = contentType === "image/jpeg" ? "jpg" : contentType.split("/")[1] ?? "png";
  const key = `${id}-${Date.now()}.${ext}`;
  await env.OBJECTS.put(`ads/${key}`, binary, { httpMetadata: { contentType } });
  return key;
}

export async function countImpression(env: Env, campaignId: string, now = nowMs()): Promise<void> {
  await env.DB.batch([
    env.DB.prepare("UPDATE ad_campaigns SET impressions = impressions + 1 WHERE id = ?").bind(campaignId),
    env.DB.prepare(
      `INSERT INTO ad_daily (campaign_id, day, impressions, clicks) VALUES (?, ?, 1, 0)
       ON CONFLICT(campaign_id, day) DO UPDATE SET impressions = impressions + 1`,
    ).bind(campaignId, todayKey(now)),
  ]);
}

export async function countClick(env: Env, campaignId: string, now = nowMs()): Promise<void> {
  await env.DB.batch([
    env.DB.prepare("UPDATE ad_campaigns SET clicks = clicks + 1 WHERE id = ?").bind(campaignId),
    env.DB.prepare(
      `INSERT INTO ad_daily (campaign_id, day, impressions, clicks) VALUES (?, ?, 0, 1)
       ON CONFLICT(campaign_id, day) DO UPDATE SET clicks = clicks + 1`,
    ).bind(campaignId, todayKey(now)),
  ]);
}
