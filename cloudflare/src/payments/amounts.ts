/**
 * VND and USDT amounts, ported from derouter `src/lib/payments/amounts.js`.
 *
 * Money is never a float. VND is integer đồng; USDT is integer micro-USDT (1e6),
 * because a D1 INTEGER holds values up to 2^53 and nano precision would overflow
 * for realistic balances. Providers must never be able to turn a fraction we
 * cannot represent into a "close enough" match — unrepresentable amounts are
 * rejected so the caller decides between skip and review.
 */

export const USDT_SCALE = 1_000_000; // micro-USDT
const DECIMAL_RE = /^(?:0|[1-9]\d*)(?:\.(\d{1,6}))?$/;

/** Exact decimal string → integer micro-USDT. Returns null when not representable. */
export function parseUsdtToMicro(value: unknown): number | null {
  if (typeof value === "number") {
    if (!Number.isFinite(value) || value < 0) return null;
    value = String(value);
  }
  if (typeof value !== "string") return null;
  const text = value.trim();
  if (!text || !DECIMAL_RE.test(text)) return null;
  const [whole, frac = ""] = text.split(".");
  const micro = Number(whole) * USDT_SCALE + Number(frac.padEnd(6, "0"));
  return Number.isSafeInteger(micro) ? micro : null;
}

/** VND from a provider field that may be an integer or a formatted string. */
export function parseVnd(value: unknown): number {
  if (typeof value === "number") return Number.isFinite(value) ? Math.round(Math.abs(value)) : 0;
  if (typeof value !== "string") return 0;
  const cleaned = value.replace(/[,\s.]/g, "");
  const n = Number(cleaned);
  return Number.isFinite(n) ? Math.round(Math.abs(n)) : 0;
}

/** "250000" → "250.000đ" (Vietnamese thousands separator is a dot). */
export function formatVnd(value: number): string {
  const n = Math.round(Number(value) || 0);
  const sign = n < 0 ? "-" : "";
  const digits = String(Math.abs(n));
  let out = "";
  for (let i = 0; i < digits.length; i += 1) {
    if (i > 0 && (digits.length - i) % 3 === 0) out += ".";
    out += digits[i];
  }
  return `${sign}${out}đ`;
}

/** Integer micro-USDT → "10.5" (trailing zeros dropped, never rounded). */
export function formatUsdt(value: number): string {
  const n = Math.round(Number(value) || 0);
  const sign = n < 0 ? "-" : "";
  const abs = Math.abs(n);
  const whole = Math.floor(abs / USDT_SCALE);
  const frac = String(abs % USDT_SCALE).padStart(6, "0").replace(/0+$/, "");
  return `${sign}${whole}${frac ? `.${frac}` : ""}`;
}

/**
 * Does money received satisfy an order? Ported from derouter `decideSync`:
 *
 * - VND is exact. 249.999đ against a 250.000đ order is a different amount, and
 *   crediting it would make the shortfall somebody's invisible loss.
 * - USDT accepts overpayment (rate drift is real and the customer meant to pay)
 *   but never underpayment.
 */
export function amountSatisfies(params: {
  currency: string;
  received: number;
  expected: number;
}): "ok" | "amount_mismatch" | "underpaid" {
  if (!Number.isFinite(params.expected) || params.expected <= 0) return "amount_mismatch";
  if (params.currency === "VND") {
    return params.received === params.expected ? "ok" : "amount_mismatch";
  }
  return params.received < params.expected ? "underpaid" : "ok";
}

export function amountText(currency: string, amount: number): string {
  return currency === "VND" ? formatVnd(amount) : `${formatUsdt(amount)} USDT`;
}
