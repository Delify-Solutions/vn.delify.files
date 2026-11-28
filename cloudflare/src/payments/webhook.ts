import { HTTPException } from "hono/http-exception";
import { timingSafeEqual } from "../crypto";
import { nowMs, type Env } from "../types";
import { decryptSecrets } from "./secrets";
import { ingestTransaction, expireOrders } from "./reconcile";
import { accountKey, normalizeSepay } from "./providers";

/**
 * SePay webhook: the only unauthenticated payment endpoint.
 *
 * Ported from derouter `src/lib/payments/webhook.js`. It authenticates itself with
 * the provider's webhook key (constant-time), then answers `{success:true}` for
 * every authenticated request — including duplicates and needs-review rows —
 * because SePay retries anything else and a retry loop on a wrong-amount transfer
 * would page the admin forever.
 */

export const MAX_BODY_BYTES = 64 * 1024;

interface ProviderRecord {
  id: string;
  kind: string;
  name: string;
  config: string;
  secrets: string;
}

/** The active SePay provider whose webhook key verifies `authorization`, or null. */
async function findProviderForAuth(
  env: Env,
  authorization: string | null,
): Promise<{ provider: ProviderRecord; secrets: Record<string, string> } | null> {
  if (!authorization) return null;
  const match = /^Apikey\s+(.+)$/i.exec(authorization.trim());
  if (!match) return null;
  const given = match[1]?.trim() ?? "";
  if (!given) return null;

  const rows = await env.DB.prepare(
    "SELECT id, kind, name, config, secrets FROM payment_providers WHERE kind = 'sepay' AND is_active = 1",
  ).all<ProviderRecord>();

  for (const provider of rows.results) {
    let secrets: Record<string, string>;
    try {
      secrets = await decryptSecrets(env, provider.secrets);
    } catch {
      continue; // A row whose key no longer decrypts must not block the others.
    }
    const key = secrets.webhookKey;
    if (key && timingSafeEqual(given, key)) return { provider, secrets };
  }
  return null;
}

export async function handleSepayWebhook(
  env: Env,
  request: Request,
): Promise<{ status: number; body: { success: boolean; outcome?: string } }> {
  const denied = { status: 401, body: { success: false } };

  const text = await request.text();
  if (text.length > MAX_BODY_BYTES) return { status: 413, body: { success: false } };

  const auth = await findProviderForAuth(env, request.headers.get("Authorization"));
  if (!auth) return denied;

  let payload: Record<string, unknown>;
  try {
    const parsed: unknown = JSON.parse(text);
    if (parsed === null || typeof parsed !== "object" || Array.isArray(parsed)) return denied;
    payload = parsed as Record<string, unknown>;
  } catch {
    return { status: 400, body: { success: false } };
  }

  const tx = normalizeSepay(payload);
  if (!tx) return { status: 400, body: { success: false } };

  const config = safeParse(auth.provider.config);
  // SePay sends both the bank account and, for a virtual account, the VA the
  // customer paid into. A coincidental code in the memo of money that landed in a
  // different account must never approve an order.
  const configuredAccount = typeof config.accountNumber === "string" ? config.accountNumber : null;
  const reachedAccount = receivingAccount(config, tx);

  const settings = await env.DB.prepare("SELECT value FROM config WHERE key = 'pay:prefix'").first<{
    value: string;
  }>();

  const result = await ingestTransaction(env, {
    providerId: auth.provider.id,
    kind: "sepay",
    tx,
    via: "webhook",
    prefix: settings?.value ?? "DF",
    forceReason: reachedAccount ? null : "wrong_provider",
    now: nowMs(),
  });

  // Any authenticated delivery is ack'd, whatever the reconciliation outcome.
  void configuredAccount;
  return { status: 200, body: { success: true, outcome: result.outcome } };
}

function receivingAccount(config: Record<string, unknown>, tx: { accountNumber: string | null; subAccount: string | null }): boolean {
  const want = accountKey(config["accountNumber"]);
  if (!want) return true;
  const reported = [tx.accountNumber, tx.subAccount].map(accountKey).filter(Boolean);
  if (reported.length === 0) return true;
  return reported.includes(want);
}

function safeParse(value: string): Record<string, unknown> {
  try {
    const parsed: unknown = JSON.parse(value);
    if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) return parsed as Record<string, unknown>;
  } catch {
    /* ignore */
  }
  return {};
}

/** Shared by the cron and the order expiry sweep. */
export async function sweepExpiredOrders(env: Env): Promise<number> {
  return expireOrders(env);
}

export { HTTPException };
