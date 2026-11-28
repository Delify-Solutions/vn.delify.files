import { HTTPException } from "hono/http-exception";
import { sha256Hex } from "../crypto";
import { isValidObjectId, type UserRow } from "../types";
import { isPremium, quotaFor, requireUser, type App } from "../session";

const MAX_MANIFEST_BYTES = 32 * 1024 * 1024;

function parseIfMatch(header: string | undefined): number {
  if (!header) {
    throw new HTTPException(428, { message: "if_match_required" });
  }
  const match = /^"?(\d+)"?$/.exec(header.trim());
  if (!match) throw new HTTPException(400, { message: "invalid_if_match" });
  return Number(match[1]);
}

function parseSalt(header: string | undefined): string {
  if (!header || header.trim().length === 0) {
    throw new HTTPException(400, { message: "invalid_vault_salt" });
  }
  return header.trim();
}

async function bytesOf(request: Request, limit: number): Promise<Uint8Array> {
  const buffer = await request.arrayBuffer();
  if (buffer.byteLength > limit) throw new HTTPException(413, { message: "payload_too_large" });
  return new Uint8Array(buffer);
}

export function registerSyncRoutes(app: App) {
  app.get("/sync/state", async (c) => {
    const user = await requireUser(c.env, c.req.header("Authorization") ?? null);
    return c.json({
      revision: user.revision,
      vaultSalt: user.vault_salt,
      updatedAt: user.manifest_updated_at ?? 0,
      quotaBytes: quotaFor(c.env, user),
      usedBytes: user.used_bytes,
    });
  });

  app.get("/sync/manifest", async (c) => {
    const user = await requireUser(c.env, c.req.header("Authorization") ?? null);
    if (!user.manifest) throw new HTTPException(404, { message: "manifest_not_found" });
    const bytes = new Uint8Array(user.manifest);
    return new Response(bytes, {
      headers: {
        "Content-Type": "application/octet-stream",
        ETag: `"${user.revision}"`,
      },
    });
  });

  /**
   * Optimistic-concurrency manifest push. `If-Match` is the revision the client last saw;
   * `X-Vault-Salt` is recorded on first push and immutable afterwards, because changing it
   * would silently orphan every object encrypted with the old key.
   */
  app.put("/sync/manifest", async (c) => {
    const user = await requireUser(c.env, c.req.header("Authorization") ?? null);
    const expected = parseIfMatch(c.req.header("If-Match"));
    const salt = parseSalt(c.req.header("X-Vault-Salt"));
    const body = await bytesOf(c.req.raw, MAX_MANIFEST_BYTES);

    if (user.vault_salt && user.vault_salt !== salt) {
      return c.json({ error: "vault_salt_mismatch", revision: user.revision }, 409);
    }
    if (user.revision !== expected) {
      return c.json({ error: "revision_conflict", revision: user.revision }, 409);
    }

    const next = user.revision + 1;
    const now = Date.now();
    const result = await c.env.DB.prepare(
      `UPDATE users SET manifest = ?, manifest_updated_at = ?, revision = ?, vault_salt = ?, updated_at = ?
       WHERE id = ? AND revision = ?`,
    )
      .bind(body, now, next, user.vault_salt ?? salt, now, user.id, expected)
      .run();

    if (!result.meta.changed_db) {
      const fresh = await c.env.DB.prepare("SELECT revision FROM users WHERE id = ?").bind(user.id).first<{
        revision: number;
      }>();
      return c.json({ error: "revision_conflict", revision: fresh?.revision ?? expected }, 409);
    }
    return c.json({ revision: next }, 200, { ETag: `"${next}"` });
  });

  app.get("/sync/objects/:id", async (c) => {
    const user = await requireUser(c.env, c.req.header("Authorization") ?? null);
    const id = c.req.param("id");
    if (!isValidObjectId(id)) throw new HTTPException(400, { message: "invalid_object_id" });
    const key = `${user.id}/${id}`;
    const object = await c.env.OBJECTS.get(key);
    if (!object) throw new HTTPException(404, { message: "object_not_found" });
    return new Response(object.body, {
      headers: {
        "Content-Type": "application/octet-stream",
        ETag: `"${id}"`,
      },
    });
  });

  /**
   * Content-addressed upload. The id must equal sha256(body); objects are immutable and
   * quota is checked against the account's effective plan quota.
   */
  app.put("/sync/objects/:id", async (c) => {
    const user = await requireUser(c.env, c.req.header("Authorization") ?? null);
    const id = c.req.param("id");
    if (!isValidObjectId(id)) throw new HTTPException(400, { message: "invalid_object_id" });

    const quota = quotaFor(c.env, user);
    const body = await bytesOf(c.req.raw, quota);
    const digest = await sha256Hex(body);
    if (digest !== id) throw new HTTPException(400, { message: "object_hash_mismatch" });

    const existing = await c.env.DB.prepare("SELECT size FROM objects WHERE user_id = ? AND object_id = ?")
      .bind(user.id, id)
      .first<{ size: number }>();
    if (existing) return c.json({ id, size: existing.size });

    const used = user.used_bytes + body.byteLength;
    if (used > quota) throw new HTTPException(413, { message: "quota_exceeded" });

    await c.env.OBJECTS.put(`${user.id}/${id}`, body, {
      httpMetadata: { contentType: "application/octet-stream" },
    });
    const now = Date.now();
    await c.env.DB.batch([
      c.env.DB.prepare("INSERT INTO objects (user_id, object_id, size, created_at) VALUES (?, ?, ?, ?)").bind(
        user.id,
        id,
        body.byteLength,
        now,
      ),
      c.env.DB.prepare("UPDATE users SET used_bytes = used_bytes + ?, updated_at = ? WHERE id = ?").bind(
        body.byteLength,
        now,
        user.id,
      ),
    ]);
    return c.json({ id, size: body.byteLength });
  });

  /**
   * Premium gate helper used by clients to explain limits: reports what the plan allows
   * and which premium capabilities are active for this account.
   */
  app.get("/account/plan", async (c) => {
    const user = await requireUser(c.env, c.req.header("Authorization") ?? null);
    const premium = isPremium(user);
    const product = await c.env.DB.prepare(
      "SELECT id, title, price_vnd, period_days, benefits FROM products WHERE active = 1 ORDER BY price_vnd ASC LIMIT 1",
    ).first<{ id: string; title: string; price_vnd: number; period_days: number; benefits: string }>();
    return c.json({
      plan: premium ? "premium" : "free",
      expiresAt: user.plan_expires_at,
      quotaBytes: quotaFor(c.env, user),
      usedBytes: user.used_bytes,
      capabilities: {
        crossDeviceSync: premium,
        webAccess: premium,
        sharedFolders: premium,
        maxDevices: premium ? 10 : 2,
      },
      upgrade: product
        ? {
            id: product.id,
            title: product.title,
            priceVnd: product.price_vnd,
            periodDays: product.period_days,
            benefits: JSON.parse(product.benefits) as string[],
          }
        : null,
    });
  });

  app.get("/account/devices", async (c) => {
    const user: UserRow = await requireUser(c.env, c.req.header("Authorization") ?? null);
    const rows = await c.env.DB.prepare(
      "SELECT name, last_seen_at FROM devices WHERE user_id = ? ORDER BY last_seen_at DESC LIMIT 50",
    )
      .bind(user.id)
      .all<{ name: string; last_seen_at: number }>();
    return c.json({ devices: rows.results.map((r) => ({ name: r.name, lastSeenAt: r.last_seen_at })) });
  });
}
