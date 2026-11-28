/**
 * Order payment codes, ported from derouter `src/lib/payments/codes.js`.
 *
 * Banks rewrite memos: punctuation and accents are stripped, and a human reading a
 * code off a banking app confuses 0/O and 1/I/L. So the alphabet excludes those and
 * the code is letters + digits only.
 *
 * Format: `<PREFIX><8 chars>`, prefix 2–6 uppercase letters (default `DF`).
 */

export const CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
export const CODE_LENGTH = 8;
export const DEFAULT_PREFIX = "DF";

const PREFIX_RE = /^[A-Z]{2,6}$/;

export function isValidPrefix(prefix: string): boolean {
  return PREFIX_RE.test(prefix);
}

export function normalizePrefix(raw: string | null | undefined): string {
  const value = String(raw ?? "").trim().toUpperCase();
  return isValidPrefix(value) ? value : DEFAULT_PREFIX;
}

/** Random code with `prefix` in front. Collisions are caught by the UNIQUE index. */
export function generatePaymentCode(prefix = DEFAULT_PREFIX, randomInt?: (max: number) => number): string {
  const base = normalizePrefix(prefix);
  const pick = randomInt ?? ((max: number) => randomBelow(max));
  let out = base;
  for (let i = 0; i < CODE_LENGTH; i += 1) out += CODE_ALPHABET[pick(CODE_ALPHABET.length)];
  return out;
}

/** Uniform random integer in [0, max) from the CSPRNG, no modulo bias. */
function randomBelow(max: number): number {
  const limit = Math.floor(0xffffffff / max) * max;
  const view = new Uint32Array(1);
  for (;;) {
    crypto.getRandomValues(view);
    const value = view[0] ?? 0;
    if (value < limit) return value % max;
  }
}

/**
 * Every distinct code-shaped token in `content`, in matching order.
 *
 * Two passes: as received (banks wrap the customer's memo in their own prefix) and
 * with every non-alphanumeric removed (spaces, line wraps). Both anchor on the
 * prefix, so a memo without it can never produce a candidate.
 *
 * `\p{L}`/`\p{N}` rather than `[a-z0-9]`: a Vietnamese memo may contain accented
 * letters, and stripping only ASCII would glue "Đ" to the code.
 */
export function extractCandidateCodes(content: string | null | undefined, prefix: string): string[] {
  const base = normalizePrefix(prefix);
  if (typeof content !== "string" || content === "") return [];

  const pattern = new RegExp(`${base}[${CODE_ALPHABET}]{${CODE_LENGTH}}`, "g");
  const out: string[] = [];
  const seen = new Set<string>();
  const collect = (text: string) => {
    const matches = text.match(pattern);
    if (!matches) return;
    for (const match of matches) {
      if (seen.has(match)) continue;
      seen.add(match);
      out.push(match);
    }
  };
  collect(content.toUpperCase());
  collect(content.normalize("NFC").toUpperCase().replace(/[^\p{L}\p{N}]/gu, ""));
  return out;
}

/**
 * SePay's dedup key: webhook `id` (numeric) and API `id` (UUID) name the same
 * transfer differently, so the bank reference is the shared value. Combined with
 * amount and instant so a bank reusing one reference cannot merge two payments.
 */
export function dedupKey(params: {
  reference?: string | null;
  amount: number;
  occurredAt: number | null;
  fallbackId: string;
}): string {
  const ref = String(params.reference ?? "").trim();
  if (ref.length < 4 || params.occurredAt === null) return params.fallbackId;
  return `ref:${ref}:${params.amount}:${params.occurredAt}`;
}

/** Ambiguous characters removed, for codes shown to a human. */
export function formatCodeForHumans(code: string): string {
  return code.replace(/(.{4})(?=.)/g, "$1 ");
}
