import { dedupKey } from "./codes";
import { parseUsdtToMicro, parseVnd } from "./amounts";

/**
 * Provider adapters: SePay (VietQR), web2m, Binance Pay.
 *
 * Ported from derouter `src/lib/payments/providers/*`. Each adapter has two jobs:
 *
 *   normalize*  — map one provider row to `{ externalId, direction, amount,
 *                 currency, content, occurredAt, accountNumber }`, returning null
 *                 when the row is unusable (never guessing a direction or amount);
 *   fetch*      — read recent transactions for polling.
 *
 * ACB is deliberately NOT ported: it signs in with an unofficial copy of the
 * banking app's API. Binance Pay's REST history plus SePay's webhook and API give
 * the same coverage (VND bank transfer, USDT) without impersonating a bank app.
 */

export type PaymentKind = "sepay" | "web2m" | "binance";

export const VND_KINDS: PaymentKind[] = ["sepay", "web2m"];
export const USDT_KINDS: PaymentKind[] = ["binance"];

export interface NormalizedTransaction {
  externalId: string;
  direction: "in" | "out";
  amount: number;
  currency: "VND" | "USDT";
  content: string;
  occurredAt: number | null;
  accountNumber: string | null;
  subAccount: string | null;
  raw: unknown;
}

/** SePay timestamps are Vietnam time (UTC+7, no DST). */
export function sepayDateToMs(value: unknown): number | null {
  if (typeof value !== "string" || !value.trim()) return null;
  const text = value.trim();
  if (/[zZ]$|[+-]\d{2}:?\d{2}$/.test(text)) {
    const parsed = Date.parse(text.replace(" ", "T"));
    return Number.isFinite(parsed) ? parsed : null;
  }
  const match = /^(\d{4})-(\d{2})-(\d{2})[ T](\d{2}):(\d{2})(?::(\d{2}))?/.exec(text);
  if (!match) return null;
  const [, y, mo, d, h, mi, s = "00"] = match as unknown as string[];
  const ms = Date.UTC(
    Number(y),
    Number(mo) - 1,
    Number(d),
    Number(h) - 7,
    Number(mi),
    Number(s),
  );
  return Number.isFinite(ms) ? ms : null;
}

/**
 * One SePay transaction — webhook body or v2 API row.
 *
 * `externalId` uses the bank reference so the same transfer arriving twice (webhook
 * then poll) is a duplicate, not a second row that would land in "needs review".
 */
export function normalizeSepay(payload: Record<string, unknown> | null): NormalizedTransaction | null {
  if (!payload) return null;
  const id = payload["id"];
  if (id === null || id === undefined || String(id).trim() === "") return null;

  const transferType = String(payload["transferType"] ?? payload["transfer_type"] ?? "").toLowerCase();
  const amountIn = parseVnd(payload["amount_in"]);
  const amountOut = parseVnd(payload["amount_out"]);
  const direction: "in" | "out" =
    transferType === "in" || transferType === "out"
      ? transferType
      : amountIn > 0 && amountOut === 0
        ? "in"
        : "out";

  const amount =
    payload["transferAmount"] !== undefined && payload["transferAmount"] !== null
      ? parseVnd(payload["transferAmount"])
      : direction === "in"
        ? amountIn
        : amountOut;

  const content = String(
    payload["content"] ?? payload["transaction_content"] ?? payload["description"] ?? "",
  );
  const occurredAt = sepayDateToMs(payload["transactionDate"] ?? payload["transaction_date"]);
  const accountNumber = payload["accountNumber"] ?? payload["account_number"] ?? null;
  const subAccount = payload["subAccount"] ?? payload["sub_account"] ?? null;

  return {
    externalId: dedupKey({
      reference: (payload["referenceCode"] ?? payload["reference_number"]) as string | null,
      amount,
      occurredAt,
      fallbackId: String(id).trim(),
    }),
    direction,
    amount,
    currency: "VND",
    content,
    occurredAt,
    accountNumber: accountNumber === null ? null : String(accountNumber),
    subAccount: subAccount === null || String(subAccount).trim() === "" ? null : String(subAccount),
    raw: payload,
  };
}

/**
 * One web2m bank-history row.
 *
 * An unknown direction is treated as OUT: money must never move because a field
 * was missing or renamed.
 */
