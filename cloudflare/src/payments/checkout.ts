import { HTTPException } from "hono/http-exception";
import { randomToken } from "../crypto";
import { nowMs, type Env, type ProductRow } from "../types";
import { generatePaymentCode, normalizePrefix } from "./codes";
import { USDT_SCALE } from "./amounts";
import type { PaymentKind } from "./providers";
import { VND_KINDS } from "./providers";

/**
 * Checkout: which methods a plan offers and how a gateway order is created.
 *
 * Ported from derouter `src/lib/payments/checkout.js`. Two invariants survive the
 * port:
 *  - a method is offered only when BOTH a price and an active receiving account
 *    exist (sending a customer to a page with nowhere to transfer is a bug);
 *  - the amount, currency, period and product are snapshotted onto the order, so an
 *    admin editing the product later cannot silently change what was paid for.
 */

export const METHOD_LABELS: Record<string, string> = {
  vietqr: "Chuyển khoản VietQR",
  binance: "Binance USDT",
  manual: "Thủ công",
};

export const MAX_PENDING_ORDERS = 5;
export const PENDING_LIMIT_MESSAGE =
  "Bạn đang có quá nhiều đơn chưa thanh toán — thanh toán hoặc hủy bớt đơn cũ";
export const DEFAULT_TTL_MINUTES = 30;

export interface ProviderRow {
  id: string;
  kind: string;
  name: string;
  config: string;
  is_active: number;
  sort_order: number;
}

export async function paymentSettings(env: Env): Promise<{ prefix: string; ttlMinutes: number; allowManual: boolean }> {
  const rows = await env.DB.prepare(
    "SELECT key, value FROM config WHERE key IN ('pay:prefix','pay:ttlMinutes','pay:allowManual')",
  ).all<{ key: string; value: string }>();
  const byKey = new Map(rows.results.map((r) => [r.key, r.value]));
  const ttl = Number(byKey.get("pay:ttlMinutes") ?? DEFAULT_TTL_MINUTES);
  return {
    prefix: normalizePrefix(byKey.get("pay:prefix")),
    ttlMinutes: Number.isFinite(ttl) && ttl >= 10 && ttl <= 1440 ? Math.floor(ttl) : DEFAULT_TTL_MINUTES,
    allowManual: byKey.get("pay:allowManual") !== "0",
  };
}

export async function activeProviders(env: Env, kind: string): Promise<ProviderRow[]> {
  const rows = await env.DB.prepare(
    "SELECT * FROM payment_providers WHERE kind = ? AND is_active = 1 ORDER BY sort_order ASC, created_at ASC",
  )
    .bind(kind)
    .all<ProviderRow>();
  return rows.results;
}

/**
 * Which methods this product offers right now.
 *
 * VND needs a product price and a VND receiving account; USDT needs a USD price and
 * a Binance account. `manual` needs the admin switch.
 */
export async function offeredMethods(
  env: Env,
  product: ProductRow,
): Promise<{ method: string; label: string; providerId: string; currency: string; amount: number }[]> {
  const settings = await paymentSettings(env);
  const out: { method: string; label: string; providerId: string; currency: string; amount: number }[] = [];

  const vndProviders = (await Promise.all(VND_KINDS.map((kind) => activeProviders(env, kind)))).flat();
  if (product.price_vnd > 0 && vndProviders.length > 0) {
    out.push({
      method: "vietqr",
      label: METHOD_LABELS["vietqr"] ?? "VietQR",
      providerId: vndProviders[0]!.id,
      currency: "VND",
      amount: product.price_vnd,
    });
  }

  const usdtProviders = await activeProviders(env, "binance");
  if (product.price_usdt > 0 && usdtProviders.length > 0) {
    out.push({
      method: "binance",
      label: METHOD_LABELS["binance"] ?? "Binance",
      providerId: usdtProviders[0]!.id,
      currency: "USDT",
      amount: Math.round(product.price_usdt * USDT_SCALE),
    });
  }

  if (settings.allowManual) {
    out.push({
      method: "manual",
      label: METHOD_LABELS["manual"] ?? "Thủ công",
      providerId: "",
      currency: product.price_vnd > 0 ? "VND" : "USDT",
      amount: product.price_vnd > 0 ? product.price_vnd : Math.round(product.price_usdt * USDT_SCALE),
    });
  }
  return out;
}

