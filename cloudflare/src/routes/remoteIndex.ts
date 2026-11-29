import { HTTPException } from "hono/http-exception";
import { nowMs } from "../types";
import { requireUser, type App } from "../session";
import { bool, num, readJson, safeId, str } from "../http";

/**
 * Metadata index for remote listings (Telegram Saved Messages today).
 *
 * Files never leave the provider; this stores the listing (name, size, optional sha256,
 * provider message id) so a second device can render the library immediately and only
 * fetch the diff. Deletions are tombstones, not row removals, so `since` stays meaningful.
 */

const MAX_ENTRIES = 500;
const MAX_PREFIX = 512;
const MAX_KEY = 700;

interface IndexRow {
  key: string;
  name: string;
  is_dir: number;
  size: number;
  message_id: number | null;
  sha256: string | null;
  deleted: number;
  updated_at: number;
}

function dto(row: IndexRow): Record<string, unknown> {
  return {
    key: row.key,
    name: row.name,
    isDir: row.is_dir === 1,
    size: row.size,
    messageId: row.message_id,
    sha256: row.sha256,
    deleted: row.deleted === 1,
    updatedAt: row.updated_at,
  };
}

export function registerRemoteIndexRoutes(app: App) {
  /** Deltas since [since] (inclusive so a cursor that lands on the same millisecond is safe). */
  app.get("/remote-index/:connectionId", async (c) => {
    const user = await requireUser(c.env, c.req.header("Authorization") ?? null);
    const connectionId = safeId(c.req.param("connectionId"));
    if (!connectionId) throw new HTTPException(400, { message: "invalid_connection" });
    const prefix = (c.req.query("prefix") ?? "").slice(0, MAX_PREFIX);
    const since = Math.max(Number(c.req.query("since") ?? 0) || 0, 0);

    const rows = await c.env.DB.prepare(
      `SELECT key, name, is_dir, size, message_id, sha256, deleted, updated_at
         FROM remote_index
        WHERE user_id = ? AND connection_id = ? AND prefix = ? AND updated_at >= ?
        ORDER BY updated_at ASC, key ASC
        LIMIT 2000`,
    )
      .bind(user.id, connectionId, prefix, since)
      .all<IndexRow>();

    const cursor = rows.results.reduce((max, row) => Math.max(max, row.updated_at), since);
    return c.json({ entries: rows.results.map(dto), cursor, truncated: rows.results.length === 2000 });
  });

  app.put("/remote-index/:connectionId", async (c) => {
    const user = await requireUser(c.env, c.req.header("Authorization") ?? null);
    const connectionId = safeId(c.req.param("connectionId"));
    if (!connectionId) throw new HTTPException(400, { message: "invalid_connection" });

    const body = await readJson(c.req.raw);
    const prefix = str(body, "prefix").slice(0, MAX_PREFIX);
    const rawEntries = Array.isArray(body["entries"]) ? (body["entries"] as unknown[]) : [];
    const rawDeleted = Array.isArray(body["deleted"]) ? (body["deleted"] as unknown[]) : [];
    if (rawEntries.length + rawDeleted.length === 0) {
      return c.json({ ok: true, updatedAt: nowMs(), applied: 0 });
    }
    if (rawEntries.length > MAX_ENTRIES || rawDeleted.length > MAX_ENTRIES) {
      throw new HTTPException(413, { message: "too_many_entries" });
    }

    const now = nowMs();
    const upsert = `INSERT INTO remote_index
        (user_id, connection_id, prefix, key, name, is_dir, size, message_id, sha256, deleted, updated_at)
      VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
      ON CONFLICT(user_id, connection_id, prefix, key) DO UPDATE SET
        name = excluded.name,
        is_dir = excluded.is_dir,
        size = excluded.size,
        message_id = excluded.message_id,
        sha256 = COALESCE(excluded.sha256, remote_index.sha256),
        deleted = excluded.deleted,
        updated_at = excluded.updated_at`;

    const statements = [];
    for (const raw of rawEntries) {
      if (typeof raw !== "object" || raw === null) continue;
      const entry = raw as Record<string, unknown>;
      const key = str(entry, "key").slice(0, MAX_KEY);
      if (!key) continue;
      const name = str(entry, "name").slice(0, 300);
      const size = Math.max(num(entry, "size", 0), 0);
      const messageId = entry["messageId"] === undefined ? null : num(entry, "messageId", 0);
      const sha = str(entry, "sha256").slice(0, 64).toLowerCase();
      const sha256 = /^[a-f0-9]{64}$/.test(sha) ? sha : null;
      statements.push(
        c.env.DB.prepare(upsert).bind(
          user.id,
          connectionId,
          prefix,
          key,
          name,
          bool(entry, "isDir", false) ? 1 : 0,
          size,
          messageId,
          sha256,
          0,
          now,
        ),
      );
    }

    for (const raw of rawDeleted) {
      const key = typeof raw === "string" ? raw.slice(0, MAX_KEY) : "";
      if (!key) continue;
      statements.push(
        c.env.DB.prepare(upsert).bind(user.id, connectionId, prefix, key, "", 0, 0, null, null, 1, now),
      );
    }

    await c.env.DB.batch(statements);
    return c.json({ ok: true, updatedAt: now, applied: statements.length });
  });
}