export function normalizeWeb2m(item: Record<string, unknown> | null): NormalizedTransaction | null {
  if (!item) return null;
  const rawId = item["transactionID"] ?? item["transactionId"] ?? item["id"] ?? "";
  const externalId = String(rawId).replace(/\s+/g, "");
  if (!externalId) return null;

  const amount = parseVnd(item["amount"]);
  const type = String(item["type"] ?? "").toUpperCase();
  const direction: "in" | "out" = type === "IN" ? "in" : "out";
  const rawDate = item["transactionDate"] ?? item["transaction_date"] ?? null;
  const occurredAt =
    typeof rawDate === "string" && rawDate
      ? (Number.isFinite(Date.parse(rawDate)) ? Date.parse(rawDate) : sepayDateToMs(rawDate))
      : null;

  return {
    externalId,
    direction,
    amount,
    currency: "VND",
    content: String(item["description"] ?? item["content"] ?? ""),
    occurredAt,
    accountNumber: null,
    subAccount: null,
    raw: item,
  };
}

/**
 * One Binance Pay transaction row.
 *
 * Rows without a USDT leg are ignored (paying in BNB must not be read as that many
 * USDT), and the sign of `amount` decides direction.
 */
export function normalizeBinance(item: Record<string, unknown> | null): NormalizedTransaction | null {
  if (!item) return null;
  const transactionId = item["transactionId"] ?? item["transaction_id"] ?? item["id"];
  if (transactionId === null || transactionId === undefined || String(transactionId) === "") return null;

  const details = Array.isArray(item["fundsDetail"])
    ? (item["fundsDetail"] as Record<string, unknown>[])
    : Array.isArray(item["funds_detail"])
      ? (item["funds_detail"] as Record<string, unknown>[])
      : [];
  const usdt = details.find((entry) => String(entry["currency"] ?? "").toUpperCase() === "USDT");
  const rawAmount = usdt ? usdt["amount"] : String(item["currency"] ?? "").toUpperCase() === "USDT" ? item["amount"] : null;
  if (rawAmount === null || rawAmount === undefined) return null;

  const signedText = String(rawAmount);
  const negative = signedText.trim().startsWith("-");
  const micro = parseUsdtToMicro(signedText.replace(/^[+-]/, ""));
  if (micro === null) return null;

  const time = item["transactionTime"] ?? item["transaction_time"] ?? null;
  const occurredAt = typeof time === "number" && Number.isFinite(time) ? time : null;

  return {
    externalId: String(transactionId),
    direction: negative ? "out" : "in",
    amount: micro,
    currency: "USDT",
    content: String(item["note"] ?? item["payerInfo"] ?? ""),
    occurredAt,
    accountNumber: null,
    subAccount: null,
    raw: item,
  };
}

export function normalizeFor(kind: string, row: Record<string, unknown> | null): NormalizedTransaction | null {
  switch (kind) {
    case "sepay":
      return normalizeSepay(row);
    case "web2m":
      return normalizeWeb2m(row);
    case "binance":
      return normalizeBinance(row);
    default:
      return null;
  }
}

/**
 * Constant-time check of SePay's `Authorization: Apikey <key>` header.
 * Lengths are compared first because timingSafeEqual throws on unequal buffers.
 */
export function verifySepayWebhookAuth(header: string | null, webhookKey: string | null): boolean {
  if (!header || !webhookKey) return false;
  const match = /^Apikey\s+(.+)$/i.exec(header.trim());
  if (!match) return false;
  const given = match[1]?.trim() ?? "";
  if (given.length !== webhookKey.length) return false;
  let diff = 0;
  for (let i = 0; i < given.length; i += 1) diff |= given.charCodeAt(i) ^ webhookKey.charCodeAt(i);
  return diff === 0;
}

/** Letters and digits only, so spacing or dashes in the admin form do not matter. */
export function accountKey(value: unknown): string {
  return String(value ?? "").replace(/[^0-9A-Za-z]+/g, "").toUpperCase();
}

/**
 * Did the transfer reach the account this provider is configured with?
 * Nothing configured or nothing reported cannot be judged and counts as a match,
 * matching derouter's behaviour.
 */
export function receivingAccountMatches(
  configured: string | null,
  tx: { accountNumber?: string | null; subAccount?: string | null },
): boolean {
  const want = accountKey(configured);
  if (!want) return true;
  const reported = [tx.accountNumber, tx.subAccount].map(accountKey).filter(Boolean);
  if (reported.length === 0) return true;
  return reported.includes(want);
}
