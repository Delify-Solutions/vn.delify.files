import { HTTPException } from "hono/http-exception";

/**
 * Reads a JSON body as a record. Untrusted input: missing/invalid JSON becomes `{}`, so
 * handlers can read optional fields without casts and without trusting the shape.
 */
export async function readJson(request: Request): Promise<Record<string, unknown>> {
  try {
    const value = await request.json();
    return value !== null && typeof value === "object" && !Array.isArray(value)
      ? (value as Record<string, unknown>)
      : {};
  } catch {
    return {};
  }
}

export function str(body: Record<string, unknown>, key: string, fallback = ""): string {
  const value = body[key];
  return typeof value === "string" ? value : fallback;
}

export function num(body: Record<string, unknown>, key: string, fallback: number): number {
  const value = body[key];
  if (typeof value === "number" && Number.isFinite(value)) return value;
  if (typeof value === "string" && value.trim() !== "") {
    const parsed = Number(value);
    if (Number.isFinite(parsed)) return parsed;
  }
  return fallback;
}

export function bool(body: Record<string, unknown>, key: string, fallback = false): boolean {
  const value = body[key];
  return typeof value === "boolean" ? value : fallback;
}

export function strArray(body: Record<string, unknown>, key: string): string[] {
  const value = body[key];
  return Array.isArray(value) ? value.filter((item): item is string => typeof item === "string") : [];
}

export function requireString(body: Record<string, unknown>, key: string, code = "invalid_request"): string {
  const value = str(body, key);
  if (!value) throw new HTTPException(400, { message: code });
  return value;
}

/** Sanitizes an id used in D1 keys/queries: letters, digits, dash, underscore. */
export function safeId(value: string): string {
  return value.replace(/[^a-zA-Z0-9_-]/g, "");
}
