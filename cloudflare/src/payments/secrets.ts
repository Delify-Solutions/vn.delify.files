import { fromBase64, randomToken, toBase64 } from "../crypto";
import type { Env } from "../types";

/**
 * Encryption for provider credentials at rest.
 *
 * derouter stores secrets with a dedicated key and returns only "set" + last four
 * characters. Same rule here: webhook keys, API tokens and bank passwords are never
 * echoed by the API after saving.
 *
 * Key: `PAYMENT_SECRET_KEY` (base64, 32 bytes). Without it the worker refuses to
 * store providers rather than writing plaintext credentials into D1.
 */

const ALGORITHM = "AES-GCM";

async function importKey(env: Env): Promise<CryptoKey> {
  const raw = env.PAYMENT_SECRET_KEY;
  if (!raw) throw new Error("PAYMENT_SECRET_KEY is not configured");
  let bytes: Uint8Array;
  try {
    bytes = fromBase64(raw);
  } catch {
    bytes = new TextEncoder().encode(raw);
  }
  if (bytes.length !== 32) {
    throw new Error("PAYMENT_SECRET_KEY must be 32 bytes (base64-encoded or raw)");
  }
  return crypto.subtle.importKey("raw", bytes, ALGORITHM, false, ["encrypt", "decrypt"]);
}

/** Encrypts a JSON object of secrets. Output is `base64(nonce||ciphertext||tag)`. */
export async function encryptSecrets(env: Env, value: Record<string, string>): Promise<string> {
  const key = await importKey(env);
  const nonce = crypto.getRandomValues(new Uint8Array(12));
  const plaintext = new TextEncoder().encode(JSON.stringify(value));
  const cipher = new Uint8Array(
    await crypto.subtle.encrypt({ name: ALGORITHM, iv: nonce }, key, plaintext),
  );
  const combined = new Uint8Array(nonce.length + cipher.length);
  combined.set(nonce, 0);
  combined.set(cipher, nonce.length);
  return toBase64(combined);
}

export async function decryptSecrets(env: Env, stored: string | null): Promise<Record<string, string>> {
  if (!stored) return {};
  const key = await importKey(env);
  const combined = fromBase64(stored);
  const nonce = combined.slice(0, 12);
  const cipher = combined.slice(12);
  const plaintext = await crypto.subtle.decrypt({ name: ALGORITHM, iv: nonce }, key, cipher);
  const parsed: unknown = JSON.parse(new TextDecoder().decode(plaintext));
  if (parsed === null || typeof parsed !== "object" || Array.isArray(parsed)) return {};
  const out: Record<string, string> = {};
  for (const [name, item] of Object.entries(parsed)) {
    if (typeof item === "string") out[name] = item;
  }
  return out;
}

/** What the admin API may return: whether each secret is set, plus its last 4 chars. */
export function secretPreview(secrets: Record<string, string>): Record<string, string | null> {
  const out: Record<string, string | null> = {};
  for (const [name, value] of Object.entries(secrets)) {
    out[name] = value ? `đã lưu (…${value.slice(-4)})` : null;
  }
  return out;
}

export function newWebhookKey(): string {
  return randomToken(24);
}
