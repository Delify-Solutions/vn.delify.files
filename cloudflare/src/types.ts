export interface Env {
  DB: D1Database;
  OBJECTS: R2Bucket;
  JWT_SECRET: string;
  ADMIN_TOKEN: string;
  /** 32-byte base64 key that encrypts provider credentials at rest. */
  PAYMENT_SECRET_KEY: string;
  PUBLIC_URL: string;
  FREE_QUOTA_BYTES: string;
  PREMIUM_QUOTA_BYTES: string;
  TOKEN_TTL_SECONDS: string;
  GOOGLE_CLIENT_ID?: string;
  GOOGLE_CLIENT_SECRET?: string;
  MICROSOFT_CLIENT_ID?: string;
  MICROSOFT_CLIENT_SECRET?: string;
  MICROSOFT_TENANT?: string;
  DISCORD_CLIENT_ID?: string;
  DISCORD_CLIENT_SECRET?: string;
  TELEGRAM_CLIENT_ID?: string;
  TELEGRAM_CLIENT_SECRET?: string;
  ASSETS?: Fetcher;
  /** Cloudflare Email Routing send binding. Optional: admin reset mail degrades. */
  EMAIL?: {
    send(message: {
      to: string;
      from: string;
      subject: string;
      text?: string;
      html?: string;
      raw?: Response;
    }): Promise<unknown>;
  };
  /** Verified sender on a zone with Email Routing enabled. */
  MAIL_FROM?: string;
  /** Bootstrap admin account created on first use (default contact@delify.vn). */
  BOOTSTRAP_ADMIN_EMAIL?: string;
}

export interface UserRow {
  id: string;
  email: string;
  password_hash: string | null;
  display_name: string | null;
  created_at: number;
  updated_at: number;
  plan: string;
  plan_expires_at: number | null;
  revision: number;
  vault_salt: string | null;
  manifest: ArrayBuffer | null;
  manifest_updated_at: number | null;
  quota_bytes: number;
  used_bytes: number;
}

export interface ProductRow {
  id: string;
  title: string;
  description: string;
  price_vnd: number;
  /** USD price for the Binance USDT method; 0 disables that method. */
  price_usdt: number;
  period_days: number;
  benefits: string;
  active: number;
  sort_order: number;
  updated_at: number;
}

export function intEnv(value: string | undefined, fallback: number): number {
  const parsed = Number(value);
  return Number.isFinite(parsed) && parsed > 0 ? Math.floor(parsed) : fallback;
}

export function nowMs(): number {
  return Date.now();
}

export function normalizeEmail(raw: string): string {
  return raw.trim().toLowerCase();
}

const EMAIL_PATTERN = /^[^@\s]+@[^@\s]+\.[^@\s]+$/;
const OBJECT_ID_PATTERN = /^[a-f0-9]{64}$/;

export function isValidEmail(email: string): boolean {
  return email.length >= 3 && email.length <= 320 && EMAIL_PATTERN.test(email);
}

export function isValidPassword(password: string): boolean {
  return password.length >= 8 && password.length <= 1024;
}

export function isValidObjectId(id: string): boolean {
  return OBJECT_ID_PATTERN.test(id);
}
