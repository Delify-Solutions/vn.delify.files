import { env, SELF } from "cloudflare:test";
import { signToken } from "../src/crypto";
import type { Env } from "../src/types";

export const testEnv = env as unknown as Env;

export async function api(path: string, init: RequestInit = {}): Promise<Response> {
  return SELF.fetch(`https://example.com${path}`, init);
}

export async function registerUser(
  email: string,
  password = "correct horse battery",
): Promise<{ token: string; id: string }> {
  const response = await api("/auth/register", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ email, password, deviceName: "test" }),
  });
  const body = (await response.json()) as { token: string; user: { id: string } };
  return { token: body.token, id: body.user.id };
}

export function auth(token: string, extra: Record<string, string> = {}): Record<string, string> {
  return { Authorization: `Bearer ${token}`, ...extra };
}

export async function makePremium(userId: string, days = 30): Promise<void> {
  await testEnv.DB.prepare("UPDATE users SET plan = 'premium', plan_expires_at = ?, quota_bytes = ? WHERE id = ?")
    .bind(Date.now() + days * 86_400_000, 10 * 1024 * 1024, userId)
    .run();
}

export { signToken };
