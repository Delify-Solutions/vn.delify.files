import { nowMs, type Env } from "../types";
import { amountSatisfies, formatVnd } from "./amounts";
import { extractCandidateCodes } from "./codes";
import { CLOCK_SKEW_MS } from "./checkout";
import type { NormalizedTransaction } from "./providers";

/**
 * Reconciliation: one path from "money arrived" to "order paid".
 *
 * Ported from derouter `src/lib/payments/reconcile.js`. Every caller — the SePay
 * webhook, the poller, the admin dry run — goes through `ingestTransaction`, which
 * is what makes the guarantees hold:
 *
 *   * a transaction is stored EXACTLY once (UNIQUE provider+externalId);
 *   * an order is approved EXACTLY once (status is re-checked inside the same
 *     statement that flips it);
 *   * anything unmatchable is KEPT as needs_review with one reason, so money never
 *     disappears because it did not parse.
 */

export type Outcome = "matched" | "needs_review" | "duplicate" | "ignored";

export interface IngestResult {
  outcome: Outcome;
  reason?: string;
  orderId?: string | null;
  transactionId?: string | null;
}

interface OrderRow {
  id: string;
  user_id: string;
  product_id: string;
  provider_id: string | null;
  payment_code: string;
  pay_currency: string;
  pay_amount: number;
  period_days: number;
  status: string;
  expires_at: number;
  created_at: number;
}

export interface Decision {
  outcome: "matched" | "needs_review";
  reason?: string;
  orderId?: string | null;
  allowExpired?: boolean;
}

/**
 * The matching rules, with no side effects, so the dry run and the real ingest can
 * never disagree.
 */
export async function decide(
  env: Env,
  params: { providerId: string; tx: NormalizedTransaction; prefix: string; now?: number },
): Promise<Decision> {
  const codes = extractCandidateCodes(params.tx.content, params.prefix);
  if (codes.length === 0) return { outcome: "needs_review", reason: "no_code", orderId: null };

  let order: OrderRow | null = null;
  for (const code of codes) {
    order = await env.DB.prepare("SELECT * FROM payment_orders WHERE payment_code = ?")
      .bind(code)
      .first<OrderRow>();
    if (order) break;
  }
  if (!order) return { outcome: "needs_review", reason: "order_not_found", orderId: null };

  const orderId = order.id;

  // The order must name the account the money actually arrived at; otherwise two
  // receiving accounts could both claim the same code.
  if (order.provider_id && order.provider_id !== params.providerId) {
    return { outcome: "needs_review", reason: "wrong_provider", orderId };
  }

  const now = params.now ?? nowMs();
  const occurred = params.tx.occurredAt;
  const paidInWindow = occurred !== null && occurred <= order.expires_at;
  const revivesExpired = order.status === "expired" && paidInWindow;

  if (order.status !== "pending" && !revivesExpired) {
    return {
      outcome: "needs_review",
      reason: order.status === "expired" ? "order_expired" : "order_not_pending",
      orderId,
    };
  }

  if (occurred !== null && occurred > order.expires_at) {
    return { outcome: "needs_review", reason: "order_expired", orderId };
  }
  // A payment predating the order by more than the skew allowance cannot belong to
  // it; codes are unique, so this only guards against a misread memo or a replay.
  if (occurred !== null && occurred < order.created_at - CLOCK_SKEW_MS) {
    return { outcome: "needs_review", reason: "order_not_found", orderId };
  }

  if (order.pay_currency && order.pay_currency !== params.tx.currency) {
    return { outcome: "needs_review", reason: "wrong_provider", orderId };
  }

  const verdict = amountSatisfies({
    currency: params.tx.currency,
    received: params.tx.amount,
    expected: order.pay_amount,
  });
  if (verdict !== "ok") return { outcome: "needs_review", reason: verdict, orderId };

  void now;
  return revivesExpired
    ? { outcome: "matched", orderId, allowExpired: true }
    : { outcome: "matched", orderId };
}