/** Creates a pending gateway order, or throws the user-facing reason it cannot. */
export async function createOrder(
  env: Env,
  params: { userId: string; product: ProductRow; method: string },
): Promise<{
  id: string;
  paymentCode: string;
  method: string;
  currency: string;
  amount: number;
  expiresAt: number;
  providerName: string | null;
  providerConfig: Record<string, unknown>;
}> {
  const offered = (await offeredMethods(env, params.product)).find((m) => m.method === params.method);
  if (!offered) {
    throw new HTTPException(400, { message: "method_not_offered" });
  }

  const pending = await env.DB.prepare(
    "SELECT COUNT(*) AS n FROM payment_orders WHERE user_id = ? AND status = 'pending'",
  )
    .bind(params.userId)
    .first<{ n: number }>();
  if ((pending?.n ?? 0) >= MAX_PENDING_ORDERS) {
    throw new HTTPException(429, { message: PENDING_LIMIT_MESSAGE });
  }

  const settings = await paymentSettings(env);
  const kind: PaymentKind | "manual" =
    params.method === "binance" ? "binance" : params.method === "vietqr" ? "sepay" : "manual";
  const provider =
    offered.providerId && params.method !== "manual"
      ? await env.DB.prepare("SELECT * FROM payment_providers WHERE id = ?")
          .bind(offered.providerId)
          .first<ProviderRow>()
      : null;

  // Codes go into a bank memo, so retry on the UNIQUE index rather than trusting
  // random(): a duplicate is a cheap retry, a lost payment is not.
  const id = crypto.randomUUID();
  const now = nowMs();
  const expiresAt = now + settings.ttlMinutes * 60_000;
  for (let attempt = 0; attempt < 5; attempt += 1) {
    const paymentCode = generatePaymentCode(settings.prefix);
    try {
      await env.DB.prepare(
        `INSERT INTO payment_orders
           (id, user_id, product_id, method, payment_code, provider_id, pay_currency, pay_amount,
            period_days, status, expires_at, created_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'pending', ?, ?)`,
      )
        .bind(
          id,
          params.userId,
          params.product.id,
          params.method,
          paymentCode,
          provider?.id ?? null,
          offered.currency,
          offered.amount,
          params.product.period_days,
          expiresAt,
          now,
        )
        .run();
      return {
        id,
        paymentCode,
        method: params.method,
        currency: offered.currency,
        amount: offered.amount,
        expiresAt,
        providerName: provider?.name ?? null,
        providerConfig: provider ? safeParse(provider.config) : {},
      };
    } catch (error) {
      const message = error instanceof Error ? error.message : String(error);
      if (!/UNIQUE|constraint/i.test(message)) throw error;
    }
  }
  throw new HTTPException(500, { message: "payment_code_exhausted" });
}

/** Payments that arrived inside the order window may still revive an expired order. */
export const CLOCK_SKEW_MS = 5 * 60 * 1000;

/**
 * VietQR payload for the order page.
 *
 * `amount` and `addInfo` are fixed on the order, so the customer cannot mistype the
 * memo: a wrong memo means the system cannot auto-activate, exactly as the order
 * page tells them.
 */
export function vietQrUrl(params: {
  bankBin: string;
  accountNumber: string;
  accountHolder: string;
  amount: number;
  content: string;
}): string | null {
  if (!params.bankBin || !params.accountNumber) return null;
  const query = new URLSearchParams({
    amount: String(params.amount),
    addInfo: params.content,
    accountName: params.accountHolder,
  });
  return `https://img.vietqr.io/image/${encodeURIComponent(params.bankBin)}-${encodeURIComponent(
    params.accountNumber,
  )}-compact2.png?${query.toString()}`;
}

function safeParse(value: string): Record<string, unknown> {
  try {
    const parsed: unknown = JSON.parse(value);
    if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
      return parsed as Record<string, unknown>;
    }
  } catch {
    /* fall through */
  }
  return {};
}

export function newOrderId(): string {
  return `ord_${randomToken(8)}`;
}
