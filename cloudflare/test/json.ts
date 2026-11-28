/**
 * Test-side JSON readers.
 *
 * Responses come from our own worker, but the type is still `unknown`; these helpers
 * narrow once so assertions read typed fields instead of inline casts.
 */
export interface JsonRecord {
  [key: string]: unknown;
}

export async function jsonObject(response: Response): Promise<JsonRecord> {
  const value: unknown = await response.json();
  if (value === null || typeof value !== "object" || Array.isArray(value)) {
    throw new Error("expected a JSON object");
  }
  return value as JsonRecord;
}

export function stringField(record: JsonRecord, key: string): string {
  const value = record[key];
  if (typeof value !== "string") throw new Error(`expected string at ${key}`);
  return value;
}

export function numberField(record: JsonRecord, key: string): number {
  const value = record[key];
  if (typeof value !== "number") throw new Error(`expected number at ${key}`);
  return value;
}

export function objectField(record: JsonRecord, key: string): JsonRecord {
  const value = record[key];
  if (value === null || typeof value !== "object" || Array.isArray(value)) {
    throw new Error(`expected object at ${key}`);
  }
  return value as JsonRecord;
}

export function arrayField(record: JsonRecord, key: string): unknown[] {
  const value = record[key];
  if (!Array.isArray(value)) throw new Error(`expected array at ${key}`);
  return value;
}