/**
 * Store and reconcile one transaction.
 *
 * `dryRun` runs every rule and writes nothing, which is what the admin "Chạy thử"
 * button reports.
 */
export async function ingestTransaction(
  env: Env,
  params: {
    providerId: string;
    kind: string;
    tx: NormalizedTransaction;
    via: "webhook" | "poll";
    prefix: string;
    dryRun?: boolean;
    forceReason?: string | null;
    now?: number;
  },
): Promise<IngestResult> {
  const tx = params.tx;
  if (!tx || !tx.externalId) return { outcome: "ignored", reason: "no_external_id" };
  // Outgoing money is not a payment: never stored.
  if (tx.direction !== "in") return { outcome: "ignored", reason: "outgoing" };

  const receivedAt = params.now ?? nowMs();
  const existing = await env.DB.prepare(
    "SELECT id FROM payment_transactions WHERE provider_id = ? AND external_id = ?",
  )
    .bind(params.providerId, tx.externalId)
    .first<{ id: string }>();
  if (existing) return { outcome: "duplicate", transactionId: existing.id };

  const decision: Decision = params.forceReason
    ? { outcome: "needs_review", reason: params.forceReason, orderId: null }
    : await decide(env, { providerId: params.providerId, tx, prefix: params.prefix, now: receivedAt });

  if (params.dryRun) return { ...decision, transactionId: null };

  const transactionId = crypto.randomUUID();
  try {
    await env.DB.prepare(
      `INSERT INTO payment_transactions
         (id, provider_id, kind, external_id, amount, currency, content, occurred_at,
          received_at, via, raw, status, reason, order_id)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    )
      .bind(
        transactionId,
        params.providerId,
        params.kind,
        tx.externalId,
        tx.amount,
        tx.currency,
        tx.content ?? null,
        tx.occurredAt,
        receivedAt,
        params.via,
        JSON.stringify(tx.raw ?? {}),
        decision.outcome === "matched" ? "matched" : "needs_review",
        decision.reason ?? null,
        decision.orderId ?? null,
      )
      .run();
  } catch (error) {
    const message = error instanceof Error ? error.message : String(error);
    if (/UNIQUE|constraint/i.test(message)) {
      const row = await env.DB.prepare(
        "SELECT id FROM payment_transactions WHERE provider_id = ? AND external_id = ?",
      )
        .bind(params.providerId, tx.externalId)
        .first<{ id: string }>();
      return { outcome: "duplicate", transactionId: row?.id ?? null };
    }
    throw error;
  }

  if (decision.outcome !== "matched" || !decision.orderId) {
    return {
      outcome: "needs_review",
      reason: decision.reason,
      orderId: decision.orderId ?? null,
      transactionId,
    };
  }

  const approved = await approveOrder(env, {
    orderId: decision.orderId,
    approvedBy: `payment:${params.kind}`,
    transactionId,
    now: receivedAt,
    allowExpired: decision.allowExpired === true,
  });
  if (!approved) {
    // The order was paid or cancelled between decide() and here: keep the money as
    // needs_review instead of claiming a match that did not happen.
    await env.DB.prepare(
      "UPDATE payment_transactions SET status = 'needs_review', reason = 'order_not_pending' WHERE id = ?",
    )
      .bind(transactionId)
      .run();
    return { outcome: "needs_review", reason: "order_not_pending", orderId: decision.orderId, transactionId };
  }
  return { outcome: "matched", orderId: decision.orderId, transactionId };
}

/**
 * Flips a pending (or expired-in-window) order to paid and grants the plan.
 *
 * The UPDATE is conditional on the current status, so two concurrent confirmations
 * cannot grant twice: the loser sees zero changed rows.
 */
export async function approveOrder(
  env: Env,
  params: { orderId: string; approvedBy: string; transactionId?: string; now?: number; allowExpired?: boolean },
): Promise<boolean> {
  const now = params.now ?? nowMs();
  const statuses = params.allowExpired ? "'pending','expired'" : "'pending'";
  const order = await env.DB.prepare(
    `SELECT * FROM payment_orders WHERE id = ? AND status IN (${statuses})`,
  )
    .bind(params.orderId)
    .first<OrderRow>();
  if (!order) return false;

  const updated = await env.DB.prepare(
    `UPDATE payment_orders SET status = 'paid', paid_at = ?, approved_by = ?, transaction_id = ?
      WHERE id = ? AND status IN (${statuses})`,
  )
    .bind(now, params.approvedBy, params.transactionId ?? null, order.id)
    .run();
  if (!updated.meta.changed_db) return false;

  const base = await env.DB.prepare("SELECT plan, plan_expires_at FROM users WHERE id = ?")
    .bind(order.user_id)
    .first<{ plan: string; plan_expires_at: number | null }>();
  const currentExpiry =
    base?.plan === "premium" && base.plan_expires_at && base.plan_expires_at > now ? base.plan_expires_at : now;
  const expiresAt = currentExpiry + order.period_days * 24 * 60 * 60 * 1000;
  await env.DB.prepare(
    "UPDATE users SET plan = 'premium', plan_expires_at = ?, updated_at = ? WHERE id = ?",
  )
    .bind(expiresAt, now, order.user_id)
    .run();

  // Extend a product-level ledger entry so the admin can see why the plan changed.
  await env.DB.prepare(
    "INSERT INTO audit_log (actor, action, target, detail, created_at) VALUES (?, ?, ?, ?, ?)",
  )
    .bind(
      params.approvedBy,
      "order.paid",
      order.id,
      `${order.product_id} ${formatVnd(order.pay_amount)} → premium until ${new Date(expiresAt).toISOString()}`,
      now,
    )
    .run();
  return true;
}

/** Expires pending gateway orders past their window; returns how many were closed. */
export async function expireOrders(env: Env, now = nowMs()): Promise<number> {
  const result = await env.DB.prepare(
    "UPDATE payment_orders SET status = 'expired' WHERE status = 'pending' AND expires_at <= ?",
  )
    .bind(now)
    .run();
  return result.meta.changes ?? 0;
}

/**
 * Admin resolution of a needs_review row: `assign` approves the order the admin
 * picked (regardless of amount, because a human looked at the bank), `dismiss`
 * closes the row without crediting anything.
 */
export async function resolveTransaction(
  env: Env,
  params: { transactionId: string; action: "assign" | "dismiss"; orderId?: string | null; actor: string; note?: string },
): Promise<{ ok: boolean; error?: string }> {
  const row = await env.DB.prepare("SELECT * FROM payment_transactions WHERE id = ?")
    .bind(params.transactionId)
    .first<{ id: string; status: string; order_id: string | null; amount: number; currency: string }>();
  if (!row) return { ok: false, error: "not_found" };
  if (row.status !== "needs_review") return { ok: false, error: "already_resolved" };

  if (params.action === "dismiss") {
    await env.DB.prepare("UPDATE payment_transactions SET status = 'matched', reason = 'dismissed' WHERE id = ?")
      .bind(row.id)
      .run();
    await env.DB.prepare(
      "INSERT INTO audit_log (actor, action, target, detail, created_at) VALUES (?, ?, ?, ?, ?)",
    )
      .bind(params.actor, "payment.dismiss", row.id, params.note ?? null, nowMs())
      .run();
    return { ok: true };
  }

  const orderId = params.orderId ?? row.order_id;
  if (!orderId) return { ok: false, error: "order_required" };
  const approved = await approveOrder(env, {
    orderId,
    approvedBy: `admin:${params.actor}`,
    transactionId: row.id,
    allowExpired: true,
  });
  if (!approved) return { ok: false, error: "order_not_resolvable" };

  await env.DB.prepare(
    "UPDATE payment_transactions SET status = 'matched', reason = 'manual_assign', order_id = ? WHERE id = ?",
  )
    .bind(orderId, row.id)
    .run();
  return { ok: true };
}
